//go:build !windows

package main

import "fmt"

// The system service exists on Windows only.
func runCommand(command string, _ []string) error {
	return fmt.Errorf("unknown command %q", command)
}
