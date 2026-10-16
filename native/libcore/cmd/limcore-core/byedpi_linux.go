package main

import (
	"os/exec"
	"syscall"
)

// byedpi dies with the core.
func configureByedpiProcess(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
}

func afterByedpiStart(*exec.Cmd) {}
