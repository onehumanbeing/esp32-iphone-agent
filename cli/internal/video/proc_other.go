//go:build !windows

package video

import "os/exec"

func noConsole(*exec.Cmd) {}
