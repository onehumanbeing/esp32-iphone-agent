package daemon

import (
	"context"
	"fmt"
	"image"
	"image/color"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/config"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/pointer"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/video"
)

// #194: each phone has its own calibration on a board; the board's old file goes to the first phone seen.
func TestCalibrationIsKeptPerPhone(t *testing.T) {
	dir := t.TempDir()
	c := newConn("246f28aa6ad5", "test", "")
	os.WriteFile(config.CalibrationPath(dir, c.ID), []byte(`{"w":400,"h":860,"moves":"axis"}`), 0o600)

	if p := c.pointer(dir); !p.Calibrated() { // phone not known yet: the board's file, as before
		t.Fatal("the board's calibration is not used while the phone is unknown")
	}
	c.onStatus([]byte(`{"ap":"streaming","src":"iPhone13,2"}`))
	if p := c.pointer(dir); !p.Calibrated() || p.Phone != "iPhone13,2" {
		t.Fatalf("the first phone did not take it over: %+v", p)
	}
	if _, err := os.Stat(config.PhoneCalibrationPath(dir, c.ID, "iPhone13,2")); err != nil {
		t.Fatal(err)
	}
	c.onStatus([]byte(`{"ap":"streaming","src":"iPhone18,1"}`))
	if p := c.pointer(dir); p.Calibrated() {
		t.Fatal("another phone uses the first one's calibration")
	}
	c.onStatus([]byte(`{"ap":"idle","src":""}`)) // mirroring stopped: keep the last phone's
	if p := c.pointer(dir); p.Phone != "iPhone18,1" {
		t.Fatalf("phone %q", p.Phone)
	}
	c.onStatus([]byte(`{"ap":"streaming","src":"iPhone13,2"}`))
	if p := c.pointer(dir); !p.Calibrated() {
		t.Fatal("back on the first phone: its calibration is gone")
	}
}

// #194: a tap nothing checked says so; the board's pacing is asked in the background, not before the tap.
func TestTapSaysItWasNotVerified(t *testing.T) {
	b := fakeBoard()
	b.Handle = func(cmd string) string {
		if cmd == "pace" {
			return "ok 3"
		}
		return "ok"
	}
	c, s := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Status(`{"up":5000,"ap":"idle","w":480,"h":1040}`)
	time.Sleep(50 * time.Millisecond)
	os.WriteFile(config.CalibrationPath(s.Dir, "246f28aa6ad5"), []byte(`{"w":400,"h":860,"moves":"axis"}`), 0o600)
	r, data := call(t, c, Request{Cmd: "tap", Pts: []float64{240, 520}})
	if r.Status != "ok" || data["verified"] != false || !strings.HasPrefix(data["message"].(string), "tap done (not verified: ") {
		t.Fatalf("tap: %+v", r)
	}
	time.Sleep(50 * time.Millisecond)
	if p := s.conns["246f28aa6ad5"].pointer(s.Dir); p.Pace != 0 && p.Pace != 3 || s.conns["246f28aa6ad5"].boardPace() != 3 {
		t.Fatalf("board pace %d", s.conns["246f28aa6ad5"].boardPace())
	}
}

func pointerTestFrame(px, py float64) image.Image {
	const w, h = 498, 1080
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			c := color.RGBA{40, uint8(60 + y/10), 120, 255}
			dx, dy := float64(x)-px, float64(y)-py
			if dx*dx+dy*dy <= 12.5*12.5 {
				c = color.RGBA{200, 200, 200, 255}
			}
			img.SetRGBA(x, y, c)
		}
	}
	return img
}

func TestCalibrateOnAirPlayPrewakesBeforeCalibrating(t *testing.T) {
	b := fakeBoard()
	var mu sync.Mutex
	var cmds []string
	x, y := 0, 0
	var conn *Conn
	draw := func(mx, my int) image.Image {
		return pointerTestFrame((0.02+float64(mx)/410)*498, (0.01+float64(my)/870)*1080)
	}
	b.Handle = func(cmd string) string {
		mu.Lock()
		cmds = append(cmds, cmd)
		switch {
		case cmd == "home":
			x, y = 0, 0
		case strings.HasPrefix(cmd, "move "):
			var dx, dy int
			fmt.Sscanf(cmd, "move %d %d", &dx, &dy)
			x, y = max(0, x+dx), max(0, y+dy)
		}
		mx, my, c := x, y, conn
		mu.Unlock()
		if c != nil {
			c.onFrame(video.Frame{Img: draw(mx, my)})
		}
		return "ok"
	}
	client, s := start(t, fakeTransport{b})
	call(t, client, Request{Cmd: "pair"})
	b.Status(`{"ap":"streaming","fz":0,"usb":"ok","hid":"ok","hidm":"ble","vage":80,"fps":5.3}`)
	time.Sleep(50 * time.Millisecond)
	var err error
	conn, err = s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	conn.ffmpeg = "fake-ffmpeg"
	conn.onFrame(video.Frame{Img: draw(0, 0)})
	ptr := conn.pointer(s.Dir)
	ptr.Sleep = func(_ context.Context, _ time.Duration) error { return nil }

	stopFeed := make(chan struct{})
	defer close(stopFeed)
	go func() {
		tk := time.NewTicker(20 * time.Millisecond)
		defer tk.Stop()
		for {
			select {
			case <-stopFeed:
				return
			case <-tk.C:
				mu.Lock()
				mx, my := x, y
				mu.Unlock()
				conn.onFrame(video.Frame{Img: draw(mx, my)})
			}
		}
	}()

	r, data := call(t, client, Request{Cmd: "calibrate"})
	if r.Status != "ok" {
		t.Fatalf("calibrate: %s", r.Error)
	}
	errVal, ok := data["error"].(float64)
	if !ok || errVal > pointer.RejectAbove {
		t.Fatalf("error %v (data=%v)", errVal, data)
	}
	mu.Lock()
	got := append([]string(nil), cmds...)
	mu.Unlock()
	var motion []string
	for _, c := range got {
		if c == "home" || strings.HasPrefix(c, "move ") {
			motion = append(motion, c)
		}
	}
	if len(motion) < 3 || motion[0] != "home" || motion[1] != "home" || motion[2] != "move 150 0" {
		t.Fatalf("expected prewake home before Calibrate home and first stop, got %v", motion)
	}
}

func TestPrewakeAirPlayPointerSkipsAndroid(t *testing.T) {
	b := fakeBoard()
	var mu sync.Mutex
	var cmds []string
	b.Handle = func(cmd string) string {
		mu.Lock()
		cmds = append(cmds, cmd)
		mu.Unlock()
		return "ok"
	}
	client, s := start(t, fakeTransport{b})
	call(t, client, Request{Cmd: "pair"})
	conn, err := s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	conn.onStatus([]byte(`{"abs":1}`))

	if err := s.prewakeAirPlayPointer(context.Background(), conn); err != nil {
		t.Fatal(err)
	}
	mu.Lock()
	got := append([]string(nil), cmds...)
	mu.Unlock()
	for _, cmd := range got {
		if cmd == "home" {
			t.Fatalf("Android prewake sent home: %v", got)
		}
	}
}

func TestCalibrateRestoresPreviousWhenVerifyRejects(t *testing.T) {
	b := fakeBoard()
	var mu sync.Mutex
	x, y := 0, 0
	homes := 0
	var conn *Conn
	draw := func(mx, my, homeCount int) image.Image {
		fx := 0.02 + float64(mx)/410
		fy := 0.01 + float64(my)/870
		// On the Verify move (3rd home: prewake=1, Calibrate=2, Verify=3), inject a large miss (>0.06).
		if homeCount >= 3 {
			fy -= 0.15
		}
		return pointerTestFrame(fx*498, fy*1080)
	}
	b.Handle = func(cmd string) string {
		mu.Lock()
		switch {
		case cmd == "home":
			x, y = 0, 0
			homes++
		case strings.HasPrefix(cmd, "move "):
			var dx, dy int
			fmt.Sscanf(cmd, "move %d %d", &dx, &dy)
			x, y = max(0, x+dx), max(0, y+dy)
		}
		mx, my, hc, c := x, y, homes, conn
		mu.Unlock()
		if c != nil {
			c.onFrame(video.Frame{Img: draw(mx, my, hc)})
		}
		return "ok"
	}
	client, s := start(t, fakeTransport{b})
	call(t, client, Request{Cmd: "pair"})
	b.Status(`{"ap":"streaming","fz":0,"usb":"ok","hid":"ok","hidm":"ble","vage":80,"fps":5.3}`)
	time.Sleep(50 * time.Millisecond)
	var err error
	conn, err = s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	conn.ffmpeg = "fake-ffmpeg"
	conn.onFrame(video.Frame{Img: draw(0, 0, 0)})
	// Seed a valid previous calibration (500x1080) so we can assert it is restored on rejection.
	if err := os.WriteFile(config.CalibrationPath(s.Dir, conn.ID), []byte(`{"w":500,"h":1080,"aspect":0.461,"moves":"axis"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	ptr := conn.pointer(s.Dir)
	if ptr.Span == nil || ptr.Span.W != 500 {
		t.Fatalf("seed calibration did not load: %+v", ptr.Span)
	}
	ptr.Sleep = func(_ context.Context, _ time.Duration) error { return nil }

	stopFeed := make(chan struct{})
	defer close(stopFeed)
	go func() {
		tk := time.NewTicker(20 * time.Millisecond)
		defer tk.Stop()
		for {
			select {
			case <-stopFeed:
				return
			case <-tk.C:
				mu.Lock()
				mx, my, hc := x, y, homes
				mu.Unlock()
				conn.onFrame(video.Frame{Img: draw(mx, my, hc)})
			}
		}
	}()

	r, _ := call(t, client, Request{Cmd: "calibrate"})
	if r.Status != "error" || !strings.Contains(r.Error, "check miss") {
		t.Fatalf("expected Verify Assess rejection, got %+v", r)
	}
	if ptr.Span == nil || ptr.Span.W != 500 || ptr.Span.H != 1080 {
		t.Fatalf("previous calibration was not restored: %+v", ptr.Span)
	}
}
