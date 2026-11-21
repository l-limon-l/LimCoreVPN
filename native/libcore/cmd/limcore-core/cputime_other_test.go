//go:build !windows

package main

import (
	"testing"
	"time"
)

// utime and stime are the 14th and 15th fields; a name with spaces and ')' doesn't shift them.
func TestParseProcStat(t *testing.T) {
	stat := "4242 (sing box) x) S 1 4242 4242 0 -1 4194560 1234 0 0 0 250 50 0 0 20 0 9 0 100 1000 200"
	got, err := parseProcStat(stat)
	if err != nil || got != 3*time.Second {
		t.Fatalf("got %v, %v", got, err)
	}
	if _, err := parseProcStat("garbage"); err == nil {
		t.Fatal("garbage parsed")
	}
}
