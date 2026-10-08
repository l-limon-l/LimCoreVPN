package main

// Platform hooks around start and stop (the Linux service points the system DNS at the
// tunnel). Both run after the core changed.
var (
	onStarted = func(config string) {}
	onStopped = func() {}
)

func started(config string) { onStarted(config) }

func stopped() { onStopped() }
