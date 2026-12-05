package pointer

import (
	"encoding/json"
	"fmt"
	"math"
)

// spanAspectSlack is how far span width/height may sit from the frame's
// width/height. One mouse unit scales similarly on both axes, so a real span
// matches the frame's aspect. A distorted span (e.g. 643x1160 on a 0.462 frame,
// 0.092 off) can pass a center check tap and still miss taps near the edges.
const spanAspectSlack = 0.06

// Sample is one calibration fit: the span, the frame aspect, the sightings
// (aimed fraction, seen fraction) per axis, and the check-tap miss when known.
type Sample struct {
	W, H   int
	Aspect float64
	SeenX  [][2]float64
	SeenY  [][2]float64
	CalErr *float64
}

// Assess rejects a fit that must not be kept.
//
// A constant axis offset by itself is the rounded corner home does not reach
// and Origin/Fix correct it. A normal span is still rejected when the check tap
// misses by more than RejectAbove: the sightings were not the pointer. A span
// whose aspect does not match the frame is rejected even when the check miss
// looks small.
func Assess(s Sample) error {
	if s.W <= 0 || s.H <= 0 {
		return fmt.Errorf("calibration: span %d x %d is not usable", s.W, s.H)
	}
	frame := s.Aspect
	if frame <= 0 {
		frame = 9 / 19.5
	}
	got := float64(s.W) / float64(s.H)
	if math.Abs(got-frame) > spanAspectSlack {
		return fmt.Errorf("calibration: span %d x %d is distorted (aspect %.3f, frame %.3f)", s.W, s.H, got, frame)
	}
	if s.CalErr != nil && *s.CalErr > RejectAbove {
		return fmt.Errorf("calibration: check miss %.4f is over %.2f (constant x bias %+.3f, y bias %+.3f)",
			*s.CalErr, RejectAbove, meanBias(s.SeenX), meanBias(s.SeenY))
	}
	return nil
}

// meanBias is the mean of seen-aimed. A steady value is a corner offset; the
// check tap is what shows the sightings were not the pointer.
func meanBias(pts [][2]float64) float64 {
	if len(pts) == 0 {
		return 0
	}
	s := 0.0
	for _, p := range pts {
		s += p[1] - p[0]
	}
	return s / float64(len(pts))
}

// AssessSaved reads a calibration file and applies Assess.
func AssessSaved(raw []byte) error {
	var s saved
	if err := json.Unmarshal(raw, &s); err != nil {
		return err
	}
	return Assess(sampleFrom(s))
}

func sampleFrom(s saved) Sample {
	out := Sample{W: s.W, H: s.H}
	if s.Aspect != nil {
		out.Aspect = *s.Aspect
	}
	if s.Quality != nil {
		q := *s.Quality
		out.CalErr = &q
	}
	out.SeenX = pairs(s.Seen["x"])
	out.SeenY = pairs(s.Seen["y"])
	return out
}

func pairs(in [][]float64) [][2]float64 {
	out := make([][2]float64, 0, len(in))
	for _, v := range in {
		if len(v) == 2 {
			out = append(out, [2]float64{v[0], v[1]})
		}
	}
	return out
}
