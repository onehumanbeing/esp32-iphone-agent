package pointer

import (
	"context"
	"strings"
	"testing"
	"time"
)

func TestPen(t *testing.T) {
	d := &fakeDevice{}
	p := New(d, nil, "")
	p.Sleep = func(context.Context, time.Duration) error { return nil }
	rot := 0
	p.Pen = func() (int, bool) { return rot, true }
	p.Android = func() bool { return true }
	if !p.Calibrated() || p.Stale() != "" {
		t.Fatal("the pen needs no calibration")
	}
	ctx := context.Background()
	p.Tap(ctx, 0.25, 0.5, true, true, 2)
	rot = 1 // landscape: the screen's top-left is the natural bottom-left
	p.Tap(ctx, 0, 0, false, false, 1)
	rot = 0
	p.LongPress(ctx, 1, 1, time.Second)
	p.GoHome(ctx)
	got := strings.Join(d.sent, ",")
	want := "abs 8192 16384,click,click,abs 32767 0,click,abs 32767 32767,press,release,key cmd+enter"
	if got != want {
		t.Fatalf("got  %s\nwant %s", got, want)
	}
}
