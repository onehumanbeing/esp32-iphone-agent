package daemon

import (
	"context"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"image"
	"log"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/pointer"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/video"
)

// Conn is one board: its current session (reconnected on demand), status, latest frame and pointer.
type Conn struct {
	ID   string // board id, 12 hex
	Name string

	mu       sync.Mutex
	swap     sync.RWMutex // Send holds it shared across a write, attach exclusively: no frame on a replaced session
	sess     *proto.Session
	via      string        // the session's link: "ble" or "wifi"
	quit     chan struct{} // stops the session's reader (a BLE session moved to Wi-Fi keeps its link)
	bleLink  proto.Link    // the BLE link, kept while the session runs over Wi-Fi: the way back
	links    int
	nextID   int
	pending  map[string]chan string
	status   map[string]any
	statusAt time.Time
	// When the board last got a frame from AirPlay, from the latest status's vage (#192). Zero: unknown (that
	// status had no vage: older firmware leaves it out of the compact status; or no frame yet).
	airplayAt time.Time
	lastMove  time.Time // the last pointer move sent (move, home): it changes the mirrored screen

	re        *video.Reassembler
	dec       *video.Decoder
	epoch     uint64    // callbacks from a previous decoder cannot publish into this stream
	inStep    bool      // dec has every AU up to lastTS: a new session or a gap goes on from there (`stream on at`)
	lastTS    uint32    // board ms of the last AU dec got
	gaps      int       // re.Gaps when the stream was last in order
	gapAt     time.Time // when units went missing and nothing went on from lastTS yet (zero: in order)
	askedAt   time.Time // the last `stream on at` sent after a gap
	ffmpeg    string
	frame     image.Image
	frameHash uint64
	captured  time.Time  // when the board got the shown frame (local clock)
	updated   time.Time  // when it was decoded here
	changed   time.Time  // when the shown image last differed from the one before
	offset    *int64     // local ms − board ms, the smallest seen (≈ the link latency)
	config    []byte     // last SPS/PPS, for screencapture
	gop       []video.AU // AUs since the last IDR, so a new screencapture starts at once
	subs      map[chan video.AU]bool
	frameSubs map[chan image.Image]bool
	wake      chan struct{} // closed and replaced on every new frame

	onApp      func() // the board said the app is using it
	ptr        *pointer.Pointer
	phone      string // the phone ptr's calibration is for (status src); "": not known when it was loaded
	pace       int    // the board's move pacing ("pace"), asked once a calibration is in use; 0: not known
	paceAsked  bool
	lastAction time.Time
	lastShot   time.Time

	keyMu   sync.Mutex // held across the gap and the send of key/type commands
	lastKey time.Time  // when the board acknowledged the last one

	wifi *wifiLink // moves the session to the board's Wi-Fi and back (wifi.go); nil: BLE only

	hear      *hearing    // phone audio transcribed here (listen.go); nil: never
	rawWanted func() bool // ask each session for the raw audio

	share      *phoneLink // the Android app's screen share (android.go); nil: not connected
	shareWhy   string     // why the last one ended, as the app said
	shareMode  string     // the phone's pointer as the app last said: "abs" (pen) or "mouse"
	shareUsed  time.Time  // last command that touched this device's screen or input
	shareFresh bool       // the current Android share session has delivered at least one frame
	shareDial  sync.Mutex // one dial or idle close at a time
}

// KeyGap separates key and type commands: sent back to back, iOS dropped a backspace (2026-10-21).
const KeyGap = 80 * time.Millisecond

func newConn(id, name, ffmpeg string) *Conn {
	return &Conn{ID: id, Name: name, ffmpeg: ffmpeg, pending: map[string]chan string{}, status: map[string]any{},
		subs: map[chan video.AU]bool{}, frameSubs: map[chan image.Image]bool{}, wake: make(chan struct{})}
}

func (c *Conn) connected() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.sess != nil
}

// attach takes over a fresh session on link l (via "ble" or "wifi") and turns on the CLI's own video stream.
// The session it replaces stops: a BLE one keeps its link as the way back, a Wi-Fi one is closed.
func (c *Conn) attach(s *proto.Session, via string, l proto.Link) error {
	c.swap.Lock()
	defer c.swap.Unlock()
	c.mu.Lock()
	old, oldVia := c.sess, c.via
	if c.quit != nil {
		close(c.quit)
	}
	quit := make(chan struct{})
	c.sess, c.via, c.quit, c.links = s, via, quit, c.links+1
	if via == "ble" { // maybe a rebooted board, with new firmware: ask its pacing again
		c.pace, c.paceAsked = 0, false
	}
	if via == "ble" {
		if c.bleLink != nil && c.bleLink != l {
			c.bleLink.Close()
		}
		c.bleLink = l
	}
	// The decoder stays: start() asks the board to go on from its last AU, and whatever the board sends again
	// (a firmware without `stream on at` starts over from the GOP) is dropped by timestamp in onVideo.
	c.re, c.gaps, c.gapAt = video.NewReassembler(), 0, time.Time{}
	c.mu.Unlock() // pending commands stay: the board sends their replies on the new session
	if old != nil && oldVia == "wifi" {
		old.Close()
	}
	go c.read(s, quit)
	return nil
}

// start turns on the CLI's video stream on a fresh session; also the client's proof of K (the board sends
// nothing before it), so the board moves the session to this link now.
// It goes on from the decoder's last AU: after the GOP fills, starting over from its IDR is no longer possible.
func (c *Conn) start() error {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_, err := c.Send(ctx, "stream on at "+strconv.FormatUint(uint64(c.resumePoint()), 10))
	if err != nil && strings.HasPrefix(err.Error(), "usage") { // a firmware without `stream on at`
		_, err = c.Send(ctx, "stream on")
	}
	if err == nil && c.rawWanted != nil && c.rawWanted() && c.Via() == "wifi" {
		c.Send(ctx, "listen raw on") // the board forgets it with every session
	}
	return err
}

// resumePoint is the board timestamp the decoder is in step up to, 0 if it has nothing to go on from.
func (c *Conn) resumePoint() uint32 {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.dec == nil || !c.inStep {
		return 0
	}
	return c.lastTS
}

// askResume asks the board to go on from the decoder's last AU (or over from the IDR) after units went missing and
// none of them came again: a board that retries a failed send by itself (VF_RESUME) needs no asking. Holds mu.
func (c *Conn) askResume(now time.Time) {
	if c.gapAt.IsZero() || now.Sub(c.gapAt) < time.Second || now.Sub(c.askedAt) < 2*time.Second {
		return
	}
	c.askedAt = now
	ts := uint32(0)
	if c.dec != nil && c.inStep {
		ts = c.lastTS
	}
	go func() { // after mu is released
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		c.Send(ctx, "stream on at "+strconv.FormatUint(uint64(ts), 10))
	}()
}

func (c *Conn) detach(s *proto.Session, why error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.sess != s {
		return
	}
	s.Close()
	if c.via == "ble" {
		c.bleLink = nil
	} else if c.wifi != nil && c.bleLink != nil {
		go c.wifi.fallBack(c, c.bleLink) // after mu is released
	}
	c.sess = nil
	for id, ch := range c.pending {
		close(ch)
		delete(c.pending, id)
	}
	if c.share == nil { // Android screen sharing has its own connection
		c.resetVideo()
	}
	log.Printf("%s: session ended: %v", c.ID, why)
}

// resetVideo discards the decoder's timeline, including the displayed frame. A new board
// clock may start at zero. A live link handoff keeps the decoder and skips this reset.
// Caller holds mu.
func (c *Conn) resetVideo() {
	if c.dec != nil {
		c.dec.Close()
		c.dec = nil
	}
	c.epoch++
	c.inStep, c.lastTS, c.offset = false, 0, nil
	c.config, c.gop = nil, nil
	c.re, c.gaps = video.NewReassembler(), 0
	c.gapAt, c.askedAt = time.Time{}, time.Time{}
	c.frame, c.frameHash = nil, 0
	c.captured, c.updated, c.changed = time.Time{}, time.Time{}, time.Time{}
	c.airplayAt, c.lastMove = time.Time{}, time.Time{}
}

func (c *Conn) close() {
	if c.wifi != nil {
		c.wifi.stop()
	}
	c.closePhone()
	c.mu.Lock()
	s, bl := c.sess, c.bleLink
	c.bleLink = nil
	c.mu.Unlock()
	if s != nil {
		c.detach(s, errors.New("closed"))
	}
	if bl != nil {
		bl.Close()
	}
}

// Via is the current session's link ("ble", "wifi"), "" without one.
func (c *Conn) Via() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.sess == nil {
		return ""
	}
	return c.via
}

func (c *Conn) read(s *proto.Session, quit chan struct{}) {
	for {
		var f []byte
		var open bool
		select {
		case <-quit:
			return
		case f, open = <-s.Recv():
		}
		if !open {
			break
		}
		m, ok, err := s.Decode(f)
		if err != nil {
			c.detach(s, err)
			return
		}
		if !ok {
			continue
		}
		switch m.Kind {
		case 'r':
			id, rest, _ := strings.Cut(string(m.Data), " ")
			c.mu.Lock()
			if ch := c.pending[id]; ch != nil {
				ch <- rest
				delete(c.pending, id)
			}
			c.mu.Unlock()
		case 's':
			c.onSessionStatus(s, m.Data)
		case 'v':
			c.onVideo(s, m.Data, m.Gap)
		case 'a':
			c.onAudio(m.Data, m.Gap)
		}
	}
	c.detach(s, proto.ErrSession)
}

// Send runs one command and returns the reply after "ok"; an "err" reply is an error.
func (c *Conn) Send(ctx context.Context, line string) (string, error) {
	c.mu.Lock()
	s := c.sess
	if s == nil {
		c.mu.Unlock()
		return "", proto.ErrSession
	}
	c.nextID++
	id := strconv.Itoa(c.nextID)
	ch := make(chan string, 1)
	c.pending[id] = ch
	c.mu.Unlock()
	c.swap.RLock() // the session may have moved to another link since: send on the current one
	c.mu.Lock()
	if c.sess != nil {
		s = c.sess
	}
	c.mu.Unlock()
	err := s.Send(id + " " + line)
	c.swap.RUnlock()
	if err != nil {
		c.detach(s, err)
		return "", err
	}
	select {
	case <-ctx.Done():
		c.mu.Lock()
		delete(c.pending, id)
		c.mu.Unlock()
		return "", fmt.Errorf("%s: no reply from the board", strings.Fields(line)[0])
	case r, ok := <-ch:
		if !ok {
			return "", proto.ErrSession
		}
		if r == "ok" || strings.HasPrefix(r, "ok ") {
			return strings.TrimPrefix(strings.TrimPrefix(r, "ok"), " "), nil
		}
		if strings.HasPrefix(r, "err busy: the app") {
			c.appBusy()
			return "", ErrAppBusy
		}
		return "", errors.New(strings.TrimPrefix(r, "err "))
	}
}

func (c *Conn) appBusy() {
	if c.onApp != nil {
		c.onApp()
	}
}

// onSessionStatus merges a status notify; the compact one only carries a few keys.
func (c *Conn) onSessionStatus(s *proto.Session, b []byte) {
	var m map[string]any
	if json.Unmarshal(b, &m) != nil {
		return
	}
	now := time.Now()
	c.mu.Lock()
	if c.sess != s {
		c.mu.Unlock()
		return
	}
	notify := false
	defer func() {
		c.mu.Unlock()
		if notify {
			c.appBusy()
		}
	}()
	for k, v := range m {
		if sub, ok := v.(map[string]any); ok {
			if old, ok := c.status[k].(map[string]any); ok {
				for sk, sv := range sub {
					old[sk] = sv
				}
				continue
			}
		}
		c.status[k] = v
	}
	c.statusAt = now
	c.airplayAt = time.Time{}
	if vage, ok := m["vage"].(float64); ok && vage > 0 {
		c.airplayAt = now.Add(-time.Duration(vage) * time.Millisecond)
	}
	notify = m["owner"] == "app" || m["busy"] == float64(1)
	if up, ok := m["up"].(float64); ok {
		c.learnClock(now, uint32(up))
	}
	if m["ap"] == "streaming" && m["owner"] != "app" {
		c.askResume(now) // the board sends a status every second: units still missing since a gap
	}
}

// learnClock must hold mu.
func (c *Conn) learnClock(now time.Time, boardMs uint32) {
	off := now.UnixMilli() - int64(boardMs)
	if c.offset == nil || off < *c.offset {
		c.offset = &off
	}
}

func (c *Conn) onVideo(s *proto.Session, chunk []byte, gap bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.sess != s {
		return
	}
	if gap {
		c.re.Lost()
	}
	if len(chunk) >= 7 && chunk[2]&video.Start != 0 {
		c.learnClock(time.Now(), binary.LittleEndian.Uint32(chunk[3:]))
	}
	au := c.re.Feed(chunk)
	if c.re.Gaps != c.gaps && c.gapAt.IsZero() {
		c.gapAt = time.Now()
	}
	if au == nil {
		return
	}
	c.gaps = c.re.Gaps
	// a config unit carries the IDR's timestamp (the simulated board: the same one): it neither counts nor is dropped
	if c.dec != nil && c.inStep && au.Flags&video.Config == 0 && int32(au.TS-c.lastTS) <= 0 {
		return // the decoder has it: sent again after a reconnect or a retried send
	}
	c.gapAt = time.Time{}
	switch {
	case au.Flags&video.Config != 0:
		c.config = au.Data
	case au.Flags&video.IDR != 0:
		c.gop = []video.AU{*au}
	case c.gop != nil && len(c.gop) < 600:
		c.gop = append(c.gop, *au)
	}
	for ch := range c.subs {
		select {
		case ch <- *au:
		default:
		}
	}
	if c.dec == nil && c.ffmpeg != "" && au.Flags&(video.Config|video.IDR) != 0 {
		epoch := c.epoch
		d, err := video.NewDecoder(c.ffmpeg, func(f video.Frame) { c.onFrame(epoch, f) })
		if err != nil {
			log.Printf("%s: decoder: %v", c.ID, err)
			c.ffmpeg = ""
			return
		}
		c.dec = d
		go func() {
			<-d.Done()
			c.mu.Lock()
			defer c.mu.Unlock()
			if c.dec == d {
				log.Printf("%s: decoder stopped (%v); restarting at the next IDR", c.ID, d.Err())
				c.resetVideo()
				c.gapAt = time.Now()
			}
		}()
		if au.Flags&video.Config == 0 && c.config != nil {
			d.Write(video.AU{Flags: video.Config, Data: c.config})
		}
	}
	if c.dec == nil {
		return
	}
	if !c.dec.Write(*au) {
		log.Printf("%s: decoder fell behind or stopped, restarting at the next IDR", c.ID)
		c.resetVideo()
		c.gapAt = time.Now()
		return
	}
	if au.Flags&video.Config == 0 {
		c.lastTS, c.inStep = au.TS, true
	}
}

func hashImage(img image.Image) uint64 {
	h := fnv.New64a()
	if r, ok := img.(*image.RGBA); ok {
		h.Write(r.Pix)
	}
	return h.Sum64()
}

func (c *Conn) onFrame(epoch uint64, f video.Frame) {
	hash := hashImage(f.Img)
	captured := time.Now()
	c.mu.Lock()
	defer c.mu.Unlock()
	if epoch != c.epoch {
		return
	}
	if c.offset != nil && f.TS != 0 {
		captured = time.UnixMilli(int64(f.TS) + *c.offset)
	}
	c.publishFrame(f.Img, captured, hash)
}

// setFrame shows a picture from the Android app's independent connection.
func (c *Conn) setFrame(img image.Image, captured time.Time) {
	hash := hashImage(img)
	c.mu.Lock()
	defer c.mu.Unlock()
	c.shareFresh = true
	c.publishFrame(img, captured, hash)
}

// publishFrame updates the visible picture and its timestamps together. Caller holds mu.
func (c *Conn) publishFrame(img image.Image, captured time.Time, hash uint64) {
	now := time.Now()
	c.updated, c.captured = now, captured
	if hash != c.frameHash || c.frame == nil {
		c.changed = now
	}
	c.frame, c.frameHash = img, hash
	for ch := range c.frameSubs {
		select {
		case ch <- img:
		default:
		}
	}
	close(c.wake)
	c.wake = make(chan struct{})
}

// Status returns a copy of the merged status and its age.
func (c *Conn) Status() (map[string]any, time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := map[string]any{}
	for k, v := range c.status {
		if sub, ok := v.(map[string]any); ok { // copied: onStatus merges into it
			cp := map[string]any{}
			for sk, sv := range sub {
				cp[sk] = sv
			}
			v = cp
		}
		out[k] = v
	}
	if c.statusAt.IsZero() {
		return out, -1
	}
	return out, time.Since(c.statusAt)
}

// StallAfter: a pointer move this old with no frame from AirPlay since means the sender stalled (the app's rule,
// AppPresence.airplayStalled). The moving pointer changes the screen, so a still screen is no excuse.
const StallAfter = 4 * time.Second

// stalled reports a video stall since a pointer move at t: the board's last frame from AirPlay (and ours) is older
// than t, and t is StallAfter ago. Unknown (old firmware without vage, no status yet): not stalled.
func (c *Conn) stalled(t time.Time) (time.Duration, bool) {
	if c.android() { // the app sends a frame when the screen changes, and says so when it didn't
		return 0, false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if t.IsZero() || c.airplayAt.IsZero() || time.Since(t) < StallAfter || c.status["ap"] != "streaming" ||
		!c.airplayAt.Before(t) || c.captured.After(t) {
		return 0, false
	}
	return time.Since(c.airplayAt), true
}

// stalledNow: stalled since the last pointer move.
func (c *Conn) stalledNow() (time.Duration, bool) {
	c.mu.Lock()
	t := c.lastMove
	c.mu.Unlock()
	return c.stalled(t)
}

// Screen (pointer.Screen).

func (c *Conn) Live() bool {
	if c.android() {
		return c.phoneUp() && c.Frame() != nil
	}
	st, _ := c.Status()
	return st["ap"] == "streaming" && c.Frame() != nil
}

func (c *Conn) Frame() image.Image {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.frame
}

func (c *Conn) times() (captured, updated, changed time.Time, wake chan struct{}) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.captured, c.updated, c.changed, c.wake
}

// Settled waits until the screen stops changing. AirPlay keeps sending frames of a still screen, so this
// watches when the image last changed; a gap is only "quiet" once it also covers the last frame's lag.
func (c *Conn) Settled(ctx context.Context, quiet, least, most time.Duration) {
	start := time.Now()
	if sleepCtx(ctx, least) != nil {
		return
	}
	for time.Since(start) < most {
		captured, updated, changed, _ := c.times()
		lag := min(max(updated.Sub(captured), 0), time.Second)
		if time.Since(changed) >= quiet+lag {
			return
		}
		if sleepCtx(ctx, 100*time.Millisecond) != nil {
			return
		}
	}
}

// Fresh returns the first frame captured after since, nil if none in time.
func (c *Conn) Fresh(ctx context.Context, since time.Time, timeout time.Duration) image.Image {
	deadline := time.NewTimer(timeout)
	defer deadline.Stop()
	for {
		captured, _, _, wake := c.times()
		if captured.After(since) {
			return c.Frame()
		}
		select {
		case <-ctx.Done():
			return nil
		case <-deadline.C:
			return nil
		case <-wake:
		}
	}
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

// Device (pointer.Device).

func (c *Conn) Links() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.links
}

type device struct{ c *Conn }

func (d device) Send(ctx context.Context, line string) error {
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	if strings.HasPrefix(line, "key ") || strings.HasPrefix(line, "type ") {
		d.c.keyMu.Lock()
		defer d.c.keyMu.Unlock()
		if err := sleepCtx(ctx, time.Until(d.c.lastKey.Add(KeyGap))); err != nil {
			return err
		}
		defer func() { d.c.lastKey = time.Now() }()
	}
	_, err := d.c.Send(ctx, line)
	if err == nil && (strings.HasPrefix(line, "move ") || line == "home") {
		d.c.mu.Lock()
		d.c.lastMove = time.Now()
		d.c.mu.Unlock()
	}
	return err
}

func (d device) Links() int { return d.c.Links() }

func idHex(b []byte) string { return hex.EncodeToString(b) }
