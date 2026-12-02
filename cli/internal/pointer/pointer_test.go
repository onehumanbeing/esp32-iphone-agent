package pointer

import (
	"context"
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
	moved time.Time
}

func (d *fakeDevice) Links() int { return 1 }

func (d *fakeDevice) Send(_ context.Context, line string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	if d.fail[cmd] {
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

// offsetAimScreen draws the pointer shifted by a constant (ox, oy) from the device's physical position.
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

func TestEdgeAndOutOfBoundsTapDoesNotPoisonNextOpenLoopX(t *testing.T) {
	d := &clampedDevice{maxX: 505, maxY: 1200}
	screen := &offsetAimScreen{d: d, sw: 566, sh: 1207, ox: 0.089}
	p := newPointer(t, d, screen)
	p.Span = &Span{566, 1207}
	for _, v := range [][2]float64{
		{0.26501766784452296, 0.35488888888888886},
		{0.6007067137809188, 0.6905555555555556},
		{0.8073871591439431, 0.9175670482613434},
		{0.16122439171540826, 0.2588507877071636},
	} {
		p.remember("x", v)
	}
	for _, v := range [][2]float64{
		{0.231980115990058, 0.22520325203252034},
		{0.5633802816901409, 0.5566110397946085},
		{0.9400939109765876, 0.9207724215891021},
		{0.9941068612021595, 0.9762494248768513},
	} {
		p.remember("y", v)
	}

	// 1. dx clamps screen fraction to [0, 1] before Fix: dx(2.492) equals dx(1.0) (< Span.W).
	if got, want := p.dx(2.492), p.dx(1.0); got != want || got >= p.Span.W {
		t.Fatalf("dx(2.492) = %d, want dx(1.0)=%d (< Span.W=%d)", got, want, p.Span.W)
	}

	// 2. Interior tap keeps p.pos tracked.
	if err := p.Tap(context.Background(), 0.897, 0.936, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if p.pos == nil {
		t.Fatal("interior tap (0.897, 0.936) unexpectedly cleared p.pos")
	}

	// 3. Out-of-bounds bare tap clears p.pos so it cannot poison subsequent moves.
	if err := p.Tap(context.Background(), 2.492, 1.200, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if p.pos != nil {
		t.Fatalf("out-of-bounds tap kept p.pos=%v; want nil", *p.pos)
	}

	// 4. Relative aimed tap at an edge/out-of-bounds target also leaves p.pos == nil.
	if err := p.Tap(context.Background(), 0.50, 0.50, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if err := p.Tap(context.Background(), 2.492, 1.200, true, false, 1); err != nil {
		t.Fatal(err)
	}
	if p.pos != nil {
		t.Fatalf("post-edge aimed tap kept p.pos=%v; want nil", *p.pos)
	}

	// 5. Next open-loop tap re-homes and lands dead-on.
	beforeNext := len(d.sent)
	if err := p.Tap(context.Background(), 0.897, 0.936, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if d.sent[beforeNext] != "home" {
		t.Fatalf("follow-up tap did not re-home after corner clamp: %v", d.sent[beforeNext:])
	}
	if d.x != p.dx(0.897) || d.y != p.dy(0.936) {
		t.Fatalf("follow-up tap landed at (%d,%d), want (%d,%d)", d.x, d.y, p.dx(0.897), p.dy(0.936))
	}

	// 6. Valid corner tap (0.98, 0.98) and LongPress also clear p.pos on return.
	if err := p.Tap(context.Background(), 0.98, 0.98, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if p.pos != nil {
		t.Fatalf("corner tap (0.98, 0.98) kept p.pos=%v; want nil", *p.pos)
	}
	if err := p.LongPress(context.Background(), 0.02, 0.50, time.Millisecond); err != nil {
		t.Fatal(err)
	}
	if p.pos != nil {
		t.Fatalf("edge longpress (0.02, 0.50) kept p.pos=%v; want nil", *p.pos)
	}
}
