package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	// proxyUser is the user name the proxy asks for. What counts is the token that goes with it.
	proxyUser = "hearth"

	// errorHeader has the code of the [failure] that kept a connection from opening.
	errorHeader = "Hearth-Error"

	// timeoutHeader is how many milliseconds a connection may take to open.
	timeoutHeader = "Hearth-Timeout"

	// serverHeader and serverAuthHeader turn a plain request to the proxy's own address into one for the server
	// named in the first, such as "http://casaos". The second has what Proxy-Authorization would. Android's
	// media player needs this: it can't be told to use a proxy, but it does send headers it's given.
	serverHeader     = "Hearth-Server"
	serverAuthHeader = "Hearth-Authorization"

	// dialTimeout is how long it may take when the request doesn't say, as from the in-app browser.
	dialTimeout = 30 * time.Second

	// closeWait is how long the app has to hang up once the other side has.
	closeWait = 30 * time.Second
)

// proxy is an HTTP proxy on the phone's loopback address that opens its connections with dial. Hearth's HTTP
// client, its SSH client and its in-app browser all reach the tailnet through it.
//
// Every app on the phone can connect to a loopback port, so the proxy asks for a login that only Hearth knows.
// It's made up anew each time the device is turned on and never leaves the app's memory. The realm is made up
// too, for the in-app browser to tell this question from one a web page asks.
type proxy struct {
	port  int
	token string
	realm string

	dial   func(ctx context.Context, addr string) (net.Conn, error)
	auth   []byte // the Proxy-Authorization header that's let through
	server *http.Server
	plain  *http.Transport
}

func newProxy(dial func(ctx context.Context, addr string) (net.Conn, error)) (*proxy, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	p := &proxy{
		port:  ln.Addr().(*net.TCPAddr).Port,
		token: randomHex(24),
		realm: "Hearth " + randomHex(12),
		dial:  dial,
	}
	p.auth = []byte("Basic " + base64.StdEncoding.EncodeToString([]byte(proxyUser+":"+p.token)))
	p.plain = &http.Transport{
		DialContext: func(ctx context.Context, _, addr string) (net.Conn, error) {
			ctx, cancel := context.WithTimeout(ctx, dialTimeout)
			defer cancel()
			return p.dial(ctx, addr)
		},
		// Bodies go through as they are, for the browser to unpack.
		DisableCompression:  true,
		MaxIdleConnsPerHost: 8,
		IdleConnTimeout:     20 * time.Second,
	}
	p.server = &http.Server{
		Handler:           p,
		ReadHeaderTimeout: 15 * time.Second,
		ErrorLog:          log.New(io.Discard, "", 0),
	}
	go p.server.Serve(ln)
	return p, nil
}

// close stops the proxy. Connections to the tailnet end with the device, and others once either side hangs up.
func (p *proxy) close() {
	p.server.Close()
	p.plain.CloseIdleConnections()
}

func (p *proxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if server := r.Header.Get(serverHeader); server != "" && r.URL.Host == "" && p.knows(r, serverAuthHeader) {
		to, err := url.Parse(server)
		if err != nil || (to.Scheme != "http" && to.Scheme != "https") || to.Host == "" {
			http.Error(w, "Not a server.", http.StatusBadRequest)
			return
		}
		r.Header.Del(serverHeader)
		r.Header.Del(serverAuthHeader)
		r.URL.Scheme, r.URL.Host, r.Host = to.Scheme, to.Host, to.Host
		p.forward(w, r)
		return
	}
	if !p.knows(r, "Proxy-Authorization") {
		w.Header().Set("Proxy-Authenticate", `Basic realm="`+p.realm+`"`)
		http.Error(w, "This proxy is only for Hearth.", http.StatusProxyAuthRequired)
		return
	}
	if r.Method == http.MethodConnect {
		p.tunnel(w, r)
		return
	}
	if r.URL.Scheme != "http" || r.URL.Host == "" {
		http.Error(w, "Not a request for a proxy.", http.StatusBadRequest)
		return
	}
	p.forward(w, r)
}

// knows says whether the request has the proxy's login in the given header.
func (p *proxy) knows(r *http.Request, header string) bool {
	return subtle.ConstantTimeCompare([]byte(r.Header.Get(header)), p.auth) == 1
}

// forward passes on a request for a whole address, as browsers send them to a proxy for plain http.
func (p *proxy) forward(w http.ResponseWriter, r *http.Request) {
	rp := &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			// The page's server sees the request as the browser made it, minus what was for the proxy, which
			// ReverseProxy takes out itself. It also takes these out, which some apps check.
			pr.Out.Host = pr.In.Host
			for _, name := range []string{"Forwarded", "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto"} {
				if v, ok := pr.In.Header[name]; ok {
					pr.Out.Header[name] = v
				}
			}
		},
		Transport:     p.plain,
		FlushInterval: -1, // pass on logs and progress as they come
		ErrorLog:      log.New(io.Discard, "", 0),
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			refuse(w, err)
		},
	}
	rp.ServeHTTP(w, r)
}

// tunnel opens a connection and passes bytes both ways until either side hangs up.
func (p *proxy) tunnel(w http.ResponseWriter, r *http.Request) {
	timeout := dialTimeout
	if ms, err := strconv.Atoi(r.Header.Get(timeoutHeader)); err == nil && ms > 0 {
		timeout = time.Duration(ms) * time.Millisecond
	}
	ctx, cancel := context.WithTimeout(r.Context(), timeout)
	far, err := p.dial(ctx, r.Host)
	cancel()
	if err != nil {
		refuse(w, err)
		return
	}
	defer far.Close()

	near, buf, err := http.NewResponseController(w).Hijack()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	defer near.Close()
	// The server set one for reading the request.
	near.SetDeadline(time.Time{})
	if _, err := io.WriteString(near, "HTTP/1.1 200 Connection established\r\n\r\n"); err != nil {
		return
	}

	up := make(chan struct{})
	go func() {
		defer close(up)
		io.Copy(far, unread(near, buf.Reader))
		// Hearth's clients only hang up once they have all they want, so there's nothing more to bring back.
		far.Close()
	}()
	if _, err := io.Copy(near, far); err != nil {
		return
	}
	// The far side is done. Let the app read what's still on its way to it before hanging up.
	if closeWrite(near) != nil {
		return
	}
	select {
	case <-up:
	case <-time.After(closeWait):
	}
}

// refuse answers a request whose connection couldn't be opened, with why.
func refuse(w http.ResponseWriter, err error) {
	f := asFailure(err)
	w.Header().Set(errorHeader, f.Code)
	status := http.StatusBadGateway
	if f.Code == codeTimeout || f.Code == codeConnecting || f.Code == codeOffline {
		status = http.StatusGatewayTimeout
	}
	http.Error(w, oneLine(f.Message), status)
}

// unread is conn, starting with what the server already read from it.
func unread(conn net.Conn, buf *bufio.Reader) io.Reader {
	n := buf.Buffered()
	if n == 0 {
		return conn
	}
	return io.MultiReader(io.LimitReader(buf, int64(n)), conn)
}

func closeWrite(conn net.Conn) error {
	if c, ok := conn.(interface{ CloseWrite() error }); ok {
		return c.CloseWrite()
	}
	return errors.ErrUnsupported
}

func oneLine(s string) string { return strings.NewReplacer("\r", " ", "\n", " ").Replace(s) }

func randomHex(n int) string {
	b := make([]byte, n)
	rand.Read(b) // never fails
	return hex.EncodeToString(b)
}
