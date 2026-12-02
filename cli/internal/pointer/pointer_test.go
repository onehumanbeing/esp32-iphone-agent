package pointer

import (
	"context"
	"errors"
	"fmt"
	"image"
	"image/color"
	"math"
	"os"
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
	p.FinishCalibration(0.5, 0.25) // span 400 x 800
	if err := p.HomeSwipe(context.Background()); err != nil {
		t.Fatal(err)
	}
	if len(d.sent) < 2 || d.sent[len(d.sent)-2] != "move 0 80" || d.sent[len(d.sent)-1] != "flick 0 -680 40" {
		t.Fatalf("sent %v", d.sent)
	}
	if p.flickInOne == nil || !*p.flickInOne {
		t.Fatalf("flickInOne = %v, want true", p.flickInOne)
	}
}

func TestGoHomeFallsBackWithoutTheHomeKey(t *testing.T) {
	d := &fakeDevice{fail: map[string]bool{"homescreen": true}}
	p := newPointer(t, d, nil)
	p.FinishCalibration(0.5, 0.25)
	if err := p.GoHome(context.Background()); err != nil {
		t.Fatal(err)
	}
	if len(d.sent) < 4 || d.sent[0] != "homescreen" || d.sent[1] != "key cmd+h" ||
		d.sent[len(d.sent)-2] != "move 0 80" || d.sent[len(d.sent)-1] != "flick 0 -680 40" {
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

func TestDragHoldCancelsInertia(t *testing.T) {
	if Hold != 350*time.Millisecond || len(relativeEase) != 3 || relativeEase[0] != 0.7 || relativeEase[1] != 0.9 || relativeEase[2] != 1 {
		t.Fatalf("Hold %v ease %v", Hold, relativeEase)
	}
	const x, y0, y1 = 0.5, 0.2, 0.8
	d := &fakeDevice{}
	p := newPointer(t, d, nil)
	if err := p.FinishCalibration(0.5, 0.25); err != nil { // span 400 x 800
		t.Fatal(err)
	}
	saved, err := os.ReadFile(p.file)
	if err != nil {
		t.Fatal(err)
	}
	var gaps []time.Duration
	p.Sleep = func(ctx context.Context, dt time.Duration) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		gaps = append(gaps, dt)
		return nil
	}
	if err := p.Drag(context.Background(), []Point{{x, y0}, {x, y1}}, true); err != nil {
		t.Fatal(err)
	}
	press := indexOf(d.sent, "press")
	release := indexOf(d.sent, "release")
	if press < 0 || release < 0 || d.sent[len(d.sent)-1] != "release" {
		t.Fatalf("sent %v", d.sent)
	}
	var stroke, still []string
	for _, line := range d.sent[press+1 : len(d.sent)-1] {
		if line == "move 0 1" || line == "move 0 -1" {
			still = append(still, line)
			continue
		}
		if len(still) != 0 {
			t.Fatalf("command after the rest: %v", d.sent)
		}
		stroke = append(stroke, line)
	}
	deltas := moveYs(t, stroke)
	if len(deltas) != 3 {
		t.Fatalf("ease %v", stroke)
	}
	total := deltas[0] + deltas[1] + deltas[2]
	if deltas[0]*10 != total*7 || deltas[1]*10 != total*2 || deltas[2]*10 != total {
		t.Fatalf("shares %v of %d", deltas, total)
	}
	if len(still) != stillReports*2 {
		t.Fatalf("still %v", still)
	}
	net := 0
	for i, line := range still {
		want := "move 0 1"
		dy := 1
		if i%2 == 1 {
			want, dy = "move 0 -1", -1
		}
		if line != want {
			t.Fatalf("still[%d]=%q", i, line)
		}
		net += dy
	}
	if net != 0 {
		t.Fatalf("net still %d", net)
	}
	if p.pos != nil {
		t.Fatalf("held drag kept %v", *p.pos)
	}
	gap := Hold / time.Duration(stillReports*2)
	if len(gaps) != stillReports*2 {
		t.Fatalf("gaps %v", gaps)
	}
	for _, g := range gaps {
		if g != gap {
			t.Fatalf("gap %v want %v", g, gap)
		}
	}
	afterDrag, err := os.ReadFile(p.file)
	if err != nil || string(afterDrag) != string(saved) {
		t.Fatal("held drag rewrote the calibration")
	}

	d = &fakeDevice{}
	flick := newPointer(t, d, nil)
	if err := flick.FinishCalibration(0.5, 0.25); err != nil {
		t.Fatal(err)
	}
	slept := false
	flick.Sleep = func(context.Context, time.Duration) error { slept = true; return nil }
	if err := flick.Swipe(context.Background(), x, y0, x, y1, false); err != nil {
		t.Fatal(err)
	}
	for _, line := range d.sent {
		if line == "move 0 1" || line == "move 0 -1" {
			t.Fatalf("flick inserted a rest: %v", d.sent)
		}
	}
	if slept {
		t.Fatal("flick slept")
	}
	flickPress := indexOf(d.sent, "press")
	if flickPress < 0 || d.sent[len(d.sent)-1] != "release" {
		t.Fatalf("flick %v", d.sent)
	}
	flickYs := moveYs(t, d.sent[flickPress+1:len(d.sent)-1])
	if len(flickYs) != 1 || flickYs[0] != total {
		t.Fatalf("flick moves %v", d.sent[flickPress:])
	}
	if flick.pos != nil {
		t.Fatalf("flick kept %v", *flick.pos)
	}
	if err := flick.HomeSwipe(context.Background()); err != nil {
		t.Fatal(err)
	}
	if flick.pos != nil {
		t.Fatalf("home swipe kept %v", *flick.pos)
	}
	if len(d.sent) < 2 || d.sent[len(d.sent)-2] != "move 0 80" || d.sent[len(d.sent)-1] != "flick 0 -680 40" {
		t.Fatalf("home swipe %v", d.sent)
	}

	d = &fakeDevice{}
	tap := newPointer(t, d, nil)
	tap.Span = &Span{400, 800}
	if err := tap.Tap(context.Background(), x, y1, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(tap.file); !os.IsNotExist(err) {
		t.Fatalf("tap wrote a calibration: %v", err)
	}
	if err := p.Tap(context.Background(), x, y1, false, false, 1); err != nil {
		t.Fatal(err)
	}
	rewritten, err := os.ReadFile(p.file)
	if err != nil || string(rewritten) != string(saved) {
		t.Fatal("tap rewrote the calibration")
	}

	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	d = &fakeDevice{}
	stopped := newPointer(t, d, nil)
	if err := stopped.FinishCalibration(0.5, 0.25); err != nil {
		t.Fatal(err)
	}
	stopped.Sleep = func(ctx context.Context, _ time.Duration) error { return ctx.Err() }
	err = stopped.Drag(ctx, []Point{{x, y0}, {x, y1}}, true)
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("cancel %v", err)
	}
	if d.sent[len(d.sent)-1] != "release" {
		t.Fatalf("cancelled drag did not release: %v", d.sent)
	}
	ups, downs := 0, 0
	for _, line := range d.sent {
		switch line {
		case "move 0 1":
			ups++
		case "move 0 -1":
			downs++
		}
	}
	if ups != 1 || downs != 0 {
		t.Fatalf("cancelled rest %v", d.sent)
	}
	if stopped.pos != nil {
		t.Fatalf("cancelled drag kept %v", *stopped.pos)
	}
}

// driftingDragDevice models two real iPhone behaviors during drags:
// 1) moves past the physical left edge (x < minX) clamp at minX;
// 2) moves while the button is pressed drift vertically by dragDriftY per move.
type driftingDragDevice struct {
	sent       []string
	x, y       int
	minX       int
	dragDriftY int
	pressed    bool
}

func (d *driftingDragDevice) Links() int { return 1 }

func (d *driftingDragDevice) Send(_ context.Context, line string) error {
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	switch cmd {
	case "home":
		d.x, d.y = 0, 0
	case "press":
		d.pressed = true
	case "release":
		d.pressed = false
	case "move":
		var dx, dy int
		fmt.Sscanf(arg, "%d %d", &dx, &dy)
		d.x = max(d.minX, d.x+dx)
		d.y = max(0, d.y+dy)
		if d.pressed && (dx != 0 || dy != 0) && !(dx == 0 && (dy == 1 || dy == -1)) {
			d.y = max(0, d.y+d.dragDriftY)
		}
	}
	return nil
}

func TestDragClearsTrackedPositionAndRehomesNextTap(t *testing.T) {
	// Match a rounded-corner home offset (~+0.082w -> physical left edge at -45 units)
	// and held-drag Y drift.
	d := &driftingDragDevice{minX: -45, dragDriftY: -8}
	p := newPointer(t, d, nil)
	p.Span = &Span{548, 1233}
	p.remember("x", [2]float64{150.0 / 548.0, 0.355})
	p.remember("x", [2]float64{340.0 / 548.0, 0.702})
	p.remember("y", [2]float64{280.0 / 1233.0, 0.227})
	p.remember("y", [2]float64{680.0 / 1233.0, 0.551})

	// Left-edge x target should use the negative lower margin (-0.15) rather than clamping to 0.
	if got := p.dx(12.0 / 360.0); got >= 0 {
		t.Fatalf("dx(12/360) = %d, want negative left-edge offset", got)
	}
	if gotOOB, wantMin := p.dx(-0.5), p.dx(0); gotOOB != wantMin {
		t.Fatalf("dx(-0.5) = %d, want clampUnit dx(0) = %d", gotOOB, wantMin)
	}

	// Initial open-loop tap anchors from home.
	if err := p.Tap(context.Background(), 140.0/360.0, 430.0/780.0, false, false, 1); err != nil {
		t.Fatal(err)
	}
	if p.pos == nil {
		t.Fatal("tap cleared pos")
	}

	// Left-edge back swipe (12,390 -> 310,390 on 360x780): dx(12/360) < minX clamps at the left edge.
	beforeSwipe := len(d.sent)
	if err := p.Swipe(context.Background(), 12.0/360.0, 0.5, 310.0/360.0, 0.5, true); err != nil {
		t.Fatal(err)
	}
	swipeCmds := d.sent[beforeSwipe:]
	press := indexOf(swipeCmds, "press")
	release := indexOf(swipeCmds, "release")
	if press < 0 || release <= press {
		t.Fatalf("swipe cmds %v", swipeCmds)
	}
	for _, line := range swipeCmds[press:release] {
		if line == "home" {
			t.Fatalf("re-homed mid-drag: %v", swipeCmds)
		}
	}
	if p.pos != nil {
		t.Fatalf("swipe kept tracked pos %v", *p.pos)
	}

	// Next open-loop tap must re-home first and land at the exact nominal target without inheriting swipe drift.
	beforeTap1 := len(d.sent)
	const tx1, ty1 = 103.0 / 360.0, 304.0 / 780.0
	if err := p.Tap(context.Background(), tx1, ty1, false, false, 1); err != nil {
		t.Fatal(err)
	}
	tap1Cmds := d.sent[beforeTap1:]
	if len(tap1Cmds) == 0 || tap1Cmds[0] != "home" {
		t.Fatalf("tap after swipe did not re-home: %v", tap1Cmds)
	}
	wantX1, wantY1 := p.dx(tx1), p.dy(ty1)
	if d.x != wantX1 || d.y != wantY1 {
		t.Fatalf("tap after swipe landed at (%d,%d), want (%d,%d)", d.x, d.y, wantX1, wantY1)
	}

	// A second consecutive open-loop tap keeps tracking without re-homing every tap.
	beforeTap2 := len(d.sent)
	const tx2, ty2 = 250.0 / 360.0, 728.0 / 780.0
	if err := p.Tap(context.Background(), tx2, ty2, false, false, 1); err != nil {
		t.Fatal(err)
	}
	for _, line := range d.sent[beforeTap2:] {
		if line == "home" {
			t.Fatalf("consecutive tap re-homed unnecessarily: %v", d.sent[beforeTap2:])
		}
	}
	wantX2, wantY2 := p.dx(tx2), p.dy(ty2)
	if d.x != wantX2 || d.y != wantY2 {
		t.Fatalf("second tap landed at (%d,%d), want (%d,%d)", d.x, d.y, wantX2, wantY2)
	}

	// Consecutive vertical swipes re-home before each swipe (never mid-drag) so Y drift cannot stack.
	if err := p.Swipe(context.Background(), 0.5, 240.0/780.0, 0.5, 560.0/780.0, true); err != nil {
		t.Fatal(err)
	}
	beforeSwipe2 := len(d.sent)
	if err := p.Swipe(context.Background(), 0.5, 220.0/780.0, 0.5, 620.0/780.0, true); err != nil {
		t.Fatal(err)
	}
	swipe2Cmds := d.sent[beforeSwipe2:]
	if len(swipe2Cmds) == 0 || swipe2Cmds[0] != "home" {
		t.Fatalf("second swipe did not re-home before press: %v", swipe2Cmds)
	}
	p2, r2 := indexOf(swipe2Cmds, "press"), indexOf(swipe2Cmds, "release")
	for _, line := range swipe2Cmds[p2:r2] {
		if line == "home" {
			t.Fatalf("second swipe re-homed mid-drag: %v", swipe2Cmds)
		}
	}
	if p.pos != nil {
		t.Fatalf("second swipe kept tracked pos %v", *p.pos)
	}
}

// bottomBarDevice simulates an iPhone whose y-axis calibration lands slightly short near the
// bottom edge (landed_y = 0.9885*aimed - 0.0042, where aimed=1.0 lands at y=0.9843, ~12px above
// the Home Bar on a 780px screen). GoHome only transitions the screen when the flick/press
// actually starts on the Home Bar (physical y >= 0.995).
type bottomBarDevice struct {
	mu         sync.Mutex
	sent       []string
	links      int
	spanH      float64
	x, y       int
	physY      float64
	fail       map[string]string
	homeBarHit bool
	wentHome   bool
	screen     *homeBarScreen
}

func (d *bottomBarDevice) Links() int {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.links == 0 {
		return 1
	}
	return d.links
}

func (d *bottomBarDevice) landedY(units int) float64 {
	raw := 0.9885*(float64(units)/d.spanH) - 0.0042
	if raw < 0 {
		return 0
	}
	if raw > 1 {
		return 1
	}
	return raw
}

func (d *bottomBarDevice) Send(_ context.Context, line string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.sent = append(d.sent, line)
	cmd, arg, _ := strings.Cut(line, " ")
	if msg, ok := d.fail[cmd]; ok {
		return errors.New(msg)
	}
	switch cmd {
	case "home":
		d.x, d.y = 0, 0
		d.physY = 0
	case "move":
		var dx, dy int
		fmt.Sscanf(arg, "%d %d", &dx, &dy)
		d.x = max(0, d.x+dx)
		d.y = max(0, d.y+dy)
		d.physY = d.landedY(d.y)
	case "flick":
		var dx, dy, speed int
		fmt.Sscanf(arg, "%d %d %d", &dx, &dy, &speed)
		if d.physY >= 0.995 && dy <= -int(d.spanH*0.80) {
			d.homeBarHit = true
			d.wentHome = true
			if d.screen != nil {
				d.screen.atHome = true
			}
		}
	case "press":
		if d.physY >= 0.995 {
			d.homeBarHit = true
		}
	case "release":
		if d.homeBarHit && d.physY <= 0.25 {
			d.wentHome = true
			if d.screen != nil {
				d.screen.atHome = true
			}
		}
	}
	return nil
}

type homeBarScreen struct {
	d      *bottomBarDevice
	atHome bool
}

func (s *homeBarScreen) Live() bool { return true }
func (s *homeBarScreen) Frame() image.Image {
	img := image.NewRGBA(image.Rect(0, 0, 120, 260))
	if s.atHome {
		for y := 20; y < 240; y++ {
			for x := 10; x < 110; x++ {
				img.SetRGBA(x, y, color.RGBA{220, 230, 240, 255})
			}
		}
	}
	return img
}
func (s *homeBarScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}
func (s *homeBarScreen) Fresh(_ context.Context, _ time.Time, _ time.Duration) image.Image {
	if !s.atHome {
		return nil
	}
	return s.Frame()
}

func TestHomeSwipeReachesBottomEdgeWithOvershootAndFirmwareFlick(t *testing.T) {
	// Span 559x1213 where Fix(0.995, "y") ~= 1.0108. Before the fix, dy(0.995) clamped
	// 1.0108 -> 1.0 (1213 units -> landed_y=0.9843, short of the Home Bar) and HomeSwipe
	// lacked bottom overshoot `move 0 +(Span.H/10)` and single-command `flick`.
	d := &bottomBarDevice{
		spanH: 1213,
		fail:  map[string]string{"homescreen": "no Home key over Bluetooth HID: swipe up from the home bar"},
	}
	s := &homeBarScreen{d: d}
	d.screen = s
	p := newPointer(t, d, s)
	p.Span = &Span{559, 1213}
	for _, aimed := range []float64{0.20, 0.50, 0.80, 0.95} {
		p.remember("y", [2]float64{aimed, 0.9885*aimed - 0.0042})
	}

	fixY := p.Fix(0.995, "y")
	if fixY < 1.010 || fixY > 1.012 {
		t.Fatalf("unexpected Fix(0.995, y) = %.6f, want ~1.0108", fixY)
	}
	wantY := int(math.RoundToEven(fixY * 1213))
	if gotY := p.dy(0.995); gotY != wantY {
		t.Fatalf("dy(0.995) = %d (clamped?), want %d for Fix=%.4f", gotY, wantY, fixY)
	}
	if gotOOB, wantMax := p.dy(1.5), p.dy(1.0); gotOOB != wantMax {
		t.Fatalf("dy(1.5) = %d, want clampUnit dy(1.0) = %d", gotOOB, wantMax)
	}

	if err := p.GoHome(context.Background()); err != nil {
		t.Fatalf("GoHome failed on BLE bottom-edge calibration: %v (sent=%v, physY=%.4f)", err, d.sent, d.physY)
	}
	if !d.homeBarHit || !d.wentHome {
		t.Fatalf("GoHome did not hit Home Bar: homeBarHit=%v wentHome=%v physY=%.4f sent=%v", d.homeBarHit, d.wentHome, d.physY, d.sent)
	}
	if p.pos != nil {
		t.Fatalf("HomeSwipe kept p.pos=%v, want nil", *p.pos)
	}
	// Expect overshoot `move 0 121` (1213/10) followed by single-command `flick 0 -1031 40`.
	if len(d.sent) < 2 || d.sent[len(d.sent)-2] != "move 0 121" || d.sent[len(d.sent)-1] != "flick 0 -1031 40" {
		t.Fatalf("unexpected HomeSwipe command tail: %v", d.sent)
	}
	for _, line := range d.sent {
		if line == "press" {
			t.Fatalf("firmware supporting flick must not send separate press: %v", d.sent)
		}
	}
}

func TestHomeSwipeOldFirmwareFallbackAndLinkReset(t *testing.T) {
	// Firmware < 0.2.5 rejects `flick` with "unknown command": keep bottom overshoot,
	// fall back to press / move / release, cache flickInOne=false, and re-probe after reconnect.
	d := &bottomBarDevice{
		spanH: 800,
		links: 1,
		fail:  map[string]string{"flick": "unknown command"},
	}
	p := newPointer(t, d, nil)
	p.Span = &Span{400, 800}

	if err := p.HomeSwipe(context.Background()); err != nil {
		t.Fatalf("old-firmware HomeSwipe failed: %v", err)
	}
	if p.flickInOne == nil || *p.flickInOne {
		t.Fatalf("flickInOne = %v, want false", p.flickInOne)
	}
	wantTail1 := []string{"move 0 80", "flick 0 -680 40", "press", "move 0 -680", "release"}
	if got := d.sent[len(d.sent)-len(wantTail1):]; fmt.Sprint(got) != fmt.Sprint(wantTail1) {
		t.Fatalf("first old-fw tail = %v, want %v (all=%v)", got, wantTail1, d.sent)
	}

	// Second call on same link skips `flick` completely.
	d.sent = nil
	if err := p.HomeSwipe(context.Background()); err != nil {
		t.Fatalf("second old-firmware HomeSwipe failed: %v", err)
	}
	for _, line := range d.sent {
		if strings.HasPrefix(line, "flick ") {
			t.Fatalf("second old-fw HomeSwipe unexpectedly retried flick: %v", d.sent)
		}
	}
	wantTail2 := []string{"move 0 80", "press", "move 0 -680", "release"}
	if got := d.sent[len(d.sent)-len(wantTail2):]; fmt.Sprint(got) != fmt.Sprint(wantTail2) {
		t.Fatalf("second old-fw tail = %v, want %v (all=%v)", got, wantTail2, d.sent)
	}

	// Reconnect (new Links count) to firmware supporting `flick` resets flickInOne and uses `flick`.
	d.sent = nil
	d.links = 2
	delete(d.fail, "flick")
	if err := p.HomeSwipe(context.Background()); err != nil {
		t.Fatalf("post-reconnect HomeSwipe failed: %v", err)
	}
	if p.flickInOne == nil || !*p.flickInOne {
		t.Fatalf("post-reconnect flickInOne = %v, want true", p.flickInOne)
	}
	if got := d.sent[len(d.sent)-2:]; fmt.Sprint(got) != "[move 0 80 flick 0 -680 40]" {
		t.Fatalf("post-reconnect tail = %v", d.sent)
	}

	// Non-unknown error from `flick` (e.g. board busy) returns error immediately without fallback.
	d.sent = nil
	d.fail["flick"] = "busy: the app is using the board"
	err := p.HomeSwipe(context.Background())
	if err == nil || !strings.Contains(err.Error(), "busy") {
		t.Fatalf("expected busy error, got %v", err)
	}
	for _, line := range d.sent {
		if line == "press" {
			t.Fatalf("non-unknown flick error must not fall back to press: %v", d.sent)
		}
	}
	if p.flickInOne == nil || !*p.flickInOne {
		t.Fatalf("transient flick error poisoned flickInOne=%v", p.flickInOne)
	}

	// Fallback move failure under a cancelled context must still release the mouse button.
	ctx, cancel := context.WithCancel(context.Background())
	dFailMove := &bottomBarDevice{
		spanH: 800,
		fail:  map[string]string{"flick": "unknown command"},
	}
	dWrap := &failAfterPressDevice{inner: dFailMove, cancel: cancel}
	pWrap := newPointer(t, dWrap, nil)
	pWrap.Span = &Span{400, 800}
	if err := pWrap.HomeSwipe(ctx); !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled fallback move err = %v, want context.Canceled", err)
	}
	if len(dFailMove.sent) == 0 || dFailMove.sent[len(dFailMove.sent)-1] != "release" {
		t.Fatalf("cancelled fallback HomeSwipe did not release: %v", dFailMove.sent)
	}

	// Uncalibrated pointer still returns ErrNotCalibrated cleanly.
	uncal := newPointer(t, &fakeDevice{}, nil)
	if err := uncal.HomeSwipe(context.Background()); !errors.Is(err, ErrNotCalibrated) {
		t.Fatalf("uncalibrated HomeSwipe err = %v, want ErrNotCalibrated", err)
	}
}

type failAfterPressDevice struct {
	inner   *bottomBarDevice
	pressed bool
	cancel  context.CancelFunc
}

func (d *failAfterPressDevice) Links() int { return d.inner.Links() }

func (d *failAfterPressDevice) Send(ctx context.Context, line string) error {
	if d.pressed && strings.HasPrefix(line, "move 0 -") {
		d.inner.sent = append(d.inner.sent, line)
		d.cancel()
		return context.Canceled
	}
	err := d.inner.Send(ctx, line)
	if line == "press" && err == nil {
		d.pressed = true
	}
	return err
}

func indexOf(lines []string, want string) int {
	for i, line := range lines {
		if line == want {
			return i
		}
	}
	return -1
}

func moveYs(t *testing.T, lines []string) []int {
	t.Helper()
	var ys []int
	for _, line := range lines {
		var dx, dy int
		if _, err := fmt.Sscanf(line, "move %d %d", &dx, &dy); err != nil || dx != 0 {
			t.Fatalf("move %q", line)
		}
		ys = append(ys, dy)
	}
	return ys
}
