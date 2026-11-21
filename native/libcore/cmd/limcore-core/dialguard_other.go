//go:build !windows

package main

// The dial guard is Windows-only (see dialguard_windows.go): on Linux the service's loop guard
// rule does that job, and Android's VpnService excludes the app itself from the tunnel.
func dialGuardStart(string) {}
func dialGuardStop()        {}
