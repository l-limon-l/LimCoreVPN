package main

import "github.com/l-limon-l/limcorevpn/native/libcore"

// Platform hooks around start and stop (the Linux service points the system DNS at the
// tunnel). prepareStart changes the config before the core starts; the others run after the
// core changed.
var (
	prepareStart = func(config string) string { return config }
	onStarted    = func(config string) error { return nil }
	onStopped    = func() {}
)

func started(config string) error { return onStarted(config) }

func stopped() { onStopped() }

// stopCore stops Xray and the byedpi it dialed through.
func stopCore() error {
	dialGuardStop()
	disengageSplitTunnel()
	stopTunProvider()
	stopByedpi()
	return libcore.Stop()
}
