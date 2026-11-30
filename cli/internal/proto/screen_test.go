package proto

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"net"
	"os"
	"strings"
	"testing"
)

func seq(start byte, n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = start + byte(i)
	}
	return b
}

func TestOfferLine(t *testing.T) {
	o := Offer{Addrs: []string{"192.168.1.23:40123", "10.0.0.5:40123"}, Key: seq(0, 16)}
	line := o.Line()
	if line != "manina-screen/1 192.168.1.23:40123,10.0.0.5:40123 000102030405060708090a0b0c0d0e0f" {
		t.Fatal(line)
	}
	got, ok := ParseOffer(line)
	if !ok || len(got.Addrs) != 2 || !bytes.Equal(got.Key, o.Key) {
		t.Fatalf("%+v %v", got, ok)
	}
	for _, bad := range []string{"[en] hello", OfferPrefix + "1.2.3.4:5 00", OfferPrefix + "1.2.3.4:5", OfferPrefix + " " + hex.EncodeToString(o.Key)} {
		if _, ok := ParseOffer(bad); ok {
			t.Fatalf("parsed %q", bad)
		}
	}
	heard, _ := json.Marshal(map[string]any{"app": 0, "lines": []map[string]any{
		{"ago": 10, "t": "[en] something said"}, {"ago": 900, "t": line}, {"ago": 30000, "t": Offer{Addrs: []string{"1.1.1.1:1"}, Key: seq(1, 16)}.Line()}}})
	got, ok = FindOffer(string(heard))
	if !ok || got.Addrs[0] != "192.168.1.23:40123" {
		t.Fatalf("newest offer not found: %+v", got)
	}
	if _, ok := FindOffer(`{"app":1,"lines":[{"ago":1,"t":"[zh] 你好"}]}`); ok {
		t.Fatal("offer found in plain words")
	}
}

func TestScreenHandshakeAndFrames(t *testing.T) {
	key := seq(7, 16)
	cli, phone := net.Pipe()
	defer cli.Close()
	type accepted struct {
		s     *ScreenSession
		hello []byte
		err   error
	}
	done := make(chan accepted, 1)
	go func() {
		s, hello, err := ScreenAccept(phone, key)
		done <- accepted{s, hello, err}
	}()
	cs, err := ScreenHello(cli, key, []byte(`{"cli":"test"}`))
	if err != nil {
		t.Fatal(err)
	}
	a := <-done
	if a.err != nil || string(a.hello) != `{"cli":"test"}` {
		t.Fatalf("accept: %v %q", a.err, a.hello)
	}
	jpeg := bytes.Repeat([]byte{0xff, 0xd8}, 40000) // longer than a u16 record
	go func() {
		a.s.Keepalive()
		a.s.Send(ScreenStatus, []byte(`{"w":1080,"h":2400,"rot":0,"pointer":"abs"}`))
		a.s.Send(ScreenFrame, FrameBody(123456, 1, jpeg))
	}()
	kind, body, err := cs.Recv()
	if err != nil || kind != ScreenStatus || !strings.Contains(string(body), `"abs"`) {
		t.Fatalf("status: %c %s %v", kind, body, err)
	}
	kind, body, err = cs.Recv()
	ts, rot, img, ok := ParseFrame(body)
	if err != nil || kind != ScreenFrame || !ok || ts != 123456 || rot != 1 || !bytes.Equal(img, jpeg) {
		t.Fatalf("frame: %c %v %d %d", kind, err, ts, rot)
	}
	go cs.Send(ScreenPing, nil)
	if kind, _, err := a.s.Recv(); err != nil || kind != ScreenPing {
		t.Fatalf("ping: %c %v", kind, err)
	}
}

func TestScreenWrongKey(t *testing.T) {
	cli, phone := net.Pipe()
	defer cli.Close()
	defer phone.Close()
	go ScreenAccept(phone, seq(1, 16))
	if _, err := ScreenHello(cli, seq(2, 16), nil); err == nil || !strings.Contains(err.Error(), "proof") {
		t.Fatalf("a phone without S was trusted: %v", err)
	}
	// and a CLI without S: the phone's accept fails on its hello
	cli2, phone2 := net.Pipe()
	defer cli2.Close()
	errc := make(chan error, 1)
	go func() { _, _, err := ScreenAccept(phone2, seq(1, 16)); errc <- err }()
	WriteRecord(cli2, append([]byte{TScreenHello}, seq(0, 16)...))
	ReadRecord(cli2)
	forged, _ := NewAEAD(seq(9, 16))
	WriteRecord(cli2, forged.Seal(StreamC, TData, 1, []byte("h{}")))
	if err := <-errc; err == nil {
		t.Fatal("a CLI without S was accepted")
	}
}

func TestScreenReplayEnds(t *testing.T) {
	key := seq(3, 16)
	cli, phone := net.Pipe()
	defer cli.Close()
	done := make(chan *ScreenSession, 1)
	go func() { s, _, _ := ScreenAccept(phone, key); done <- s }()
	cs, err := ScreenHello(cli, key, nil)
	if err != nil {
		t.Fatal(err)
	}
	ps := <-done
	var buf bytes.Buffer
	ps.rw = &buf
	ps.Send(ScreenTick, make([]byte, 8))
	rec := append([]byte{}, buf.Bytes()...)
	cs.rw = bytes.NewBuffer(append(rec, rec...))
	if _, _, err := cs.Recv(); err != nil {
		t.Fatal(err)
	}
	if _, _, err := cs.Recv(); err == nil {
		t.Fatal("a replayed frame was taken")
	}
}

// screenVectors are checked by the app too (android/…/ScreenProtoTest.kt): same keys, same frames.
type screenVectors struct {
	S, CNonce, ANonce, WelcomeMAC, C2A, A2C string
	Plain, SealedP1, SealedC1               string
}

func TestScreenVectors(t *testing.T) {
	s, c, a := seq(0, 16), seq(0x10, 16), seq(0x20, 16)
	c2a, a2c := ScreenKeys(s, c, a)
	pa, _ := NewAEAD(a2c)
	ca, _ := NewAEAD(c2a)
	plain := []byte("s{\"w\":1080}")
	v := screenVectors{S: hex.EncodeToString(s), CNonce: hex.EncodeToString(c), ANonce: hex.EncodeToString(a),
		WelcomeMAC: hex.EncodeToString(ScreenWelcomeMAC(s, c, a)), C2A: hex.EncodeToString(c2a), A2C: hex.EncodeToString(a2c),
		Plain: hex.EncodeToString(plain), SealedP1: hex.EncodeToString(pa.Seal(StreamPhone, TData, 1, plain)),
		SealedC1: hex.EncodeToString(ca.Seal(StreamC, TData, 1, plain))}
	path := "../../testdata/screen_vectors.json"
	if os.Getenv("WRITE_VECTORS") == "1" {
		b, _ := json.MarshalIndent(v, "", "  ")
		os.WriteFile(path, append(b, '\n'), 0o644)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var want screenVectors
	if err := json.Unmarshal(raw, &want); err != nil || want != v {
		t.Fatalf("vectors changed:\n%+v\n%+v", want, v)
	}
}
