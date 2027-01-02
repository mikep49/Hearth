package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/netns"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

const testDomain = "tail-test.ts.net"

// startTailnet runs a pretend Tailscale with one device on it, "casaos", that serves a page on port 80.
func startTailnet(t *testing.T) *testcontrol.Server {
	t.Helper()
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	control := &testcontrol.Server{
		DERPMap:        startRelay(t),
		DNSConfig:      &tailcfg.DNSConfig{Proxied: true},
		MagicDNSDomain: testDomain,
		RequireAuth:    true,
		AllOnline:      true,
		Logf:           logger.Discard,
	}
	control.HTTPTestServer = httptest.NewServer(control)
	t.Cleanup(control.HTTPTestServer.Close)

	casaos := &tsnet.Server{
		Dir: t.TempDir(), Hostname: "casaos", ControlURL: control.HTTPTestServer.URL,
		Store: new(mem.Store), Ephemeral: true, Logf: logger.Discard, UserLogf: logger.Discard,
	}
	t.Cleanup(func() { casaos.Close() })
	lc, err := casaos.LocalClient()
	if err != nil {
		t.Fatal(err)
	}
	eventually(t, "casaos to join", func() bool {
		st, err := lc.StatusWithoutPeers(context.Background())
		if err != nil {
			t.Fatal(err)
		}
		if st.AuthURL != "" {
			control.CompleteAuth(st.AuthURL)
		}
		return st.BackendState == ipn.Running.String()
	})
	ln, err := casaos.Listen("tcp", ":80")
	if err != nil {
		t.Fatal(err)
	}
	go http.Serve(ln, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Proxy-Authorization") != "" || r.Header.Get(serverAuthHeader) != "" {
			t.Error("the proxy's login was passed on")
		}
		if r.URL.Path == "/film" && r.Method == "POST" {
			n, _ := io.Copy(io.Discard, r.Body)
			fmt.Fprint(w, n)
			return
		}
		if r.URL.Path == "/film.mp4" {
			w.Header().Set("Content-Length", fmt.Sprint(filmSize))
			io.CopyN(w, zeros{}, filmSize)
			return
		}
		fmt.Fprintf(w, "%s %s%s", r.Method, r.Host, r.URL.Path)
	}))
	return control
}

// startRelay runs a DERP relay on 127.0.0.1, and a STUN server. It does what Tailscale's own
// integration.RunDERPAndSTUN does, whose package needs parts of Tailscale that tags.txt leaves out.
func startRelay(t *testing.T) *tailcfg.DERPMap {
	t.Helper()
	relay := derpserver.New(key.NewNode(), logger.Discard)
	srv := httptest.NewUnstartedServer(derpserver.Handler(relay))
	srv.Config.ErrorLog = logger.StdLogger(logger.Discard)
	srv.Config.TLSNextProto = map[string]func(*http.Server, *tls.Conn, http.Handler){}
	srv.StartTLS()
	stun, stopSTUN := stuntest.Serve(t)
	t.Cleanup(func() {
		srv.CloseClientConnections()
		srv.Close()
		relay.Close()
		stopSTUN()
	})
	return &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{1: {
		RegionID: 1, RegionCode: "test",
		Nodes: []*tailcfg.DERPNode{{
			Name: "1a", RegionID: 1, HostName: "127.0.0.1", IPv4: "127.0.0.1", IPv6: "none",
			DERPPort: srv.Listener.Addr().(*net.TCPAddr).Port, STUNPort: stun.Port, STUNTestIP: "127.0.0.1",
			InsecureForTests: true,
		}},
	}}}
}

func testConfig(t *testing.T, control *testcontrol.Server) config {
	return config{
		Dir:        filepath.Join(t.TempDir(), "tailnet"),
		Hostname:   "hearth-test",
		Key:        []byte("0123456789abcdef0123456789abcdef"),
		ControlURL: control.HTTPTestServer.URL,
	}
}

// signIn presses the button on the page the device asks to sign in on.
func signIn(t *testing.T, n *node, control *testcontrol.Server) {
	t.Helper()
	eventually(t, "a page to sign in on", func() bool {
		st := statusOf(t, n)
		return st.AuthURL != "" && control.CompleteAuth(st.AuthURL)
	})
	if err := n.ready(soon(t)); err != nil && codeOf(err) != codeSignedOut {
		t.Fatalf("ready: %v", err)
	}
	eventually(t, "the device to connect", func() bool { return n.ready(soon(t)) == nil })
}

func statusOf(t *testing.T, n *node) *ipnstate.Status {
	t.Helper()
	body, _, err := n.status(soon(t))
	if err != nil {
		t.Fatal(err)
	}
	st := new(ipnstate.Status)
	if err := json.Unmarshal(body, st); err != nil {
		t.Fatal(err)
	}
	return st
}

func soon(t *testing.T) context.Context {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	t.Cleanup(cancel)
	return ctx
}

func eventually(t *testing.T, what string, done func() bool) {
	t.Helper()
	for end := time.Now().Add(30 * time.Second); time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
		if done() {
			return
		}
	}
	t.Fatalf("waited too long for %s", what)
}

func codeOf(err error) string {
	var f *failure
	if errors.As(err, &f) {
		return f.Code
	}
	return ""
}

// connect opens a connection through the proxy the way Hearth's own sockets do.
func connect(t *testing.T, p *proxy, addr, token string) (net.Conn, *http.Response) {
	t.Helper()
	conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", p.port))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	req := &http.Request{Method: "CONNECT", URL: &url.URL{Opaque: addr}, Host: addr, Header: http.Header{}}
	if token != "" {
		auth := &http.Request{Header: http.Header{}}
		auth.SetBasicAuth(proxyUser, token)
		req.Header.Set("Proxy-Authorization", auth.Header.Get("Authorization"))
	}
	req.Header.Set(timeoutHeader, "8000")
	if err := req.Write(conn); err != nil {
		t.Fatal(err)
	}
	res, err := http.ReadResponse(bufio.NewReader(conn), req)
	if err != nil {
		t.Fatal(err)
	}
	return conn, res
}

// browser is an HTTP client that goes through the proxy the way the in-app browser does.
func browser(p *proxy) *http.Client {
	proxyURL := &url.URL{Scheme: "http", Host: fmt.Sprintf("127.0.0.1:%d", p.port), User: url.UserPassword(proxyUser, p.token)}
	return &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(proxyURL), DisableKeepAlives: true}, Timeout: 20 * time.Second}
}

func get(t *testing.T, c *http.Client, url string) string {
	t.Helper()
	res, err := c.Get(url)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(body)
}

func TestSignInAndConnect(t *testing.T) {
	control := startTailnet(t)
	cfg := testConfig(t, control)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(true)
	p, err := n.start(cfg)
	if err != nil {
		t.Fatal(err)
	}

	// Before signing in, connections fail right away with the reason.
	eventually(t, "a page to sign in on", func() bool { return statusOf(t, n).AuthURL != "" })
	_, res := connect(t, p, "casaos:80", p.token)
	if got := res.Header.Get(errorHeader); got != codeSignedOut {
		t.Errorf("before signing in: %s %q, want %q", res.Status, got, codeSignedOut)
	}

	signIn(t, n, control)

	ips, err := n.resolve(soon(t), "casaos")
	if err != nil || len(ips) != 2 || !ips[0].Is4() {
		t.Fatalf("resolve: %v, %v; want an IPv4 and an IPv6 address", ips, err)
	}
	for _, host := range []string{"casaos", "CasaOS." + testDomain + ".", ips[0].String(), "[" + ips[1].String() + "]"} {
		conn, res := connect(t, p, host+":80", p.token)
		if res.StatusCode != 200 {
			t.Errorf("CONNECT %s: %s %q", host, res.Status, res.Header.Get(errorHeader))
			continue
		}
		fmt.Fprint(conn, "GET /hello HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
		if body, err := io.ReadAll(conn); err != nil || !strings.HasSuffix(string(body), "GET x/hello") {
			t.Errorf("through %s: %q, %v", host, body, err)
		}
	}
	if got, want := get(t, browser(p), "http://casaos/page"), "GET casaos/page"; got != want {
		t.Errorf("a page in the browser: %q, want %q", got, want)
	}

	// Android's media player asks the proxy itself, with headers that say what it's after.
	played := func(token string) (int, string) {
		req, _ := http.NewRequest("GET", fmt.Sprintf("http://127.0.0.1:%d/film", p.port), nil)
		auth := &http.Request{Header: http.Header{}}
		auth.SetBasicAuth(proxyUser, token)
		req.Header.Set(serverHeader, "http://casaos")
		req.Header.Set(serverAuthHeader, auth.Header.Get("Authorization"))
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		body, _ := io.ReadAll(res.Body)
		return res.StatusCode, string(body)
	}
	if status, body := played(p.token); status != 200 || body != "GET casaos/film" {
		t.Errorf("for the media player: %d %q", status, body)
	}
	if status, _ := played("wrong"); status != http.StatusProxyAuthRequired {
		t.Errorf("for a media player with the wrong token: %d", status)
	}

	// Nobody else gets in.
	for _, token := range []string{"", "wrong"} {
		_, res := connect(t, p, "casaos:80", token)
		if res.StatusCode != http.StatusProxyAuthRequired || !strings.Contains(res.Header.Get("Proxy-Authenticate"), p.realm) {
			t.Errorf("with the token %q: %s", token, res.Status)
		}
	}

	for addr, want := range map[string]string{
		"casaos:81":                  codeRefused,
		"100.99.1.2:80":              codeUnknown,
		"localhost:80":               codeUnknown, // names of the tailnet's kind are never looked up anywhere else
		"gone." + testDomain + ":80": codeUnknown,
		"nas.tail-other.ts.net:80":   codeUnknown, // nor are those of other tailnets, except for what Funnel publishes
	} {
		_, res := connect(t, p, addr, p.token)
		if got := res.Header.Get(errorHeader); got != want {
			t.Errorf("CONNECT %s: %s %q, want %q", addr, res.Status, got, want)
		}
	}

	// Anything off the tailnet goes straight there.
	direct := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, "direct") }))
	defer direct.Close()
	conn, res := connect(t, p, strings.TrimPrefix(direct.URL, "http://"), p.token)
	if res.StatusCode != 200 {
		t.Errorf("off the tailnet: %s", res.Status)
	}
	conn.Close()
}

// filmSize is more than any buffer on the way holds.
const filmSize = 24 << 20

// zeros is as many zeros as anyone wants to read.
type zeros struct{}

func (zeros) Read(b []byte) (int, error) {
	clear(b)
	return len(b), nil
}

func TestBigFiles(t *testing.T) {
	control := startTailnet(t)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(true)
	p, err := n.start(testConfig(t, control))
	if err != nil {
		t.Fatal(err)
	}
	signIn(t, n, control)

	began := time.Now()
	res, err := browser(p).Get("http://casaos/film.mp4")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if got, err := io.Copy(io.Discard, res.Body); err != nil || got != filmSize {
		t.Errorf("downloaded %d bytes of %d: %v", got, filmSize, err)
	}
	t.Logf("down in %v", time.Since(began))

	began = time.Now()
	res, err = browser(p).Post("http://casaos/film", "video/mp4", io.LimitReader(zeros{}, filmSize))
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if body, err := io.ReadAll(res.Body); err != nil || string(body) != fmt.Sprint(filmSize) {
		t.Errorf("uploaded %s bytes of %d: %v", body, filmSize, err)
	}
	t.Logf("up in %v", time.Since(began))
}

func TestStaysSignedIn(t *testing.T) {
	control := startTailnet(t)
	cfg := testConfig(t, control)
	n := new(node)
	t.Cleanup(n.stop)
	if _, err := n.start(cfg); err != nil {
		t.Fatal(err)
	}
	signIn(t, n, control)
	before := statusOf(t, n).Self.TailscaleIPs
	n.stop()
	if _, _, err := n.status(soon(t)); codeOf(err) != codeOff {
		t.Errorf("status while off: %v", err)
	}

	p, err := n.start(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if err := n.ready(soon(t)); err != nil {
		t.Fatalf("after starting again: %v", err)
	}
	if after := statusOf(t, n).Self.TailscaleIPs; fmt.Sprint(after) != fmt.Sprint(before) {
		t.Errorf("it's another device now: %v, was %v", after, before)
	}
	if got := get(t, browser(p), "http://casaos/"); got != "GET casaos/" {
		t.Errorf("after starting again: %q", got)
	}

	// The keys aren't on the phone for anyone to read.
	saved, err := os.ReadFile(filepath.Join(cfg.Dir, "login"))
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(saved), "privkey") || strings.Contains(string(saved), "_machinekey") {
		t.Error("the login is saved in the clear")
	}

	if err := n.signOut(soon(t)); err != nil {
		t.Errorf("signOut: %v", err)
	}
	if _, err := os.Stat(cfg.Dir); !os.IsNotExist(err) {
		t.Errorf("signing out left the login behind: %v", err)
	}
	if _, err := n.start(cfg); err != nil {
		t.Fatal(err)
	}
	if err := n.ready(soon(t)); codeOf(err) != codeSignedOut {
		t.Errorf("after signing out: %v", err)
	}
}

func TestSignsInAgain(t *testing.T) {
	control := startTailnet(t)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(true)
	if _, err := n.start(testConfig(t, control)); err != nil {
		t.Fatal(err)
	}
	signIn(t, n, control)

	// Not with SetExpireAllNodes: that refuses new keys too, so there'd be no page to sign in on, and turning
	// it off brings the old sign-in back by itself.
	nodes := func() (list []*tailcfg.Node) {
		for _, device := range control.AllNodes() {
			if device.Hostinfo.Hostname() == "hearth-test" {
				list = append(list, device)
			}
		}
		return list
	}
	before := nodes()
	if len(before) != 1 {
		t.Fatalf("the tailnet has it %d times", len(before))
	}
	before[0].KeyExpiry = time.Now().Add(-time.Minute)
	control.UpdateNode(before[0])
	eventually(t, "the sign-in to end", func() bool { return codeOf(n.ready(soon(t))) == codeSignedOut })
	if err := n.signIn(soon(t)); err != nil {
		t.Fatal(err)
	}
	eventually(t, "a page to sign in on again", func() bool {
		st := statusOf(t, n)
		return st.AuthURL != "" && control.CompleteAuth(st.AuthURL)
	})
	// Tailscale gives a new key a new expiry time, but the pretend one copies the old key's.
	for _, device := range nodes() {
		if device.Key != before[0].Key {
			device.KeyExpiry = time.Time{}
			control.UpdateNode(device)
		}
	}
	eventually(t, "the device to connect again", func() bool { return n.ready(soon(t)) == nil })
	if statusOf(t, n).Self.PublicKey == before[0].Key {
		t.Error("it's connected with the key that had expired")
	}
}

func TestRestsAndWakesUp(t *testing.T) {
	old := restAfter
	restAfter = 200 * time.Millisecond
	defer func() { restAfter = old }()
	control := startTailnet(t)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(true)
	p, err := n.start(testConfig(t, control))
	if err != nil {
		t.Fatal(err)
	}
	signIn(t, n, control)
	resting := func() bool {
		_, resting, err := n.status(soon(t))
		if err != nil {
			t.Fatal(err)
		}
		return resting
	}

	time.Sleep(3 * restAfter)
	if resting() {
		t.Error("it rests with the app on screen")
	}

	conn, res := connect(t, p, "casaos:80", p.token)
	if res.StatusCode != 200 {
		t.Fatalf("CONNECT: %s", res.Status)
	}
	n.setFront(false)
	time.Sleep(3 * restAfter)
	if resting() {
		t.Error("it rests with a connection open")
	}
	conn.Close()
	eventually(t, "it to rest", resting)
	if st := statusOf(t, n); st.BackendState != ipn.Stopped.String() {
		t.Errorf("resting, it's %s", st.BackendState)
	}

	if got := get(t, browser(p), "http://casaos/awake"); got != "GET casaos/awake" {
		t.Errorf("after resting: %q", got)
	}
	eventually(t, "it to rest again", resting)
}

// The page to sign in on covers the app, so the device is signed in while the app is off screen.
func TestStaysAwakeToSignIn(t *testing.T) {
	old := restAfter
	restAfter = 5 * time.Millisecond
	defer func() { restAfter = old }()
	control := startTailnet(t)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(false)
	if _, err := n.start(testConfig(t, control)); err != nil {
		t.Fatal(err)
	}
	eventually(t, "a page to sign in on", func() bool {
		st := statusOf(t, n)
		return st.AuthURL != "" && control.CompleteAuth(st.AuthURL)
	})
	// The app asks once a second, and not at all while Android has it frozen.
	time.Sleep(3 * time.Second)
	if st := statusOf(t, n); st.BackendState != ipn.Running.String() {
		t.Errorf("signed in, it's %s", st.BackendState)
	}
	eventually(t, "it to rest once the app knows", func() bool {
		_, resting, err := n.status(soon(t))
		return err == nil && resting
	})
}

func TestNoNetwork(t *testing.T) {
	old := giveUpAfter
	giveUpAfter = 300 * time.Millisecond
	defer func() { giveUpAfter = old }()
	control := startTailnet(t)
	n := new(node)
	t.Cleanup(n.stop)
	n.setFront(true)
	p, err := n.start(testConfig(t, control))
	if err != nil {
		t.Fatal(err)
	}
	signIn(t, n, control)
	conn, res := connect(t, p, "casaos:80", p.token)
	if res.StatusCode != 200 {
		t.Fatalf("CONNECT: %s", res.Status)
	}
	conn.SetDeadline(time.Now().Add(20 * time.Second))

	// From Wi-Fi to mobile data, with a moment of nothing in between.
	n.setOffline(true)
	time.Sleep(giveUpAfter / 3)
	n.setOffline(false)
	time.Sleep(2 * giveUpAfter)
	fmt.Fprint(conn, "GET /still HTTP/1.1\r\nHost: x\r\n\r\n")
	if res, err := http.ReadResponse(bufio.NewReader(conn), nil); err != nil {
		t.Errorf("a moment without a network ended the connection: %v", err)
	} else if body, _ := io.ReadAll(res.Body); string(body) != "GET x/still" {
		t.Errorf("after a moment without a network: %q", body)
	}

	n.setOffline(true)
	began := time.Now()
	if _, err := conn.Read(make([]byte, 1)); err == nil || time.Since(began) > 5*time.Second {
		t.Errorf("without a network, the connection is still there after %v: %v", time.Since(began), err)
	}
	began = time.Now()
	_, res = connect(t, p, "casaos:80", p.token)
	if got := res.Header.Get(errorHeader); got != codeConnecting || time.Since(began) > time.Second {
		t.Errorf("without a network: %s %q after %v", res.Status, got, time.Since(began))
	}

	n.setOffline(false)
	if got := get(t, browser(p), "http://casaos/back"); got != "GET casaos/back" {
		t.Errorf("with a network again: %q", got)
	}
}

func TestLoginStore(t *testing.T) {
	path := filepath.Join(t.TempDir(), "login")
	key := []byte("0123456789abcdef0123456789abcdef")
	s, err := openStore(path, key)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.ReadState("a"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Errorf("reading nothing: %v", err)
	}
	for id, v := range map[ipn.StateKey]string{"a": "secret one", "b": "secret two", "c": "gone"} {
		if err := s.WriteState(id, []byte(v)); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.WriteState("c", nil); err != nil {
		t.Fatal(err)
	}

	again, err := openStore(path, key)
	if err != nil {
		t.Fatal(err)
	}
	if v, err := again.ReadState("b"); err != nil || string(v) != "secret two" {
		t.Errorf("read back %q, %v", v, err)
	}
	if _, err := again.ReadState("c"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Errorf("a deleted value is still there: %v", err)
	}
	if raw, _ := os.ReadFile(path); strings.Contains(string(raw), "secret") {
		t.Error("the file isn't encrypted")
	}

	if _, err := openStore(path, []byte("another key, also 32 bytes long!")); codeOf(err) != codeState {
		t.Errorf("with another key: %v", err)
	}
	os.WriteFile(path, []byte("short"), 0o600)
	if _, err := openStore(path, key); codeOf(err) != codeState {
		t.Errorf("a damaged file: %v", err)
	}
	if _, err := openStore(path, []byte("too short")); err == nil {
		t.Error("a short key is taken")
	}
}

func TestNetworkFromTheApp(t *testing.T) {
	list := network{Interfaces: []netInterface{{
		Name: "wlan0", Index: 7, MTU: 1500, Up: true, Multicast: true,
		Addresses: []string{"192.168.1.5/24", "fe80::1/64", "nonsense"},
	}, {Name: "lo", Index: 1, Up: true, Loopback: true}}}.toNetmon()
	if len(list) != 2 {
		t.Fatalf("%d interfaces", len(list))
	}
	wlan := list[0]
	if !wlan.IsUp() || wlan.IsLoopback() || !list[1].IsLoopback() {
		t.Errorf("flags: %v, %v", wlan.Flags, list[1].Flags)
	}
	addrs, err := wlan.Addrs()
	if err != nil || fmt.Sprint(addrs) != "[192.168.1.5/24 fe80::1/64]" {
		t.Errorf("addresses: %v, %v", addrs, err)
	}
	if addrs, err := list[1].Addrs(); err != nil || len(addrs) != 0 {
		t.Errorf("an interface without addresses has %v, %v", addrs, err)
	}
}

func TestCall(t *testing.T) {
	for body, want := range map[string]string{
		`{"op":"status"}`: `{"error":{"code":"off","message":"Tailscale is off"}}`,
		`{"op":"dance"}`:  `{"error":{"code":"other","message":"unknown op dance"}}`,
		`{"op":"front"}`:  `{}`,
	} {
		if got := string(call([]byte(body))); got != want {
			t.Errorf("%s: %s, want %s", body, got, want)
		}
	}
	if got := string(call([]byte("nonsense"))); !strings.Contains(got, "bad request") {
		t.Errorf("nonsense: %s", got)
	}
}
