package daemon

import (
	"context"
	"fmt"
	"image"
	"image/color"
	"math"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/config"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/history"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/pointer"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/video"
)

func writeSavedCal(t *testing.T, dir string, w, h int, q float64) {
	t.Helper()
	raw := fmt.Sprintf(`{"w":%d,"h":%d,"quality":%.4f,"moves":%q}`, w, h, q, pointer.MovesAxis)
	if err := os.WriteFile(config.CalibrationPath(dir, "246f28aa6ad5"), []byte(raw), 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestParseCoordSpace(t *testing.T) {
	good := []struct {
		in   string
		w, h int
	}{
		{"360x780", 360, 780},
		{" 1170x2532 ", 1170, 2532},
		{"558X1226", 558, 1226},
		{"480×1038", 480, 1038},
		{"1x1", 1, 1},
		{"65535x65535", 65535, 65535},
	}
	for _, tc := range good {
		w, h, err := ParseCoordSpace(tc.in)
		if err != nil || w != tc.w || h != tc.h {
			t.Fatalf("ParseCoordSpace(%q) = (%d, %d, %v), want (%d, %d, nil)", tc.in, w, h, err, tc.w, tc.h)
		}
	}

	bad := []string{
		"",
		"360",
		"360x",
		"x780",
		"0x780",
		"360x0",
		"-360x780",
		"360x-780",
		"360.5x780",
		"360x780x2",
		"70000x780",
		"360x70000",
		"abcxdef",
	}
	for _, in := range bad {
		if _, _, err := ParseCoordSpace(in); err == nil {
			t.Fatalf("ParseCoordSpace(%q) succeeded unexpectedly", in)
		}
	}
}

func TestPreserveCoordSpaceKeepsShotSize(t *testing.T) {
	c := newConn("246f28aa6ad5", "ESP32 Agent 6AD5", "ffmpeg")
	c.statusAt = time.Now()
	c.status["ap"], c.status["fz"] = "streaming", float64(0)
	airImg := image.NewRGBA(image.Rect(0, 0, 480, 1038))
	airImg.Set(10, 10, color.White)
	c.onFrame(video.Frame{Img: airImg})

	s := &Server{Dir: t.TempDir()}
	ctx := context.Background()

	// 1. Baseline max-size=780 screenshot on 480x1038 AirPlay establishes 361x780 coordinate space.
	r1 := s.screenshot(ctx, c, Request{Cmd: "screenshot", Format: "jpeg", Quality: 70, MaxSize: 780})
	d1, _ := r1.Data.(map[string]any)
	if r1.Status != "ok" || d1["width"] != 361 || d1["height"] != 780 {
		t.Fatalf("baseline screenshot: status=%q err=%q w=%v h=%v", r1.Status, r1.Error, d1["width"], d1["height"])
	}
	if _, has := d1["coord_space_preserved"]; has {
		t.Fatalf("default screenshot should not emit coord_space_preserved: %+v", d1)
	}
	if w, h, err := c.size(); err != nil || w != 361 || h != 780 {
		t.Fatalf("baseline c.size() = %.0fx%.0f (%v), want 361x780", w, h, err)
	}

	// 2. Side-band full-resolution PNG with PreserveCoordSpace=true does not overwrite active shotSize.
	r2 := s.screenshot(ctx, c, Request{
		Cmd:                "screenshot",
		Format:             "png",
		MaxSize:            0,
		PreserveCoordSpace: true,
	})
	d2, _ := r2.Data.(map[string]any)
	if r2.Status != "ok" || d2["format"] != "png" || d2["width"] != 480 || d2["height"] != 1038 {
		t.Fatalf("full-res screenshot: status=%q err=%q fmt=%v w=%v h=%v", r2.Status, r2.Error, d2["format"], d2["width"], d2["height"])
	}
	if d2["coord_space_preserved"] != true || d2["coord_width"] != 361 || d2["coord_height"] != 780 {
		t.Fatalf("expected preserved 361x780 metadata, got preserved=%v cw=%v ch=%v", d2["coord_space_preserved"], d2["coord_width"], d2["coord_height"])
	}
	if w, h, err := c.size(); err != nil || w != 361 || h != 780 {
		t.Fatalf("active coordinate basis polluted after PreserveCoordSpace: %.0fx%.0f (%v)", w, h, err)
	}

	// 3. Preserving coord space also preserves stale video warnings.
	c.lastMove = time.Now().Add(-5 * time.Second)
	c.onStatus([]byte(`{"ap":"streaming","fz":0,"vage":12000}`))
	c.captured = time.Now().Add(-12 * time.Second)
	r3 := s.screenshot(ctx, c, Request{Cmd: "screenshot", Format: "png", PreserveCoordSpace: true})
	d3, _ := r3.Data.(map[string]any)
	if r3.Status != "ok" || d3["stale"] != true || d3["coord_space_preserved"] != true {
		t.Fatalf("stale + preserve screenshot: %+v", d3)
	}
}

func TestDecoupledCoordSpaceAndNormMapIdenticallyAcrossResolutions(t *testing.T) {
	b := fakeBoard()
	var mu sync.Mutex
	var cmds []string
	b.Handle = func(cmd string) string {
		if cmd == "pace" {
			return "ok 3"
		}
		mu.Lock()
		cmds = append(cmds, cmd)
		mu.Unlock()
		return "ok"
	}
	c, s := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	// Notice: no w/h in status and no screenshot taken yet (cold daemon start).
	b.Status(`{"up":5000,"ap":"idle"}`)
	time.Sleep(40 * time.Millisecond)
	writeSavedCal(t, s.Dir, 558, 1226, 0.015)

	conn, err := s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	p := conn.pointer(s.Dir)
	p.Sleep = func(context.Context, time.Duration) error { return nil }

	takeMoves := func() []string {
		mu.Lock()
		defer mu.Unlock()
		var out []string
		for _, cmd := range cmds {
			if cmd == "home" || strings.HasPrefix(cmd, "move ") || cmd == "click" || cmd == "press" {
				out = append(out, cmd)
			}
		}
		cmds = nil
		return out
	}
	_ = takeMoves()

	// Target fraction (0.5, 0.5) on a cold daemon without any prior screenshot:
	// 1) --coord-space 360x780 -> (180, 390)
	p.Forget()
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{180, 390}, CoordSpace: "360x780"}); r.Status != "ok" {
		t.Fatalf("cold --coord-space 360x780 tap failed: %+v", r)
	}
	moves360 := takeMoves()

	// 2) --coord-space 360x780 -> (180, 390) while shotSize is 1170x2532
	conn.mu.Lock()
	conn.shotSize = image.Pt(1170, 2532)
	conn.mu.Unlock()
	p.Forget()
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{180, 390}, CoordSpace: "360x780"}); r.Status != "ok" {
		t.Fatalf("360x780 over 1170x2532 shotSize failed: %+v", r)
	}
	moves360OverHD := takeMoves()

	// 3) --coord-space 558x1226 -> (279, 613) while shotSize is 360x780
	conn.mu.Lock()
	conn.shotSize = image.Pt(360, 780)
	conn.mu.Unlock()
	p.Forget()
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{279, 613}, CoordSpace: "558x1226"}); r.Status != "ok" {
		t.Fatalf("558x1226 over 360x780 shotSize failed: %+v", r)
	}
	moves558 := takeMoves()

	// 4) --coord-space 1170x2532 -> (585, 1266) while shotSize is 360x780
	p.Forget()
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{585, 1266}, CoordSpace: "1170x2532"}); r.Status != "ok" {
		t.Fatalf("1170x2532 over 360x780 shotSize failed: %+v", r)
	}
	moves1170 := takeMoves()

	// 5) --norm -> (500, 500) while shotSize is 360x780
	p.Forget()
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{500, 500}, Norm: true}); r.Status != "ok" {
		t.Fatalf("--norm tap failed: %+v", r)
	}
	movesNorm := takeMoves()

	wantTap := "home,move 279 0,move 0 613,click"
	for name, got := range map[string][]string{
		"cold-360x780":    moves360,
		"360x780-over-HD": moves360OverHD,
		"558x1226":        moves558,
		"1170x2532":       moves1170,
		"norm-500":        movesNorm,
	} {
		if strings.Join(got, ",") != wantTap {
			t.Fatalf("%s moves = %v, want %s", name, got, wantTap)
		}
	}

	// Test longpress, swipe, and multi-point drag with --coord-space and --norm:
	if r, _ := call(t, c, Request{Cmd: "longpress", Pts: []float64{117, 253.2}, Ms: 400, CoordSpace: "1170x2532"}); r.Status != "ok" {
		t.Fatalf("longpress --coord-space failed: %+v", r)
	}
	if r, _ := call(t, c, Request{Cmd: "swipe", Pts: []float64{500, 800, 500, 200}, Norm: true}); r.Status != "ok" {
		t.Fatalf("swipe --norm failed: %+v", r)
	}
	if r, data := call(t, c, Request{Cmd: "drag", Pts: []float64{90, 195, 180, 390, 270, 585}, CoordSpace: "360x780"}); r.Status != "ok" || data["verified"] != false {
		t.Fatalf("drag --coord-space failed: %+v", r)
	}

	// Verify history steps.jsonl recorded accurate 0..1000 units for every decoupled gesture.
	run, err := history.Load(history.Root(s.Dir), "latest")
	if err != nil {
		t.Fatal(err)
	}
	if len(run.Steps) != 8 {
		t.Fatalf("recorded %d steps, want 8", len(run.Steps))
	}
	for i := 0; i < 5; i++ {
		if got := run.Steps[i].JSON(); got != `{"action": "tap", "x": 500, "y": 500}` {
			t.Fatalf("step %d = %s, want 500,500", i, got)
		}
	}
	if got := run.Steps[5].JSON(); got != `{"action": "longpress", "ms": 400, "x": 100, "y": 100}` {
		t.Fatalf("longpress step = %s", got)
	}
	if got := run.Steps[6].JSON(); got != `{"action": "swipe", "x1": 500, "x2": 500, "y1": 800, "y2": 200}` {
		t.Fatalf("swipe step = %s", got)
	}
	if got := run.Steps[7].JSON(); !strings.Contains(got, `"action": "drag"`) || !strings.Contains(got, `"x1": 250`) || !strings.Contains(got, `"x2": 750`) {
		t.Fatalf("drag step = %s", got)
	}
}

func TestOutOfBoundsAndMalformedRequestsNeverMovePointer(t *testing.T) {
	b := fakeBoard()
	var mu sync.Mutex
	var cmds []string
	b.Handle = func(cmd string) string {
		if cmd == "pace" {
			return "ok 3"
		}
		mu.Lock()
		cmds = append(cmds, cmd)
		mu.Unlock()
		return "ok"
	}
	c, s := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Status(`{"up":5000,"ap":"idle","w":360,"h":780}`)
	time.Sleep(40 * time.Millisecond)
	writeSavedCal(t, s.Dir, 560, 1200, 0.012)

	conn, err := s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	p := conn.pointer(s.Dir)
	p.Sleep = func(context.Context, time.Duration) error { return nil }

	// Move pointer once to a known interior position (180, 390 -> mouse 280, 600) so p.pos is tracked.
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{180, 390}}); r.Status != "ok" {
		t.Fatalf("initial tap: %+v", r)
	}

	mu.Lock()
	cmds = nil
	mu.Unlock()

	badReqs := []struct {
		req     Request
		wantErr string
	}{
		{Request{Cmd: "tap", Pts: []float64{100, 100}, CoordSpace: "360x780", Norm: true}, "cannot use both"},
		{Request{Cmd: "tap", Pts: []float64{100, 100}, CoordSpace: "0x780"}, "invalid coord-space"},
		{Request{Cmd: "tap", Pts: []float64{100, 100}, CoordSpace: "bad"}, "invalid coord-space"},
		{Request{Cmd: "tap", Pts: nil}, "requires 2 coordinates"},
		{Request{Cmd: "tap", Pts: []float64{100}}, "requires 2 coordinates"},
		{Request{Cmd: "longpress", Pts: []float64{100, 200, 300}}, "requires 2 coordinates"},
		{Request{Cmd: "swipe", Pts: []float64{100, 200}}, "requires 4 coordinates"},
		{Request{Cmd: "drag", Pts: []float64{100, 200}}, "at least 4 coordinates"},
		{Request{Cmd: "drag", Pts: []float64{10, 20, 30, 40, 50}}, "even number"},
		{Request{Cmd: "tap", Pts: []float64{361, 390}, CoordSpace: "360x780"}, "outside declared coord-space 360x780"},
		{Request{Cmd: "tap", Pts: []float64{180, 781}, CoordSpace: "360x780"}, "outside declared coord-space 360x780"},
		{Request{Cmd: "tap", Pts: []float64{-0.1, 390}, CoordSpace: "360x780"}, "outside declared coord-space 360x780"},
		{Request{Cmd: "swipe", Pts: []float64{100, 100, 1171, 500}, CoordSpace: "1170x2532"}, "outside declared coord-space 1170x2532"},
		{Request{Cmd: "drag", Pts: []float64{10, 10, 20, 20, 30, 2533}, CoordSpace: "1170x2532"}, "outside declared coord-space 1170x2532"},
		{Request{Cmd: "tap", Pts: []float64{1000.1, 500}, Norm: true}, "outside 0..1000"},
		{Request{Cmd: "tap", Pts: []float64{500, -1}, Norm: true}, "outside 0..1000"},
		{Request{Cmd: "swipe", Pts: []float64{0, 0, 500, 1001}, Norm: true}, "outside 0..1000"},
		{Request{Cmd: "tap", Pts: []float64{math.NaN(), 100}, CoordSpace: "360x780"}, "must be finite"},
		{Request{Cmd: "tap", Pts: []float64{100, math.Inf(1)}, Norm: true}, "must be finite"},
	}

	for i, tc := range badReqs {
		r := s.Do(context.Background(), tc.req)
		if r.Status != "error" || !strings.Contains(r.Error, tc.wantErr) {
			t.Fatalf("case %d (%+v): got status=%q err=%q, want substring %q", i, tc.req, r.Status, r.Error, tc.wantErr)
		}
	}

	mu.Lock()
	sentDuringBad := append([]string(nil), cmds...)
	mu.Unlock()
	if len(sentDuringBad) != 0 {
		t.Fatalf("rejected requests must send 0 board commands, got %v", sentDuringBad)
	}

	// Next valid relative tap from (280, 600) to (25%, 25% -> 140, 300) moves cleanly by (-140, -300).
	if r, _ := call(t, c, Request{Cmd: "tap", Pts: []float64{250, 250}, Norm: true}); r.Status != "ok" {
		t.Fatalf("follow-up valid tap failed: %+v", r)
	}
	mu.Lock()
	follow := append([]string(nil), cmds...)
	mu.Unlock()
	if got := strings.Join(follow, ","); got != "move -140 0,move 0 -300,click" {
		t.Fatalf("tracked pointer state corrupted: got %q, want %q", got, "move -140 0,move 0 -300,click")
	}
}

func TestConcurrentPreserveScreenshotAndDecoupledTapRaceSafe(t *testing.T) {
	b := fakeBoard()
	b.Handle = func(string) string { return "ok" }
	c, s := start(t, fakeTransport{b})
	call(t, c, Request{Cmd: "pair"})
	b.Status(`{"up":5000,"ap":"streaming","fz":0}`)
	time.Sleep(40 * time.Millisecond)
	writeSavedCal(t, s.Dir, 558, 1226, 0.015)

	conn, err := s.conn(context.Background(), "")
	if err != nil {
		t.Fatal(err)
	}
	conn.ffmpeg = "ffmpeg"
	airImg := image.NewRGBA(image.Rect(0, 0, 480, 1040))
	airImg.Set(5, 5, color.White)
	conn.onFrame(video.Frame{Img: airImg})

	p := conn.pointer(s.Dir)
	p.Sleep = func(context.Context, time.Duration) error { return nil }

	// Seed baseline 360x780 coordinate space.
	if r := s.Do(context.Background(), Request{Cmd: "screenshot", Format: "jpeg", MaxSize: 780}); r.Status != "ok" {
		t.Fatalf("seed screenshot: %+v", r)
	}

	stopFeed := make(chan struct{})
	defer close(stopFeed)
	go func() {
		tk := time.NewTicker(10 * time.Millisecond)
		defer tk.Stop()
		for {
			select {
			case <-stopFeed:
				return
			case <-tk.C:
				conn.onFrame(video.Frame{Img: airImg})
			}
		}
	}()

	var wg sync.WaitGroup
	errCh := make(chan error, 64)

	for g := 0; g < 4; g++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 6; i++ {
				r := s.Do(context.Background(), Request{
					Cmd:                "screenshot",
					Format:             "png",
					MaxSize:            0,
					PreserveCoordSpace: true,
				})
				if r.Status != "ok" {
					errCh <- fmt.Errorf("preserve screenshot: status=%q err=%q", r.Status, r.Error)
					return
				}
			}
		}()
	}

	for g := 0; g < 4; g++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			for i := 0; i < 8; i++ {
				var req Request
				switch (id + i) % 3 {
				case 0:
					req = Request{Cmd: "tap", Pts: []float64{180, 390}}
				case 1:
					req = Request{Cmd: "tap", Pts: []float64{585, 1266}, CoordSpace: "1170x2532"}
				default:
					req = Request{Cmd: "tap", Pts: []float64{500, 500}, Norm: true}
				}
				r := s.Do(context.Background(), req)
				if r.Status != "ok" {
					errCh <- fmt.Errorf("tap (%+v): %+v", req, r)
					return
				}
			}
		}(g)
	}

	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatal(err)
	}

	if w, h, err := conn.size(); err != nil || w != 360 || h != 780 {
		t.Fatalf("final conn.size() = %.0fx%.0f (%v), want 360x780", w, h, err)
	}
}
