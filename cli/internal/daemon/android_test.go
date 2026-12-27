package daemon

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"net"
	"strings"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
)

// fakePhone is the Manina app's screen share: one session, a status, one frame, then ticks until told to end.
type fakePhone struct {
	l     net.Listener
	key   []byte
	end   chan string
	hello chan string
}

func newFakePhone(t *testing.T, pointer string) *fakePhone {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	p := &fakePhone{l: l, key: bytes.Repeat([]byte{5}, 16), end: make(chan string, 1), hello: make(chan string, 1)}
	img := image.NewRGBA(image.Rect(0, 0, 100, 200))
	for i := range img.Pix {
		img.Pix[i] = 200
	}
	img.Set(10, 10, color.Black)
	var jb bytes.Buffer
	jpeg.Encode(&jb, img, nil)
	go func() {
		nc, err := l.Accept()
		if err != nil {
			return
		}
		defer nc.Close()
		s, hello, err := proto.ScreenAccept(nc, p.key)
		if err != nil {
			return
		}
		p.hello <- string(hello)
		go func() { // drain pings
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
		defer tick.Stop()
		for {
			select {
			case why := <-p.end:
				s.Send(proto.ScreenEnd, []byte(why))
				l.Close() // sharing stopped: the offer leads nowhere now
				return
			case <-tick.C:
				b := make([]byte, 8)
				binary.LittleEndian.PutUint64(b, uint64(time.Now().UnixMilli()))
				if s.Send(proto.ScreenTick, b) != nil {
					return
				}
			}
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
