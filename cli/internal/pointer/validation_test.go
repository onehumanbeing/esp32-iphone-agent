package pointer

import (
	"bytes"
	"context"
	"errors"
	"image"
	"image/color"
	"math"
	"os"
	"testing"
	"time"
)

func TestLowContrastNudge(t *testing.T) {
	draw := func(x int, blink bool) image.Image {
		f := image.NewGray(image.Rect(0, 0, 400, 800))
		for i := range f.Pix {
			f.Pix[i] = 150
		}
		for j := -10; j <= 10; j++ {
			for i := -10; i <= 10; i++ {
				if i*i+j*j <= 100 {
					f.SetGray(x+i, 300+j, color.Gray{Y: 130})
				}
			}
		}
		if blink {
			for y := 450; y < 480; y++ {
				for x := 250; x < 280; x++ {
					f.SetGray(x, y, color.Gray{Y: 10})
				}
			}
		}
		return f
	}
	before, after := draw(160, false), draw(170, true)
	center := Point{0.5, 0.5}
	locate := func(a, b, c image.Image) (Point, bool) { return LocateBack(a, b, c, center, 0.025, center) }
	if p, ok := locate(before, after, before); !ok || math.Abs(p.X-0.4) > 0.01 || math.Abs(p.Y-0.375) > 0.01 {
		t.Fatalf("pointer: %v %v", p, ok)
	}
	if _, ok := locate(after, before, after); ok {
		t.Error("accepted movement in the opposite direction")
	}
	if _, ok := locate(before, after, after); ok {
		t.Error("accepted movement without a return")
	}
	if _, ok := locate(before, draw(160, true), before); ok {
		t.Error("accepted a blinking square")
	}
}

type checkScreen struct {
	*fakeScreen
	mode   string
	missed bool
}

func (s *checkScreen) Frame() image.Image {
	x, y := s.d.x, s.d.y
	if y > 375 {
		switch s.mode {
		case "hidden":
			return frame(-100, -100)
		case "first":
			if y > 480 {
				s.missed = true
				return frame(-100, -100)
			}
		case "off":
			return frame((0.11+float64(x)/410)*W, (0.005+float64(y)/870)*H)
		}
	}
	return s.fakeScreen.Frame()
}

func (s *checkScreen) Fresh(context.Context, time.Time, time.Duration) image.Image {
	if s.d.y > 375 && (s.mode == "gap" || (s.mode == "missing return" && s.d.sent[len(s.d.sent)-1] == "move -12 0")) {
		return nil
	}
	return s.Frame()
}

func TestCalibrationChecksAnotherPatchAndKeepsVerifiedFit(t *testing.T) {
	ctx := context.Background()
	d := &fakeDevice{}
	s := &checkScreen{fakeScreen: &fakeScreen{d}, mode: "first"}
	p := newPointer(t, d, s)
	if err := p.Calibrate(ctx); err != nil {
		t.Fatal(err)
	}
	if !s.missed || p.Quality == nil || *p.Quality > RejectAbove {
		t.Fatal("did not verify on a second patch")
	}
	saved := p.Snapshot()
	for _, tc := range []struct {
		mode string
		want error
	}{{"gap", ErrNoFrame}, {"missing return", ErrNoFrame}, {"hidden", ErrNotFound}, {"off", ErrBadFit}} {
		s.mode = tc.mode
		if err := p.Calibrate(ctx); !errors.Is(err, tc.want) {
			t.Fatalf("%s: %v", tc.mode, err)
		}
		disk, err := os.ReadFile(p.file)
		if err != nil || !bytes.Equal(saved, disk) || !bytes.Equal(saved, p.Snapshot()) || p.pos != nil {
			t.Fatalf("%s replaced the fit or kept a stale position", tc.mode)
		}
	}
}
