//go:build !windows

package main

import (
	"os"
	"strconv"
	"strings"
)

// processMemory: this process's resident set in bytes, 0 if unknown (happ-desktop.md B11).
func processMemory() int64 {
	data, err := os.ReadFile("/proc/self/statm")
	if err != nil {
		return 0
	}
	fields := strings.Fields(string(data))
	if len(fields) < 2 {
		return 0
	}
	pages, err := strconv.ParseInt(fields[1], 10, 64)
	if err != nil {
		return 0
	}
	return pages * int64(os.Getpagesize())
}
