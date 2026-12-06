package app

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/daemon"
)

// esp32agent serve: the MCP tools for an agent that is not on this computer. The phone stays where it is (the board
// talks Bluetooth to this computer); the agent reaches it one of two ways:
//
//   - HTTP: MCP's Streamable HTTP transport (POST one JSON-RPC message, a JSON reply) on --listen, 127.0.0.1 unless
//     told otherwise. Every request carries the token as "Authorization: Bearer <token>".
//   - Relay: --relay URL. This computer dials out (no open port, works behind NAT): it long-polls GET URL/next for the
//     next JSON-RPC message (204 when none came in time), handles it, and posts the reply to URL/reply/<id>. Any server
//     that keeps that contract can be the relay; the token goes with every request.
//
// One message runs at a time, so two agents never interleave their taps. Actions go into history as with the
// local CLI.

const serveTokenFile = "serve-token"

var serveMu sync.Mutex // one tool call at a time, over every transport

func (a *App) serve(rest []string) int {
	fs := newFS(new(string))
	listen := fs.String("listen", "127.0.0.1:7300", "address for MCP over HTTP (\"\": no HTTP)")
	relay := fs.String("relay", "", "relay URL to dial out to (long-polls URL/next, posts URL/reply/ID)")
	pos, err := parse(fs, rest)
	if err != nil {
		return a.fail(err)
	}
	token, path, err := a.serveToken()
	if err != nil {
		return a.fail(err)
	}
	if len(pos) == 1 && pos[0] == "token" {
		return a.print(daemon.Response{Status: "ok", Data: map[string]string{"token": token, "file": path}})
	}
	if len(pos) > 0 || (*listen == "" && *relay == "") {
		return a.fail(errors.New("usage: esp32agent serve [--listen ADDR] [--relay URL] | serve token"))
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	errc := make(chan error, 2)
	if *listen != "" {
		l, err := net.Listen("tcp", *listen)
		if err != nil {
			return a.fail(err)
		}
		fmt.Fprintf(a.Err, "esp32agent serve: MCP over HTTP on http://%s/mcp (token: esp32agent serve token)\n", l.Addr())
		srv := &http.Server{Handler: a.serveHandler(token), ReadHeaderTimeout: 10 * time.Second}
		go func() { <-ctx.Done(); srv.Close() }()
		go func() { errc <- srv.Serve(l) }()
	}
	if *relay != "" {
		if _, err := url.ParseRequestURI(*relay); err != nil {
			return a.fail(fmt.Errorf("--relay: %v", err))
		}
		fmt.Fprintf(a.Err, "esp32agent serve: dialing out to the relay %s\n", *relay)
		go func() { errc <- a.relayLoop(ctx, http.DefaultClient, strings.TrimRight(*relay, "/"), token) }()
	}
	go a.keepDaemon(ctx)
	select {
	case <-ctx.Done():
		return 0
	case err := <-errc:
		if errors.Is(err, http.ErrServerClosed) || ctx.Err() != nil {
			return 0
		}
		return a.fail(err)
	}
}

// keepDaemon asks the daemon for the board's status now and then while serve runs. Otherwise the daemon exits after
// 10 idle minutes, and the next agent call met a new daemon whose video had no keyframe yet ("video frozen") until
// Screen Mirroring was restarted (2026-12-06).
func (a *App) keepDaemon(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case <-time.After(2 * time.Minute):
		}
		serveMu.Lock()
		a.Client.Call(daemon.Request{Cmd: "info", Device: os.Getenv("ESP32AGENT_DEVICE")})
		serveMu.Unlock()
	}
}

// serveToken: ESP32AGENT_SERVE_TOKEN, else the token kept in the config dir (made on first use, readable only by you).
func (a *App) serveToken() (string, string, error) {
	if t := os.Getenv("ESP32AGENT_SERVE_TOKEN"); t != "" {
		return t, "ESP32AGENT_SERVE_TOKEN", nil
	}
	path := filepath.Join(a.Dir, serveTokenFile)
	if b, err := os.ReadFile(path); err == nil && len(bytes.TrimSpace(b)) > 0 {
		return string(bytes.TrimSpace(b)), path, nil
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", "", err
	}
	t := hex.EncodeToString(b)
	if err := os.MkdirAll(a.Dir, 0o700); err != nil {
		return "", "", err
	}
	return t, path, os.WriteFile(path, []byte(t+"\n"), 0o600)
}

func (a *App) serveRPC(body []byte) (*rpcMsg, error) {
	var m rpcMsg
	if err := json.Unmarshal(body, &m); err != nil {
		return &rpcMsg{JSONRPC: "2.0", ID: json.RawMessage("null"), Error: &rpcError{-32700, "parse error"}}, err
	}
	serveMu.Lock()
	defer serveMu.Unlock()
	return a.handleRPC(m), nil
}

func (a *App) serveHandler(token string) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/mcp", func(w http.ResponseWriter, r *http.Request) {
		got := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
		if subtle.ConstantTimeCompare([]byte(got), []byte(token)) != 1 {
			http.Error(w, "missing or wrong token (esp32agent serve token)", http.StatusUnauthorized)
			return
		}
		// a browser page must not drive the phone through a local port (DNS rebinding): no foreign Origin
		if o := r.Header.Get("Origin"); o != "" && !localOrigin(o) {
			http.Error(w, "origin not allowed", http.StatusForbidden)
			return
		}
		if r.Method != http.MethodPost {
			w.Header().Set("Allow", http.MethodPost)
			http.Error(w, "POST one JSON-RPC message", http.StatusMethodNotAllowed)
			return
		}
		body, err := io.ReadAll(io.LimitReader(r.Body, 4<<20))
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		resp, _ := a.serveRPC(body)
		if resp == nil { // a notification
			w.WriteHeader(http.StatusAccepted)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(resp)
	})
	return mux
}

func localOrigin(o string) bool {
	u, err := url.Parse(o)
	if err != nil {
		return false
	}
	h := u.Hostname()
	return h == "localhost" || h == "127.0.0.1" || h == "::1"
}

// relayLoop polls the relay until ctx ends. A failed poll waits 1 s, doubling up to 30 s, so a relay that is down
// costs nothing and the loop picks up again by itself when it is back.
// relayWait bounds one exchange with the relay: a poll is held at most ~25 s there, a reply is one POST (a
// screenshot is at most a few MB).
var relayWait = 90 * time.Second

func (a *App) relayLoop(ctx context.Context, c *http.Client, base, token string) error {
	wait := time.Second
	for ctx.Err() == nil {
		err := a.relayOnce(ctx, c, base, token)
		if err == nil {
			wait = time.Second
			continue
		}
		if ctx.Err() != nil {
			break
		}
		c.CloseIdleConnections() // the next poll dials again instead of reusing a connection that went dead
		fmt.Fprintf(a.Err, "esp32agent serve: relay: %v (again in %s)\n", err, wait)
		select {
		case <-ctx.Done():
		case <-time.After(wait):
		}
		wait = min(wait*2, 30*time.Second)
	}
	return ctx.Err()
}

func (a *App) relayOnce(ctx context.Context, c *http.Client, base, token string) error {
	// Every exchange has a deadline: on a connection that died without a word (Wi-Fi, a sleeping router) a poll
	// waited 9 minutes, and the agent's calls queued at the relay until they timed out (2026-12-06).
	pctx, cancel := context.WithTimeout(ctx, relayWait)
	defer cancel()
	req, _ := http.NewRequestWithContext(pctx, http.MethodGet, base+"/next", nil)
	req.Header.Set("Authorization", "Bearer "+token)
	res, err := c.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNoContent {
		return nil
	}
	if res.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(io.LimitReader(res.Body, 512))
		return fmt.Errorf("%s: %s", res.Status, strings.TrimSpace(string(b)))
	}
	var job struct {
		ID      string          `json:"id"`
		Message json.RawMessage `json:"message"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(&job); err != nil || job.ID == "" {
		return fmt.Errorf("bad job from the relay: %v", err)
	}
	resp, _ := a.serveRPC(job.Message)
	var body []byte
	if resp != nil {
		body, _ = json.Marshal(resp)
	}
	rctx, rcancel := context.WithTimeout(ctx, relayWait)
	defer rcancel()
	post, _ := http.NewRequestWithContext(rctx, http.MethodPost, base+"/reply/"+url.PathEscape(job.ID), bytes.NewReader(body))
	post.Header.Set("Authorization", "Bearer "+token)
	post.Header.Set("Content-Type", "application/json")
	pres, err := c.Do(post)
	if err != nil {
		return err
	}
	pres.Body.Close()
	if pres.StatusCode/100 != 2 {
		return fmt.Errorf("reply %s: %s", job.ID, pres.Status)
	}
	return nil
}
