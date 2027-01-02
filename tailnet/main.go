// Hearth's own device on a tailnet, so the app can reach the server through Tailscale without the Tailscale
// app and without a VPN. It's Tailscale's tsnet library behind a small proxy on the phone's loopback address,
// built as a shared library for Android and loaded by dev.hearth.casaos.data.TailnetNative.
//
// The app talks to it in JSON, one request and one answer per call; see [request]. Connections don't go that
// way: the app opens them through the proxy, see [proxy].
package main

import (
	"context"
	"encoding/json"
	"errors"
	"time"
)

// main is never run: a shared library has no start of its own, but Go needs it there.
func main() {}

// request is one call from the app. Op says what it asks for, and the other fields belong to some ops only.
type request struct {
	// Op is one of:
	//   start     turn the device on (again); answers with the proxy's port and login
	//   status    how the device is doing, as `tailscale status --json` prints it
	//   signIn    ask for a page to sign in on, for a device whose sign-in has ended
	//   ready     wait until the device is connected, for at most TimeoutMs
	//   resolve   the tailnet addresses of Host
	//   network   the phone's network changed to Network
	//   front     whether the app is on screen, in Front
	//   signOut   leave the tailnet and forget the login
	//   stop      turn the device off, keeping the login
	Op string `json:"op"`

	Config    *config  `json:"config,omitempty"`
	TimeoutMs int      `json:"timeoutMs,omitempty"`
	Host      string   `json:"host,omitempty"`
	Network   *network `json:"network,omitempty"`
	Front     bool     `json:"front,omitempty"`
}

// answer is what a call returns: Error, or the fields its op fills in.
type answer struct {
	Error *failure `json:"error,omitempty"`

	Port   int             `json:"port,omitempty"`
	User   string          `json:"user,omitempty"`
	Token  string          `json:"token,omitempty"`
	Realm  string          `json:"realm,omitempty"`
	Status json.RawMessage `json:"status,omitempty"`
	// Resting says the device is off for now and wakes up with the next connection.
	Resting bool     `json:"resting,omitempty"`
	IPs     []string `json:"ips,omitempty"`
}

// failure is an error the app can tell apart by its Code.
type failure struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func (f *failure) Error() string { return f.Message }

// The codes of a [failure]. The app has its own words for each.
const (
	codeOff        = "off"        // the device isn't on
	codeSignedOut  = "signed-out" // it needs someone to sign in
	codeApproval   = "approval"   // an admin of the tailnet has to approve it
	codeConnecting = "connecting" // it couldn't connect to the tailnet in time
	codeUnknown    = "unknown"    // nothing on the tailnet has that name or address
	codeOffline    = "offline"    // the other device is off or not connected
	codeTimeout    = "timeout"    // the other device didn't answer
	codeRefused    = "refused"    // it answered, but nothing listens on that port
	codeState      = "state"      // the saved login can't be read
	codeOther      = "other"
)

func fail(code, message string) *failure { return &failure{Code: code, Message: message} }

// asFailure gives any error a code.
func asFailure(err error) *failure {
	var f *failure
	if errors.As(err, &f) {
		return f
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return fail(codeTimeout, "timed out")
	}
	return fail(codeOther, err.Error())
}

// device is the one this process runs.
var device node

// call answers one JSON request from the app.
func call(body []byte) []byte {
	var req request
	var ans answer
	if err := json.Unmarshal(body, &req); err != nil {
		ans.Error = fail(codeOther, "bad request: "+err.Error())
	} else if got, err := handle(&req); err != nil {
		ans.Error = asFailure(err)
	} else if got != nil {
		ans = *got
	}
	out, err := json.Marshal(ans)
	if err != nil {
		return []byte(`{"error":{"code":"other","message":"couldn't write the answer"}}`)
	}
	return out
}

func handle(req *request) (*answer, error) {
	timeout := 15 * time.Second
	if req.TimeoutMs > 0 {
		timeout = time.Duration(req.TimeoutMs) * time.Millisecond
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	switch req.Op {
	case "start":
		if req.Config == nil {
			return nil, errors.New("start needs a config")
		}
		p, err := device.start(*req.Config)
		if err != nil {
			return nil, err
		}
		return &answer{Port: p.port, User: proxyUser, Token: p.token, Realm: p.realm}, nil
	case "status":
		status, resting, err := device.status(ctx)
		if err != nil {
			return nil, err
		}
		return &answer{Status: status, Resting: resting}, nil
	case "signIn":
		return nil, device.signIn(ctx)
	case "ready":
		release := device.hold()
		defer release()
		return nil, device.ready(ctx)
	case "resolve":
		release := device.hold()
		defer release()
		ips, err := device.resolve(ctx, req.Host)
		if err != nil {
			return nil, err
		}
		ans := &answer{}
		for _, ip := range ips {
			ans.IPs = append(ans.IPs, ip.String())
		}
		return ans, nil
	case "network":
		if req.Network != nil {
			device.networkChanged(*req.Network)
		}
		return nil, nil
	case "front":
		device.setFront(req.Front)
		return nil, nil
	case "signOut":
		return nil, device.signOut(ctx)
	case "stop":
		device.stop()
		return nil, nil
	}
	return nil, errors.New("unknown op " + req.Op)
}
