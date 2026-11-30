package main

import (
	"strings"
	"testing"
	"time"
)

func TestWatchdogStopsATunnelWhoseAppStoppedPulsing(t *testing.T) {
	var w watchState
	t0 := time.Unix(1_800_000_000, 0)
	pulse := t0
	for now := t0; now.Before(t0.Add(30 * time.Second)); now = now.Add(watchdogTick) {
		if stop, why := w.check(now, true, t0, pulse, 0); stop {
			t.Fatalf("stopped at %s: %s", now.Sub(t0), why)
		}
	}
	stop, why := w.check(t0.Add(35*time.Second), true, t0, pulse, 0)
	if !stop || !strings.Contains(why, "heartbeat") {
		t.Fatalf("not stopped after 35 s without a pulse: %v %q", stop, why)
	}
	// A hold connection (Linux) doesn't keep a tunnel whose app hangs.
	w = watchState{}
	if stop, _ := w.check(t0.Add(35*time.Second), true, t0, pulse, 1); !stop {
		t.Fatal("a holder kept a tunnel without pulses")
	}
	// Nothing running: nothing to stop.
	w = watchState{}
	if stop, _ := w.check(t0.Add(time.Hour), false, t0, pulse, 0); stop {
		t.Fatal("stopped a tunnel that isn't running")
	}
}

func TestWatchdogKeepsTheRequestRuleForAppsThatDontPulse(t *testing.T) {
	var w watchState
	t0 := time.Unix(1_800_000_000, 0)
	if stop, _ := w.check(t0.Add(15*time.Second), true, t0, time.Time{}, 0); stop {
		t.Fatal("stopped after 15 s")
	}
	if stop, _ := w.check(t0.Add(20*time.Second), true, t0, time.Time{}, 1); stop {
		t.Fatal("stopped a held tunnel")
	}
	if stop, why := w.check(t0.Add(25*time.Second), true, t0, time.Time{}, 0); !stop || !strings.Contains(why, "no requests") {
		t.Fatalf("not stopped after 25 s without requests: %v %q", stop, why)
	}
}

func TestWatchdogGivesTheAppTimeAfterASleep(t *testing.T) {
	var w watchState
	t0 := time.Unix(1_800_000_000, 0)
	w.check(t0, true, t0, t0, 0)
	// An hour asleep: the last pulse is an hour old, but the app gets wakeGrace to notice.
	wake := t0.Add(time.Hour)
	if stop, _ := w.check(wake, true, t0, t0, 0); stop {
		t.Fatal("stopped right after the wake")
	}
	if stop, _ := w.check(wake.Add(10*time.Second), true, t0, t0, 0); stop {
		t.Fatal("stopped within the grace")
	}
	// The app pulsed after the wake: kept.
	if stop, _ := w.check(wake.Add(20*time.Second), true, t0, wake.Add(12*time.Second), 0); stop {
		t.Fatal("stopped although the app came back")
	}
	// It didn't: taken down once the grace is over.
	w = watchState{}
	w.check(t0, true, t0, t0, 0)
	w.check(wake, true, t0, t0, 0)
	stoppedAt := time.Duration(0)
	for now := wake.Add(watchdogTick); now.Before(wake.Add(time.Minute)); now = now.Add(watchdogTick) {
		if stop, _ := w.check(now, true, t0, t0, 0); stop {
			stoppedAt = now.Sub(wake)
			break
		}
	}
	if stoppedAt < wakeGrace || stoppedAt > wakeGrace+watchdogTick {
		t.Fatalf("a tunnel whose app didn't come back stopped %s after the wake", stoppedAt)
	}
}

func TestEventsAreCollectedOnce(t *testing.T) {
	_, start := eventsSince(^uint64(0))
	pushEvent(eventTunnelStopped, "test one")
	pushEvent(eventTunnelDied, "test two")
	list, seq := eventsSince(start)
	if len(list) != 2 || list[0].Kind != eventTunnelStopped || list[1].Detail != "test two" || seq != start+2 {
		t.Fatalf("events since %d: %+v, seq %d", start, list, seq)
	}
	if again, _ := eventsSince(seq); len(again) != 0 {
		t.Fatalf("seen again: %+v", again)
	}
	// Only the newest are kept.
	for i := 0; i < maxEvents+10; i++ {
		pushEvent(eventTunnelStopped, "flood")
	}
	if all, _ := eventsSince(0); len(all) != maxEvents {
		t.Fatalf("kept %d events", len(all))
	}
}

func TestHeartbeatRecordsThePulseAndHandsOutEvents(t *testing.T) {
	_, seq := eventsSince(^uint64(0))
	before := wallNow()
	pushEvent(eventShutdown, "test")
	got := heartbeat(request{Client: "test-client", Seq: seq})
	if len(got.Events) != 1 || got.Events[0].Kind != eventShutdown {
		t.Fatalf("heartbeat events: %+v", got)
	}
	if lastPulse().Before(before) {
		t.Fatal("the pulse wasn't recorded")
	}
}

func TestHelloRestartsOnlyIntoTheAppsCoreOnDisk(t *testing.T) {
	oldMode, oldRestart, oldStart := serviceMode, restartForUpdate, startBuild
	t.Cleanup(func() { serviceMode, restartForUpdate, startBuild = oldMode, oldRestart, oldStart })
	serviceMode = true
	restarted := make(chan struct{}, 1)
	restartForUpdate = func() { restarted <- struct{}{} }
	disk := diskBuild()
	if disk == "" {
		t.Skip("no executable to hash")
	}

	// Same core as the app's: nothing to do.
	startBuild = func() string { return disk }
	if r := hello(request{Client: "a", Build: disk}); r.Restarting || r.Build != disk {
		t.Fatalf("same build: %+v", r)
	}
	// The service runs an older core, the app's is on disk: restart.
	startBuild = func() string { return "old" }
	if r := hello(request{Client: "a", Build: disk}); !r.Restarting {
		t.Fatalf("older service didn't restart: %+v", r)
	}
	select {
	case <-restarted:
	case <-time.After(3 * time.Second):
		t.Fatal("no restart")
	}
	// The app's core isn't on disk either (an outdated installation): the app has to update it.
	if r := hello(request{Client: "a", Build: "something else"}); r.Restarting {
		t.Fatalf("restarted into a file that isn't the app's: %+v", r)
	}
	// An app that sends no build (older versions) never restarts the service.
	if r := hello(request{Client: "a"}); r.Restarting {
		t.Fatalf("restarted for an older app: %+v", r)
	}
}
