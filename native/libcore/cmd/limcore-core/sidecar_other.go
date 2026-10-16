//go:build !windows && !linux

package main

import "os/exec"

func configureSidecar(*exec.Cmd) {}

func afterSidecarStart(*exec.Cmd) {}
