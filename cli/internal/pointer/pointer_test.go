package pointer

import (
	"context"
	"errors"
	"fmt"
	"image"
	"image/color"
	"math"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeDevice records commands and, as a phone would, tracks where the pointer is in mouse units.
type fakeDevice struct {
	mu    sync.Mutex
	sent  []string
	x, y  int
	fail  map[string]bool
	why   string // the error a failing command returns (default: unknown command)
	moved time.Time
}

func (d *fakeDevice) Links() int { return 1 }

func (d *fakeDevice) Send(_ context.Context, line string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	if d.fail[cmd] {
		if d.why != "" {
			return errors.New(d.why)
		}
		return fmt.Errorf("err unknown command")
	}
	switch cmd {
	case "home":
		d.x, d.y = 0, 0
	case "move":
		var dx, dy int
		fmt.Sscanf(arg, "%d %d", &dx, &dy)
		d.x, d.y = max(0, d.x+dx), max(0, d.y+dy)
	}
	d.moved = time.Now()
	return nil
}

func nosleep(context.Context, time.Duration) error { return nil }

func newPointer(t *testing.T, d Device, s Screen) *Pointer {
	p := New(d, s, filepath.Join(t.TempDir(), "cal.json"))
	p.Sleep = nosleep
	return p
}

func TestPointerRehomesEveryTenGestures(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25) // span 400 x 800
	for i := 0; i < 11; i++ {
		if err := p.Point(context.Background(), 0.5, 0.5, false); err != nil {
			t.Fatal(err)
		}
	}
	homes := 0
	for _, s := range d.sent {
		if s == "home" {
			homes++
		}
	}
	if homes != 2 || d.sent[0] != "release" || d.sent[2] != "move 200 0" || d.sent[3] != "move 0 400" {
		t.Fatalf("sent %v", d.sent)
	}
}

func TestDoubleTapClicksTwiceInPlace(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	if err := p.Tap(context.Background(), 0.5, 0.5, false, false, 2); err != nil {
		t.Fatal(err)
	}
	if n := len(d.sent); n < 2 || d.sent[n-1] != "click" || d.sent[n-2] != "click" {
		t.Fatalf("sent %v", d.sent)
	}
}

func TestChineseIsTypedAsPinyin(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	for _, s := range []string{"hello world", "拿铁 3杯", "café 👋"} {
		p.Type(context.Background(), s)
	}
	if _, err := p.Type(context.Background(), "👋"); err == nil {
		t.Fatal("emoji-only text was typed")
	}
	want := []string{"type hello", "key space", "type world", "type natie", "key space", "type 3bei", "type cafe"}
	if fmt.Sprint(d.sent) != fmt.Sprint(want) {
		t.Fatalf("sent %q", d.sent)
	}
}

func TestFreshCalibrationHasNoDriftAndSurvivesARestart(t *testing.T) {
	file := filepath.Join(t.TempDir(), "cal.json")
	p := New(&fakeDevice{}, nil, file)
	if p.Calibrated() {
		t.Fatal("calibrated without a file")
	}
	p.FinishCalibration(0.5, 0.25)
	if p.Drift() != 0 {
		t.Fatal("drift")
	}
	again := New(&fakeDevice{}, nil, file)
	if *again.Span != (Span{400, 800}) {
		t.Fatalf("span %+v", again.Span)
	}
}

func TestHomeSwipeIsAFlickFromTheHomeBar(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	if err := p.HomeSwipe(context.Background()); err != nil {
		t.Fatal(err)
	}
	joined := strings.Join(d.sent, ",")
	if !strings.Contains(joined, "press") || d.sent[len(d.sent)-1] != "release" || !strings.Contains(joined, "move 0 -676") {
		t.Fatalf("sent %v", d.sent)
	}
}

func TestGoHomeFallsBackWithoutTheHomeKey(t *testing.T) {
	d := &fakeDevice{fail: map[string]bool{"homescreen": true}}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	if err := p.GoHome(context.Background()); err != nil {
		t.Fatal(err)
	}
	if d.sent[0] != "homescreen" || d.sent[1] != "key cmd+h" || d.sent[len(d.sent)-1] != "release" {
		t.Fatalf("sent %v", d.sent)
	}
}

func TestGoHomeOverBluetoothFlicksWithoutCmdH(t *testing.T) {
	d := &fakeDevice{fail: map[string]bool{"homescreen": true}, why: "err no Home key over Bluetooth HID: swipe up from the home bar"}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	if err := p.GoHome(context.Background()); err != nil {
		t.Fatal(err)
	}
	joined := strings.Join(d.sent, ",")
	if d.sent[0] != "homescreen" || strings.Contains(joined, "cmd+h") || !strings.Contains(joined, "press") {
		t.Fatalf("sent %v", d.sent)
	}
}

func TestLongPressHoldsThenReleases(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	var held time.Duration
	p.Sleep = func(_ context.Context, dd time.Duration) error { held = dd; return nil }
	p.LongPress(context.Background(), 0.25, 0.5, 2*time.Second)
	if held != 2*time.Second || fmt.Sprint(d.sent[len(d.sent)-4:]) != "[move 100 0 move 0 400 press release]" {
		t.Fatalf("sent %v held %v", d.sent, held)
	}
}

func TestFixLearnsAnOffset(t *testing.T) {
	p := newPointer(t, &fakeDevice{}, nil)
	p.FinishCalibration(0.5, 0.25)
	for _, aimed := range []float64{0.2, 0.5, 0.8} {
		p.remember("x", [2]float64{aimed, aimed + 0.02}) // always lands 2% right
	}
	if got := p.Fix(0.5, "x"); math.Abs(got-0.48) > 1e-9 {
		t.Fatalf("fix %v", got)
	}
	if math.Abs(p.Drift()-0.02) > 1e-9 {
		t.Fatalf("drift %v", p.Drift())
	}
}

// fakeScreen draws the fake device's pointer, with true span 410 x 870 and an offset.
type fakeScreen struct{ d *fakeDevice }

func (s *fakeScreen) Live() bool { return true }

func (s *fakeScreen) Frame() image.Image {
	s.d.mu.Lock()
	x, y := s.d.x, s.d.y
	s.d.mu.Unlock()
	fx, fy := 0.01+float64(x)/410, 0.005+float64(y)/870
	return frame(fx*W, fy*H)
}

func (s *fakeScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}

func (s *fakeScreen) Fresh(_ context.Context, since time.Time, _ time.Duration) image.Image {
	return s.Frame()
}

func TestCalibrationFindsTheSpanFromTheScreen(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, &fakeScreen{d})
	if err := p.Calibrate(context.Background()); err != nil {
		t.Fatal(err)
	}
	if math.Abs(float64(p.Span.W-410)) > 12 || math.Abs(float64(p.Span.H-870)) > 25 {
		t.Fatalf("span %+v", p.Span)
	}
	// the stops' offset is learned too: a tap at the middle lands there
	p.Point(context.Background(), 0.5, 0.5, false)
	fx, fy := 0.01+float64(d.x)/410, 0.005+float64(d.y)/870
	if math.Abs(fx-0.5) > 0.01 || math.Abs(fy-0.5) > 0.01 {
		t.Fatalf("landed at %.3f, %.3f", fx, fy)
	}
}

func TestCalibrationFailsWhenThePointerIsInvisible(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, &blankScreen{})
	if err := p.Calibrate(context.Background()); err != ErrNotFound {
		t.Fatalf("err %v", err)
	}
}

type blankScreen struct{}

func (blankScreen) Live() bool                                                           { return true }
func (blankScreen) Frame() image.Image                                                   { return frame(-100, -100) }
func (blankScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (blankScreen) Fresh(context.Context, time.Time, time.Duration) image.Image {
	return frame(-100, -100)
}

// Vision, ported from VisionTests.swift.

const W, H = 498.0, 1080.0

// frame is a synthetic home screen: gradient background and a pointer dot at px, py.
func frame(px, py float64) image.Image {
	img := image.NewRGBA(image.Rect(0, 0, int(W), int(H)))
	for y := 0; y < int(H); y++ {
		for x := 0; x < int(W); x++ {
			c := color.RGBA{40, uint8(60 + y/10), 120, 255}
			if (float64(x)-px)*(float64(x)-px)+(float64(y)-py)*(float64(y)-py) <= 12.5*12.5 {
				c = color.RGBA{200, 200, 200, 255}
			}
			img.SetRGBA(x, y, c)
		}
	}
	return img
}

func TestPointerIsFoundFromANudge(t *testing.T) {
	pt, ok := Locate(frame(262, 856), frame(274, 856), Point{0.5, 0.8}, 12/W, Point{0.12, 0.08})
	if !ok || math.Abs(pt.X*W-262) > 3 || math.Abs(pt.Y*H-856) > 3 {
		t.Fatalf("found %v %+v", ok, pt)
	}
}

func TestPointerNotFoundWhenNothingMoved(t *testing.T) {
	f := frame(262, 856)
	if _, ok := Locate(f, f, Point{0.5, 0.8}, 12/W, Point{0.12, 0.08}); ok {
		t.Fatal("found a pointer in two equal frames")
	}
}

func TestPointerFarFromTheTargetIsFoundWithAFullScreenSearch(t *testing.T) {
	before, after := frame(354, 136), frame(366, 136)
	if _, ok := Locate(before, after, Point{0.9, 0.1}, 12/W, Point{0.12, 0.08}); ok {
		t.Fatal("found outside the window")
	}
	pt, ok := Locate(before, after, Point{0.5, 0.5}, 12/W, Point{0.5, 0.5})
	if !ok || math.Abs(pt.X*W-354) > 3 || math.Abs(pt.Y*H-136) > 3 {
		t.Fatalf("found %v %+v", ok, pt)
	}
}

// fastScreen: a high Tracking Speed on a narrow phone (#200): 300 units cross the screen and home leaves the pointer
// 13% in, so 350 units run into the right edge, where it stays stuck and a wiggle moves nothing.
type fastScreen struct{ d *fakeDevice }

func (s *fastScreen) at() (float64, float64) {
	s.d.mu.Lock()
	defer s.d.mu.Unlock()
	return math.Min(0.13+float64(s.d.x)/300, 1), math.Min(0.005+float64(s.d.y)/650, 1)
}
func (s *fastScreen) Live() bool { return true }
func (s *fastScreen) Frame() image.Image {
	x, y := s.at()
	return frame(x*W, y*H)
}
func (s *fastScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (s *fastScreen) Fresh(context.Context, time.Time, time.Duration) image.Image          { return s.Frame() }

func TestCalibrationHalvesTheStopsWhenThePointerRunsIntoTheEdge(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, &fastScreen{d})
	if err := p.Calibrate(context.Background()); err != nil {
		t.Fatal(err)
	}
	if math.Abs(float64(p.Span.W-300)) > 15 || math.Abs(float64(p.Span.H-650)) > 30 {
		t.Fatalf("span %+v", p.Span)
	}
	if math.Abs(p.Origin[0]-0.13) > 0.02 {
		t.Fatalf("origin %v", p.Origin)
	}
}

func TestDotStillAndDrifted(t *testing.T) {
	a := frame(0.5*W, 0.5*H)
	b := frame(0.5*W, 0.56*H)
	if dotStill(nil, a) || dotStill(a, nil) {
		t.Fatal("nil frame reported still")
	}
	if !dotStill(a, a) {
		t.Fatal("identical frames reported moving")
	}
	if dotStill(a, b) {
		t.Fatal("moved dot reported still")
	}
	if drifted(a, a) {
		t.Fatal("identical frames reported drifted")
	}
	if !drifted(a, b) {
		t.Fatal("0.06 vertical shift not reported drifted")
	}
	if !drifted(nil, a) {
		t.Fatal("nil frame not reported drifted")
	}
}

func TestTapSettleDelayAdaptive(t *testing.T) {
	cases := []struct {
		name    string
		dx, dy  int
		rehomed bool
		want    time.Duration
	}{
		{"zero_move", 0, 0, false, 100 * time.Millisecond},
		{"small_move", 40, -80, false, 100 * time.Millisecond},
		{"small_boundary", -100, 100, false, 100 * time.Millisecond},
		{"medium_quarter", 150, 50, false, 125 * time.Millisecond},
		{"medium_mid", 0, -200, false, 150 * time.Millisecond},
		{"large_boundary_x", 300, 0, false, 200 * time.Millisecond},
		{"large_boundary_y", 0, -300, false, 200 * time.Millisecond},
		{"large_mid", 10, -500, false, 220 * time.Millisecond},
		{"large_dy_neg768", 0, -768, false, 240 * time.Millisecond},
		{"full_screen_clamped", 556, -1238, false, 240 * time.Millisecond},
		{"rehome_zero_target", 0, 0, true, 200 * time.Millisecond},
		{"rehome_small_target", 40, 80, true, 200 * time.Millisecond},
		{"rehome_large_target", 200, 500, true, 220 * time.Millisecond},
		{"rehome_bottom_target", 200, 950, true, 240 * time.Millisecond},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := tapSettleDelay(tc.dx, tc.dy, tc.rehomed)
			if got != tc.want {
				t.Fatalf("tapSettleDelay(%d, %d, %v) = %v, want %v", tc.dx, tc.dy, tc.rehomed, got, tc.want)
			}
			if got < TapSettleBase || got > TapSettleMax {
				t.Fatalf("tapSettleDelay(%d, %d, %v) = %v outside [%v, %v]", tc.dx, tc.dy, tc.rehomed, got, TapSettleBase, TapSettleMax)
			}
		})
	}
}

func TestTapUsesAdaptiveSettleDelay(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	p.Span = &Span{500, 1000}

	var sleeps []time.Duration
	p.Sleep = func(_ context.Context, dt time.Duration) error {
		sleeps = append(sleeps, dt)
		return nil
	}
	tapAndGetPreClickSettle := func(x, y float64) time.Duration {
		t.Helper()
		sleeps = sleeps[:0]
		if err := p.Tap(context.Background(), x, y, false, false, 1); err != nil {
			t.Fatal(err)
		}
		if len(sleeps) != 2 || sleeps[1] != TapGap {
			t.Fatalf("sleeps = %v, want [settle, %v]", sleeps, TapGap)
		}
		return sleeps[0]
	}

	// 1. First tap (p.pos == nil) forces re-home: even a small target near top-left gets >= 200ms.
	if got := tapAndGetPreClickSettle(0.10, 0.08); got != 200*time.Millisecond {
		t.Fatalf("initial re-home settle = %v, want 200ms", got)
	}
	// 2. Small relative move (dx=25, dy=40 <= 100): base 100ms settle.
	if got := tapAndGetPreClickSettle(0.15, 0.12); got != 100*time.Millisecond {
		t.Fatalf("small move settle = %v, want 100ms", got)
	}
	// 3. Medium relative move (dx=0, dy=200): interpolated 150ms settle.
	if got := tapAndGetPreClickSettle(0.15, 0.32); got != 150*time.Millisecond {
		t.Fatalf("medium move settle = %v, want 150ms", got)
	}
	// 4. Move near bottom first, then huge upward jump dy=-768 (0.92 -> 0.152): clamped 240ms.
	if got := tapAndGetPreClickSettle(0.50, 0.92); got != 230*time.Millisecond {
		t.Fatalf("downward 600u move settle = %v, want 230ms", got)
	}
	if got := tapAndGetPreClickSettle(0.50, 0.152); got != 240*time.Millisecond {
		t.Fatalf("large dy=-768 move settle = %v, want 240ms", got)
	}
	// 5. After Forget() (p.pos == nil), re-home triggers >= 200ms even for near-origin tap.
	p.Forget()
	if got := tapAndGetPreClickSettle(0.05, 0.05); got != 200*time.Millisecond {
		t.Fatalf("post-Forget re-home settle = %v, want 200ms", got)
	}
	// 6. Crossing RehomeEvery also triggers re-home settle >= 200ms.
	p.moves = RehomeEvery
	if got := tapAndGetPreClickSettle(0.06, 0.06); got != 200*time.Millisecond {
		t.Fatalf("RehomeEvery settle = %v, want 200ms", got)
	}
}

// scriptedScreen serves scripted frames for waitUntilPointerRests (Frame) and probe captures (Fresh).
type scriptedScreen struct {
	rest     []image.Image
	fresh    []image.Image
	restIdx  int
	freshIdx int
	cur      image.Image
}

func (s *scriptedScreen) Live() bool                                                           { return true }
func (s *scriptedScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (s *scriptedScreen) Frame() image.Image {
	if s.restIdx < len(s.rest) {
		f := s.rest[s.restIdx]
		s.restIdx++
		if f != nil {
			s.cur = f
		}
		return f
	}
	if s.cur != nil {
		return s.cur
	}
	return frame(-100, -100)
}
func (s *scriptedScreen) Fresh(context.Context, time.Time, time.Duration) image.Image {
	if s.freshIdx >= len(s.fresh) {
		return s.cur
	}
	f := s.fresh[s.freshIdx]
	s.freshIdx++
	if f != nil {
		s.cur = f
	}
	return f
}

// frameWithBanner draws the synthetic frame plus an extra bright rectangle (e.g. a
// notification banner appearing between before and after).
func frameWithBanner(px, py float64, bannerY float64) image.Image {
	img := frame(px, py).(*image.RGBA)
	y0 := max(0, int((bannerY-0.015)*H))
	y1 := min(int(H), int((bannerY+0.015)*H))
	x0 := int(math.Round(0.84 * W))
	x1 := int(math.Round(0.94 * W))
	for y := y0; y < y1; y++ {
		for x := x0; x < x1; x++ {
			img.SetRGBA(x, y, color.RGBA{235, 235, 235, 255})
		}
	}
	return img
}

func TestAimRejectsGlidingPointerAndOneWayAnimation(t *testing.T) {
	t.Run("gliding_pointer", func(t *testing.T) {
		d := &fakeDevice{}
		s := &scriptedScreen{
			rest: []image.Image{
				frame(0.897*W, 0.800*H),
				frame(0.897*W, 0.800*H),
			},
			fresh: []image.Image{
				frame(0.918*W, 0.860*H), // after: nudged + still gliding down
				frame(0.897*W, 0.920*H), // back: glided further down -> drifted
			},
		}
		p := newPointer(t, d, s)
		p.Span = &Span{524, 1234}
		var logs []string
		p.Log = func(m string) { logs = append(logs, m) }

		if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
			t.Fatal(err)
		}
		if len(p.seen["y"]) != 0 {
			t.Fatalf("gliding pointer polluted seen.y: %v", p.seen["y"])
		}
		if !strings.Contains(strings.Join(logs, "\n"), "pointer not found") {
			t.Fatalf("expected pointer not found log, got %v", logs)
		}
		if d.y != p.dy(0.936) {
			t.Fatalf("pointer y moved to %d, want %d (sent %v)", d.y, p.dy(0.936), d.sent)
		}
	})

	t.Run("one_way_banner", func(t *testing.T) {
		d := &fakeDevice{}
		before := frame(-100, -100)
		withBanner := frameWithBanner(-100, -100, 0.878)
		s := &scriptedScreen{
			rest:  []image.Image{before, before},
			fresh: []image.Image{withBanner, withBanner},
		}
		p := newPointer(t, d, s)
		p.Span = &Span{524, 1234}
		var logs []string
		p.Log = func(m string) { logs = append(logs, m) }

		if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
			t.Fatal(err)
		}
		if len(p.seen["y"]) != 0 {
			t.Fatalf("one-way banner polluted seen.y: %v", p.seen["y"])
		}
		if !strings.Contains(strings.Join(logs, "\n"), "pointer not found") {
			t.Fatalf("expected pointer not found log, got %v", logs)
		}
		if d.y != p.dy(0.936) {
			t.Fatalf("pointer y moved to %d, want %d", d.y, p.dy(0.936))
		}
	})

	t.Run("missing_back_frame", func(t *testing.T) {
		d := &fakeDevice{}
		s := &scriptedScreen{
			rest: []image.Image{
				frame(0.897*W, 0.878*H),
				frame(0.897*W, 0.878*H),
			},
			fresh: []image.Image{
				frame(0.920*W, 0.878*H),
				nil, // back frame missing
			},
		}
		p := newPointer(t, d, s)
		p.Span = &Span{524, 1234}
		if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
			t.Fatal(err)
		}
		if len(p.seen["y"]) != 0 || d.y != p.dy(0.936) {
			t.Fatalf("accepted missing back frame: seen=%v y=%d want=%d", p.seen["y"], d.y, p.dy(0.936))
		}
	})
}

// clampedDevice models a real iPhone screen whose physical pointer clamps at [0..maxX, 0..maxY].
type clampedDevice struct {
	sent       []string
	x, y       int
	maxX, maxY int
}

func (d *clampedDevice) Links() int { return 1 }
func (d *clampedDevice) Send(_ context.Context, line string) error {
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	switch cmd {
	case "home":
		d.x, d.y = 0, 0
	case "move":
		var dx, dy int
		fmt.Sscanf(arg, "%d %d", &dx, &dy)
		d.x = min(d.maxX, max(0, d.x+dx))
		d.y = min(d.maxY, max(0, d.y+dy))
	}
	return nil
}

// offsetAimScreen draws the pointer shifted by a constant (ox, oy) from the device physical position.
type offsetAimScreen struct {
	d      *clampedDevice
	sw, sh float64
	ox, oy float64
}

func (s *offsetAimScreen) Live() bool                                                           { return true }
func (s *offsetAimScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (s *offsetAimScreen) Fresh(context.Context, time.Time, time.Duration) image.Image {
	return s.Frame()
}
func (s *offsetAimScreen) Frame() image.Image {
	fx := float64(s.d.x)/s.sw + s.ox
	fy := float64(s.d.y)/s.sh + s.oy
	return frame(fx*W, fy*H)
}

func TestAimRejectsOutlierSightingAndPreventsBottomEdgeOvershootCascade(t *testing.T) {
	d := &clampedDevice{maxX: 524, maxY: 1227}
	screen := &offsetAimScreen{d: d, sw: 524, sh: 1234, oy: -0.15}
	p := newPointer(t, d, screen)
	p.Span = &Span{524, 1234}
	var logs []string
	p.Log = func(m string) { logs = append(logs, m) }

	if err := p.Swipe(context.Background(), 0.042, 0.5, 0.722, 0.5, true); err != nil {
		t.Fatal(err)
	}
	if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
		t.Fatal(err)
	}
	// Pointer must stay at y=0.936 (1155), not slam into the bottom wall (1227).
	if d.y != p.dy(0.936) {
		t.Fatalf("outlier slammed pointer to y=%d, want %d (sent %v)", d.y, p.dy(0.936), d.sent)
	}
	if len(p.seen["y"]) != 0 {
		t.Fatalf("outlier polluted seen.y: %v", p.seen["y"])
	}
	if p.pos != nil {
		t.Fatalf("outlier kept p.pos=%v; want nil so next gesture re-homes", *p.pos)
	}
	if !strings.Contains(strings.Join(logs, "\n"), "outlier sighting") {
		t.Fatalf("expected outlier log, got %v", logs)
	}

	// Next open-loop tap must re-home and land dead-on 0.936, not drift upward.
	screen.oy = 0
	beforeNext := len(d.sent)
	if err := p.Tap(context.Background(), 0.897, 0.936, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if d.sent[beforeNext] != "home" || d.y != p.dy(0.936) {
		t.Fatalf("open-loop tap after outlier drifted: cmds=%v y=%d want=%d", d.sent[beforeNext:], d.y, p.dy(0.936))
	}
}

func TestAimRehomesOnRelativeOutlierInsteadOfBlindChase(t *testing.T) {
	d := &clampedDevice{maxX: 524, maxY: 1234}
	screen := &offsetAimScreen{d: d, sw: 524, sh: 1234, oy: 0}
	p := newPointer(t, d, screen)
	p.Span = &Span{524, 1234}

	// First bare tap establishes p.pos (p.moves == 1).
	if err := p.Tap(context.Background(), 0.5, 0.5, false, false, 1); err != nil {
		t.Fatal(err)
	}
	// Simulate accumulated relative drift shifting pointer up by 120 units (~0.097 > MaxMiss).
	d.y -= 120
	beforeAim := len(d.sent)
	if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
		t.Fatal(err)
	}
	cmds := d.sent[beforeAim:]
	if indexOf(cmds, "home") < 0 {
		t.Fatalf("relative outlier did not re-home: %v", cmds)
	}
	if d.y != p.dy(0.936) {
		t.Fatalf("after re-home y=%d, want %d", d.y, p.dy(0.936))
	}
	if p.pos != nil {
		t.Fatalf("recovery move kept p.pos=%v; want nil", *p.pos)
	}
	if len(p.seen["y"]) != 0 {
		t.Fatalf("relative outlier polluted seen.y: %v", p.seen["y"])
	}
}

func TestAimCorrectionClearsTrackedPosAndRespectsLearnGate(t *testing.T) {
	d := &clampedDevice{maxX: 524, maxY: 1234}
	screen := &offsetAimScreen{d: d, sw: 524, sh: 1234, oy: -0.045}
	p := newPointer(t, d, screen)
	p.Span = &Span{524, 1234}

	if err := p.Tap(context.Background(), 0.897, 0.936, true, false, 1); err != nil {
		t.Fatal(err)
	}
	// Current tap corrected onto target: physical y + oy*1234 ~= 0.936*1234.
	landedY := float64(d.y)/1234.0 + screen.oy
	if math.Abs(landedY-0.936) > 0.005 {
		t.Fatalf("corrected landing %.4f, want 0.936", landedY)
	}
	if len(p.seen["y"]) != 0 {
		t.Fatalf("0.045 miss (> MaxLearnMiss) polluted seen.y: %v", p.seen["y"])
	}
	if p.pos != nil {
		t.Fatalf("aim correction kept p.pos=%v; next open-loop tap would undo correction", *p.pos)
	}

	// Next open-loop tap at same (0.897, 0.936) must re-home cleanly.
	screen.oy = 0
	beforeNext := len(d.sent)
	if err := p.Tap(context.Background(), 0.897, 0.936, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if d.sent[beforeNext] != "home" || d.y != p.dy(0.936) {
		t.Fatalf("next open-loop tap drifted: cmds=%v y=%d want=%d", d.sent[beforeNext:], d.y, p.dy(0.936))
	}

	// Second relative aimed tap (p.moves > 1) with small miss (0.02 <= MaxLearnMiss) corrects
	// in place, clears p.pos, and does not write relative-move drift into seen.
	screen.oy = -0.02
	if err := p.Tap(context.Background(), 0.5, 0.5, true, false, 1); err != nil {
		t.Fatal(err)
	}
	if len(p.seen["y"]) != 0 {
		t.Fatalf("relative aimed tap (p.moves > 1) polluted seen.y: %v", p.seen["y"])
	}
	if p.pos != nil {
		t.Fatalf("relative aimed correction kept p.pos=%v", *p.pos)
	}

	// Freshly-homed aimed tap (p.moves == 1) with small miss (0.02 <= MaxLearnMiss) does learn.
	if err := p.Tap(context.Background(), 0.5, 0.5, true, false, 1); err != nil {
		t.Fatal(err)
	}
	if len(p.seen["y"]) != 1 {
		t.Fatalf("freshly-homed small miss did not learn: seen.y=%v", p.seen["y"])
	}
}

func TestFixFiltersSeenOutliers(t *testing.T) {
	p := newPointer(t, &fakeDevice{}, nil)
	p.Span = &Span{524, 1234}

	// Recorded seen samples with two corrupted Y outliers ([6] -0.0506 and [11] -0.0558)
	// and one X outlier ([8]).
	recordedX := [][2]float64{
		{0.860585, 0.906759}, {0.175443, 0.264687}, {0.844346, 0.864159}, {0.856412, 0.890471},
		{0.648297, 0.709303}, {0.864219, 0.909312}, {0.432260, 0.486303}, {0.832371, 0.853023},
		{0.645635, 0.648498}, {0.172951, 0.258082}, {0.875028, 0.909188}, {0.868216, 0.888928},
	}
	recordedY := [][2]float64{
		{0.948503, 0.949206}, {0.800028, 0.797737}, {0.943454, 0.942236}, {0.540823, 0.539585},
		{0.938670, 0.942507}, {0.938122, 0.942092}, {0.191509, 0.140912}, {0.194197, 0.209459},
		{0.939632, 0.936592}, {0.271208, 0.270413}, {0.218300, 0.215784}, {0.933861, 0.878071},
	}
	for _, v := range recordedX {
		p.remember("x", v)
	}
	for _, v := range recordedY {
		p.remember("y", v)
	}
	if got := p.Fix(0.936, "y"); math.Abs(got-0.936) > 0.003 {
		t.Fatalf("Fix(0.936, y) = %.5f, want ~0.936", got)
	}
	if got := p.Fix(0.897, "x"); math.Abs(got-0.865) > 0.01 {
		t.Fatalf("Fix(0.897, x) = %.5f, want ~0.865", got)
	}

	// Small table (n=4) with a single severe endpoint outlier.
	p2 := newPointer(t, &fakeDevice{}, nil)
	p2.Span = &Span{524, 1234}
	for _, v := range [][2]float64{{0.227, 0.227}, {0.551, 0.551}, {0.936, 0.936}, {0.8419, 0.7839}} {
		p2.remember("y", v)
	}
	if got := p2.Fix(0.936, "y"); math.Abs(got-0.936) > 1e-6 {
		t.Fatalf("n=4 outlier poisoned Fix(0.936, y) = %.5f, want 0.936", got)
	}
}

// laggedAirPlayDevice + laggedAirPlayScreen model ~5fps AirPlay + iOS pointer spring-glide:
// Settled() is blind to pointer-scale motion, and frames captured <500ms after a move still
// show mid-glide lag rather than the rested spot.
type laggedAirPlayDevice struct {
	mu          sync.Mutex
	sent        []string
	prevX       int
	prevY       int
	x, y        int
	movedAt     time.Duration
	virtualTime time.Duration
}

func (d *laggedAirPlayDevice) Links() int { return 1 }

func (d *laggedAirPlayDevice) Send(_ context.Context, line string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	d.prevX, d.prevY = d.shownLocked()
	switch cmd {
	case "home":
		d.x, d.y = 0, 0
	case "move":
		var dx, dy int
		fmt.Sscanf(arg, "%d %d", &dx, &dy)
		d.x, d.y = max(0, d.x+dx), max(0, d.y+dy)
	}
	d.movedAt = d.virtualTime
	return nil
}

func (d *laggedAirPlayDevice) shownLocked() (int, int) {
	const glide = 500 * time.Millisecond
	elapsed := d.virtualTime - d.movedAt
	if elapsed >= glide {
		return d.x, d.y
	}
	if elapsed <= 0 {
		return d.prevX, d.prevY
	}
	frac := float64(elapsed) / float64(glide)
	sx := int(math.Round(float64(d.prevX) + float64(d.x-d.prevX)*frac))
	sy := int(math.Round(float64(d.prevY) + float64(d.y-d.prevY)*frac))
	return sx, sy
}

type laggedAirPlayScreen struct {
	d *laggedAirPlayDevice
}

func (s *laggedAirPlayScreen) Live() bool                                                           { return true }
func (s *laggedAirPlayScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (s *laggedAirPlayScreen) Frame() image.Image {
	s.d.mu.Lock()
	sx, sy := s.d.shownLocked()
	s.d.mu.Unlock()
	return frame((0.01+float64(sx)/410)*W, (0.005+float64(sy)/870)*H)
}
func (s *laggedAirPlayScreen) Fresh(_ context.Context, _ time.Time, _ time.Duration) image.Image {
	s.d.mu.Lock()
	s.d.virtualTime += 100 * time.Millisecond
	s.d.mu.Unlock()
	return s.Frame()
}

func TestFindPointerAndAimWaitOutAirPlayNudgeGlide(t *testing.T) {
	d := &laggedAirPlayDevice{}
	screen := &laggedAirPlayScreen{d: d}
	p := New(d, screen, filepath.Join(t.TempDir(), "cal.json"))
	p.Sleep = func(_ context.Context, dt time.Duration) error {
		d.mu.Lock()
		d.virtualTime += dt
		d.mu.Unlock()
		return nil
	}
	var logs []string
	p.Log = func(msg string) { logs = append(logs, msg) }

	if err := p.Calibrate(context.Background()); err != nil {
		t.Fatalf("Calibrate failed on lagged AirPlay screen: %v (logs=%v)", err, logs)
	}
	if math.Abs(float64(p.Span.W-410)) > 12 || math.Abs(float64(p.Span.H-870)) > 25 {
		t.Fatalf("span %+v", p.Span)
	}
	e, found, err := p.Verify(context.Background(), 0.5, 0.62)
	if err != nil || !found || e > 0.02 {
		t.Fatalf("Verify e=%v found=%v err=%v logs=%v", e, found, err, logs)
	}
	logs = nil
	if err := p.Tap(context.Background(), 0.45, 0.55, true, false, 1); err != nil {
		t.Fatalf("aimed Tap failed: %v", err)
	}
	if strings.Contains(strings.Join(logs, "\n"), "pointer not found") {
		t.Fatalf("aim missed rested pointer on lagged AirPlay screen: %v", logs)
	}
}

func indexOf(lines []string, want string) int {
	for i, line := range lines {
		if line == want {
			return i
		}
	}
	return -1
}
