package main

import (
	"os/exec"
	"syscall"
)

// Helper programs (byedpi, sing-box, tun2proxy) die with the core.
func configureSidecar(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
}

func afterSidecarStart(*exec.Cmd) {}
