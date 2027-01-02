package daemon

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/ble"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/config"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
)

type fakeTransport struct{ b *proto.FakeBoard }

func (f fakeTransport) Scan(context.Context, time.Duration) ([]ble.Found, error) {
	return []ble.Found{{Name: "ESP32 Agent 6AD5", Addr: "fake"}}, nil
}

func (f fakeTransport) Connect(context.Context, ble.Found) (proto.Link, error) {
	return f.b.Connect(), nil
}

// start runs a daemon in process on a short temp dir (unix socket paths are limited to ~100 bytes).
func start(t *testing.T, tr ble.Transport) (*Client, *Server) { return startWith(t, tr, nil) }

func startWith(t *testing.T, tr ble.Transport, dial func(context.Context, string) (proto.Link, error)) (*Client, *Server) {
	dir, err := os.MkdirTemp("/tmp", "e32a")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { os.RemoveAll(dir) })
	t.Setenv("ESP32AGENT_HOME", dir)
	cfg, err := config.Load()
	if err != nil {
		t.Fatal(err)
	}
	l, err := Listen(dir)
	if err != nil {
		t.Fatal(err)
	}
	s := &Server{Transport: tr, Config: cfg, Dir: dir, Version: "test", ScanTime: time.Millisecond, DialWiFi: dial}
	go s.Serve(l)
	t.Cleanup(s.Stop)
	return &Client{Dir: dir, Version: "test", NoSpawn: true}, s
}

func call(t *testing.T, c *Client, req Request) (Response, map[string]any) {
	t.Helper()
	line, err := c.Call(req)
	if err != nil {
		t.Fatal(err)
	}
	var r Response
	if err := json.Unmarshal(line, &r); err != nil {
		t.Fatalf("%s: %v", line, err)
	}
	data, _ := r.Data.(map[string]any)
	return r, data
}

func fakeBoard() *proto.FakeBoard {
	b, _ := hex.DecodeString("246f28aa6ad5")
	return proto.NewFakeBoard(b)
}

func TestPairInfoAndBusy(t *testing.T) {
	b := fakeBoard()
	busy := false
	b.Handle = func(cmd string) string {
		if busy && !strings.HasPrefix(cmd, "stream on") {
			return "err busy: the app is using the board"
		}
		return "ok"
	}
	c, s := start(t, fakeTransport{b})

	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "error" || !strings.Contains(r.Error, "not paired") {
		t.Fatalf("info before pairing: %+v", r)
	}
	r, data := call(t, c, Request{Cmd: "pair"})
	if r.Status != "ok" || data["id"] != "246f28aa6ad5" {
		t.Fatalf("pair: %+v", r)
	}
	if s.Config.Key(mustHex("246f28aa6ad5")) == nil {
		t.Fatal("key not stored")
	}
	st, err := os.Stat(s.Dir + "/config.json")
	if err != nil || st.Mode().Perm() != 0o600 {
		t.Fatalf("config.json mode %v %v", st.Mode(), err)
	}

	b.Status(`{"fw":"0.2.1","up":5000,"ap":"idle","fz":0,"busy":0,"ble":{"mtu":247,"n":2}}`)
	b.Status(`{"up":6000,"ap":"idle","ble":{"mtu":23}}`) // the compact form keeps the rest
	time.Sleep(50 * time.Millisecond)
	r, data = call(t, c, Request{Cmd: "info"})
	ble, _ := data["ble"].(map[string]any)
	if r.Status != "ok" || data["fw"] != "0.2.1" || data["up"] != 6000.0 || ble["mtu"] != 23.0 || ble["n"] != 2.0 || data["busy"] != 0.0 {
		t.Fatalf("info: %+v", data)
	}

	if r, _ := call(t, c, Request{Cmd: "keys", Text: "Enter"}); r.Status != "ok" {
		t.Fatalf("keys: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "error" || !strings.Contains(r.Error, "mirroring is off") {
		t.Fatalf("screenshot without mirroring: %+v", r)
	}
	busy = true
	if r, _ := call(t, c, Request{Cmd: "text", Text: "hi"}); r.Status != "error" || r.Error != ErrAppBusy.Error() {
		t.Fatalf("busy: %+v", r)
	}
	b.Status(`{"ap":"streaming","fz":1}`)
	time.Sleep(50 * time.Millisecond)
	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "error" || !strings.Contains(r.Error, "restart Screen Mirroring") {
		t.Fatalf("frozen: %+v", r)
	}
	if got := strings.Join(b.Commands, ","); got != "stream on at 0,key enter,type hi" {
		t.Fatalf("board got %s", got)
	}
	if r, _ := call(t, c, Request{Cmd: "button", Text: "VOLUME_UP"}); r.Status != "error" {
		t.Fatal("volume button accepted")
	}

	r, _ = call(t, c, Request{Cmd: "unpair"})
	if r.Status != "ok" || s.Config.Key(mustHex("246f28aa6ad5")) != nil {
		t.Fatalf("unpair: %+v", r)
	}
}

// A firmware without `stream on at` answers its usage: the CLI turns its video on the old way.
func TestStreamOnFallsBackForOldFirmware(t *testing.T) {
	b := fakeBoard()
	b.Handle = func(cmd string) string {
		if strings.HasPrefix(cmd, "stream on at ") {
			return "err usage: stream on|off"
		}
		return "ok"
	}
	c, _ := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	if r, _ := call(t, c, Request{Cmd: "keys", Text: "esc"}); r.Status != "ok" {
		t.Fatalf("keys: %+v", r)
	}
	if got := strings.Join(b.Commands, ","); got != "stream on at 0,stream on,key esc" {
		t.Fatalf("board got %s", got)
	}
}

func TestPairingWindowClosed(t *testing.T) {
	b := fakeBoard()
	b.PairOpen = false
	c, _ := start(t, fakeTransport{b})
	if r, _ := call(t, c, Request{Cmd: "pair"}); r.Status != "error" || !strings.Contains(r.Error, "pairing window closed") {
		t.Fatalf("pair: %+v", r)
	}
}

func TestReconnectsAfterTheLinkDrops(t *testing.T) {
	b := fakeBoard()
	c, _ := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Inject([]byte{proto.TData, 9, 9, 9, 9}) // garbage is dropped, the session stays
	b.SkipB()
	b.Status(`{}`) // a control counter gap ends the session
	time.Sleep(50 * time.Millisecond)
	if r, _ := call(t, c, Request{Cmd: "keys", Text: "esc"}); r.Status != "ok" {
		t.Fatalf("after reconnect: %+v", r)
	}
	if got := strings.Join(b.Commands, ","); got != "stream on at 0,stream on at 0,key esc" {
		t.Fatalf("board got %s", got)
	}
}

func mustHex(s string) []byte { b, _ := hex.DecodeString(s); return b }

type takenTransport struct{}

func (takenTransport) Scan(context.Context, time.Duration) ([]ble.Found, error) {
	return []ble.Found{{Name: "ESP32 Agent E029", Addr: "app", AppOnly: true}}, nil
}

func (takenTransport) Connect(context.Context, ble.Found) (proto.Link, error) {
	panic("an app-only board must not be connected to")
}

// A board seen only on the app's identity (its slots taken, e.g. by macOS) is listed with the reason, not dropped.
func TestBoardWithSlotsTaken(t *testing.T) {
	c, _ := start(t, takenTransport{})
	r, data := call(t, c, Request{Cmd: "devices"})
	list, _ := data["devices"].([]any)
	if r.Status != "ok" || len(list) != 1 {
		t.Fatalf("devices: %+v", r)
	}
	d := list[0].(map[string]any)
	if d["state"] != "unreachable" || !strings.Contains(d["reason"].(string), "Forget This Device") {
		t.Fatalf("device: %+v", d)
	}
	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "error" || !strings.Contains(r.Error, "board e029 is near") {
		t.Fatalf("info: %+v", r)
	}
}

type emptyTransport struct{}

func (emptyTransport) Scan(context.Context, time.Duration) ([]ble.Found, error) { return nil, nil }
func (emptyTransport) Connect(context.Context, ble.Found) (proto.Link, error) {
	panic("nothing to connect to")
}

// A board whose two slots are both held by links with a job advertises nothing: a computer paired with it before
// is told that may be why, a first-time one only that no board is near.
func TestNothingFoundMentionsFullSlotsOnlyAfterPairing(t *testing.T) {
	c, s := start(t, emptyTransport{})
	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "error" || strings.Contains(r.Error, "slots") {
		t.Fatalf("unpaired: %+v", r)
	}
	if err := s.Config.SetKey([]byte{0x1c, 0x29, 0x04, 0x3e, 0x21, 0xd9}, make([]byte, 16), "Manina04"); err != nil {
		t.Fatal(err)
	}
	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "error" || !strings.Contains(r.Error, "both of its Bluetooth slots may be held") {
		t.Fatalf("paired: %+v", r)
	}
}

// heldTransport: the fake board, but its next `held` scans show only the app's identity (our own dead link still
// holding the CLI slot during the board's grace).
type heldTransport struct {
	fakeTransport
	mu   sync.Mutex
	held int
}

func (h *heldTransport) Scan(ctx context.Context, d time.Duration) ([]ble.Found, error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.held > 0 {
		h.held--
		return []ble.Found{{Name: "ESP32 Agent 6AD5", Addr: "app", AppOnly: true}}, nil
	}
	return h.fakeTransport.Scan(ctx, d)
}

// A board this daemon was just connected to, whose slot our own failed link still holds, is waited for
// (scanned again) instead of reported as taken at once.
func TestOwnDeadLinkIsWaitedOutNotReportedAsTaken(t *testing.T) {
	b := fakeBoard()
	b.Handle = func(string) string { return "ok" }
	tr := &heldTransport{fakeTransport: fakeTransport{b}}
	c, s := start(t, tr)
	if r, _ := call(t, c, Request{Cmd: "pair"}); r.Status != "ok" {
		t.Fatalf("pair: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "ok" {
		t.Fatalf("info: %+v", r)
	}
	s.mu.Lock()
	cc := s.conns["246f28aa6ad5"]
	s.mu.Unlock()
	cc.mu.Lock()
	sess := cc.sess
	cc.mu.Unlock()
	cc.detach(sess, errors.New("did not answer"))
	tr.mu.Lock()
	tr.held = 2
	tr.mu.Unlock()
	began := time.Now()
	if r, _ := call(t, c, Request{Cmd: "info"}); r.Status != "ok" {
		t.Fatalf("info after our own link failed: %+v", r)
	}
	if time.Since(began) < 3*time.Second {
		t.Fatalf("connected without waiting (%v): the held scans were skipped", time.Since(began))
	}
}

func TestServeContextClosesSessionsCleanly(t *testing.T) {
	b := fakeBoard()
	dir, err := os.MkdirTemp("/tmp", "e32ctx")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { os.RemoveAll(dir) })
	t.Setenv("ESP32AGENT_HOME", dir)
	cfg, err := config.Load()
	if err != nil {
		t.Fatal(err)
	}
	l, err := Listen(dir)
	if err != nil {
		t.Fatal(err)
	}
	s := &Server{Transport: fakeTransport{b}, Config: cfg, Dir: dir, Version: "test", ScanTime: time.Millisecond}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		done <- s.ServeContext(ctx, l)
	}()
	c := &Client{Dir: dir, Version: "test", NoSpawn: true}
	if r, _ := call(t, c, Request{Cmd: "pair"}); r.Status != "ok" {
		t.Fatalf("pair: %+v", r)
	}
	cancel()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("ServeContext returned error on cancel: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("ServeContext did not stop after context cancel")
	}
	s.mu.Lock()
	for id, conn := range s.conns {
		if conn.connected() {
			s.mu.Unlock()
			t.Fatalf("connection %s still connected after ServeContext cancel", id)
		}
	}
	s.mu.Unlock()
}
