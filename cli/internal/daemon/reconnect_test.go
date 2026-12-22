package daemon

import (
	"bytes"
	"context"
	"encoding/binary"
	"image"
	"os/exec"
	"testing"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/video"
)

func attachVideo(t *testing.T, c *Conn, via string) *proto.Session {
	t.Helper()
	l := fakeBoard().Connect()
	id := make([]byte, 16)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	k, _, err := proto.Pair(ctx, l, id)
	if err != nil {
		t.Fatal(err)
	}
	s, err := proto.Hello(ctx, l, id, func([]byte) []byte { return k })
	if err != nil {
		t.Fatal(err)
	}
	if err := c.attach(s, via, l); err != nil {
		t.Fatal(err)
	}
	return s
}

func TestDetachDiscardsVideo(t *testing.T) {
	c := newConn("test", "test", "")
	s := attachVideo(t, c, "ble")
	old := c.epoch
	c.onSessionStatus(s, []byte(`{"up":60000}`))
	c.config = []byte{1}
	c.gop = []video.AU{{TS: 60000}}
	c.lastTS, c.inStep = 60000, true
	f := video.Frame{Img: image.NewRGBA(image.Rect(0, 0, 2, 2)), TS: 60000}
	c.onFrame(old, f)
	c.detach(s, proto.ErrSession)
	c.onFrame(old, f)
	c.onSessionStatus(s, []byte(`{"up":70000}`))
	if c.Frame() != nil || c.offset != nil || c.inStep || c.lastTS != 0 || c.config != nil || c.gop != nil || !c.captured.IsZero() || !c.updated.IsZero() || !c.changed.IsZero() {
		t.Fatal("previous session survived detach")
	}
}

func TestRebootAcceptsEarlierIDRAndLiveHandoffKeepsDecoder(t *testing.T) {
	ff, err := video.FFmpeg()
	if err != nil {
		t.Skip(err)
	}
	c := newConn("test", "test", ff)
	defer c.close()
	feed := func(s *proto.Session, ts uint32, color string) image.Image {
		t.Helper()
		raw, err := exec.Command(ff, "-loglevel", "error", "-f", "lavfi", "-i", "color="+color+":size=160x320", "-frames:v", "1", "-c:v", "libx264", "-profile:v", "baseline", "-f", "h264", "-").Output()
		if err != nil {
			t.Skipf("libx264 unavailable: %v", err)
		}
		cut := bytes.Index(raw, []byte{0, 0, 1, 0x65})
		if cut < 1 {
			t.Fatal("missing IDR")
		}
		for i, data := range [][]byte{raw[:cut], raw[cut:]} {
			chunk := make([]byte, 7)
			chunk[0] = byte(i)
			chunk[2] = video.Start | video.End | []byte{video.Config, video.IDR}[i]
			binary.LittleEndian.PutUint32(chunk[3:], ts)
			c.onVideo(s, append(chunk, data...), false)
		}
		img := c.Fresh(context.Background(), time.Time{}, 3*time.Second)
		if img == nil || c.resumePoint() != ts {
			t.Fatalf("no fresh frame at %d", ts)
		}
		return img
	}
	first := attachVideo(t, c, "ble")
	before := feed(first, 60000, "red")
	wifi := attachVideo(t, c, "wifi")
	c.detach(first, proto.ErrSession)
	if c.Frame() != before || c.resumePoint() != 60000 {
		t.Fatal("lost live decoder on handoff")
	}
	c.detach(wifi, proto.ErrSession)
	if c.Frame() != nil || c.resumePoint() != 0 {
		t.Fatal("stale picture after disconnect")
	}
	after := feed(attachVideo(t, c, "ble"), 100, "blue")
	if hashImage(before) == hashImage(after) {
		t.Fatal("old picture returned after reboot")
	}
}
