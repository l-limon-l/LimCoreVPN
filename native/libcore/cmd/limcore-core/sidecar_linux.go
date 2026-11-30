package main

import (
	"os/exec"
	"syscall"
)

// Helper programs (sing-box, tun2proxy) die with the core.
func configureSidecar(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
}

func afterSidecarStart(*exec.Cmd) {}

// softStop asks the helper to quit (SIGTERM); false if it couldn't be asked.
func softStop(cmd *exec.Cmd) bool { return cmd.Process.Signal(syscall.SIGTERM) == nil }
