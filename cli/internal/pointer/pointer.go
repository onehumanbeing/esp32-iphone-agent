// Package pointer turns screen positions into the board's relative mouse moves. Port of the iOS app's
// Pointer.swift (itself a port of phone.py).
//
// The pointer is relative, so we track where it is (in mouse units) and move from there; every few gestures it
// is slammed into the top-left corner (`home`) again to cancel drift. Coordinates are fractions of the screen
// (0..1, origin top-left), so they work for any frame size.
package pointer

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"math"
	"os"
	"sort"
	"strings"
	"time"
)

const (
	CalibrationMove    = 200                    // mouse units moved diagonally for a one-point calibration
	RehomeEvery        = 10                     // gestures between re-homing
	Hold               = 250 * time.Millisecond // rest before lifting, so iOS adds no momentum
	TapGap             = 150 * time.Millisecond // stay still after a click, so iOS sees a finished tap
	TapSettleBase      = 100 * time.Millisecond // minimum rest before clicking after a move, avoiding accidental UIScrollView drags
	TapSettleLarge     = 200 * time.Millisecond // rest when re-homing or crossing >= TapSettleLargeSpan mouse units
	TapSettleMax       = 240 * time.Millisecond // upper cap for full-screen travel before clicking
	TapSettleSmallSpan = 100                    // mouse units at or below which TapSettleBase applies
	TapSettleLargeSpan = 300                    // mouse units at which settle reaches TapSettleLarge
	TapSettleMaxSpan   = 700                    // mouse units at which settle reaches TapSettleMax
	Nudge              = 12                     // mouse units the pointer is wiggled by to find it on screen
	AimTolerance       = 0.008                  // screen fraction; a bigger miss is corrected before pressing
	MaxMiss            = 0.06                   // bigger misses are treated as outliers, not blindly chased or learned
	MaxLearnMiss       = 0.035                  // only normal low-drift sightings update the saved seen table
	seenInlier         = 0.025                  // max residual from the majority line when filtering seen outliers
	SettleLag          = 300 * time.Millisecond // after a key, frames captured sooner still show the old screen
	ChangeWait         = 5 * time.Second        // how long GoHome watches for the screen to change
	// FreshWait: how long a wiggle waits for a frame captured after it. Over BLE, video yields to commands, and a
	// frame often took over a second: calibration with 1 s saw no pointer (2026-11-06).
	FreshWait = 3 * time.Second
	// calRestLeast covers the ~1 s glide plus ~0.2 s of AirPlay delay. The coarse settle grid
	// cannot see a pointer, so the rest of the wait is dotStill.
	calRestLeast = 1400 * time.Millisecond
	calRestGap   = 200 * time.Millisecond
	calRestMost  = 3 * time.Second
	// calProbeRest and aimProbeRest let iOS pointer spring-glide plus ~5fps AirPlay H.264
	// pipeline lag finish after a nudge/return move before sampling Fresh.
	calProbeRest = 750 * time.Millisecond
	aimProbeRest = 550 * time.Millisecond
	// calDrift is the tallest before/back smear that is still one resting dot.
	calDrift = 0.03
	// When a calibration no longer fits (the app's AutoCalibrator rules, #194): a check missing by more than
	// RejectAbove, a screen shape off by AspectTolerance, landings drifted by more than Tolerance.
	RejectAbove     = 0.06
	AspectTolerance = 0.02
	Tolerance       = 0.015
	Speed           = 10.0 // the board's speed per report, the probes' and every long move's (the app's Pointer.speed)
	SamplesVersion  = 4    // the app's: landing samples include the origin
)

// CalibrationStops are the distances at which calibration finds the pointer.
var CalibrationStops = []int{150, 350}

// A high Tracking Speed (or a narrow phone: XS Max, #200) carries 350 units past the right edge, where the pointer
// sits stuck and the wiggle finds nothing. Like the app's touch probes (TouchCalibration roughStops, Wiki #1177), the
// stops are halved and tried again, down to ShortestStop, when a stop is missed or lands beyond CalibrationEdge.
const (
	ShortestStop    = 30
	CalibrationEdge = 0.94 // the app's manualEdge
)

// Device sends one board command; an "err" reply is an error. Links counts (re)connections.
type Device interface {
	Send(ctx context.Context, line string) error
	Links() int
}

// Screen is the mirrored screen.
type Screen interface {
	Live() bool
	Frame() image.Image
	// Settled waits until the image stopped changing for `quiet` (at least `least`, at most `most`).
	Settled(ctx context.Context, quiet, least, most time.Duration)
	// Fresh returns the first frame captured after `since`, nil if none within timeout.
	Fresh(ctx context.Context, since time.Time, timeout time.Duration) image.Image
}

type Span struct{ W, H int }

type pointerMove struct {
	dx, dy  int
	rehomed bool
}

func absInt(v int) int {
	if v < 0 {
		return -v
	}
	return v
}

// tapSettleDelay returns how long Tap waits between pointer motion and click so BLE HID reports
// finish draining and iOS stops gliding before press (avoiding accidental UIScrollView scrolls).
func tapSettleDelay(dx, dy int, rehomed bool) time.Duration {
	span := max(absInt(dx), absInt(dy))
	var d time.Duration
	switch {
	case span <= TapSettleSmallSpan:
		d = TapSettleBase
	case span < TapSettleLargeSpan:
		num := time.Duration(span-TapSettleSmallSpan) * (TapSettleLarge - TapSettleBase)
		den := time.Duration(TapSettleLargeSpan - TapSettleSmallSpan)
		d = TapSettleBase + num/den
	case span < TapSettleMaxSpan:
		num := time.Duration(span-TapSettleLargeSpan) * (TapSettleMax - TapSettleLarge)
		den := time.Duration(TapSettleMaxSpan - TapSettleLargeSpan)
		d = TapSettleLarge + num/den
	default:
		d = TapSettleMax
	}
	if rehomed && d < TapSettleLarge {
		d = TapSettleLarge
	}
	return d
}

// saved is the app's calibration file (Pointer.swift Saved) plus moves and src, so either side can read the other's.
type saved struct {
	W       int                    `json:"w"`
	H       int                    `json:"h"`
	Seen    map[string][][]float64 `json:"seen,omitempty"`
	Quality *float64               `json:"quality,omitempty"`
	Aspect  *float64               `json:"aspect,omitempty"`
	Moves   string                 `json:"moves,omitempty"` // "axis": measured with moveXY's moves; older ones are redone
	V       *int                   `json:"v,omitempty"`     // the samples' version (the app's files have no moves)
	Pace    int                    `json:"pace,omitempty"`  // the board's move pacing it was made under; 0: unknown
	Ox      float64                `json:"ox"`
	Oy      float64                `json:"oy"`
	Gain    [][]float64            `json:"gain,omitempty"`
	Src     string                 `json:"src,omitempty"`     // the phone (status src) it was made on
	Rekeyed string                 `json:"rekeyed,omitempty"` // a board's file from before #194, taken over by this phone
}

// MovesAxis marks a calibration measured with axis-by-axis moves.
const MovesAxis = "axis"

type Pointer struct {
	dev      Device
	screen   Screen
	file     string
	Span     *Span // mouse units needed to cross the full screen width / height
	pos      *[2]int
	moves    int
	link     int
	lastMove pointerMove
	// where the pointer really landed (seen on screen) for the fraction aimed at, per axis; a line fit through
	// them corrects every later move, so taps get better as the agent works
	seen    map[string][][2]float64
	Quality *float64 // pointer error at the last check, fraction of the screen
	Aspect  *float64 // frame width / height when calibrated
	// Where home really leaves the pointer (screen fraction): the rounded corner pushes x in to about 0.14.
	Origin [2]float64
	// How far a move goes at a slower speed per report, relative to Speed: (speed, ratio). Measured by the app's
	// touch calibration; the CLI applies it when a calibration carries it.
	Gain      [][2]float64
	Pace      int        // the board's move pacing when calibrated; 0: unknown, taken from BoardPace when known
	BoardPace func() int // the connected board's pacing ("pace"); 0: not known yet
	Phone     string     // the phone (status src) this calibration is for
	far       int        // aims in a row that found the pointer more than MaxMiss off: 2 calibrates again
	Miss      float64    // how far off the last aim found the pointer (before correcting it)
	Seen      bool       // the last aim found the pointer (and put it on the target)
	Log       func(string)
	Sleep     func(context.Context, time.Duration) error
	// Pen, when it says true, drives an Android board's absolute pen instead (abs.go): nothing to calibrate or aim.
	// rotation is the screen's (Display.getRotation, 0-3). Android: Home is a key, not a gesture. Both may be nil.
	Pen     func() (rotation int, ok bool)
	Android func() bool
}

func sleep(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

// New loads a saved calibration from file, if any. screen may be nil.
func New(dev Device, screen Screen, file string) *Pointer {
	p := &Pointer{dev: dev, screen: screen, file: file, seen: map[string][][2]float64{"x": nil, "y": nil},
		Log: func(string) {}, Sleep: sleep}
	if raw, err := os.ReadFile(file); err == nil {
		p.load(raw)
	}
	return p
}

// load takes a saved calibration: the CLI's (moves "axis") or the app's (v). False: none in raw.
func (p *Pointer) load(raw []byte) bool {
	var s saved
	if json.Unmarshal(raw, &s) != nil || s.W <= 0 || s.H <= 0 || s.Moves != MovesAxis && s.V == nil {
		return false
	}
	// Reject geometrically distorted saved spans immediately; check-miss staleness is handled by Stale().
	sample := sampleFrom(s)
	sample.CalErr = nil
	if err := Assess(sample); err != nil {
		p.Log(fmt.Sprintf("calibration: ignored saved fit: %v", err))
		return false
	}
	p.reset()
	p.Span = &Span{s.W, s.H}
	p.Quality, p.Aspect, p.Pace, p.Origin = s.Quality, s.Aspect, s.Pace, [2]float64{s.Ox, s.Oy}
	for _, g := range s.Gain {
		if len(g) == 2 {
			p.Gain = append(p.Gain, [2]float64{g[0], g[1]})
		}
	}
	if s.V != nil && *s.V != SamplesVersion { // the app's older samples: it drops them too
		return true
	}
	for _, axis := range []string{"x", "y"} {
		for _, v := range s.Seen[axis] {
			if len(v) == 2 {
				p.remember(axis, [2]float64{v[0], v[1]})
			}
		}
	}
	return true
}

func (p *Pointer) reset() {
	p.Span, p.Quality, p.Aspect, p.Pace, p.Origin, p.Gain, p.far = nil, nil, nil, 0, [2]float64{}, nil, 0
	p.seen, p.pos = map[string][][2]float64{"x": nil, "y": nil}, nil
}

// Adopt takes over legacy, a board's calibration from before they were keyed by phone, once: it becomes this
// phone's (in this pointer's file), and legacy is marked so another phone does not take it too. Older CLIs
// ignore the mark and still read it.
func (p *Pointer) Adopt(legacy string) bool {
	raw, err := os.ReadFile(legacy)
	var s saved
	if p.Span != nil || err != nil || json.Unmarshal(raw, &s) != nil || s.Rekeyed != "" || !p.load(raw) {
		return false
	}
	p.Log(fmt.Sprintf("calibration: %s taken over for %s", legacy, p.Phone))
	p.TakeOver(p.file, p.Phone, legacy)
	return true
}

// TakeOver saves this calibration as phone's, in file, and marks legacy (if there is one) as taken.
func (p *Pointer) TakeOver(file, phone, legacy string) {
	p.file, p.Phone = file, phone
	p.save()
	var m map[string]any
	if raw, err := os.ReadFile(legacy); err == nil && json.Unmarshal(raw, &m) == nil && m["rekeyed"] == nil {
		m["rekeyed"] = phone
		raw, _ = json.Marshal(m)
		os.WriteFile(legacy, raw, 0o600)
	}
}

// Snapshot is the calibration as it is (nil: none), for Restore when a new one is rejected.
func (p *Pointer) Snapshot() []byte {
	if p.Span == nil {
		return nil
	}
	return p.marshal()
}

// Restore goes back to a Snapshot: the previous calibration, or none (the app's issue #96).
func (p *Pointer) Restore(snap []byte) {
	p.reset()
	if snap != nil && p.load(snap) {
		p.save()
	} else if p.file != "" {
		os.Remove(p.file)
	}
}

// Stale says why the calibration no longer fits ("": it does), by the app's rules (AutoCalibrator.needed).
func (p *Pointer) Stale() string {
	if _, ok := p.pen(); ok {
		return ""
	}
	if p.Span == nil {
		return "not calibrated"
	}
	if bp := p.boardPace(); bp != 0 {
		if p.Pace == 0 { // made before the board's pacing was known (or by CLI 0.1.4): under this one
			p.Pace = bp
			p.save()
		}
		if p.Pace != bp {
			return fmt.Sprintf("made under the board's move pacing %d, the board now uses %d", p.Pace, bp)
		}
	}
	if p.Quality != nil && *p.Quality > RejectAbove {
		return fmt.Sprintf("its check missed by %.1f%%", *p.Quality*100)
	}
	if a, ok := p.frameAspect(); ok && p.Aspect != nil && math.Abs(a-*p.Aspect) > AspectTolerance {
		return fmt.Sprintf("the screen's shape changed (%.3f, calibrated at %.3f)", a, *p.Aspect)
	}
	if d := p.Drift(); d > Tolerance {
		return fmt.Sprintf("the learned correction drifted %.1f%%", d*100)
	}
	if p.far >= 2 {
		return "two aims in a row found the pointer far off"
	}
	return ""
}

func (p *Pointer) boardPace() int {
	if p.BoardPace == nil {
		return 0
	}
	return p.BoardPace()
}

func (p *Pointer) Calibrated() bool {
	_, pen := p.pen()
	return pen || p.Span != nil
}

// Forget makes the position unknown (someone else moved the pointer): the next gesture homes first.
func (p *Pointer) Forget() { p.pos = nil }

func (p *Pointer) remember(axis string, sample [2]float64) {
	s := append(p.seen[axis], sample)
	if len(s) > 12 { // deque(maxlen=12)
		s = s[len(s)-12:]
	}
	p.seen[axis] = s
}

// send runs one command; after a failed one the pointer position is unknown (the next gesture homes first).
func (p *Pointer) send(ctx context.Context, format string, a ...any) error {
	err := p.dev.Send(ctx, fmt.Sprintf(format, a...))
	if err != nil {
		p.pos = nil
	}
	return err
}

func (p *Pointer) screenAspect() float64 {
	if a, ok := p.frameAspect(); ok {
		return a
	}
	return 9 / 19.5
}

func (p *Pointer) frameAspect() (float64, bool) {
	if p.screen != nil {
		if f := p.screen.Frame(); f != nil && f.Bounds().Dy() > 0 {
			return float64(f.Bounds().Dx()) / float64(f.Bounds().Dy()), true
		}
	}
	return 0, false
}

// ErrNotFound: calibration could not see the pointer on screen.
// The second half is the common cause when the pointer is on screen but never moves (#200, #199): the board's
// Bluetooth mouse went to another bonded device (an iPad, a Mac or PC) when the board powered up.
var ErrNotFound = errors.New("calibration: pointer not found on screen (is the mouse pointer visible, AssistiveTouch on, Screen Mirroring on? " +
	"If the pointer shows but doesn't move, the board's mouse is likely connected to another device: forget the board in that device's Bluetooth settings or turn its Bluetooth off, then replug the board)")

// ErrAimNotFound: aim could not see the pointer. A strict tap is then not sent; otherwise it taps at the calibrated
// position, as before, and Seen stays false (#194: it used to look like a checked tap).
var ErrAimNotFound = errors.New("aim: pointer not found near the target, so the tap was not sent (is the pointer visible? take a screenshot: an old picture means the video is stale)")

// Calibrate finds the pointer on screen at two known distances from the corner and fits the mapping from both.
func (p *Pointer) Calibrate(ctx context.Context) error {
	p.pos = nil
	stops := CalibrationStops
	found, err := p.probeStops(ctx, stops)
	for err == nil && !calibrationOK(found, len(stops)) && stops[0]/2 >= ShortestStop && p.screen != nil && p.screen.Live() {
		stops = []int{stops[0] / 2, stops[1] / 2}
		p.Log(fmt.Sprintf("calibration: pointer missed or at the screen edge; again with stops %v", stops))
		found, err = p.probeStops(ctx, stops)
	}
	if err != nil {
		return err
	}
	if len(found) < 2 {
		return ErrNotFound
	}
	a, b := found[0], found[1]
	if b.x == a.x || b.y == a.y {
		return ErrNotFound
	}
	s := Span{int(math.RoundToEven(float64(b.units-a.units) / (b.x - a.x))), int(math.RoundToEven(float64(b.units-a.units) / (b.y - a.y)))}
	// Two sightings of one spot (a stale frame) give a huge span, and the check move after it then took the board
	// 20 s: its watchdog reset it (2026-11-06). A real span is a few hundred to a few thousand units.
	if s.W < 100 || s.H < 100 || s.W > 5000 || s.H > 5000 {
		return ErrNotFound
	}
	aspect := p.screenAspect()
	// Reject a distorted span before it replaces a good fit. A normal span with a
	// bad sighting is caught later, when the check tap's miss is known.
	if err := Assess(Sample{W: s.W, H: s.H, Aspect: aspect}); err != nil {
		return err
	}
	p.Span = &s
	// the corner home leaves the pointer in is not exactly (0, 0): fit it from the same two stops (Pointer.swift)
	o := [2]float64{a.x - float64(a.units)/float64(s.W), a.y - float64(a.units)/float64(s.H)}
	if math.Abs(o[0]) > 0.2 || math.Abs(o[1]) > 0.2 { // not a corner: none
		o = [2]float64{}
	}
	p.Quality, p.Aspect, p.Origin, p.Pace, p.far = nil, &aspect, o, p.boardPace(), 0 // the speed gain still holds
	p.seen = map[string][][2]float64{"x": nil, "y": nil}
	for _, f := range found { // where each stop landed, in the same terms as dx/dy aim
		p.remember("x", [2]float64{float64(f.units)/float64(s.W) + o[0], f.x})
		p.remember("y", [2]float64{float64(f.units)/float64(s.H) + o[1], f.y})
	}
	p.Log(fmt.Sprintf("calibration: span %d x %d, offset %.3f / %.3f", s.W, s.H, o[0], o[1]))
	return p.save()
}

type stop struct {
	units int
	x, y  float64
}

// calibrationOK: every stop seen, none stuck at the right or bottom edge.
func calibrationOK(found []stop, n int) bool {
	if len(found) < n {
		return false
	}
	for _, f := range found {
		if math.Max(f.x, f.y) > CalibrationEdge {
			return false
		}
	}
	return true
}

// probeStops homes the pointer, moves it to each stop in turn and finds it there; it stops at the first miss.
func (p *Pointer) probeStops(ctx context.Context, stops []int) ([]stop, error) {
	if err := p.send(ctx, "home"); err != nil {
		return nil, err
	}
	var found []stop
	for _, units := range stops {
		step := units
		if len(found) > 0 {
			step = units - found[len(found)-1].units
		}
		if err := p.moveXY(ctx, step, step); err != nil {
			return nil, err
		}
		if p.screen == nil || !p.screen.Live() {
			break
		}
		pt, ok, err := p.findPointer(ctx)
		if err == nil && !ok { // once more: a frame lost or a late one
			pt, ok, err = p.findPointer(ctx)
		}
		if err != nil {
			return nil, err
		}
		if !ok {
			break
		}
		found = append(found, stop{units, pt.X, pt.Y})
	}
	return found, nil
}

// findPointer wiggles the pointer and finds it anywhere on screen (the span may still be unknown).
func (p *Pointer) findPointer(ctx context.Context) (Point, bool, error) {
	// iOS glides the pointer for ~1 s after the stop's move, and a coarse settle grid never sees that
	// disc. Wait for two consecutive frames to show no pointer-scale motion before probing.
	if err := p.waitUntilPointerRests(ctx); err != nil {
		return Point{}, false, err
	}
	before := p.screen.Frame()
	if err := p.send(ctx, "move %d 0", Nudge); err != nil {
		return Point{}, false, err
	}
	if err := p.Sleep(ctx, calProbeRest); err != nil {
		return Point{}, false, err
	}
	sent := time.Now()
	after := p.screen.Fresh(ctx, sent, FreshWait)
	if after != nil {
		p.screen.Settled(ctx, 150*time.Millisecond, 100*time.Millisecond, 600*time.Millisecond)
		after = p.screen.Frame()
	}
	if err := p.send(ctx, "move -%d 0", Nudge); err != nil {
		return Point{}, false, err
	}
	if err := p.Sleep(ctx, calProbeRest); err != nil {
		return Point{}, false, err
	}
	sent = time.Now()
	// No return frame: do not fall back to a two-frame diff. That accepted a clock tick,
	// a badge, or one frame of a moving background.
	if after == nil || p.screen.Fresh(ctx, sent, FreshWait) == nil {
		return Point{}, false, nil
	}
	p.screen.Settled(ctx, 150*time.Millisecond, 100*time.Millisecond, 600*time.Millisecond)
	back := p.screen.Frame()
	if drifted(before, back) {
		return Point{}, false, nil
	}
	pt, ok := LocateBack(before, after, back, Point{0.5, 0.5}, 0.025, Point{0.5, 0.5})
	if !ok || pt.X <= 0.03 || pt.X >= 0.97 || pt.Y <= 0.03 || pt.Y >= 0.97 {
		return Point{}, false, nil
	}
	return pt, true, nil
}

// waitUntilPointerRests sleeps through the glide, then until two frames a gap apart show no
// pointer-scale motion. After calRestMost it measures anyway; a before/back drift is still rejected.
func (p *Pointer) waitUntilPointerRests(ctx context.Context) error {
	start := time.Now()
	if err := p.Sleep(ctx, calRestLeast); err != nil {
		return err
	}
	deadline := start.Add(calRestMost)
	for {
		first := p.screen.Frame()
		if err := p.Sleep(ctx, calRestGap); err != nil {
			return err
		}
		if dotStill(first, p.screen.Frame()) {
			return nil
		}
		if !time.Now().Before(deadline) {
			p.Log("calibration: pointer still moving; measuring anyway")
			return nil
		}
	}
}

// FinishCalibration: x, y is where the pointer ended up after `home` + `move 200 200` (one point).
func (p *Pointer) FinishCalibration(x, y float64) error {
	aspect := p.screenAspect()
	p.Quality, p.Aspect, p.Origin, p.Gain, p.Pace, p.far = nil, &aspect, [2]float64{}, nil, p.boardPace(), 0
	p.Span = &Span{int(math.RoundToEven(CalibrationMove / x)), int(math.RoundToEven(CalibrationMove / y))}
	p.seen = map[string][][2]float64{"x": nil, "y": nil}
	return p.save()
}

// save keeps the calibration plus the observed landings, so the correction survives a restart.
func (p *Pointer) save() error {
	if p.Span == nil || p.file == "" {
		return nil
	}
	return os.WriteFile(p.file, p.marshal(), 0o600)
}

// marshal writes the app's fields too (v, pace, ox, oy, gain), and moves "axis" so CLI 0.1.4 still reads it.
func (p *Pointer) marshal() []byte {
	v := SamplesVersion
	s := saved{W: p.Span.W, H: p.Span.H, Seen: map[string][][]float64{}, Quality: p.Quality, Aspect: p.Aspect, Moves: MovesAxis,
		V: &v, Pace: p.Pace, Ox: p.Origin[0], Oy: p.Origin[1], Src: p.Phone}
	for axis, pts := range p.seen {
		s.Seen[axis] = [][]float64{}
		for _, v := range pts {
			s.Seen[axis] = append(s.Seen[axis], []float64{v[0], v[1]})
		}
	}
	for _, g := range p.Gain {
		s.Gain = append(s.Gain, []float64{g[0], g[1]})
	}
	raw, _ := json.Marshal(s)
	return raw
}

// ErrNotCalibrated: run Calibrate first.
var ErrNotCalibrated = errors.New("pointer not calibrated")

// Point moves the pointer to x, y. aim: find it on screen afterwards and fix a miss (slower).
func (p *Pointer) Point(ctx context.Context, x, y float64, aim bool) error {
	if !p.Calibrated() {
		return ErrNotCalibrated
	}
	if err := p.moveTo(ctx, p.dx(x), p.dy(y), true); err != nil {
		return err
	}
	if aim && p.screen != nil {
		return p.aim(ctx, x, y)
	}
	return nil
}

// aim is the closed loop: find the real pointer on screen, fix a miss, and learn the error for later moves.
func (p *Pointer) aim(ctx context.Context, x, y float64) error {
	p.Seen = false
	found, ok, err := p.measure(ctx, x, y)
	if err != nil {
		return err
	}
	if !ok {
		p.Log(fmt.Sprintf("aim (%.3f, %.3f): pointer not found", x, y))
		p.lastMove = pointerMove{}
		return ErrAimNotFound
	}
	p.Seen, p.Miss = true, math.Max(math.Abs(found.X-x), math.Abs(found.Y-y))
	if p.Miss > MaxMiss {
		p.far++
		p.Log(fmt.Sprintf("aim (%.3f, %.3f): outlier sighting (%.3f, %.3f) miss %.3f (> %.2f)",
			x, y, found.X, found.Y, p.Miss, MaxMiss))
		// Do not blindly chase a wild sighting (which can slam the pointer into a screen edge and
		// desync p.pos for subsequent taps). If this move was relative to an older tracked position,
		// re-home and move cleanly to the target instead; if already freshly homed, keep the position
		// and force the next gesture to re-home.
		relative := p.moves > 1
		p.pos = nil
		if relative {
			err := p.moveTo(ctx, p.dx(x), p.dy(y), true)
			// Re-home the next gesture too: this recovery move was not re-verified.
			p.pos = nil
			return err
		}
		p.lastMove = pointerMove{}
		return nil
	}
	p.far = 0
	// Learn only from freshly-homed moves with normal low drift, so accumulated relative tracking
	// error or transient outliers never poison saved calibration files.
	if p.moves <= 1 && p.Miss <= MaxLearnMiss {
		p.remember("x", [2]float64{p.Fix(x, "x"), found.X})
		p.remember("y", [2]float64{p.Fix(y, "y"), found.Y})
		p.save()
	}
	if math.Abs(found.X-x) <= AimTolerance && math.Abs(found.Y-y) <= AimTolerance {
		p.lastMove = pointerMove{}
		return nil
	}
	mx := int(math.RoundToEven((x - found.X) * float64(p.Span.W)))
	my := int(math.RoundToEven((y - found.Y) * float64(p.Span.H)))
	if err := p.travel(ctx, mx, my); err != nil { // fix this miss right away
		return err
	}
	// A closed-loop correction leaves the pointer out of sync with the open-loop home-origin
	// model (adding mx/my to p.pos either overshoots past an edge or makes the next open-loop
	// move undo the correction), so force the next gesture to re-home cleanly.
	p.pos = nil
	p.lastMove = pointerMove{dx: mx, dy: my, rehomed: false}
	return nil
}

// measure wiggles the pointer and finds it on screen, near the target first, then anywhere.
// Like findPointer, it waits for the pointer glide to rest and verifies the return frame
// (before/after/back) so a still-gliding pointer or one-way UI animation is rejected.
func (p *Pointer) measure(ctx context.Context, x, y float64) (Point, bool, error) {
	if p.screen == nil || p.Span == nil {
		return Point{}, false, nil
	}
	if err := p.waitUntilPointerRests(ctx); err != nil {
		return Point{}, false, err
	}
	nudge := Nudge
	if x >= 0.9 { // stay clear of the screen edge
		nudge = -Nudge
	}
	before := p.screen.Frame()
	if err := p.send(ctx, "move %d 0", nudge); err != nil {
		return Point{}, false, err
	}
	if err := p.Sleep(ctx, aimProbeRest); err != nil {
		return Point{}, false, err
	}
	sent := time.Now()
	after := p.screen.Fresh(ctx, sent, 1500*time.Millisecond)
	if after != nil {
		p.screen.Settled(ctx, 100*time.Millisecond, 50*time.Millisecond, 400*time.Millisecond)
		after = p.screen.Frame()
	}
	if err := p.send(ctx, "move %d 0", -nudge); err != nil {
		return Point{}, false, err
	}
	if err := p.Sleep(ctx, aimProbeRest); err != nil {
		return Point{}, false, err
	}
	sentBack := time.Now()
	// Require a verified return frame: a two-frame diff accepted a still-gliding pointer or
	// a one-way UI transition.
	if after == nil || p.screen.Fresh(ctx, sentBack, 1500*time.Millisecond) == nil {
		return Point{}, false, nil
	}
	p.screen.Settled(ctx, 100*time.Millisecond, 50*time.Millisecond, 400*time.Millisecond)
	back := p.screen.Frame()
	if drifted(before, back) {
		return Point{}, false, nil
	}
	shift := float64(nudge) / float64(p.Span.W)
	if pt, ok := LocateBack(before, after, back, Point{x, y}, shift, Point{0.12, 0.08}); ok {
		return pt, true, nil
	}
	pt, ok := LocateBack(before, after, back, Point{0.5, 0.5}, shift, Point{0.5, 0.5})
	return pt, ok, nil
}

// Verify moves to a known point and measures the miss (fraction of the screen); ok=false: pointer not found.
func (p *Pointer) Verify(ctx context.Context, x, y float64) (float64, bool, error) {
	if err := p.Point(ctx, x, y, false); err != nil {
		return 0, false, err
	}
	found, ok, err := p.measure(ctx, x, y)
	if err != nil || !ok {
		return 0, false, err
	}
	e := math.Max(math.Abs(found.X-x), math.Abs(found.Y-y))
	aspect := 0.0
	if p.Aspect != nil {
		aspect = *p.Aspect
	}
	if err := Assess(Sample{W: p.Span.W, H: p.Span.H, Aspect: aspect, SeenX: p.seen["x"], SeenY: p.seen["y"], CalErr: &e}); err != nil {
		return e, true, err
	}
	p.Quality = &e
	return e, true, p.save()
}

// Drift is how far the learned correction has moved targets away from the plain calibration.
func (p *Pointer) Drift() float64 {
	d := 0.0
	for _, t := range []float64{0.2, 0.8} {
		for _, axis := range []string{"x", "y"} {
			d = math.Max(d, math.Abs(p.Fix(t, axis)-t))
		}
	}
	return d
}

// Fix is the fraction to aim at so the pointer lands on t, from the line through the observed landings.
func (p *Pointer) Fix(t float64, axis string) float64 {
	pts := p.seen[axis]
	if len(pts) < 2 {
		return t
	}
	pts = filterSeenInliers(pts)
	n := float64(len(pts))
	mc, mf := 0.0, 0.0
	for _, v := range pts {
		mc += v[0] / n
		mf += v[1] / n
	}
	variance, cov := 0.0, 0.0
	for _, v := range pts {
		variance += (v[0] - mc) * (v[0] - mc)
		cov += (v[0] - mc) * (v[1] - mf)
	}
	a := 1.0 // landed = a*aimed + b
	if variance > 1e-4 {
		a = cov / variance
	}
	if a <= 0.85 || a >= 1.15 {
		a = 1
	}
	b := mf - a*mc
	if math.Abs(b) < 0.1 {
		return (t - b) / a
	}
	return t
}

// filterSeenInliers drops isolated outlier sightings (e.g. a mid-glide or false dot saved in
// calibration files) when a strict majority of the remembered samples agree on one valid
// linear mapping (0.85 < a < 1.15, |b| < 0.15) within seenInlier.
func filterSeenInliers(pts [][2]float64) [][2]float64 {
	if len(pts) < 4 {
		return pts
	}
	type line struct{ a, b float64 }
	cands := make([]line, 0, len(pts)+len(pts)*(len(pts)-1)/2)
	for _, v := range pts {
		if b := v[1] - v[0]; math.Abs(b) < 0.15 {
			cands = append(cands, line{1, b})
		}
	}
	for i := 0; i < len(pts); i++ {
		for j := i + 1; j < len(pts); j++ {
			dx := pts[j][0] - pts[i][0]
			if math.Abs(dx) < 0.05 {
				continue
			}
			a := (pts[j][1] - pts[i][1]) / dx
			b := pts[i][1] - a*pts[i][0]
			if a > 0.85 && a < 1.15 && math.Abs(b) < 0.15 {
				cands = append(cands, line{a, b})
			}
		}
	}
	var best [][2]float64
	bestSq := math.Inf(1)
	for _, c := range cands {
		var inl [][2]float64
		sq := 0.0
		for _, v := range pts {
			r := v[1] - (c.a*v[0] + c.b)
			if math.Abs(r) <= seenInlier {
				inl = append(inl, v)
				sq += r * r
			}
		}
		if len(inl) > len(best) || (len(inl) == len(best) && sq < bestSq) {
			best, bestSq = inl, sq
		}
	}
	if len(best) >= 2 && len(best)*2 > len(pts) {
		return best
	}
	return pts
}

func (p *Pointer) moveTo(ctx context.Context, tx, ty int, rehome bool) error {
	didRehome := false
	if l := p.dev.Links(); p.link != l { // new link: a dropped gesture may have left the button down
		if err := p.send(ctx, "release"); err != nil {
			return err
		}
		p.pos, p.link = nil, l
	}
	if p.pos == nil || rehome && p.moves >= RehomeEvery {
		if err := p.send(ctx, "home"); err != nil {
			return err
		}
		p.pos, p.moves = &[2]int{0, 0}, 0
		didRehome = true
	}
	x, y := p.pos[0], p.pos[1]
	dx, dy := tx-x, ty-y
	p.pos = nil // unknown until the move succeeds
	if err := p.travel(ctx, dx, dy); err != nil {
		return err
	}
	p.pos, p.moves = &[2]int{tx, ty}, p.moves+1
	p.lastMove = pointerMove{dx: dx, dy: dy, rehomed: didRehome}
	return nil
}

// travel moves by (dx, dy) as meant at full speed: each axis's move paced for the speed gain (the app's travel).
func (p *Pointer) travel(ctx context.Context, dx, dy int) error {
	dx, _ = p.paced(dx, 0)
	_, dy = p.paced(0, dy)
	return p.moveXY(ctx, dx, dy)
}

// ratio is how far a move goes at v per report relative to Speed, between the measured speeds (Pointer.swift).
func (p *Pointer) ratio(v float64) float64 {
	pts := append([][2]float64{{Speed, 1}}, p.Gain...)
	sort.Slice(pts, func(i, j int) bool { return pts[i][0] < pts[j][0] })
	if v <= pts[0][0] {
		return pts[0][1]
	}
	for i := 1; i < len(pts); i++ {
		if a, b := pts[i-1], pts[i]; v <= b[0] {
			return a[1] + (b[1]-a[1])*(v-a[0])/(b[0]-a[0])
		}
	}
	return 1
}

// paced: the units to send for a move meant to go (mx, my) at full speed. The board paces a move of length L at
// L / ceil(L / Speed) per report, so a short one is slower and goes ratio(v) as far.
func (p *Pointer) paced(mx, my int) (int, int) {
	d := math.Hypot(float64(mx), float64(my))
	if d == 0 || len(p.Gain) == 0 {
		return mx, my
	}
	l := d
	for i := 0; i < 4; i++ {
		l = d / p.ratio(l/math.Max(math.Ceil(l/Speed), 1))
	}
	k := l / d
	return int(math.Round(float64(mx) * k)), int(math.Round(float64(my) * k))
}

// moveXY moves the pointer along x, then along y. The board paces a move in reports of at most 10 units per axis,
// and iOS accelerates by a report's length: a diagonal report (10, 10) went 40% further per unit than (10, 0), so
// how far one axis went depended on the other, and taps after a diagonal calibration missed (2026-11-06).
// One axis at a time keeps every report the same length: the units per screen stay the same in any direction.
func (p *Pointer) moveXY(ctx context.Context, dx, dy int) error {
	if dx != 0 {
		if err := p.send(ctx, "move %d 0", dx); err != nil {
			return err
		}
	}
	if dy != 0 {
		return p.send(ctx, "move 0 %d", dy)
	}
	return nil
}

// Reset lets go of the button and re-homes the pointer, whatever state a gesture left.
func (p *Pointer) Reset(ctx context.Context) error {
	p.pos = nil
	if err := p.send(ctx, "release"); err != nil {
		return err
	}
	if err := p.send(ctx, "home"); err != nil {
		return err
	}
	p.pos, p.moves = &[2]int{0, 0}, 0
	return nil
}

// Tap clicks count times (at least once) at x, y without moving in between: 2 is a double tap. aim: find the pointer
// and put it on the target first (Seen says whether it was found); strict: and don't tap when it wasn't.
func (p *Pointer) Tap(ctx context.Context, x, y float64, aim, strict bool, count int) error {
	if rot, ok := p.pen(); ok {
		return p.penTap(ctx, x, y, rot, count)
	}
	if err := p.Point(ctx, x, y, aim); err != nil && !(errors.Is(err, ErrAimNotFound) && !strict) {
		return err
	}
	// Let BLE HID pointer motion finish before pressing, scaling settle time with travel span
	// (and re-homing) so UITableView/UIScrollView does not treat the click as a drag.
	settle := tapSettleDelay(p.lastMove.dx, p.lastMove.dy, p.lastMove.rehomed)
	if err := p.Sleep(ctx, settle); err != nil {
		return err
	}
	for i := 0; i < max(count, 1); i++ {
		if err := p.send(ctx, "click"); err != nil {
			return err
		}
	}
	return p.Sleep(ctx, TapGap)
}

// LongPress presses at x, y for d without moving.
func (p *Pointer) LongPress(ctx context.Context, x, y float64, d time.Duration) error {
	if rot, ok := p.pen(); ok {
		if err := p.send(ctx, "abs %d %d", absX(x, y, rot), absY(x, y, rot)); err != nil {
			return err
		}
	} else if err := p.Point(ctx, x, y, false); err != nil {
		return err
	}
	if err := p.send(ctx, "press"); err != nil {
		return err
	}
	err := p.Sleep(ctx, d)
	if rerr := p.send(context.WithoutCancel(ctx), "release"); err == nil {
		err = rerr
	}
	return err
}

func (p *Pointer) Swipe(ctx context.Context, x1, y1, x2, y2 float64, hold bool) error {
	return p.Drag(ctx, []Point{{x1, y1}, {x2, y2}}, hold)
}

// Drag presses at the first point, moves through the rest, releases: one continuous stroke. hold rests at the
// end first, so lists and pickers stop exactly there; system gestures (home, back) need the flick.
func (p *Pointer) Drag(ctx context.Context, pts []Point, hold bool) error {
	if rot, ok := p.pen(); ok {
		return p.penDrag(ctx, pts, hold, rot)
	}
	if err := p.Point(ctx, pts[0].X, pts[0].Y, false); err != nil {
		return err
	}
	if err := p.send(ctx, "press"); err != nil {
		return err
	}
	err := func() error {
		for _, pt := range pts[1:] {
			if err := p.moveTo(ctx, p.dx(pt.X), p.dy(pt.Y), false); err != nil { // never home mid-drag
				return err
			}
		}
		if hold {
			return p.Sleep(ctx, Hold)
		}
		return nil
	}()
	if rerr := p.send(context.WithoutCancel(ctx), "release"); err == nil {
		err = rerr
	}
	return err
}

// Type types text as the board can (see Typeable).
func (p *Pointer) Type(ctx context.Context, text string) (string, error) {
	ascii := Typeable(text)
	if ascii == "" {
		return "", errors.New("nothing typeable in that text (the board types ASCII only)")
	}
	// Spaces go as their own key: inside a `type` line iOS dropped every one ("coffee near East Broadway" came
	// out "coffeenearEastBroadway" in Maps, 2026-10-21), while a separate space key always landed.
	for i, word := range strings.Split(ascii, " ") {
		if i > 0 {
			if err := p.Key(ctx, "space"); err != nil {
				return ascii, err
			}
		}
		if word == "" {
			continue
		}
		if err := p.send(ctx, "type %s", word); err != nil {
			return ascii, err
		}
	}
	return ascii, nil
}

func (p *Pointer) Key(ctx context.Context, combo string) error { return p.send(ctx, "key %s", combo) }

// GoHome goes to the Home Screen like the app's leaveApp: the consumer-control Home key, then Cmd+H, then the flick
// up from the home bar, each until the screen really changes. The board acknowledges a key iOS ignores (seen on
// an iPhone in a video app, 2026-10-21), so an "ok" alone proves nothing; without video the key's "ok" is all there is.
func (p *Pointer) GoHome(ctx context.Context) error {
	if p.Android != nil && p.Android() {
		return p.Key(ctx, AndroidHome)
	}
	// Over Bluetooth the board refuses the Home key and iOS ignores Cmd+H (iPhone 15, 2026-12-06): waiting out Cmd+H
	// only added ~5 s, so after a refused Home key it goes straight to the flick, and flicks once more if the first
	// one left the screen as it was (the app does the same over Bluetooth).
	bluetooth := false
	flick := func() error {
		if !p.Calibrated() {
			if err := p.Calibrate(ctx); err != nil {
				return err
			}
		}
		return p.HomeSwipe(ctx)
	}
	tries := []func() error{
		func() error {
			err := p.send(ctx, "homescreen")
			bluetooth = err != nil && strings.Contains(err.Error(), "Bluetooth")
			return err
		},
		func() error {
			if bluetooth {
				return errSkipped
			}
			return p.Key(ctx, "cmd+h")
		},
		flick,
		flick,
	}
	var last error
	for i, try := range tries {
		before, sent := p.frame(), time.Now()
		err := try()
		if err == errSkipped {
			continue
		}
		if err != nil && strings.HasPrefix(err.Error(), "busy") {
			return err
		}
		if err == nil && before == nil && i != 1 {
			return nil // no video to check against: trust the Home key, and after Cmd+H still flick (as before)
		}
		// a flick whose last report failed over Bluetooth can still have gone Home (2026-12-06): the screen decides
		if (err == nil || i >= 2) && before != nil {
			changed, seen := p.lookSince(ctx, before, sent)
			if changed {
				return nil
			}
			// flick again only on a fresh frame that shows the same screen: with no frame in time (the picture lags)
			// the first flick had gone Home, and the second, on the Home Screen, opened the app switcher (2026-12-06)
			if i >= 2 && !seen && err == nil {
				return nil
			}
		}
		last = err
	}
	if last != nil {
		return last
	}
	return errors.New("the Home Screen did not come up (Home key, Cmd+H and two swipes up all left the screen as it was)")
}

func (p *Pointer) frame() image.Image {
	if p.screen == nil || !p.screen.Live() {
		return nil
	}
	return p.screen.Frame()
}

// changedSince: a frame captured at least SettleLag after `sent` differs from before in more than a sliver (the
// pointer alone is not it). Frames from the first SettleLag still show the old screen, and over BLE the picture
// lags the phone and the Home Screen animation starts late: one look after 1.5 s, and later a 3 s window, missed
// it and the next fallback ran on top (2026-10-21). So: board capture time >= sent+SettleLag, for up to ChangeWait.
func (p *Pointer) changedSince(ctx context.Context, before image.Image, sent time.Time) bool {
	changed, _ := p.lookSince(ctx, before, sent)
	return changed
}

// lookSince is changedSince that also says whether any fresh frame came in time (seen).
func (p *Pointer) lookSince(ctx context.Context, before image.Image, sent time.Time) (changed, seen bool) {
	deadline := sent.Add(ChangeWait)
	for since := sent.Add(SettleLag); time.Now().Before(deadline); since = later(since, time.Now()) {
		f := p.screen.Fresh(ctx, since, time.Until(deadline))
		if f == nil {
			return false, seen
		}
		seen = true
		if Changed(before, f, 0.05) {
			return true, true
		}
	}
	return false, seen
}

func later(a, b time.Time) time.Time {
	if a.After(b) {
		return a
	}
	return b
}

var errSkipped = errors.New("skipped")

// HomeSwipe is a real home-bar flick (a flick, not a rest: resting opens the app switcher). The press starts below
// the screen's bottom edge as aimed and is then pushed further down, so the edge stops the pointer on the home bar:
// a pointer that had drifted up started the flick inside the app, which only scrolled it (iPhone 15, 2026-12-06).
func (p *Pointer) HomeSwipe(ctx context.Context) error {
	defer func() { p.pos = nil }() // edge clamping invalidates the tracked position
	if _, ok := p.pen(); ok {
		return p.Swipe(ctx, 0.5, 0.995, 0.5, 0.15, false)
	}
	if err := p.Point(ctx, 0.5, 0.995, false); err != nil {
		return err
	}
	if err := p.moveXY(ctx, 0, max(p.Span.H/10, 20)); err != nil {
		return err
	}
	if err := p.send(ctx, "press"); err != nil {
		return err
	}
	err := p.moveTo(ctx, p.dx(0.5), p.dy(0.15), false)
	if rerr := p.send(context.WithoutCancel(ctx), "release"); err == nil {
		err = rerr
	}
	return err
}

// dx, dy: mouse units from home for a target, less the origin home really leaves the pointer at.
func (p *Pointer) dx(x float64) int {
	return int(math.RoundToEven((math.Min(math.Max(p.Fix(x, "x"), 0), 1) - p.Origin[0]) * float64(p.Span.W)))
}

func (p *Pointer) dy(y float64) int {
	return int(math.RoundToEven((math.Min(math.Max(p.Fix(y, "y"), 0), 1) - p.Origin[1]) * float64(p.Span.H)))
}
