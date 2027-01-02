// A pretend tailnet for trying out Hearth's Tailscale sign-in without a Tailscale account: a server to sign in
// to, a relay, and one device called "casaos" that passes its ports on to this computer.
//
//	go run ./testnet -host 192.168.1.10 -forward 80=127.0.0.1:8765,22=127.0.0.1:2222
//
// The host is this computer's address on a network the phone or emulator can reach. 127.0.0.1 works too, with
// `adb reverse` for both ports it prints. Debug builds of Hearth sign in here instead of to Tailscale when told to:
//
//	echo -n http://192.168.1.10:9123 | adb shell "run-as dev.hearth.casaos sh -c 'cat > files/tailnet-control-url'"
package main

import (
	"context"
	"crypto/tls"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"strings"
	"sync"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/envknob"
	"tailscale.com/ipn/store/mem"
	"tailscale.com/net/netns"
	"tailscale.com/net/stun"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

var (
	host    = flag.String("host", "127.0.0.1", "this computer's address, as the phone reaches it")
	port    = flag.Int("port", 9123, "port to sign in on; the relay takes the next one")
	forward = flag.String("forward", "80=127.0.0.1:8765", "ports of the casaos device, and where each leads")
	expire  = flag.Bool("expire", false, "offer http://host:port/expire, which ends every login but that of casaos")
)

func main() {
	flag.Parse()
	envknob.SetNoLogsNoSupport()
	netns.SetEnabled(false)

	control := &testcontrol.Server{
		DERPMap:         startRelay(*host, *port+1),
		DNSConfig:       &tailcfg.DNSConfig{Proxied: true},
		MagicDNSDomain:  "tail-test.ts.net",
		RequireAuth:     true,
		AllOnline:       true,
		ExplicitBaseURL: fmt.Sprintf("http://%s:%d", *host, *port),
		Logf:            logger.Discard,
	}
	logins := &logins{control: control, ended: map[key.NodePublic]bool{}}
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		// The pretend Tailscale panics when asked for anything else, and browsers want a favicon.ico.
		switch first, _, _ := strings.Cut(strings.TrimPrefix(r.URL.Path, "/"), "/"); first {
		case "key", "machine", "ts2021", "c2n", "generate_204":
			control.ServeHTTP(w, r)
		default:
			http.NotFound(w, r)
		}
	})
	mux.HandleFunc("GET /auth/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		io.WriteString(w, `<!doctype html><meta name="viewport" content="width=device-width"><title>Pretend Tailscale</title>
<h1>Pretend Tailscale</h1><p>Connect this device to the test tailnet?</p>
<form method="post"><button style="font-size:1.5em;padding:.5em 1em">Connect</button></form>`)
	})
	mux.HandleFunc("POST /auth/", func(w http.ResponseWriter, r *http.Request) {
		if !control.CompleteAuth(r.URL.Path) {
			http.Error(w, "That sign-in has gone.", http.StatusNotFound)
			return
		}
		logins.renew()
		log.Printf("signed in: %s", r.URL.Path)
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		io.WriteString(w, `<!doctype html><meta name="viewport" content="width=device-width"><h1>Login successful</h1><p>Your device is connected.</p>`)
	})
	if *expire {
		mux.HandleFunc("/expire", func(w http.ResponseWriter, r *http.Request) {
			logins.end()
			io.WriteString(w, "expired\n")
		})
	}
	go func() { log.Fatal(http.ListenAndServe(net.JoinHostPort(*host, fmt.Sprint(*port)), mux)) }()
	time.Sleep(100 * time.Millisecond)

	dir, err := os.MkdirTemp("", "testnet")
	if err != nil {
		log.Fatal(err)
	}
	defer os.RemoveAll(dir)
	casaos := &tsnet.Server{
		Dir: dir, Hostname: "casaos", ControlURL: control.ExplicitBaseURL,
		Store: new(mem.Store), Ephemeral: true, Logf: logger.Discard, UserLogf: logger.Discard,
	}
	defer casaos.Close()
	signIn(control, casaos)
	ip4, _ := casaos.TailscaleIPs()
	for pair := range strings.SplitSeq(*forward, ",") {
		from, to, ok := strings.Cut(pair, "=")
		if !ok {
			log.Fatalf("-forward: %q isn't port=address", pair)
		}
		ln, err := casaos.Listen("tcp", ":"+from)
		if err != nil {
			log.Fatal(err)
		}
		log.Printf("http://%s:%s and casaos.tail-test.ts.net:%s lead to %s", ip4, from, from, to)
		go pass(ln, to)
	}
	log.Printf("sign in at %s; the relay is on port %d", control.ExplicitBaseURL, *port+1)
	select {}
}

// logins ends logins so that devices can sign in again. SetExpireAllNodes can't do that: while it's on, the
// pretend Tailscale refuses new keys too, and turning it off brings the old logins back.
type logins struct {
	control *testcontrol.Server

	mu    sync.Mutex
	ended map[key.NodePublic]bool
}

func (l *logins) end() {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, device := range l.control.AllNodes() {
		if device.Hostinfo.Hostname() != "casaos" {
			l.ended[device.Key] = true
			device.KeyExpiry = time.Now().Add(-time.Minute)
			l.control.UpdateNode(device)
		}
	}
}

// renew gives the key of a device that has just signed in again a new expiry time, as Tailscale does. The
// pretend one copies the old key's.
func (l *logins) renew() {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, device := range l.control.AllNodes() {
		if !device.KeyExpiry.IsZero() && !l.ended[device.Key] {
			device.KeyExpiry = time.Time{}
			l.control.UpdateNode(device)
		}
	}
}

// signIn joins the tailnet as s, pressing the button on the sign-in page itself.
func signIn(control *testcontrol.Server, s *tsnet.Server) {
	lc, err := s.LocalClient()
	if err != nil {
		log.Fatal(err)
	}
	for {
		st, err := lc.StatusWithoutPeers(context.Background())
		if err != nil {
			log.Fatal(err)
		}
		if st.BackendState == "Running" {
			return
		}
		if st.AuthURL != "" {
			control.CompleteAuth(st.AuthURL)
		}
		time.Sleep(100 * time.Millisecond)
	}
}

func pass(ln net.Listener, to string) {
	for {
		in, err := ln.Accept()
		if err != nil {
			log.Fatal(err)
		}
		go func() {
			defer in.Close()
			out, err := net.Dial("tcp", to)
			if err != nil {
				log.Print(err)
				return
			}
			defer out.Close()
			go func() {
				io.Copy(out, in)
				out.Close()
			}()
			io.Copy(in, out)
		}()
	}
}

// startRelay runs a DERP relay on host:port, and on the same UDP port the STUN server that tells devices their
// own address.
func startRelay(host string, port int) *tailcfg.DERPMap {
	relay := derpserver.New(key.NewNode(), logger.Discard)
	ln, err := net.Listen("tcp", net.JoinHostPort(host, fmt.Sprint(port)))
	if err != nil {
		log.Fatal(err)
	}
	srv := httptest.NewUnstartedServer(derpserver.Handler(relay))
	srv.Listener.Close()
	srv.Listener = ln
	srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	srv.Config.TLSNextProto = map[string]func(*http.Server, *tls.Conn, http.Handler){}
	srv.StartTLS()

	udp, err := net.ListenUDP("udp", net.UDPAddrFromAddrPort(netip.AddrPortFrom(netip.MustParseAddr(host), uint16(port))))
	if err != nil {
		log.Fatal(err)
	}
	go func() {
		buf := make([]byte, 1500)
		for {
			n, from, err := udp.ReadFromUDPAddrPort(buf)
			if err != nil {
				continue
			}
			if id, err := stun.ParseBindingRequest(buf[:n]); err == nil {
				udp.WriteToUDPAddrPort(stun.Response(id, netip.AddrPortFrom(from.Addr().Unmap(), from.Port())), from)
			}
		}
	}()

	return &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{1: {
		RegionID: 1, RegionCode: "test", RegionName: "Test",
		Nodes: []*tailcfg.DERPNode{{
			Name: "1a", RegionID: 1, HostName: host, IPv4: host, IPv6: "none",
			DERPPort: port, STUNPort: port, STUNTestIP: host, InsecureForTests: true,
		}},
	}}}
}
