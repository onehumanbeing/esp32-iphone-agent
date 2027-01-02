package ble

import (
	"errors"
	"sync/atomic"
	"testing"
	"time"

	"tinygo.org/x/bluetooth"
)

func TestConnectedRejectsZeroDevice(t *testing.T) {
	if connected(bluetooth.Device{}) { // what darwin's Connect returns for a failed connect, with a nil error
		t.Fatal("a zero Device must not count as connected")
	}
}

func TestBoardsKeepsAppOnlyIdentity(t *testing.T) {
	all := map[string]*seen{
		"a": {f: Found{Name: "CLI ESP32 Agent E029", Addr: "a"}, cli: true},
		"b": {f: Found{Name: "ESP32 Agent E029", Addr: "b"}, app: true}, // same board, its app identity: dropped
		"c": {f: Found{Name: "ESP32 Agent 6AD5", Addr: "c"}, app: true}, // only the app identity: kept, AppOnly
		"d": {f: Found{Name: "Keyboard", Addr: "d"}},                    // not a board
	}
	got := map[string]Found{}
	for _, f := range boards(all) {
		got[f.Addr] = f
	}
	if len(got) != 2 || got["a"].AppOnly || !got["c"].AppOnly {
		t.Fatalf("boards = %+v", got)
	}
}

func TestCloseWaitsForDisconnectConfirmation(t *testing.T) {
	b := &BLE{disconnectTimeout: 1500 * time.Millisecond}
	const addr = "AA:BB:CC:DD:EE:FF"
	entry := newBLELink(nil)
	b.links.Store(addr, entry)

	var discCalled atomic.Bool
	l := newChanLink(func([]byte) error { return nil }, func() {
		b.disconnectAndWait(addr, entry, func() error {
			discCalled.Store(true)
			go func() {
				time.Sleep(40 * time.Millisecond)
				b.handleConnectEvent(addr, false)
			}()
			return nil
		})
	})
	entry.setLink(l)

	start := time.Now()
	if err := l.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	elapsed := time.Since(start)

	if !discCalled.Load() {
		t.Fatal("disconnect callback was not invoked")
	}
	if elapsed < 30*time.Millisecond {
		t.Fatalf("Close returned too early (%v); did not wait for disconnect confirmation", elapsed)
	}
	if elapsed > 500*time.Millisecond {
		t.Fatalf("Close waited too long (%v); expected prompt wakeup on disconnect event", elapsed)
	}
	if _, ok := b.links.Load(addr); ok {
		t.Fatal("address entry was not cleaned up from links map")
	}
}

func TestCloseBoundsDisconnectWaitOnTimeout(t *testing.T) {
	b := &BLE{disconnectTimeout: 60 * time.Millisecond}
	const addr = "11:22:33:44:55:66"
	entry := newBLELink(nil)
	b.links.Store(addr, entry)

	l := newChanLink(func([]byte) error { return nil }, func() {
		b.disconnectAndWait(addr, entry, func() error {
			return nil
		})
	})
	entry.setLink(l)

	start := time.Now()
	if err := l.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	elapsed := time.Since(start)

	if elapsed < 45*time.Millisecond {
		t.Fatalf("Close returned before disconnectTimeout (%v)", elapsed)
	}
	if elapsed > 500*time.Millisecond {
		t.Fatalf("Close exceeded disconnectTimeout bound (%v)", elapsed)
	}
	if _, ok := b.links.Load(addr); ok {
		t.Fatal("address entry was not cleaned up after timeout")
	}
}

func TestCloseReturnsImmediatelyWhenAlreadyDisconnected(t *testing.T) {
	b := &BLE{disconnectTimeout: 1500 * time.Millisecond}
	const addr = "22:33:44:55:66:77"
	entry := newBLELink(nil)
	b.links.Store(addr, entry)

	var discCalled atomic.Bool
	l := newChanLink(func([]byte) error { return nil }, func() {
		b.disconnectAndWait(addr, entry, func() error {
			discCalled.Store(true)
			return nil
		})
	})
	entry.setLink(l)

	b.handleConnectEvent(addr, false)
	select {
	case _, open := <-l.Recv():
		if open {
			t.Fatal("expected Recv channel closed on OS disconnect")
		}
	default:
		t.Fatal("expected Recv channel immediately closed after handleConnectEvent")
	}

	start := time.Now()
	if err := l.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
		t.Fatalf("Close blocked %v even though link was already disconnected", elapsed)
	}
	if !discCalled.Load() {
		t.Fatal("expected best-effort disconnect call on Close")
	}
	if _, ok := b.links.Load(addr); ok {
		t.Fatal("address entry was not cleaned up")
	}
}

func TestCloseReturnsImmediatelyOnDisconnectError(t *testing.T) {
	b := &BLE{disconnectTimeout: 1500 * time.Millisecond}
	const addr = "33:44:55:66:77:88"
	entry := newBLELink(nil)
	b.links.Store(addr, entry)

	l := newChanLink(func([]byte) error { return nil }, func() {
		b.disconnectAndWait(addr, entry, func() error {
			return errors.New("already disconnected")
		})
	})
	entry.setLink(l)

	start := time.Now()
	if err := l.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
		t.Fatalf("Close waited %v despite disconnect error", elapsed)
	}
	if _, ok := b.links.Load(addr); ok {
		t.Fatal("address entry was not cleaned up on disconnect error")
	}
}

func TestCloseDoesNotClobberReplacedLinkEntry(t *testing.T) {
	b := &BLE{disconnectTimeout: 20 * time.Millisecond}
	const addr = "44:55:66:77:88:99"
	oldEntry := newBLELink(nil)
	newEntry := newBLELink(nil)
	b.links.Store(addr, oldEntry)

	l := newChanLink(func([]byte) error { return nil }, func() {
		b.disconnectAndWait(addr, oldEntry, func() error {
			b.links.Store(addr, newEntry)
			oldEntry.markDisconnected()
			return nil
		})
	})
	oldEntry.setLink(l)

	if err := l.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	got, ok := b.links.Load(addr)
	if !ok || got != newEntry {
		t.Fatalf("expected newEntry preserved in links map, got ok=%v val=%v", ok, got)
	}
}
