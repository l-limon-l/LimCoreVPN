package main

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"os"
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// The service's side of docs/happ-spec/happ-desktop.md A3: the app says hello with the core it
// ships, pulses every two seconds and collects the service's events with each pulse.
//
//	→ {"method":"hello","client":"…","build":"<sha256 of the app's core>"}
//	← {"build":"<sha256 the service started from>","elevated":true,"restarting":false,"seq":N}
//	→ {"method":"heartbeat","client":"…","seq":N}
//	← {"seq":M,"events":[{"seq":…,"kind":"tunnelStopped","detail":"…","at":…}]}
//
// A tunnel whose app stopped pulsing for pulseTimeout is taken down; an app that never pulsed
// (older versions) keeps the request watchdog (and on Linux its hold connection). After the
// machine slept the service waits wakeGrace before judging anyone: the app needs a moment to
// notice the wake itself.

const (
	pulseTimeout   = 30 * time.Second
	requestTimeout = 20 * time.Second
	wakeGrace      = 15 * time.Second
	watchdogTick   = 5 * time.Second
	// More than this between two ticks of watchdogTick: the machine slept.
	sleepGap = 15 * time.Second
	// Events the service keeps for apps to collect.
	maxEvents = 64
)

// Kinds of service events.
const (
	eventShutdown      = "shutdown"      // the service stops; detail: why
	eventTunnelStopped = "tunnelStopped" // the service took the tunnel down; detail: why
	eventTunnelDied    = "tunnelDied"    // the TUN provider exited by itself; detail: its last output
)

type serviceEvent struct {
	Seq    uint64 `json:"seq"`
	Kind   string `json:"kind"`
	Detail string `json:"detail,omitempty"`
	At     int64  `json:"at"`
}

var events struct {
	sync.Mutex
	list []serviceEvent
	next uint64
}

func pushEvent(kind, detail string) {
	events.Lock()
	defer events.Unlock()
	events.next++
	events.list = append(events.list, serviceEvent{Seq: events.next, Kind: kind, Detail: detail, At: time.Now().UnixMilli()})
	if len(events.list) > maxEvents {
		events.list = events.list[len(events.list)-maxEvents:]
	}
	if serviceMode {
		logf("event %s: %s", kind, detail)
	}
}

// eventsSince returns the events after seq and the newest seq.
func eventsSince(seq uint64) ([]serviceEvent, uint64) {
	events.Lock()
	defer events.Unlock()
	var out []serviceEvent
	for _, e := range events.list {
		if e.Seq > seq {
			out = append(out, e)
		}
	}
	return out, events.next
}

var pulses struct {
	sync.Mutex
	last map[string]time.Time
}

func pulse(client string, now time.Time) {
	if client == "" {
		return
	}
	pulses.Lock()
	defer pulses.Unlock()
	if pulses.last == nil {
		pulses.last = map[string]time.Time{}
	}
	pulses.last[client] = now
}

// lastPulse is the newest pulse of any app (zero if none ever pulsed).
func lastPulse() time.Time {
	pulses.Lock()
	defer pulses.Unlock()
	var newest time.Time
	for _, t := range pulses.last {
		if t.After(newest) {
			newest = t
		}
	}
	return newest
}

// wallNow is the wall clock without the monotonic reading: Linux's monotonic clock stops while
// the machine sleeps, and the gap is exactly what the watchdog looks for.
func wallNow() time.Time { return time.Now().Round(0) }

// startBuild is the SHA-256 of the executable the service started from; diskBuild that of the
// file there now (an update may have replaced it under the running service).
var startBuild = sync.OnceValue(func() string { return diskBuild() })

func diskBuild() string {
	exe, err := os.Executable()
	if err != nil {
		return ""
	}
	return fileSHA256(exe)
}

func fileSHA256(path string) string {
	f, err := os.Open(path)
	if err != nil {
		return ""
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return ""
	}
	return hex.EncodeToString(h.Sum(nil))
}

type helloResult struct {
	Build      string `json:"build"`
	Elevated   bool   `json:"elevated"`
	Restarting bool   `json:"restarting"`
	Seq        uint64 `json:"seq"`
}

// restartForUpdate restarts the service from the newer executable on disk (platform code); nil
// outside the service.
var restartForUpdate func()

func hello(req request) helloResult {
	pulse(req.Client, wallNow())
	_, seq := eventsSince(^uint64(0))
	result := helloResult{Build: startBuild(), Elevated: elevated(), Seq: seq}
	// The app ships a newer core and that core is already on disk (the update replaced it, the
	// running service is the old one): restart into it. Any other difference is an outdated
	// installation, which only the app can fix (it asks for administrator rights).
	if serviceMode && restartForUpdate != nil && req.Build != "" && req.Build != result.Build && diskBuild() == req.Build {
		result.Restarting = true
		logf("hello: the app ships the core on disk, this service runs an older one; restarting")
		go func() {
			time.Sleep(300 * time.Millisecond)
			pushEvent(eventShutdown, "restart for update")
			restartForUpdate()
		}()
	}
	return result
}

type heartbeatResult struct {
	Seq    uint64         `json:"seq"`
	Events []serviceEvent `json:"events,omitempty"`
}

func heartbeat(req request) heartbeatResult {
	pulse(req.Client, wallNow())
	list, seq := eventsSince(req.Seq)
	return heartbeatResult{Seq: seq, Events: list}
}

// watchState is the service watchdog's memory between ticks.
type watchState struct {
	lastTick   time.Time
	graceUntil time.Time
}

// check decides at [now] whether the tunnel must go: nobody pulsed for pulseTimeout, or (an app
// that doesn't pulse) nobody asked anything for requestTimeout and nobody holds it. Right
// after a sleep nobody is judged for wakeGrace.
func (w *watchState) check(now time.Time, running bool, lastRequest, lastPulse time.Time, holders int32) (stop bool, why string) {
	if !w.lastTick.IsZero() {
		if gap := now.Sub(w.lastTick); gap > sleepGap {
			w.graceUntil = now.Add(wakeGrace)
			if serviceMode {
				logf("watchdog: the machine slept (%s without a tick); the apps get %s to come back", gap.Round(time.Second), wakeGrace)
			}
		}
	}
	w.lastTick = now
	if !running || now.Before(w.graceUntil) {
		return false, ""
	}
	if !lastPulse.IsZero() {
		if idle := now.Sub(lastPulse); idle > pulseTimeout {
			return true, fmt.Sprintf("no heartbeat from the app for %s", idle.Round(time.Second))
		}
		return false, ""
	}
	if idle := now.Sub(lastRequest); holders == 0 && idle > requestTimeout {
		return true, fmt.Sprintf("no requests for %s, the app is gone", idle.Round(time.Second))
	}
	return false, ""
}

// serviceWatchdog takes down a tunnel nobody looks after (see watchState.check).
func serviceWatchdog(lastRequest func() time.Time, holders func() int32) {
	var w watchState
	for range time.Tick(watchdogTick) {
		stop, why := w.check(wallNow(), libcore.IsRunning(), lastRequest(), lastPulse(), holders())
		if !stop {
			continue
		}
		logf("watchdog: %s; stopping the tunnel", why)
		pushEvent(eventTunnelStopped, why)
		stopped()
		_ = stopCore()
	}
}

// awaitPulseAfter waits up to [limit] for an app that pulsed recently to pulse after [since]
// (and so collect the event just pushed); returns at once if no app is pulsing.
func awaitPulseAfter(since time.Time, limit time.Duration) {
	if p := lastPulse(); p.IsZero() || since.Sub(p) > pulseTimeout {
		return
	}
	for deadline := time.Now().Add(limit); time.Now().Before(deadline); time.Sleep(100 * time.Millisecond) {
		if lastPulse().After(since) {
			return
		}
	}
}
