package daemon

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/draw"
	"image/jpeg"
	"log"
	"net"
	"os"
	"strings"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
)

// The Android phone's screen (docs/cli-protocol.md, "Android screen"). An Android phone doesn't mirror to the
// board, so the Manina app shares its screen itself: it leaves an offer (its LAN address and a fresh key) on the
// board, this reads it with `heard` over the paired session, connects to the phone and gets a JPEG whenever the
// screen changes. Taps still go through the board.

var errNotSharing = errors.New("the Android phone isn't sharing its screen: in the Manina app open Settings › Board, " +
	"turn on Share screen with the computer and tap Start sharing (Android asks every time), then try again")

const (
	phoneQuiet       = 5 * time.Second // the app sends a tick 4 times a second: a link quiet this long is gone
	phonePing        = 2 * time.Second
	defaultShareIdle = 30 * time.Second // drop an idle Android screen-share TCP link; MediaProjection stays ready
)

// phoneLink is one session with the app.
type phoneLink struct {
	nc     net.Conn
	sess   *proto.ScreenSession
	offset *int64 // local ms − phone ms, the smallest seen
	rot    int    // the screen's rotation in the last frame (Display.getRotation)
}

// android: this board's screen comes from the Android app. ESP32AGENT_SCREEN=airplay|android overrides the board's
// own word (androidStatus).
func (c *Conn) android() bool {
	switch os.Getenv("ESP32AGENT_SCREEN") {
	case "airplay":
		return false
	case "android":
		return true
	}
	st, _ := c.Status()
	return androidStatus(st)
}

// androidStatus: the Android build says "abs":1 in its status. So does an iPhone board on the absolute pointer:
// the standard image switches it as a setting and says which ("ptr"), the old USB-only --abs image does not, but
// its AirPlay source is then the iPhone or iPad itself.
func androidStatus(st map[string]any) bool {
	if num(st["abs"]) != 1 {
		return false
	}
	if _, ok := st["ptr"]; ok {
		return false
	}
	src, _ := st["src"].(string)
	return !strings.HasPrefix(src, "iPhone") && !strings.HasPrefix(src, "iPad") && !strings.HasPrefix(src, "iPod")
}

func (s *Server) shareIdle() time.Duration {
	if s.ShareIdle < 0 {
		return 0
	}
	if s.ShareIdle == 0 {
		return defaultShareIdle
	}
	return s.ShareIdle
}

func (c *Conn) touchShare() {
	c.mu.Lock()
	c.shareUsed = time.Now()
	c.mu.Unlock()
}

func (c *Conn) phoneUp() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.share != nil
}

// pen: taps go to the board's absolute pen (the app's touch mode), with the screen's rotation. The mouse
// fallback (old kernels, the app's mouse mode) is calibrated and aimed like the iPhone's pointer.
func (c *Conn) pen() (int, bool) {
	if !c.android() {
		return 0, false
	}
	if st, _ := c.Status(); num(st["abs"]) != 1 { // forced android on a board without the pen
		return 0, false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	rot := 0
	if c.share != nil {
		rot = c.share.rot
	}
	return rot, c.shareMode != "mouse"
}

// phoneScreen makes sure the app's screen share is connected: the offer from the board, then the phone.
func (s *Server) phoneScreen(ctx context.Context, c *Conn) error {
	c.shareDial.Lock()
	defer c.shareDial.Unlock()
	if c.phoneUp() {
		return nil
	}
	reply, err := c.Send(ctx, "heard")
	if err != nil {
		return err
	}
	c.mu.Lock()
	why := c.shareWhy
	c.mu.Unlock()
	notSharing := errNotSharing
	if why != "" { // the app ended the last session: its offer may still be on the board for a while
		notSharing = fmt.Errorf("%w (the app said: %s)", errNotSharing, why)
	}
	offer, ok := proto.FindOffer(reply)
	if !ok {
		return notSharing
	}
	var last error
	for _, addr := range offer.Addrs {
		if last = s.dialPhone(ctx, c, addr, offer.Key); last == nil {
			return nil
		}
	}
	if why != "" {
		return notSharing
	}
	return fmt.Errorf("can't reach the Android phone's screen share (%v): is this computer on the phone's Wi-Fi?", last)
}

func (s *Server) dialPhone(ctx context.Context, c *Conn, addr string, key []byte) error {
	dctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	nc, err := (&net.Dialer{}).DialContext(dctx, "tcp", addr)
	if err != nil {
		return err
	}
	nc.SetDeadline(time.Now().Add(5 * time.Second))
	hello, _ := json.Marshal(map[string]string{"cli": "esp32agent " + s.Version})
	sess, err := proto.ScreenHello(nc, key, hello)
	if err != nil {
		nc.Close()
		return err
	}
	nc.SetDeadline(time.Time{})
	pl := &phoneLink{nc: nc, sess: sess}
	// The status comes first: the pointer mode must be known before a tap.
	nc.SetReadDeadline(time.Now().Add(phoneQuiet))
	if err := c.onPhone(pl); err != nil {
		nc.Close()
		return err
	}
	c.mu.Lock()
	c.share, c.shareWhy, c.shareUsed, c.shareFresh = pl, "", time.Now(), false
	c.mu.Unlock()
	go c.readPhone(pl)
	go c.pingPhone(pl)
	if idle := s.shareIdle(); idle > 0 {
		go c.watchShareIdle(pl, idle)
	}
	log.Printf("%s: Android screen share connected (%s)", c.ID, addr)
	return nil
}

// onPhone takes one message from the app.
func (c *Conn) onPhone(pl *phoneLink) error {
	kind, body, err := pl.sess.Recv()
	if err != nil {
		return err
	}
	switch kind {
	case proto.ScreenStatus:
		var st struct {
			Pointer string `json:"pointer"`
		}
		if json.Unmarshal(body, &st) == nil && st.Pointer != "" {
			c.mu.Lock()
			c.shareMode = st.Pointer
			c.mu.Unlock()
		}
	case proto.ScreenFrame:
		t, rot, data, ok := proto.ParseFrame(body)
		if !ok {
			return errors.New("bad frame from the phone")
		}
		img, err := jpeg.Decode(bytes.NewReader(data))
		if err != nil {
			return fmt.Errorf("frame from the phone: %w", err)
		}
		rgba := image.NewRGBA(img.Bounds()) // what the decoder gives too: hashing and vision expect it
		draw.Draw(rgba, rgba.Bounds(), img, img.Bounds().Min, draw.Src)
		captured := pl.local(t)
		c.mu.Lock()
		pl.rot = int(rot & 3)
		c.mu.Unlock()
		c.setFrame(rgba, captured)
	case proto.ScreenTick:
		if len(body) >= 8 {
			c.tick(pl.local(binary.LittleEndian.Uint64(body)))
		}
	case proto.ScreenEnd:
		return phoneEnded(body)
	}
	return nil
}

type phoneEnded string

func (e phoneEnded) Error() string { return string(e) }

// local turns phone ms into this computer's clock (the offset is learned from the ticks, sent as they are made).
func (pl *phoneLink) local(t uint64) time.Time {
	now := time.Now()
	off := now.UnixMilli() - int64(t)
	if pl.offset == nil || off < *pl.offset {
		pl.offset = &off
	}
	at := time.UnixMilli(int64(t) + *pl.offset)
	if at.After(now) {
		return now
	}
	return at
}

// tick: the screen still showed the last frame at captured.
func (c *Conn) tick(captured time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.frame == nil || !captured.After(c.captured) {
		return
	}
	c.captured, c.updated = captured, time.Now()
	close(c.wake)
	c.wake = make(chan struct{})
}

func (c *Conn) readPhone(pl *phoneLink) {
	var err error
	for err == nil {
		pl.nc.SetReadDeadline(time.Now().Add(phoneQuiet))
		err = c.onPhone(pl)
	}
	pl.nc.Close()
	why := ""
	var ended phoneEnded
	if errors.As(err, &ended) {
		why = string(ended)
	}
	c.mu.Lock()
	if c.share == pl {
		c.share, c.shareWhy, c.shareFresh = nil, why, false
	}
	c.mu.Unlock()
	log.Printf("%s: Android screen share ended: %v", c.ID, err)
}

// watchShareIdle closes this device's Android screen-share TCP link after idle with no requests or live
// screencapture subscribers. The app keeps MediaProjection alive and leaves its offer on the board, so the
// next screenshot reconnects without a new consent dialog.
func (c *Conn) watchShareIdle(pl *phoneLink, idle time.Duration) {
	timer := time.NewTimer(idle)
	defer timer.Stop()
	for {
		<-timer.C
		c.mu.Lock()
		if c.share != pl {
			c.mu.Unlock()
			return
		}
		wait := idle - time.Since(c.shareUsed)
		streaming := len(c.frameSubs) > 0
		c.mu.Unlock()
		if streaming {
			timer.Reset(idle)
			continue
		}
		if wait > 0 {
			timer.Reset(wait)
			continue
		}
		if c.closeShareIf(pl, idle) {
			log.Printf("%s: Android screen share closed after %v idle", c.ID, idle)
			return
		}
		timer.Reset(idle)
	}
}

func (c *Conn) closeShareIf(pl *phoneLink, idle time.Duration) bool {
	c.shareDial.Lock()
	defer c.shareDial.Unlock()
	c.mu.Lock()
	if c.share != pl || len(c.frameSubs) > 0 || time.Since(c.shareUsed) < idle {
		c.mu.Unlock()
		return false
	}
	c.share, c.shareFresh = nil, false
	c.mu.Unlock()
	pl.nc.Close()
	return true
}

func (c *Conn) waitShareFrame(ctx context.Context, timeout time.Duration) bool {
	deadline := time.NewTimer(timeout)
	defer deadline.Stop()
	for {
		c.mu.Lock()
		ready := c.shareFresh && c.frame != nil
		wake := c.wake
		c.mu.Unlock()
		if ready {
			return true
		}
		select {
		case <-ctx.Done():
			return false
		case <-deadline.C:
			return false
		case <-wake:
		}
	}
}

func (c *Conn) pingPhone(pl *phoneLink) {
	t := time.NewTicker(phonePing)
	defer t.Stop()
	for range t.C {
		if pl.sess.Send(proto.ScreenPing, nil) != nil {
			pl.nc.Close()
			return
		}
		c.mu.Lock()
		gone := c.share != pl
		c.mu.Unlock()
		if gone {
			return
		}
	}
}

func (c *Conn) closePhone() {
	c.mu.Lock()
	pl := c.share
	c.share, c.shareFresh = nil, false
	c.mu.Unlock()
	if pl != nil {
		pl.nc.Close()
	}
}

// phoneState is videoState for an Android board: nil once the app's frames come.
func (s *Server) phoneState(ctx context.Context, c *Conn) error {
	c.touchShare()
	if err := s.phoneScreen(ctx, c); err != nil {
		if errors.Is(err, ErrAppBusy) { // the board refused `heard`: the app drives the phone
			return errors.New("busy: the Manina app on the phone is using the board; try again when its task is done")
		}
		return err
	}
	if !c.waitShareFrame(ctx, 5*time.Second) {
		return errors.New("no frame from the Android phone yet; try again")
	}
	return nil
}
