//go:build !windows

package main

// Split tunnelling through a driver exists on Windows only; elsewhere Xray's process rules do it.
func engageSplitTunnel([]string, string) error     { return nil }
func engageSplitTunnelOnly([]string, string) error { return nil }
func disengageSplitTunnel()                    {}
func resetSplitTunnel()                        {}
func removeSplitDriverService()                {}
func splitApps([]string) []string              { return nil }
