package proto

// The Android phone's screen, shared by the Manina app over the LAN (docs/cli-protocol.md, "Android screen").
// The app makes a fresh 16-byte key S for each sharing session and gives it, with its addresses, to the board
// (`heard manina-screen/1 …`, over its bonded BLE link); a paired CLI reads it back with `heard` over its own
// encrypted session. Only who holds a board pairing key can learn S, and only who holds S can finish the
// handshake below, so the app and the CLI trust each other through the board's pairing.

import (
	"bytes"
	"crypto/hmac"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
	"sync"
)

const (
	OfferPrefix    = "manina-screen/1 "
	ScreenKeySize  = 16
	TScreenHello   = 0x21 // → c_nonce[16]
	TScreenWelcome = 0xA1 // ← a_nonce[16] mac[16]
	StreamPhone    = 'P'  // phone → CLI; the CLI's own stream is StreamC
	// MaxScreenRecord bounds one record against a garbage length: ~10x a full-resolution PNG of a 1440x3200 screen.
	MaxScreenRecord = 32 << 20
)

// Messages, the first plaintext byte of a DATA frame.
const (
	ScreenHelloMsg = 'h' // CLI: {"cli":"esp32agent 1.2.3"}, the first frame (it proves the CLI holds S)
	ScreenPing     = 'p' // CLI: keepalive, every 2 s
	ScreenStatus   = 's' // phone: {"w","h","rot","pointer":"abs"|"mouse"}
	ScreenFrame    = 'v' // phone: captured u64 LE (phone ms), rotation u8, JPEG
	ScreenTick     = 'n' // phone: now u64 LE (phone ms): no newer frame than the last one until then
	ScreenEnd      = 'e' // phone: why it ends the session (busy, stopped); the link closes after it
)

// Offer is what the app leaves on the board for the CLI.
type Offer struct {
	Addrs []string // host:port, the phone's LAN addresses
	Key   []byte   // S
}

// Line is the offer as the app writes it: `manina-screen/1 ip:port[,ip:port] <S hex>`.
func (o Offer) Line() string {
	return OfferPrefix + strings.Join(o.Addrs, ",") + " " + hex.EncodeToString(o.Key)
}

// ParseOffer reads one offer line.
func ParseOffer(line string) (Offer, bool) {
	rest, ok := strings.CutPrefix(line, OfferPrefix)
	if !ok {
		return Offer{}, false
	}
	f := strings.Fields(rest)
	if len(f) != 2 {
		return Offer{}, false
	}
	key, err := hex.DecodeString(f[1])
	if err != nil || len(key) != ScreenKeySize || f[0] == "" {
		return Offer{}, false
	}
	return Offer{Addrs: strings.Split(f[0], ","), Key: key}, true
}

// FindOffer takes the newest offer out of a `heard` reply ({"app":…,"lines":[{"ago":…,"t":…},…]}, newest first).
func FindOffer(heard string) (Offer, bool) {
	var r struct {
		Lines []struct {
			Text string `json:"t"`
		} `json:"lines"`
	}
	if json.Unmarshal([]byte(heard), &r) != nil {
		return Offer{}, false
	}
	for _, l := range r.Lines {
		if o, ok := ParseOffer(l.Text); ok {
			return o, true
		}
	}
	return Offer{}, false
}

// ScreenWelcomeMAC is the phone's proof in WELCOME.
func ScreenWelcomeMAC(s, cNonce, aNonce []byte) []byte {
	return mac(s, []byte("screen-welcome"), cNonce, aNonce)
}

// ScreenKeys returns the AES-128 keys CLI→phone and phone→CLI.
func ScreenKeys(s, cNonce, aNonce []byte) (c2a, a2c []byte) {
	okm := derive(s, append(append([]byte{}, cNonce...), aNonce...), []byte("manina-screen-session-v1"))
	return okm[:16], okm[16:]
}

// WriteRecord writes one record: [u32 LE length][frame]. An empty frame is a keepalive.
func WriteRecord(w io.Writer, frame []byte) error {
	b := make([]byte, 4, 4+len(frame))
	binary.LittleEndian.PutUint32(b, uint32(len(frame)))
	_, err := w.Write(append(b, frame...))
	return err
}

// ReadRecord reads one record (an empty one is a keepalive).
func ReadRecord(r io.Reader) ([]byte, error) {
	var h [4]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return nil, err
	}
	n := binary.LittleEndian.Uint32(h[:])
	if n > MaxScreenRecord {
		return nil, fmt.Errorf("screen record of %d bytes", n)
	}
	b := make([]byte, n)
	_, err := io.ReadFull(r, b)
	return b, err
}

// ScreenSession is one authenticated screen link, either end.
type ScreenSession struct {
	rw               io.ReadWriter
	send, recv       *AEAD
	sendS, recvS     byte
	mu               sync.Mutex
	ctrSend, ctrRecv uint32
}

func newScreenSession(rw io.ReadWriter, s, cNonce, aNonce []byte, phone bool) (*ScreenSession, error) {
	c2a, a2c := ScreenKeys(s, cNonce, aNonce)
	ss := &ScreenSession{rw: rw, sendS: StreamC, recvS: StreamPhone}
	sk, rk := c2a, a2c
	if phone {
		ss.sendS, ss.recvS, sk, rk = StreamPhone, StreamC, a2c, c2a
	}
	var err error
	if ss.send, err = NewAEAD(sk); err != nil {
		return nil, err
	}
	if ss.recv, err = NewAEAD(rk); err != nil {
		return nil, err
	}
	return ss, nil
}

// readFrame skips keepalives.
func readFrame(r io.Reader) ([]byte, error) {
	for {
		f, err := ReadRecord(r)
		if err != nil || len(f) > 0 {
			return f, err
		}
	}
}

// ScreenHello opens a session as the CLI: HELLO, WELCOME (the phone proves S), then the hello message (the CLI does).
func ScreenHello(rw io.ReadWriter, s []byte, hello []byte) (*ScreenSession, error) {
	cNonce := make([]byte, nonceLen)
	if _, err := io.ReadFull(rand.Reader, cNonce); err != nil {
		return nil, err
	}
	if err := WriteRecord(rw, append([]byte{TScreenHello}, cNonce...)); err != nil {
		return nil, err
	}
	f, err := readFrame(rw)
	if err != nil {
		return nil, err
	}
	switch {
	case f[0] == TError:
		return nil, BoardError(f[1:])
	case f[0] != TScreenWelcome || len(f) != 1+nonceLen+macLen:
		return nil, errors.New("bad WELCOME from the phone")
	}
	aNonce := f[1 : 1+nonceLen]
	if !hmac.Equal(ScreenWelcomeMAC(s, cNonce, aNonce), f[1+nonceLen:]) {
		return nil, errors.New("the phone's proof does not match (an old offer? start sharing again in the app)")
	}
	ss, err := newScreenSession(rw, s, cNonce, aNonce, false)
	if err != nil {
		return nil, err
	}
	return ss, ss.Send(ScreenHelloMsg, hello)
}

// ScreenAccept is the phone's end (the Kotlin side is android/…/share/ScreenProto.kt): it answers HELLO and returns
// once the CLI's first DATA frame, its hello, authenticates.
func ScreenAccept(rw io.ReadWriter, s []byte) (*ScreenSession, []byte, error) {
	f, err := readFrame(rw)
	if err != nil {
		return nil, nil, err
	}
	if f[0] != TScreenHello || len(f) != 1+nonceLen {
		return nil, nil, errors.New("bad HELLO")
	}
	cNonce := bytes.Clone(f[1:])
	aNonce := make([]byte, nonceLen)
	if _, err := io.ReadFull(rand.Reader, aNonce); err != nil {
		return nil, nil, err
	}
	if err := WriteRecord(rw, append(append([]byte{TScreenWelcome}, aNonce...), ScreenWelcomeMAC(s, cNonce, aNonce)...)); err != nil {
		return nil, nil, err
	}
	ss, err := newScreenSession(rw, s, cNonce, aNonce, true)
	if err != nil {
		return nil, nil, err
	}
	kind, hello, err := ss.Recv()
	if err != nil {
		return nil, nil, err
	}
	if kind != ScreenHelloMsg {
		return nil, nil, errors.New("no hello first")
	}
	return ss, hello, nil
}

// Send seals one message.
func (s *ScreenSession) Send(kind byte, body []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.ctrSend++
	return WriteRecord(s.rw, s.send.Seal(s.sendS, TData, s.ctrSend, append([]byte{kind}, body...)))
}

// Recv reads the next message. Over TCP nothing is lost, so anything but the next counter ends the session.
func (s *ScreenSession) Recv() (kind byte, body []byte, err error) {
	f, err := readFrame(s.rw)
	if err != nil {
		return 0, nil, err
	}
	if f[0] != TData {
		return 0, nil, errors.New("unexpected frame on the screen link")
	}
	ctr, plain, err := s.recv.Open(s.recvS, f)
	if err != nil || ctr != s.ctrRecv+1 || len(plain) == 0 {
		return 0, nil, errors.New("screen link: a frame did not authenticate")
	}
	s.ctrRecv = ctr
	return plain[0], plain[1:], nil
}

// Keepalive writes an empty record.
func (s *ScreenSession) Keepalive() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return WriteRecord(s.rw, nil)
}

// FrameBody is a ScreenFrame's body.
func FrameBody(captured uint64, rotation byte, jpeg []byte) []byte {
	b := make([]byte, 9, 9+len(jpeg))
	binary.LittleEndian.PutUint64(b, captured)
	b[8] = rotation
	return append(b, jpeg...)
}

// ParseFrame splits a ScreenFrame's body.
func ParseFrame(b []byte) (captured uint64, rotation byte, jpeg []byte, ok bool) {
	if len(b) < 9 {
		return 0, 0, nil, false
	}
	return binary.LittleEndian.Uint64(b), b[8], b[9:], true
}
