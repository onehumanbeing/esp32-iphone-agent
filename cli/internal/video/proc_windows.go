package video

import (
	"os/exec"
	"syscall"
)

const createNoWindow = 0x08000000

// noConsole starts ffmpeg without a console. The daemon runs detached (no console), so Windows gave each ffmpeg a
// new console window of its own: closing it ended the decoder (exit 0xc000013a) and the video stopped until the
// phone's next keyframe.
func noConsole(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: createNoWindow, HideWindow: true}
}
