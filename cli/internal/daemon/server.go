// Package daemon holds the BLE sessions: the first CLI command starts `esp32agent daemon`, and every command
// reaches it over a unix socket in the config dir. It exits after 10 minutes without requests.
package daemon

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/ble"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/config"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/history"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/proto"
	"github.com/onehumanbeing/esp32-iphone-agent/cli/internal/video"
)

// MacroStep is one command inside a daemon-side macro batch.
type MacroStep struct {
	Cmd     string    `json:"cmd"`
	Pts     []float64 `json:"pts,omitempty"`
	Text    string    `json:"text,omitempty"`
	Ms      int       `json:"ms,omitempty"`
	Format  string    `json:"format,omitempty"`
	Quality int       `json:"quality,omitempty"`
	Scale   float64   `json:"scale,omitempty"`
	MaxSize int       `json:"max_size,omitempty"`
	Aim     bool      `json:"aim,omitempty"`
	Strict  bool      `json:"strict,omitempty"`
	Flick   bool      `json:"flick,omitempty"`
	Pick    bool      `json:"pick,omitempty"`
	Count   int       `json:"count,omitempty"`
	Fast    bool      `json:"fast,omitempty"`
	WaitMs  int       `json:"wait_ms,omitempty"` // alias for ms when cmd == "wait"
}

// Request is one command from the CLI.
type Request struct {
	Cmd     string      `json:"cmd"`
	Device  string      `json:"device,omitempty"`
	Pts     []float64   `json:"pts,omitempty"` // screenshot pixel coordinates
	Text    string      `json:"text,omitempty"`
	Ms      int         `json:"ms,omitempty"`
	Format  string      `json:"format,omitempty"`
	Quality int         `json:"quality,omitempty"`
	Scale   float64     `json:"scale,omitempty"`
	MaxSize int         `json:"max_size,omitempty"`
	Aim     bool        `json:"aim,omitempty"`
	Strict  bool        `json:"strict,omitempty"` // with Aim: no tap when the pointer isn't seen
	Flick   bool        `json:"flick,omitempty"`  // swipe: let go while moving (system gestures), not rest at the end
	Pick    bool        `json:"pick,omitempty"`   // text with Chinese: leave the last piece composing for a candidate tap
	Count   int         `json:"count,omitempty"`  // taps in a row at one point (2: double tap)
	Fast    bool        `json:"fast,omitempty"`   // Android screenshot: skip post-action settle wait
	Steps   []MacroStep `json:"steps,omitempty"`  // macro: run multiple commands in one daemon round trip
}

// Response is the CLI's JSON output, as mobilecli's: {"status":"ok","data":…} or {"status":"error","error":"…"}.
type Response struct {
	Status string `json:"status"`
	Data   any    `json:"data,omitempty"`
	Error  string `json:"error,omitempty"`
}

func ok(data any) Response    { return Response{Status: "ok", Data: data} }
func fail(err error) Response { return Response{Status: "error", Error: err.Error()} }

type Server struct {
	Transport ble.Transport
	Config    *config.Config
	Dir       string
	Version   string
	Idle      time.Duration // exit after this long without requests (0 = never)
	ShareIdle time.Duration // close an idle Android screen-share link after this long (0 = defaultShareIdle, <0 = never)
	ScanTime  time.Duration
	DialWiFi  func(ctx context.Context, ip string) (proto.Link, error) // the board's Wi-Fi link; nil: ble.DialWiFi
	WiFiCheck time.Duration                                            // how often to try it (0: 2 s)

	mu     sync.Mutex
	conns  map[string]*Conn
	last   time.Time
	active int
	linkMu sync.Mutex // one scan or connect at a time
	appAt  time.Time  // the board last said the app is using it (it then drops us)
	stop   chan struct{}
	once   sync.Once
	hist   *history.Recorder
}

func (s *Server) stopCh() chan struct{} {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.stop == nil {
		s.stop = make(chan struct{})
	}
	return s.stop
}

func (s *Server) Serve(l net.Listener) error {
	return s.ServeContext(context.Background(), l)
}

// ServeContext serves until Stop() is called or ctx is canceled, closing all
// active BLE/Wi-Fi sessions cleanly before returning.
func (s *Server) ServeContext(ctx context.Context, l net.Listener) error {
	stop := s.stopCh()
	s.mu.Lock()
	s.conns, s.last = map[string]*Conn{}, time.Now()
	s.mu.Unlock()
	if s.ScanTime == 0 {
		s.ScanTime = 4 * time.Second
	}
	if ctx != nil && ctx.Done() != nil {
		go func() {
			select {
			case <-ctx.Done():
				s.Stop()
			case <-stop:
			}
		}()
	}
	go func() {
		<-stop
		l.Close()
	}()
	if s.Idle > 0 {
		go s.idle(stop)
	}
	for {
		nc, err := l.Accept()
		if err != nil {
			select {
			case <-stop:
				s.closeAll()
				return nil
			default:
				return err
			}
		}
		go s.handle(nc)
	}
}

func (s *Server) Stop() {
	stop := s.stopCh()
	s.once.Do(func() { close(stop) })
}

func (s *Server) closeAll() {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, c := range s.conns {
		c.close()
	}
}

func (s *Server) idle(stop <-chan struct{}) {
	for {
		select {
		case <-stop:
			return
		case <-time.After(10 * time.Second):
		}
		s.mu.Lock()
		quiet := s.active == 0 && time.Since(s.last) > s.Idle
		s.mu.Unlock()
		if quiet {
			log.Printf("idle for %v, exiting", s.Idle)
			s.Stop()
			return
		}
	}
}

func (s *Server) touch(delta int) {
	s.mu.Lock()
	s.last, s.active = time.Now(), s.active+delta
	s.mu.Unlock()
}

func (s *Server) handle(nc net.Conn) {
	defer nc.Close()
	s.touch(1)
	defer s.touch(-1)
	var req Request
	if err := json.NewDecoder(bufio.NewReader(nc)).Decode(&req); err != nil {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() { // the CLI went away (Ctrl-C): stop what it asked for
		io.Copy(io.Discard, nc)
		cancel()
	}()
	if req.Cmd == "screencapture" {
		s.screencapture(ctx, req, nc)
		return
	}
	started := time.Now()
	resp := s.Do(ctx, req)
	if Debug { // command names and outcomes only: no typed text, screenshots or keys
		log.Printf("debug: %s device=%q -> %s %s (%s)", req.Cmd, req.Device, resp.Status, resp.Error, time.Since(started).Round(time.Millisecond))
	}
	json.NewEncoder(nc).Encode(resp)
	if req.Cmd == "stop" {
		s.Stop()
	}
}

// Do runs one request.
func (s *Server) Do(ctx context.Context, req Request) Response {
	switch req.Cmd {
	case "version":
		return ok(map[string]string{"version": s.Version})
	case "stop":
		return ok(map[string]string{"message": "daemon stopping"})
	case "devices":
		return s.devices(ctx)
	case "pair":
		return s.pair(ctx, req.Device)
	case "unpair":
		return s.unpair(req.Device)
	case "macro":
		return s.macro(ctx, req)
	}
	c, err := s.conn(ctx, req.Device)
	if err != nil {
		return fail(err)
	}
	switch req.Cmd {
	case "info":
		st, age := c.Status()
		st["id"], st["name"] = c.ID, c.Name
		l := s.Config.GetListen()
		st["listen"] = map[string]any{"on": l.On, "mode": l.ListenMode()}
		if age >= 0 {
			st["age_ms"] = age.Milliseconds()
		}
		return ok(st)
	case "screenshot":
		return s.screenshot(ctx, c, req)
	case "calibrate":
		return s.calibrate(ctx, c)
	case "tap", "longpress", "swipe", "text", "keys", "button":
		return s.io(ctx, c, req)
	case "send": // debugging: one raw board command; afterwards the pointer position is unknown
		reply, err := c.Send(ctx, req.Text)
		c.pointer(s.Dir).Forget()
		if err != nil {
			return fail(err)
		}
		return ok(map[string]string{"reply": reply})
	case "boardlog":
		return s.boardLog(ctx, c)
	case "net":
		return s.net(ctx, c, req.Text)
	case "listen":
		return s.listen(ctx, c, req.Text)
	}
	return fail(fmt.Errorf("unknown command %q", req.Cmd))
}

type deviceInfo struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	Platform  string `json:"platform"`
	Type      string `json:"type"`
	State     string `json:"state"`
	Paired    bool   `json:"paired"`
	Connected bool   `json:"connected"`
	Reason    string `json:"reason,omitempty"` // why a board in range can't be reached now
}

// slotsTaken: the board advertises only the app's identity, so it has no Bluetooth slot free for the CLI.
const slotsTaken = "near, but not taking a CLI link: both of its Bluetooth slots are held (the phone, and often " +
	"macOS keeping it as a keyboard). On this Mac: System Settings > Bluetooth > the board > Forget This Device, then try again"

var errSlotsTaken = errors.New(slotsTaken)

func (s *Server) devices(ctx context.Context) Response {
	list := []deviceInfo{}
	seen := map[string]bool{}
	s.mu.Lock()
	for _, c := range s.conns {
		if c.connected() {
			platform := "ios"
			if c.android() {
				platform = "android"
			}
			list = append(list, deviceInfo{ID: c.ID, Name: c.Name, Platform: platform, Type: "esp32agent", State: "online", Paired: true, Connected: true})
			seen[c.ID[8:]] = true
		}
	}
	s.mu.Unlock()
	found, err := s.scan(ctx)
	if err != nil {
		return fail(err)
	}
	for _, f := range found {
		suf := f.Suffix()
		if seen[suf] && suf != "" {
			continue
		}
		d := deviceInfo{ID: suf, Name: f.Name, Platform: "ios", Type: "esp32agent", State: "online"}
		if f.AppOnly {
			d.State, d.Reason = "unreachable", slotsTaken
		}
		if ids := s.Config.Match(suf); suf != "" && len(ids) == 1 {
			d.ID, d.Paired = ids[0], true
		}
		list = append(list, d)
	}
	return ok(map[string]any{"devices": list})
}

func (s *Server) scan(ctx context.Context) ([]ble.Found, error) {
	s.linkMu.Lock()
	defer s.linkMu.Unlock()
	return s.Transport.Scan(ctx, s.ScanTime)
}

// matches: a selector is a full board id or its last 4 hex digits; a board whose name was not seen matches any.
func matches(f ble.Found, sel string) bool {
	if sel == "" || f.Suffix() == "" {
		return true
	}
	sel = strings.ToLower(sel)
	return f.Suffix() == sel || len(sel) == 12 && sel[8:] == f.Suffix()
}

// slotsFull: a board with both Bluetooth slots held by links that do a job (the iPhone, and a CLI on another
// computer or another session here) advertises nothing, so from here it looks the same as no board at all.
const slotsFull = " If it was found before: both of its Bluetooth slots may be held (the iPhone, and a CLI on another " +
	"computer or another session); it advertises nothing then. Close the other CLI, or wait for it to finish."

// maybeFull: slotsFull for a computer paired with a board before (a first-time user just has none nearby).
func (s *Server) maybeFull() string {
	if s.Config == nil || len(s.Config.Boards) == 0 {
		return ""
	}
	return slotsFull
}

// pick chooses the board to connect to: the one matching sel, else the only one, else the only paired one.
func (s *Server) pick(ctx context.Context, sel string, wantPaired bool) (ble.Found, error) {
	found, err := s.scan(ctx)
	if err != nil {
		return ble.Found{}, err
	}
	var cand, paired, taken []ble.Found
	for _, f := range found {
		if f.AppOnly && matches(f, sel) {
			taken = append(taken, f)
		} else if matches(f, sel) {
			cand = append(cand, f)
			if f.Suffix() != "" && len(s.Config.Match(f.Suffix())) > 0 {
				paired = append(paired, f)
			}
		}
	}
	switch {
	case len(cand) == 0 && len(taken) > 0:
		return ble.Found{}, fmt.Errorf("board %s is %w", taken[0].Suffix(), errSlotsTaken)
	case len(cand) == 0 && sel != "":
		return ble.Found{}, fmt.Errorf("board %s not found (is it plugged into the iPhone and near this computer?)%s", sel, s.maybeFull())
	case len(cand) == 0:
		return ble.Found{}, errors.New("board not found: no \"ESP32 Agent\" nearby (plugged into the iPhone? firmware with CLI support?)" + s.maybeFull())
	case len(cand) == 1:
		return cand[0], nil
	case wantPaired && len(paired) == 1:
		return paired[0], nil
	}
	var names []string
	for _, f := range cand {
		names = append(names, f.Suffix())
	}
	return ble.Found{}, fmt.Errorf("several boards found (%s): pass --device <id> or set ESP32AGENT_DEVICE", strings.Join(names, ", "))
}

func explain(err error) error {
	var be proto.BoardError
	if errors.As(err, &be) && be == "not paired" {
		return errors.New("not paired with this board: run esp32agent pair (within 3 minutes of plugging the board in)")
	}
	return err
}

// ErrAppBusy: the app owns the board (docs/cli-protocol.md, "Sharing the phone with the app").
var ErrAppBusy = errors.New("busy: the app is using the board; try again when it's closed")

// The board drops the CLI while the app's link is up: don't reconnect for appWait after it said so.
const appWait = 30 * time.Second

func (s *Server) noteApp() {
	s.mu.Lock()
	s.appAt = time.Now()
	s.mu.Unlock()
}

func (s *Server) appBusy() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return !s.appAt.IsZero() && time.Since(s.appAt) < appWait
}

// conn returns the connected board for sel, connecting (scan + HELLO) if needed.
func (s *Server) conn(ctx context.Context, sel string) (*Conn, error) {
	var live []*Conn
	s.mu.Lock()
	for id, c := range s.conns {
		if c.connected() && (sel == "" || strings.EqualFold(id, sel) || len(sel) == 4 && strings.EqualFold(id[8:], sel)) {
			live = append(live, c)
		}
	}
	s.mu.Unlock()
	if len(live) == 1 {
		return live[0], nil
	}
	if s.appBusy() {
		return nil, ErrAppBusy
	}
	f, err := s.pick(ctx, sel, true)
	// Our own link that just failed (a session that did not answer) can stay up on the board for its 15 s grace,
	// macOS keeping it: the board then shows only the app's identity and we looked shut out by ourselves
	// (2026-11-28). A board this daemon was connected to is scanned again until the grace is over.
	for deadline := time.Now().Add(ownLinkGrace); errors.Is(err, errSlotsTaken) && s.hadConn(sel) && time.Now().Before(deadline); {
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(2 * time.Second):
		}
		f, err = s.pick(ctx, sel, true)
	}
	if err != nil {
		return nil, err
	}
	return s.open(ctx, f, sel, nil)
}

// ownLinkGrace: the board's grace for a link with no job (ble_slots.h, 15 s), plus a margin.
const ownLinkGrace = 20 * time.Second

// hadConn: this daemon has been connected to the board sel ("" = any) since it started.
func (s *Server) hadConn(sel string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for id := range s.conns {
		if sel == "" || strings.EqualFold(id, sel) || len(sel) == 4 && strings.EqualFold(id[8:], sel) {
			return true
		}
	}
	return false
}

// open connects to f and starts a session. l: an already open link (after PAIR).
func (s *Server) open(ctx context.Context, f ble.Found, sel string, l proto.Link) (*Conn, error) {
	s.linkMu.Lock()
	defer s.linkMu.Unlock()
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	var err error
	if l == nil {
		// macOS's first connect after a peripheral reboots, or after the daemon restarts, sometimes times out
		// discovering services (2026-10-21); the second goes through.
		if l, err = s.Transport.Connect(ctx, f); err != nil && ctx.Err() == nil {
			l, err = s.Transport.Connect(ctx, f)
		}
		if err != nil {
			return nil, err
		}
	}
	sess, err := proto.Hello(ctx, l, s.Config.ClientIDBytes(), s.Config.Key)
	if err != nil {
		l.Close()
		return nil, explain(err)
	}
	id := idHex(sess.BoardID)
	if sel != "" && !strings.EqualFold(id, sel) && !(len(sel) == 4 && strings.EqualFold(id[8:], sel)) {
		sess.Close()
		return nil, fmt.Errorf("board %s not found (found %s)", sel, id)
	}
	s.mu.Lock()
	c := s.conns[id]
	if c == nil {
		ff, _ := video.FFmpeg()
		c = newConn(id, f.Name, ff)
		c.onApp = s.noteApp
		s.hearingFor(c)
		dial := s.DialWiFi
		if dial == nil {
			dial = ble.DialWiFi
		}
		c.wifi = newWifiLink(dial, func(ctx context.Context, l proto.Link) (*proto.Session, error) {
			return proto.Hello(ctx, l, s.Config.ClientIDBytes(), s.Config.Key)
		})
		if s.WiFiCheck > 0 {
			c.wifi.every = s.WiFiCheck
		}
		go c.wifi.run(c)
		s.conns[id] = c
	}
	s.mu.Unlock()
	c.attach(sess, "ble", l)
	if err := c.start(); err != nil {
		c.detach(sess, err)
		return nil, fmt.Errorf("board %s did not answer: %w", id, err)
	}
	log.Printf("%s: connected (%s)", id, f.Name)
	return c, nil
}

func (s *Server) pair(ctx context.Context, sel string) Response {
	f, err := s.pick(ctx, sel, false)
	if err != nil {
		return fail(err)
	}
	pctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	s.linkMu.Lock()
	l, err := s.Transport.Connect(pctx, f)
	if err != nil {
		s.linkMu.Unlock()
		return fail(err)
	}
	k, boardID, err := proto.Pair(pctx, l, s.Config.ClientIDBytes())
	s.linkMu.Unlock()
	if err != nil {
		l.Close()
		return fail(err)
	}
	if err := s.Config.SetKey(boardID, k, f.Name); err != nil {
		l.Close()
		return fail(err)
	}
	s.mu.Lock()
	if old := s.conns[idHex(boardID)]; old != nil {
		old.close()
		delete(s.conns, idHex(boardID))
	}
	s.mu.Unlock()
	c, err := s.open(ctx, f, "", l)
	if err != nil {
		return fail(fmt.Errorf("paired, but the session failed: %w", err))
	}
	return ok(map[string]any{"id": c.ID, "name": c.Name, "message": "paired"})
}

func (s *Server) unpair(sel string) Response {
	var ids []string
	if sel == "" {
		for id := range s.Config.Boards {
			ids = append(ids, id)
		}
	} else {
		ids = s.Config.Match(sel)
	}
	if len(ids) != 1 {
		return fail(fmt.Errorf("unpair: %d paired boards match; pass --device <id>", len(ids)))
	}
	s.mu.Lock()
	if c := s.conns[ids[0]]; c != nil {
		c.close()
		delete(s.conns, ids[0])
	}
	s.mu.Unlock()
	if err := s.Config.Forget(ids[0]); err != nil {
		return fail(err)
	}
	return ok(map[string]string{"id": ids[0], "message": "forgotten here; the board keeps its key until it is unpaired in the app"})
}

// macroAllowedCmds is the explicit allowlist of commands permitted inside a macro batch.
// Administrative, pairing, network, streaming, and raw board commands are rejected before step 0 runs.
var macroAllowedCmds = map[string]bool{
	"tap":        true,
	"longpress":  true,
	"swipe":      true,
	"text":       true,
	"keys":       true,
	"button":     true,
	"screenshot": true,
	"wait":       true,
	"calibrate":  true,
	"info":       true,
}

// macro runs a sequence of allowlisted commands inside one daemon round trip, pre-validating every
// step before executing the first and stopping at the first runtime error.
func (s *Server) macro(ctx context.Context, req Request) Response {
	if len(req.Steps) == 0 {
		return fail(errors.New("macro requires at least one step"))
	}
	started := time.Now()
	results := make([]map[string]any, 0, len(req.Steps))
	for i, st := range req.Steps {
		if !macroAllowedCmds[st.Cmd] {
			return Response{
				Status: "error",
				Error:  fmt.Sprintf("macro step %d: %q is not allowed inside macro", i, st.Cmd),
				Data:   map[string]any{"failed_at": i, "results": results, "elapsed_ms": time.Since(started).Milliseconds()},
			}
		}
		if st.Cmd == "wait" && (st.Ms < 0 || st.WaitMs < 0) {
			return Response{
				Status: "error",
				Error:  fmt.Sprintf("macro step %d (wait): duration must be non-negative", i),
				Data:   map[string]any{"failed_at": i, "results": results, "elapsed_ms": time.Since(started).Milliseconds()},
			}
		}
	}
	for i, st := range req.Steps {
		if err := ctx.Err(); err != nil {
			return Response{
				Status: "error",
				Error:  fmt.Sprintf("macro step %d (%s): %v", i, st.Cmd, err),
				Data:   map[string]any{"failed_at": i, "results": results, "elapsed_ms": time.Since(started).Milliseconds()},
			}
		}
		if st.Cmd == "wait" {
			ms := st.Ms
			if ms <= 0 {
				ms = st.WaitMs
			}
			if ms > 0 {
				if err := sleepCtx(ctx, time.Duration(ms)*time.Millisecond); err != nil {
					return Response{
						Status: "error",
						Error:  fmt.Sprintf("macro step %d (wait): %v", i, err),
						Data:   map[string]any{"failed_at": i, "results": results, "elapsed_ms": time.Since(started).Milliseconds()},
					}
				}
			}
			results = append(results, map[string]any{"index": i, "cmd": "wait", "status": "ok", "data": map[string]any{"waited_ms": ms}})
			continue
		}
		stepReq := Request{
			Cmd:     st.Cmd,
			Device:  req.Device,
			Pts:     st.Pts,
			Text:    st.Text,
			Ms:      st.Ms,
			Format:  st.Format,
			Quality: st.Quality,
			Scale:   st.Scale,
			MaxSize: st.MaxSize,
			Aim:     st.Aim,
			Strict:  st.Strict,
			Flick:   st.Flick,
			Pick:    st.Pick,
			Count:   st.Count,
			Fast:    st.Fast,
		}
		r := s.Do(ctx, stepReq)
		entry := map[string]any{"index": i, "cmd": st.Cmd, "status": r.Status}
		if r.Data != nil {
			entry["data"] = r.Data
		}
		if r.Error != "" {
			entry["error"] = r.Error
		}
		results = append(results, entry)
		if r.Status != "ok" {
			return Response{
				Status: "error",
				Error:  fmt.Sprintf("macro step %d (%s): %s", i, st.Cmd, r.Error),
				Data:   map[string]any{"failed_at": i, "results": results, "elapsed_ms": time.Since(started).Milliseconds()},
			}
		}
	}
	return ok(map[string]any{
		"count":      len(results),
		"results":    results,
		"elapsed_ms": time.Since(started).Milliseconds(),
	})
}

// Listen opens the daemon socket (AF_UNIX, also on Windows 10+).
func Listen(dir string) (net.Listener, error) {
	path := SocketPath(dir)
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		c.Close()
		return nil, errors.New("a daemon is already running")
	}
	os.Remove(path)
	return net.Listen("unix", path)
}
