//go:build !windows && !linux

package main

import "os/exec"

func configureByedpiProcess(*exec.Cmd) {}

func afterByedpiStart(*exec.Cmd) {}
