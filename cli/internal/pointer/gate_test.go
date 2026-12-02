package pointer

import (
	"context"
	"encoding/json"
	"image"
	"math"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// Normal 555x1231 span where Y lands within 0.005, but both X sightings sit +0.059
// off the aim and the check tap misses by 0.2801 (misread dot, not a span to keep).
const misreadDot = `{"w":555,"h":1231,"seen":{"x":[[0.2702702702702703,0.32937542603953646],[0.6126126126126126,0.6717711912943872]],"y":[[0.22745735174654752,0.23166268956845204],[0.5523964256701869,0.5565905271098288]]},"quality":0.2801468956350285,"aspect":0.4621309370988447,"moves":"axis"}`

func TestMisreadDotOnANormalSpanFails(t *testing.T) {
	if RejectAbove != 0.06 {
		t.Fatalf("RejectAbove = %v, want 0.06", RejectAbove)
	}
	err := AssessSaved([]byte(misreadDot))
	if err == nil {
		t.Fatal("accepted a normal span whose check missed by 0.2801")
	}
	if !strings.Contains(err.Error(), "0.06") || !strings.Contains(err.Error(), "0.059") {
		t.Fatalf("err %v", err)
	}
	// The span matches the frame; only the check miss rejects it.
	raw := strings.Replace(misreadDot, `,"quality":0.2801468956350285`, "", 1)
	var kept saved
	if json.Unmarshal([]byte(raw), &kept) != nil {
		t.Fatal("strip quality")
	}
	if err := Assess(sampleFrom(kept)); err != nil {
		t.Fatalf("span 555x1231 is not distorted, got %v", err)
	}
}

func TestDistortedSpanFailsEvenWhenTheCheckLooksSmall(t *testing.T) {
	const calErr = 0.04
	if calErr > RejectAbove {
		t.Fatal("sample check error must be below RejectAbove")
	}
	x := [][2]float64{{150.0 / 643, 0.366}, {340.0 / 643, 0.662}}
	y := [][2]float64{{280.0 / 1160, 0.226}, {680.0 / 1160, 0.571}}
	err := Assess(Sample{W: 643, H: 1160, Aspect: 0.4621309370988447, SeenX: x, SeenY: y, CalErr: ptr(calErr)})
	if err == nil || !strings.Contains(err.Error(), "distorted") {
		t.Fatalf("err %v", err)
	}
	if math.Abs(meanBias(x)-0.133) > 0.005 {
		t.Fatalf("x bias %v", meanBias(x))
	}
}

func TestRealCornerOffsetOnANormalSpanIsKept(t *testing.T) {
	x := [][2]float64{{150.0 / 557, 0.363}, {340.0 / 557, 0.705}}
	y := [][2]float64{{280.0 / 1230, 0.227}, {680.0 / 1230, 0.552}}
	if math.Abs(meanBias(x)-0.094) > 0.01 {
		t.Fatalf("x bias %v", meanBias(x))
	}
	if err := Assess(Sample{W: 557, H: 1230, Aspect: 0.4621309370988447, SeenX: x, SeenY: y, CalErr: ptr(0.02)}); err != nil {
		t.Fatal(err)
	}
}

func TestCalibrationRejectsADistortedSpanBeforeSaving(t *testing.T) {
	d := &fakeDevice{}
	p := newPointer(t, d, &scaledScreen{d: d, sw: 643, sh: 1160})
	if err := p.FinishCalibration(0.5, 0.25); err != nil {
		t.Fatal(err)
	}
	prev := append([]byte(nil), p.Snapshot()...)
	err := p.Calibrate(context.Background())
	if err == nil || !strings.Contains(err.Error(), "distorted") {
		t.Fatalf("err %v", err)
	}
	if string(p.Snapshot()) != string(prev) || p.Span == nil || p.Span.W != 400 {
		t.Fatalf("replaced a good calibration: span %+v file %s", p.Span, p.Snapshot())
	}
}

func TestLoadIgnoresDistortedSavedSpan(t *testing.T) {
	dir := t.TempDir()
	distorted := filepath.Join(dir, "distorted.json")
	if err := os.WriteFile(distorted, []byte(`{"w":643,"h":1160,"aspect":0.462,"moves":"axis"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	p := New(&fakeDevice{}, nil, distorted)
	if p.Calibrated() {
		t.Fatalf("loaded distorted saved span: %+v", p.Span)
	}

	// A valid span with a high check miss still loads so Stale() can explain and trigger recalibration.
	stale := filepath.Join(dir, "stale.json")
	if err := os.WriteFile(stale, []byte(misreadDot), 0o600); err != nil {
		t.Fatal(err)
	}
	p2 := New(&fakeDevice{}, nil, stale)
	if !p2.Calibrated() || p2.Stale() == "" {
		t.Fatalf("expected stale normal span to load and report Stale(), got calibrated=%v stale=%q", p2.Calibrated(), p2.Stale())
	}
}

// scaledScreen draws the pointer with a span that does not match the frame.
type scaledScreen struct {
	d      *fakeDevice
	sw, sh float64
}

func (s *scaledScreen) Live() bool { return true }

func (s *scaledScreen) Frame() image.Image {
	s.d.mu.Lock()
	x, y := s.d.x, s.d.y
	s.d.mu.Unlock()
	return frame((0.02+float64(x)/s.sw)*W, (0.02+float64(y)/s.sh)*H)
}

func (s *scaledScreen) Settled(context.Context, time.Duration, time.Duration, time.Duration) {}

func (s *scaledScreen) Fresh(context.Context, time.Time, time.Duration) image.Image {
	return s.Frame()
}

func ptr(v float64) *float64 { return &v }
