//go:build windows || (linux && !android)

package main

import (
	"errors"
	"os"
	"time"
)

// -reset (docs/happ-spec/happ-desktop.md A3.4, «Сбросить службу»): the service is stopped, killed
// if it doesn't stop in time, and started again. The exit code tells the app what happened.

const (
	resetStopTimeout = 10 * time.Second
	// Exit codes of -reset: done; done, but the service had to be killed; failed.
	resetOK     = 0
	resetForced = 2
	resetFailed = 1
)

// serviceControl is what a reset needs from the system's service manager (tests use a fake).
type serviceControl interface {
	stop() error
	stopped() (bool, error)
	kill() error
	start() error
}

// resetService runs the reset through [c] and returns the exit code.
func resetService(c serviceControl, timeout time.Duration) (int, error) {
	if err := c.stop(); err != nil {
		logf("reset: stop: %v", err)
	}
	if !waitStopped(c, timeout) {
		logf("reset: the service didn't stop in %s; killing it", timeout)
		if err := c.kill(); err != nil {
			return resetFailed, err
		}
		if !waitStopped(c, 5*time.Second) {
			return resetFailed, errors.New("the service didn't stop even when killed")
		}
		if err := c.start(); err != nil {
			return resetFailed, err
		}
		return resetForced, nil
	}
	if err := c.start(); err != nil {
		return resetFailed, err
	}
	return resetOK, nil
}

func waitStopped(c serviceControl, timeout time.Duration) bool {
	for deadline := time.Now().Add(timeout); ; time.Sleep(200 * time.Millisecond) {
		if done, err := c.stopped(); err == nil && done {
			return true
		}
		if time.Now().After(deadline) {
			return false
		}
	}
}

// runReset is the -reset command: it exits with the outcome's code.
func runReset() error {
	c, err := systemServiceControl()
	if err != nil {
		return err
	}
	code, err := resetService(c, resetStopTimeout)
	if err != nil {
		return err
	}
	logf("reset: done (exit %d)", code)
	os.Exit(code)
	return nil
}
