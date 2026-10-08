package main

import (
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// What the running connection was started with, for status: an app that starts while the
// service still holds a tunnel (Linux keeps it up after the app is gone) shows it as connected.
var connection struct {
	sync.Mutex
	meta    string
	since   int64
	persist bool
}

// Platform hooks around start and stop (the Linux service saves the connection for the next
// boot and points the system DNS at the tunnel). Both run after the core changed.
var (
	onStarted = func(req request, config string) {}
	onStopped = func() {}
)

func started(req request, config string) {
	connection.Lock()
	connection.meta = req.Meta
	connection.since = time.Now().UnixMilli()
	connection.persist = req.Persist
	connection.Unlock()
	onStarted(req, config)
}

func stopped() {
	connection.Lock()
	connection.meta = ""
	connection.since = 0
	connection.persist = false
	connection.Unlock()
	onStopped()
}

func status() map[string]any {
	connection.Lock()
	defer connection.Unlock()
	running := libcore.IsRunning()
	result := map[string]any{"running": running, "service": serviceMode}
	if running {
		result["meta"] = connection.meta
		result["since"] = connection.since
		result["persist"] = connection.persist
	}
	return result
}

func persistent() bool {
	connection.Lock()
	defer connection.Unlock()
	return connection.persist
}
