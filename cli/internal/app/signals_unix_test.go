//go:build !windows

package app

import (
	"context"
	"os"
	"syscall"
	"testing"
	"time"
)

func TestDaemonSignalContextHandlesSIGHUP(t *testing.T) {
	ctx, stop := daemonSignalContext(context.Background())
	defer stop()

	if err := syscall.Kill(os.Getpid(), syscall.SIGHUP); err != nil {
		t.Fatalf("kill SIGHUP: %v", err)
	}
	select {
	case <-ctx.Done():
	case <-time.After(2 * time.Second):
		t.Fatal("daemonSignalContext did not cancel on SIGHUP")
	}
}
