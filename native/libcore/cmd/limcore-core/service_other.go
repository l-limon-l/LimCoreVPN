//go:build !windows && (!linux || android)

package main

import "fmt"

// The system service exists on Windows and Linux only.
func runCommand(command string, _ []string) error {
	return fmt.Errorf("unknown command %q", command)
}
