package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"maps"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/hostinfo"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/net/tsaddr"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

// config is how the app wants its device.
type config struct {
	// Dir is where the device keeps its login, in the app's private storage.
	Dir string `json:"dir"`
	// TempDir is for temporary files. Android has no place for them that every app may write to.
	TempDir string `json:"tempDir"`
	// Hostname is the name it asks for on the tailnet.
	Hostname string `json:"hostname"`
	// Key encrypts the login on the phone: 32 bytes, which the app keeps encrypted with its Keystore key.
	Key []byte `json:"key"`
	// Model and OSVersion are shown for the device in Tailscale's admin console.
	Model     string `json:"model"`
	OSVersion string `json:"osVersion"`
	// ControlURL is the server to sign in to, for tests. Empty for Tailscale's own.
	ControlURL string `json:"controlUrl"`
	// Debug writes Tailscale's log to Android's.
	Debug bool `json:"debug"`
}

// debugLog takes Tailscale's log while [config.Debug] is on. Set for Android in jni_android.go.
var debugLog io.Writer = io.Discard

// restAfter is how long the device stays connected with the app out of sight and nothing using it. Android 15 and
// later take the network away from an app some five seconds after it leaves the screen, and freeze it a minute after
// that. By then the device should be resting, or it keeps trying to connect in vain.
var restAfter = 3 * time.Second

// giveUpAfter is how long the phone can be without a network before the open connections are ended. Going from
// Wi-Fi to mobile data can take a moment without one, which they get through.
var giveUpAfter = 3 * time.Second

// peersFresh is how long the list of devices on the tailnet is good for, before looking again.
const peersFresh = 10 * time.Second

// node is the app's device on the tailnet. Its zero value is a device that's off.
type node struct {
	mu    sync.Mutex // guards what's below, and held while the device is turned on and off
	srv   *tsnet.Server
	lc    *local.Client
	dir   string
	proxy *proxy

	// restMu is held while the device goes to rest or wakes up, so the two can't cross. Lock it after mu.
	restMu  sync.Mutex
	resting bool
	front   bool
	holds   int // connections open or being opened, which keep the device from resting
	timer   *time.Timer
	// signingIn is set from when the app hears that the device needs to be signed in until it hears that the device
	// is connected. Resting in between, the device would never get there.
	signingIn bool

	peersMu sync.Mutex
	peers   []*ipnstate.PeerStatus
	peersAt time.Time

	offlineMu sync.Mutex
	offline   bool        // the phone has no network, and didn't just lose it
	losing    *time.Timer // until offline
	conns     map[*heldConn]struct{}
}

// start turns the device on, or does nothing if it's on already. A device that isn't signed in yet starts
// asking for a login, and its status has the address of the page to sign in on once Tailscale answers.
func (n *node) start(cfg config) (*proxy, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.srv != nil {
		return n.proxy, nil
	}

	logf := logger.Discard
	if cfg.Debug {
		log.SetOutput(debugLog)
		logf = log.Printf
	} else {
		log.SetOutput(io.Discard)
	}
	// Hearth sends nothing about you anywhere, so Tailscale's log doesn't go to Tailscale either.
	envknob.SetNoLogsNoSupport()
	if cfg.TempDir != "" {
		os.Setenv("TMPDIR", cfg.TempDir)
	}
	hostinfo.SetApp("hearth")
	if cfg.Model != "" {
		hostinfo.SetDeviceModel(cfg.Model)
	}
	if cfg.OSVersion != "" {
		hostinfo.SetOSVersion(cfg.OSVersion)
	}
	if err := os.MkdirAll(cfg.Dir, 0o700); err != nil {
		return nil, err
	}
	store, err := openStore(filepath.Join(cfg.Dir, "login"), cfg.Key)
	if err != nil {
		return nil, err
	}

	srv := &tsnet.Server{
		Dir:        cfg.Dir,
		Store:      store,
		Hostname:   cfg.Hostname,
		ControlURL: cfg.ControlURL,
		Logf:       logf,
		UserLogf:   logf,
	}
	if err := srv.Start(); err != nil {
		srv.Close()
		return nil, fmt.Errorf("couldn't start Tailscale: %w", err)
	}
	lc, err := srv.LocalClient()
	if err != nil {
		srv.Close()
		return nil, fmt.Errorf("couldn't start Tailscale: %w", err)
	}
	// The app only opens connections. Nothing on the tailnet has any business opening one to the phone.
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if _, err := lc.EditPrefs(ctx, &ipn.MaskedPrefs{Prefs: ipn.Prefs{ShieldsUp: true}, ShieldsUpSet: true}); err != nil {
		srv.Close()
		return nil, fmt.Errorf("couldn't set Tailscale up: %w", err)
	}
	p, err := newProxy(n.dial)
	if err != nil {
		srv.Close()
		return nil, err
	}

	n.srv, n.lc, n.dir, n.proxy = srv, lc, cfg.Dir, p
	n.restMu.Lock()
	n.resting = false
	n.scheduleRestLocked()
	n.restMu.Unlock()
	n.forgetPeers()
	return p, nil
}

// stop turns the device off. It keeps its login, and [node.start] turns it on again.
func (n *node) stop() {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.stopLocked()
}

func (n *node) stopLocked() {
	if n.srv == nil {
		return
	}
	n.restMu.Lock()
	if n.timer != nil {
		n.timer.Stop()
		n.timer = nil
	}
	n.resting = false
	n.signingIn = false
	n.restMu.Unlock()
	n.proxy.close()
	n.srv.Close()
	n.srv, n.lc, n.proxy = nil, nil, nil
	n.forgetPeers()
}

// signOut takes the device off the tailnet, turns it off and deletes its login. The login is deleted even if
// Tailscale can't be told, such as without a network; the returned error says it couldn't.
func (n *node) signOut(ctx context.Context) error {
	_, lc, err := n.client()
	if err != nil {
		return err
	}
	// Without n.mu, which everything else would wait for as long as this takes on a bad connection.
	release := n.hold()
	err = n.wake(ctx, lc)
	if err == nil {
		err = lc.Logout(ctx)
	}
	release()
	n.mu.Lock()
	defer n.mu.Unlock()
	n.stopLocked()
	if rmErr := os.RemoveAll(n.dir); rmErr != nil {
		return rmErr
	}
	return err
}

// signIn has Tailscale make a page to sign in on, if the device needs one and there's none yet. A device that
// was never signed in asks by itself when it starts; one whose sign-in ended only does when told to.
func (n *node) signIn(ctx context.Context) error {
	_, lc, err := n.client()
	if err != nil {
		return err
	}
	release := n.hold()
	defer release()
	if err := n.wake(ctx, lc); err != nil {
		return err
	}
	st, err := lc.StatusWithoutPeers(ctx)
	if err != nil {
		return err
	}
	if st.BackendState != ipn.NeedsLogin.String() || st.AuthURL != "" {
		return nil
	}
	return lc.StartLoginInteractive(ctx)
}

// client is the way to ask the device things, if it's on.
func (n *node) client() (*tsnet.Server, *local.Client, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.srv == nil {
		return nil, nil, fail(codeOff, "Tailscale is off")
	}
	return n.srv, n.lc, nil
}

// status is what `tailscale status --json` would print for this device, and whether it's resting.
func (n *node) status(ctx context.Context) (json.RawMessage, bool, error) {
	_, lc, err := n.client()
	if err != nil {
		return nil, false, err
	}
	st, err := lc.Status(ctx)
	if err != nil {
		return nil, false, err
	}
	body, err := json.Marshal(st)
	if err != nil {
		return nil, false, err
	}
	n.restMu.Lock()
	defer n.restMu.Unlock()
	switch st.BackendState {
	case ipn.NeedsLogin.String():
		n.signingIn = true
	case ipn.Running.String():
		n.signingIn = false
	}
	return body, n.resting, nil
}

// ready waits until the device is connected to the tailnet, waking it up if it's resting. Call it with a
// [node.hold], or the device could go back to rest right away.
func (n *node) ready(ctx context.Context) error {
	_, lc, err := n.client()
	if err != nil {
		return err
	}
	if n.isOffline() {
		return errOffline
	}
	if err := n.wake(ctx, lc); err != nil {
		return err
	}
	var signedOutSince time.Time
	for {
		if n.isOffline() {
			return errOffline
		}
		st, err := lc.StatusWithoutPeers(ctx)
		if err != nil {
			if ctx.Err() != nil {
				return fail(codeConnecting, "couldn't connect to the tailnet in time")
			}
			return err
		}
		switch st.BackendState {
		case ipn.Running.String():
			n.restMu.Lock()
			n.signingIn = false
			n.restMu.Unlock()
			return nil
		case ipn.NeedsMachineAuth.String():
			return fail(codeApproval, "this device needs to be approved by an admin of the tailnet")
		case ipn.NeedsLogin.String():
			// The device says this for a moment while it's starting, signed in or not. The address of a
			// page to sign in on, or staying like this, says it means it.
			if signedOutSince.IsZero() {
				signedOutSince = time.Now()
			}
			if st.AuthURL != "" || time.Since(signedOutSince) > 3*time.Second {
				return fail(codeSignedOut, "this device isn't signed in to Tailscale")
			}
		default:
			signedOutSince = time.Time{}
		}
		select {
		case <-ctx.Done():
			return fail(codeConnecting, "couldn't connect to the tailnet in time")
		case <-time.After(100 * time.Millisecond):
		}
	}
}

// region resting

// hold keeps the device from resting until the returned func is called.
func (n *node) hold() (release func()) {
	n.restMu.Lock()
	n.holds++
	n.restMu.Unlock()
	return sync.OnceFunc(func() {
		n.restMu.Lock()
		defer n.restMu.Unlock()
		n.holds--
		n.scheduleRestLocked()
	})
}

// setFront says whether the app is on screen. The device rests only while it isn't.
func (n *node) setFront(front bool) {
	if !front {
		// Kept open for the in-app browser's next request, they'd keep the device from resting.
		n.mu.Lock()
		if n.proxy != nil {
			n.proxy.plain.CloseIdleConnections()
		}
		n.mu.Unlock()
	}
	n.restMu.Lock()
	defer n.restMu.Unlock()
	n.front = front
	n.scheduleRestLocked()
}

// scheduleRestLocked has the device rest in a while, if nothing needs it. n.restMu must be held.
func (n *node) scheduleRestLocked() {
	if n.timer != nil {
		n.timer.Stop()
		n.timer = nil
	}
	if n.front || n.holds > 0 || n.resting {
		return
	}
	n.timer = time.AfterFunc(restAfter, n.rest)
}

// rest disconnects the device from the tailnet until something needs it, so Hearth keeps nothing running
// while it isn't used. A device that's still being signed in stays on, or the sign-in would never finish.
func (n *node) rest() {
	_, lc, err := n.client()
	if err != nil {
		return
	}
	n.restMu.Lock()
	defer n.restMu.Unlock()
	if n.front || n.holds > 0 || n.resting {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	st, err := lc.StatusWithoutPeers(ctx)
	busy := err != nil || n.signingIn || st.BackendState == ipn.NeedsLogin.String() || st.BackendState == ipn.NeedsMachineAuth.String()
	if busy || wantRunning(ctx, lc, false) != nil {
		n.timer = time.AfterFunc(restAfter, n.rest) // try again later
		return
	}
	n.resting = true
}

// wake undoes [node.rest].
func (n *node) wake(ctx context.Context, lc *local.Client) error {
	n.restMu.Lock()
	defer n.restMu.Unlock()
	if !n.resting {
		return nil
	}
	if err := wantRunning(ctx, lc, true); err != nil {
		return err
	}
	n.resting = false
	return nil
}

func wantRunning(ctx context.Context, lc *local.Client, on bool) error {
	_, err := lc.EditPrefs(ctx, &ipn.MaskedPrefs{Prefs: ipn.Prefs{WantRunning: on}, WantRunningSet: true})
	return err
}

// endregion

// region without a network

var errOffline = fail(codeConnecting, "the phone has no network")

// setOffline says whether the phone has no network at all. Connections over the tailnet wouldn't notice: they end on
// the phone itself, and what goes through them would wait for an answer until it timed out.
func (n *node) setOffline(offline bool) {
	n.offlineMu.Lock()
	defer n.offlineMu.Unlock()
	if !offline {
		if n.losing != nil {
			n.losing.Stop()
			n.losing = nil
		}
		n.offline = false
		return
	}
	if !n.offline && n.losing == nil {
		n.losing = time.AfterFunc(giveUpAfter, n.giveUp)
	}
}

func (n *node) isOffline() bool {
	n.offlineMu.Lock()
	defer n.offlineMu.Unlock()
	return n.offline
}

// giveUp ends the connections over the tailnet, and has new ones fail right away until there's a network again.
func (n *node) giveUp() {
	n.offlineMu.Lock()
	if n.losing == nil { // it's back just now
		n.offlineMu.Unlock()
		return
	}
	n.losing = nil
	n.offline = true
	conns := slices.Collect(maps.Keys(n.conns))
	n.offlineMu.Unlock()
	for _, c := range conns {
		c.Close()
	}
}

// endregion

// region connections

// dial opens a connection to addr, "host:port", for the proxy: through the tailnet to a device on it, and
// straight from the phone to anything else, which a page in the in-app browser can also ask for.
//
// A name that belongs to the tailnet never leads anywhere else, even if no device has it any more. Looked up on the
// network the phone happens to be on, it could be any machine that says it's "casaos", and get the server's login.
func (n *node) dial(ctx context.Context, addr string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, err
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		if !tsaddr.IsTailscaleIP(ip.Unmap()) {
			return dialDirect(ctx, addr)
		}
		return n.dialTailnet(ctx, host, port)
	}
	name := strings.ToLower(strings.TrimSuffix(host, "."))
	if !strings.Contains(name, ".") || n.ownName(ctx, name) {
		return n.dialTailnet(ctx, host, port)
	}
	if strings.HasSuffix(name, ".ts.net") {
		// Someone else's tailnet: a device they share with this one, or a site they publish with Tailscale Funnel.
		// Funnel is always encrypted and on one of these ports. Anything else would go unencrypted to whatever
		// machine the network the phone is on says has that name.
		conn, err := n.dialTailnet(ctx, host, port)
		var f *failure
		if err == nil || !errors.As(err, &f) || f.Code != codeUnknown || !slices.Contains(funnelPorts, port) {
			return conn, err
		}
	}
	// Some other site, or a domain of the user's own that leads to a device on the tailnet.
	if ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host); err == nil {
		for _, ip := range ips {
			if tsaddr.IsTailscaleIP(ip.Unmap()) {
				return n.dialTailnet(ctx, ip.Unmap().String(), port)
			}
		}
	}
	return dialDirect(ctx, addr)
}

// funnelPorts are the ports Tailscale Funnel can publish a site on.
var funnelPorts = []string{"443", "8443", "10000"}

// ownName says whether name is under the tailnet's own domain, such as "tail1234.ts.net".
func (n *node) ownName(ctx context.Context, name string) bool {
	_, lc, err := n.client()
	if err != nil {
		return false
	}
	st, err := lc.StatusWithoutPeers(ctx)
	if err != nil || st.CurrentTailnet == nil {
		return false
	}
	domain := strings.ToLower(strings.Trim(st.CurrentTailnet.MagicDNSSuffix, "."))
	return domain != "" && strings.HasSuffix(name, "."+domain)
}

// dialTailnet opens a connection to a device on the tailnet, which keeps the device from resting until it's closed.
func (n *node) dialTailnet(ctx context.Context, host, port string) (net.Conn, error) {
	release := n.hold()
	conn, err := n.dialPeer(ctx, host, port)
	if err != nil {
		release()
		return nil, err
	}
	held := &heldConn{Conn: conn}
	held.release = func() {
		n.offlineMu.Lock()
		delete(n.conns, held)
		n.offlineMu.Unlock()
		release()
	}
	n.offlineMu.Lock()
	if n.conns == nil {
		n.conns = map[*heldConn]struct{}{}
	}
	n.conns[held] = struct{}{}
	offline := n.offline
	n.offlineMu.Unlock()
	if offline {
		held.Close()
		return nil, errOffline
	}
	return held, nil
}

func (n *node) dialPeer(ctx context.Context, host, port string) (net.Conn, error) {
	srv, _, err := n.client()
	if err != nil {
		return nil, err
	}
	if err := n.ready(ctx); err != nil {
		return nil, err
	}
	peer, ips, err := n.find(ctx, host)
	if err != nil {
		return nil, err
	}
	conn, err := srv.Dial(ctx, "tcp", net.JoinHostPort(ips[0].String(), port))
	if err == nil {
		return conn, nil
	}
	return nil, dialFailure(ctx, err, peer)
}

// dialFailure says why a connection to peer failed.
func dialFailure(ctx context.Context, err error, peer *ipnstate.PeerStatus) error {
	text := err.Error()
	switch {
	case errors.Is(err, syscall.ECONNREFUSED) || strings.Contains(text, "connection was refused") || strings.Contains(text, "connection refused"):
		return fail(codeRefused, "nothing answers on that port")
	case !peer.Online:
		return fail(codeOffline, peerName(peer)+" is offline")
	case ctx.Err() != nil || strings.Contains(text, "timed out") || strings.Contains(text, "timeout"):
		return fail(codeTimeout, peerName(peer)+" didn't answer")
	}
	return err
}

func dialDirect(ctx context.Context, addr string) (net.Conn, error) {
	var d net.Dialer
	return d.DialContext(ctx, "tcp", addr)
}

// resolve is the tailnet addresses of host, a device's name or one of its addresses, IPv4 first.
func (n *node) resolve(ctx context.Context, host string) ([]netip.Addr, error) {
	if err := n.ready(ctx); err != nil {
		return nil, err
	}
	_, ips, err := n.find(ctx, host)
	return ips, err
}

// find looks host up among the devices on the tailnet: by its full name, its name within the tailnet, or an
// address. It doesn't ask a DNS server, so it works on tailnets with MagicDNS off too. For an address, that's
// the only one returned; for a name, all of the device's, IPv4 first.
func (n *node) find(ctx context.Context, host string) (*ipnstate.PeerStatus, []netip.Addr, error) {
	peers, fresh, err := n.devices(ctx, false)
	if err != nil {
		return nil, nil, err
	}
	peer, ips := findPeer(peers, host)
	if peer == nil && !fresh {
		// It may have joined since the list was made.
		if peers, _, err = n.devices(ctx, true); err != nil {
			return nil, nil, err
		}
		peer, ips = findPeer(peers, host)
	}
	if peer == nil {
		return nil, nil, fail(codeUnknown, "nothing on the tailnet is called "+host)
	}
	return peer, ips, nil
}

func findPeer(peers []*ipnstate.PeerStatus, host string) (*ipnstate.PeerStatus, []netip.Addr) {
	if ip, err := netip.ParseAddr(host); err == nil {
		ip = ip.Unmap()
		for _, p := range peers {
			for _, own := range p.TailscaleIPs {
				if own == ip {
					return p, []netip.Addr{ip}
				}
			}
		}
		return nil, nil
	}
	name := strings.ToLower(strings.TrimSuffix(host, "."))
	for _, p := range peers {
		full := strings.ToLower(strings.TrimSuffix(p.DNSName, "."))
		if full == "" || len(p.TailscaleIPs) == 0 || (full != name && peerName(p) != name) {
			continue
		}
		var v4, v6 []netip.Addr
		for _, ip := range p.TailscaleIPs {
			if ip.Is4() {
				v4 = append(v4, ip)
			} else {
				v6 = append(v6, ip)
			}
		}
		return p, append(v4, v6...)
	}
	return nil, nil
}

// peerName is a device's name within the tailnet, such as "casaos".
func peerName(p *ipnstate.PeerStatus) string {
	if name, _, _ := strings.Cut(strings.ToLower(p.DNSName), "."); name != "" {
		return name
	}
	return p.HostName
}

// devices is the other devices on the tailnet, and whether the list was made just now. A list made a little
// while ago will do unless again is set, since a busy tailnet has many and every connection looks here.
func (n *node) devices(ctx context.Context, again bool) (peers []*ipnstate.PeerStatus, fresh bool, err error) {
	// Before peersMu: turning the device off takes the two locks the other way round.
	_, lc, err := n.client()
	if err != nil {
		return nil, false, err
	}
	n.peersMu.Lock()
	defer n.peersMu.Unlock()
	if !again && len(n.peers) > 0 && time.Since(n.peersAt) < peersFresh {
		return n.peers, false, nil
	}
	st, err := lc.Status(ctx)
	if err != nil {
		return nil, false, err
	}
	n.peers = n.peers[:0:0]
	for _, p := range st.Peer {
		n.peers = append(n.peers, p)
	}
	n.peersAt = time.Now()
	return n.peers, true, nil
}

func (n *node) forgetPeers() {
	n.peersMu.Lock()
	defer n.peersMu.Unlock()
	n.peers = nil
}

// heldConn is a connection that keeps the device from resting while it's open.
type heldConn struct {
	net.Conn
	release func()
}

func (c *heldConn) Close() error {
	c.release()
	return c.Conn.Close()
}

// CloseWrite says this side is done sending, if the connection can.
func (c *heldConn) CloseWrite() error { return closeWrite(c.Conn) }

// endregion
