package daemon

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/ble"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
)

// fakePhone is the Manina app's screen share: accepts sessions (reconnecting after an idle drop),
// sending a status, one frame, then ticks until told to end.
type fakePhone struct {
	l        net.Listener
	key      []byte
	end      chan string
	hello    chan string
	connects atomic.Int32
}

func newFakePhone(t *testing.T, pointer string) *fakePhone {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	p := &fakePhone{l: l, key: bytes.Repeat([]byte{5}, 16), end: make(chan string, 1), hello: make(chan string, 4)}
	img := image.NewRGBA(image.Rect(0, 0, 100, 200))
	for i := range img.Pix {
		img.Pix[i] = 200
	}
	img.Set(10, 10, color.Black)
	var jb bytes.Buffer
	jpeg.Encode(&jb, img, nil)
	go func() {
		for {
			nc, err := l.Accept()
			if err != nil {
				return
			}
			s, hello, err := proto.ScreenAccept(nc, p.key)
			if err != nil {
				nc.Close()
				continue
			}
			p.connects.Add(1)
			select {
			case p.hello <- string(hello):
			default:
			}
			closed := make(chan struct{})
			go func() { // drain pings and notice client disconnect
				defer close(closed)
				for {
					if _, _, err := s.Recv(); err != nil {
						return
					}
				}
			}()
			s.Send(proto.ScreenStatus, []byte(`{"w":100,"h":200,"rot":0,"pointer":"`+pointer+`"}`))
			now := uint64(time.Now().UnixMilli())
			s.Send(proto.ScreenFrame, proto.FrameBody(now, 0, jb.Bytes()))
			tick := time.NewTicker(100 * time.Millisecond)
		session:
			for {
				select {
				case <-closed:
					break session
				case why := <-p.end:
					s.Send(proto.ScreenEnd, []byte(why))
					tick.Stop()
					nc.Close()
					l.Close() // sharing stopped: the offer leads nowhere now
					return
				case <-tick.C:
					b := make([]byte, 8)
					binary.LittleEndian.PutUint64(b, uint64(time.Now().UnixMilli()))
					if s.Send(proto.ScreenTick, b) != nil {
						break session
					}
				}
			}
			tick.Stop()
			nc.Close()
		}
	}()
	return p
}

func (p *fakePhone) heard() string {
	line := proto.Offer{Addrs: []string{"127.0.0.1:1", p.l.Addr().String()}, Key: p.key}.Line()
	b, _ := json.Marshal(map[string]any{"app": 0, "lines": []map[string]any{{"ago": 100, "t": line}}})
	return "ok " + string(b)
}

func TestAndroidScreenAndPen(t *testing.T) {
	b := fakeBoard()
	phone := newFakePhone(t, "abs")
	sharing := false
	b.Handle = func(cmd string) string {
		if cmd == "heard" {
			if !sharing {
				return `ok {"app":0,"lines":[]}`
			}
			return phone.heard()
		}
		return "ok"
	}
	c, _ := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Status(`{"fw":"0.3.0","abs":1,"up":1000,"ap":"idle","busy":0}`)
	time.Sleep(50 * time.Millisecond)

	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "error" || !strings.Contains(r.Error, "Share screen with the computer") {
		t.Fatalf("screenshot before sharing: %+v", r)
	}
	sharing = true
	r, data := call(t, c, Request{Cmd: "screenshot"})
	if r.Status != "ok" || data["width"] != 100.0 || data["height"] != 200.0 {
		t.Fatalf("screenshot: %+v", r)
	}
	if h := <-phone.hello; !strings.Contains(h, "esp32agent test") {
		t.Fatalf("hello %q", h)
	}
	if r, data := call(t, c, Request{Cmd: "calibrate"}); r.Status != "ok" || data["pen"] != true {
		t.Fatalf("calibrate: %+v", r)
	}
	if r, data := call(t, c, Request{Cmd: "tap", Pts: []float64{50, 100}}); r.Status != "ok" || data["pen"] != true {
		t.Fatalf("tap: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "swipe", Pts: []float64{50, 150, 50, 50}}); r.Status != "ok" {
		t.Fatalf("swipe: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "button", Text: "HOME"}); r.Status != "ok" {
		t.Fatalf("home: %+v", r)
	}
	// a screenshot after an action that changed nothing: the ticks say the frame is current, no long wait
	started := time.Now()
	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "ok" || time.Since(started) > 1400*time.Millisecond {
		t.Fatalf("screenshot after a tap: %+v in %v", r, time.Since(started))
	}
	got := strings.Join(b.Commands, ",")
	want := "stream on at 0,heard,heard,abs 16384 16384,click,abs 16384 24575,press,abs 16384 8192 400,release,key cmd+enter"
	if got != want {
		t.Fatalf("board got\n%s\nwant\n%s", got, want)
	}

	phone.end <- "busy: the app is running a task"
	time.Sleep(200 * time.Millisecond)
	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "error" || !strings.Contains(r.Error, "running a task") {
		t.Fatalf("after the app took over: %+v", r)
	}
}

func TestAndroidStatus(t *testing.T) {
	for _, tc := range []struct {
		status  string
		android bool
	}{
		{`{"fw":"0.3.0","abs":1,"ap":"idle","src":"","hid":"ok"}`, true},                                // the Android build
		{`{"fw":"0.3.0","abs":1,"ap":"idle"}`, true},                                                    // an older Android build
		{`{"fw":"0.2.18","abs":1,"ap":"streaming","src":"iPhone10,6","hidm":"usb","ptr":"abs"}`, false}, // standard image, USB absolute pointer
		{`{"fw":"0.2.18","abs":1,"ap":"idle","src":"","hidm":"usb","ptr":"abs"}`, false},                // the same before AirPlay connects
		{`{"fw":"0.2.18","ap":"streaming","src":"iPhone10,6","hidm":"ble","ptr":"rel"}`, false},         // relative pointer
		{`{"fw":"0.2.18","abs":1,"ap":"streaming","src":"iPad13,4"}`, false},                            // the old USB-only --abs image
		{`{"fw":"0.2.18","ap":"idle"}`, false},
	} {
		var st map[string]any
		if err := json.Unmarshal([]byte(tc.status), &st); err != nil {
			t.Fatal(err)
		}
		if got := androidStatus(st); got != tc.android {
			t.Errorf("androidStatus(%s) = %v, want %v", tc.status, got, tc.android)
		}
	}
}

func TestAndroidFastScreenshotAndMacro(t *testing.T) {
	b := fakeBoard()
	phone := newFakePhone(t, "abs")
	b.Handle = func(cmd string) string {
		if cmd == "heard" {
			return phone.heard()
		}
		return "ok"
	}
	c, _ := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Status(`{"fw":"0.3.0","abs":1,"up":1000,"ap":"idle","busy":0}`)
	time.Sleep(50 * time.Millisecond)

	if r, _ := call(t, c, Request{Cmd: "screenshot"}); r.Status != "ok" {
		t.Fatalf("initial screenshot: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{50, 100}}); r.Status != "ok" {
		t.Fatalf("tap: %+v", r)
	}
	// Opt-in fast screenshot skips the 300-500 ms settle wait and returns on the next fresh tick.
	started := time.Now()
	if r, _ := call(t, c, Request{Cmd: "screenshot", Fast: true}); r.Status != "ok" || time.Since(started) > 350*time.Millisecond {
		t.Fatalf("fast screenshot: %+v in %v", r, time.Since(started))
	}

	// Daemon-side macro runs multiple steps in one round trip, including wait and fast screenshot.
	r, data := call(t, c, Request{
		Cmd: "macro",
		Steps: []MacroStep{
			{Cmd: "tap", Pts: []float64{25, 50}},
			{Cmd: "wait", Ms: 20},
			{Cmd: "keys", Text: "esc"},
			{Cmd: "screenshot", Fast: true, Format: "jpeg"},
		},
	})
	if r.Status != "ok" || data["count"] != 4.0 {
		t.Fatalf("macro: %+v", r)
	}
	results, _ := data["results"].([]any)
	if len(results) != 4 {
		t.Fatalf("macro results len %d: %+v", len(results), results)
	}

	// A failing step returns status=error with failed_at and partial results; nested macros are refused.
	if r, data := call(t, c, Request{
		Cmd: "macro",
		Steps: []MacroStep{
			{Cmd: "keys", Text: "esc"},
			{Cmd: "button", Text: "VOLUME_UP"},
			{Cmd: "keys", Text: "enter"},
		},
	}); r.Status != "error" || data["failed_at"] != 1.0 {
		t.Fatalf("macro failure: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "macro", Steps: []MacroStep{{Cmd: "macro"}}}); r.Status != "error" {
		t.Fatalf("nested macro allowed: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "macro"}); r.Status != "error" {
		t.Fatalf("empty macro allowed: %+v", r)
	}

	// Disallowed commands and invalid steps are rejected before step 0 executes.
	for _, bad := range []string{"macro", "screencapture", "stop", "pair", "unpair", "send", "net", "listen", "devices", "boardlog", "version", "", "unknown"} {
		before := len(b.Commands)
		r, data := call(t, c, Request{
			Cmd: "macro",
			Steps: []MacroStep{
				{Cmd: "keys", Text: "esc"},
				{Cmd: bad, Text: "status"},
			},
		})
		if r.Status != "error" || data["failed_at"] != 1.0 {
			t.Fatalf("disallowed macro cmd %q: %+v", bad, r)
		}
		if res, _ := data["results"].([]any); len(res) != 0 {
			t.Fatalf("disallowed macro cmd %q ran earlier steps: %+v", bad, res)
		}
		if len(b.Commands) != before {
			t.Fatalf("disallowed macro cmd %q sent board commands before rejecting: %v", bad, b.Commands[before:])
		}
	}
	before := len(b.Commands)
	if r, data := call(t, c, Request{
		Cmd: "macro",
		Steps: []MacroStep{
			{Cmd: "keys", Text: "esc"},
			{Cmd: "wait", Ms: -10},
		},
	}); r.Status != "error" || data["failed_at"] != 1.0 || len(b.Commands) != before {
		t.Fatalf("negative wait in macro: %+v cmds=%v", r, b.Commands[before:])
	}
}

type multiTransport struct {
	boards map[string]*proto.FakeBoard
	found  []ble.Found
}

func (m multiTransport) Scan(context.Context, time.Duration) ([]ble.Found, error) { return m.found, nil }
func (m multiTransport) Connect(_ context.Context, f ble.Found) (proto.Link, error) {
	return m.boards[f.Addr].Connect(), nil
}

// Idle Android screen-share links close per device without disturbing other active devices,
// keep the last frame bounds for taps, and reconnect cleanly on the next screenshot.
func TestAndroidShareIdlePerDevice(t *testing.T) {
	idA, _ := hex.DecodeString("246f28aa0001")
	idB, _ := hex.DecodeString("246f28aa0002")
	boardA := proto.NewFakeBoard(idA)
	boardB := proto.NewFakeBoard(idB)
	phoneA := newFakePhone(t, "abs")
	phoneB := newFakePhone(t, "abs")
	boardA.Handle = func(cmd string) string {
		if cmd == "heard" {
			return phoneA.heard()
		}
		return "ok"
	}
	boardB.Handle = func(cmd string) string {
		if cmd == "heard" {
			return phoneB.heard()
		}
		return "ok"
	}
	tr := multiTransport{
		boards: map[string]*proto.FakeBoard{"a": boardA, "b": boardB},
		found: []ble.Found{
			{Name: "ESP32 Agent 0001", Addr: "a"},
			{Name: "ESP32 Agent 0002", Addr: "b"},
		},
	}
	c, s := start(t, tr)
	s.ShareIdle = 1200 * time.Millisecond

	for _, dev := range []string{"0001", "0002"} {
		if r, _ := call(t, c, Request{Cmd: "pair", Device: dev}); r.Status != "ok" {
			t.Fatalf("pair %s: %+v", dev, r)
		}
	}
	boardA.Status(`{"fw":"0.3.0","abs":1,"up":1000,"ap":"idle","busy":0}`)
	boardB.Status(`{"fw":"0.3.0","abs":1,"up":1000,"ap":"idle","busy":0}`)
	time.Sleep(50 * time.Millisecond)

	if r, _ := call(t, c, Request{Cmd: "screenshot", Device: "0001"}); r.Status != "ok" {
		t.Fatalf("shot A: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "screenshot", Device: "0002"}); r.Status != "ok" {
		t.Fatalf("shot B: %+v", r)
	}
	s.mu.Lock()
	connA, connB := s.conns["246f28aa0001"], s.conns["246f28aa0002"]
	s.mu.Unlock()
	// Keep device B active while waiting for device A to drop after ShareIdle.
	deadline := time.Now().Add(5 * time.Second)
	for connA.phoneUp() && time.Now().Before(deadline) {
		if r, _ := call(t, c, Request{Cmd: "tap", Device: "0002", Pts: []float64{50, 100}}); r.Status != "ok" {
			t.Fatalf("keep B warm: %+v", r)
		}
		time.Sleep(200 * time.Millisecond)
	}
	if connA.phoneUp() {
		t.Fatal("device A screen share still connected after idle timeout")
	}
	if !connB.phoneUp() {
		t.Fatal("device B screen share was closed even though it stayed active")
	}
	if got := phoneB.connects.Load(); got != 1 {
		t.Fatalf("device B reconnected %d times, want 1", got)
	}
	// Device A still knows its screen size for taps, and transparently reconnects on its next screenshot.
	if r, _ := call(t, c, Request{Cmd: "tap", Device: "0001", Pts: []float64{50, 100}}); r.Status != "ok" {
		t.Fatalf("tap A after idle close: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "screenshot", Device: "0001", Fast: true}); r.Status != "ok" {
		t.Fatalf("screenshot A reconnect: %+v", r)
	}
	if got := phoneA.connects.Load(); got != 2 {
		t.Fatalf("device A connects = %d, want 2 (initial + reconnect)", got)
	}
}
