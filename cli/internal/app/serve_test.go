package app

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func post(t *testing.T, url, token, origin, body string) *http.Response {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, url, strings.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	if origin != "" {
		req.Header.Set("Origin", origin)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func TestServeHTTPNeedsTheToken(t *testing.T) {
	a := &App{Err: io.Discard, Dir: t.TempDir()}
	srv := httptest.NewServer(a.serveHandler("s3cret"))
	defer srv.Close()
	list := `{"jsonrpc":"2.0","id":1,"method":"tools/list"}`

	for _, tok := range []string{"", "wrong"} {
		if res := post(t, srv.URL+"/mcp", tok, "", list); res.StatusCode != http.StatusUnauthorized {
			t.Fatalf("token %q: %s", tok, res.Status)
		}
	}
	if res := post(t, srv.URL+"/mcp", "s3cret", "https://evil.example", list); res.StatusCode != http.StatusForbidden {
		t.Fatalf("foreign origin: %s", res.Status)
	}
	res := post(t, srv.URL+"/mcp", "s3cret", "http://localhost:3000", list)
	if res.StatusCode != http.StatusOK {
		t.Fatalf("tools/list: %s", res.Status)
	}
	var m struct {
		Result struct{ Tools []tool }
	}
	json.NewDecoder(res.Body).Decode(&m)
	if len(m.Result.Tools) < len(tools) || m.Result.Tools[0].Name != "screenshot" {
		t.Fatalf("tools: %+v", m.Result.Tools)
	}
	// a notification has no reply
	if res := post(t, srv.URL+"/mcp", "s3cret", "", `{"jsonrpc":"2.0","method":"notifications/initialized"}`); res.StatusCode != http.StatusAccepted {
		t.Fatalf("notification: %s", res.Status)
	}
	req, _ := http.NewRequest(http.MethodGet, srv.URL+"/mcp", nil)
	req.Header.Set("Authorization", "Bearer s3cret")
	if res, _ := http.DefaultClient.Do(req); res.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("GET: %s", res.Status)
	}
}

func TestServeTokenIsMadeOnceAndPrivate(t *testing.T) {
	t.Setenv("ESP32AGENT_SERVE_TOKEN", "")
	a := &App{Err: io.Discard, Dir: t.TempDir()}
	t1, path, err := a.serveToken()
	if err != nil || len(t1) != 64 {
		t.Fatalf("token %q: %v", t1, err)
	}
	if st, _ := os.Stat(path); st.Mode().Perm() != 0o600 || filepath.Dir(path) != a.Dir {
		t.Fatalf("%s: %v", path, st.Mode())
	}
	if t2, _, _ := a.serveToken(); t2 != t1 {
		t.Fatal("a second run made a new token")
	}
	t.Setenv("ESP32AGENT_SERVE_TOKEN", "fromenv")
	if t3, _, _ := a.serveToken(); t3 != "fromenv" {
		t.Fatal("the environment's token is not used")
	}
}

// A fake relay: hands out one tools/list job, then answers 204, and keeps the reply.
func TestServeRelayAnswersAJob(t *testing.T) {
	var mu sync.Mutex
	var sent bool
	got := make(chan string, 1)
	relay := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer tok" {
			http.Error(w, "no", http.StatusUnauthorized)
			return
		}
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/p/next":
			mu.Lock()
			first := !sent
			sent = true
			mu.Unlock()
			if !first {
				time.Sleep(20 * time.Millisecond)
				w.WriteHeader(http.StatusNoContent)
				return
			}
			w.Write([]byte(`{"id":"j1","message":{"jsonrpc":"2.0","id":7,"method":"tools/list"}}`))
		case r.Method == http.MethodPost && r.URL.Path == "/p/reply/j1":
			b, _ := io.ReadAll(r.Body)
			got <- string(b)
		default:
			http.NotFound(w, r)
		}
	}))
	defer relay.Close()
	a := &App{Err: io.Discard, Dir: t.TempDir()}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go a.relayLoop(ctx, relay.Client(), relay.URL+"/p", "tok")
	select {
	case b := <-got:
		var m rpcMsg
		if json.Unmarshal([]byte(b), &m) != nil || string(m.ID) != "7" || !strings.Contains(string(m.Result), `"screenshot"`) {
			t.Fatalf("reply: %s", b)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no reply posted to the relay")
	}
}

// A poll that never answers (a dead connection) is given up after relayWait, and the next poll gets the job.
func TestServeRelayPollGivesUpOnASilentRelay(t *testing.T) {
	defer func(w time.Duration) { relayWait = w }(relayWait)
	relayWait = 200 * time.Millisecond
	var mu sync.Mutex
	polls := 0
	got := make(chan struct{}, 1)
	relay := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/p/next":
			mu.Lock()
			polls++
			n := polls
			mu.Unlock()
			if n == 1 {
				<-r.Context().Done() // silent until the client gives up
				return
			}
			if n == 2 {
				w.Write([]byte(`{"id":"j1","message":{"jsonrpc":"2.0","id":7,"method":"tools/list"}}`))
				return
			}
			time.Sleep(20 * time.Millisecond)
			w.WriteHeader(http.StatusNoContent)
		case r.Method == http.MethodPost && r.URL.Path == "/p/reply/j1":
			got <- struct{}{}
		}
	}))
	defer relay.Close()
	a := &App{Err: io.Discard, Dir: t.TempDir()}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go a.relayLoop(ctx, relay.Client(), relay.URL+"/p", "tok")
	select {
	case <-got:
	case <-time.After(5 * time.Second):
		t.Fatal("serve kept waiting on the silent poll")
	}
}
