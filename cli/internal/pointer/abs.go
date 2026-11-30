package pointer

import (
	"context"
	"math"
)

// The Android board's pen (docs/bluetooth-hid.md, "Android target"): `abs X Y` (0-32767 across the screen) puts it
// down there, and press/release/click after it touch there. Android maps it like a touchscreen, in the display's
// natural (portrait) orientation, so a point on the rotated screen is turned back first (the app's Coords.kt).

const (
	AbsMax      = 32767
	AbsGlide    = 400         // per-report step of a swipe's glide (the app's HidCommands.SWIPE_STEP)
	AndroidHome = "cmd+enter" // Meta+Enter; the consumer Home key is refused over Bluetooth HID
)

func (p *Pointer) pen() (int, bool) {
	if p.Pen == nil {
		return 0, false
	}
	return p.Pen()
}

// natural turns a fraction of the screen as it looks (rotated by rot) into one of the natural orientation.
func natural(x, y float64, rot int) (float64, float64) {
	switch rot & 3 {
	case 1:
		return 1 - y, x
	case 2:
		return 1 - x, 1 - y
	case 3:
		return y, 1 - x
	}
	return x, y
}

func absScale(f float64) int { return int(math.Round(math.Min(math.Max(f, 0), 1) * AbsMax)) }

func absX(x, y float64, rot int) int { nx, _ := natural(x, y, rot); return absScale(nx) }
func absY(x, y float64, rot int) int { _, ny := natural(x, y, rot); return absScale(ny) }

func (p *Pointer) penTap(ctx context.Context, x, y float64, rot, count int) error {
	p.Seen, p.Miss = false, 0
	if err := p.send(ctx, "abs %d %d", absX(x, y, rot), absY(x, y, rot)); err != nil {
		return err
	}
	for i := 0; i < max(count, 1); i++ {
		if err := p.send(ctx, "click"); err != nil {
			return err
		}
	}
	return p.Sleep(ctx, TapGap)
}

// penDrag: down at the first point, glide through the rest with the pen pressed, up.
func (p *Pointer) penDrag(ctx context.Context, pts []Point, hold bool, rot int) error {
	if err := p.send(ctx, "abs %d %d", absX(pts[0].X, pts[0].Y, rot), absY(pts[0].X, pts[0].Y, rot)); err != nil {
		return err
	}
	if err := p.send(ctx, "press"); err != nil {
		return err
	}
	err := func() error {
		for _, pt := range pts[1:] {
			if err := p.send(ctx, "abs %d %d %d", absX(pt.X, pt.Y, rot), absY(pt.X, pt.Y, rot), AbsGlide); err != nil {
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
