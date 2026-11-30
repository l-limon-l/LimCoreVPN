//go:build !windows && !linux

package main

import "os/exec"

func configureSidecar(*exec.Cmd) {}

func afterSidecarStart(*exec.Cmd) {}

// softStop: no gentle stop here; the helper is killed.
func softStop(*exec.Cmd) bool { return false }
