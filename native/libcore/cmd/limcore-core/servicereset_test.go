//go:build windows || (linux && !android)

package main

import (
	"errors"
	"testing"
	"time"
)

type fakeService struct {
	running      bool
	ignoresStop  bool
	stops, kills int
	starts       int
	killFails    bool
}

func (f *fakeService) stop() error {
	f.stops++
	if !f.ignoresStop {
		f.running = false
	}
	return nil
}
func (f *fakeService) stopped() (bool, error) { return !f.running, nil }
func (f *fakeService) kill() error {
	f.kills++
	if f.killFails {
		return errors.New("access denied")
	}
	f.running = false
	return nil
}
func (f *fakeService) start() error { f.starts++; f.running = true; return nil }

func TestResetStopsAndStartsTheService(t *testing.T) {
	f := &fakeService{running: true}
	code, err := resetService(f, time.Second)
	if err != nil || code != resetOK || f.kills != 0 || f.starts != 1 || !f.running {
		t.Fatalf("code %d, err %v, %+v", code, err, f)
	}
}

func TestResetKillsAServiceThatDoesntStop(t *testing.T) {
	f := &fakeService{running: true, ignoresStop: true}
	code, err := resetService(f, 300*time.Millisecond)
	if err != nil || code != resetForced || f.kills != 1 || f.starts != 1 || !f.running {
		t.Fatalf("code %d, err %v, %+v", code, err, f)
	}
	f = &fakeService{running: true, ignoresStop: true, killFails: true}
	if code, err := resetService(f, 300*time.Millisecond); err == nil || code != resetFailed || f.starts != 0 {
		t.Fatalf("a kill that failed: code %d, err %v", code, err)
	}
}
