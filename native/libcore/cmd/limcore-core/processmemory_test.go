package main

import "testing"

func TestProcessMemoryIsReported(t *testing.T) {
	ballast := make([]byte, 32<<20)
	for i := range ballast {
		ballast[i] = byte(i)
	}
	if m := processMemory(); m < 32<<20 {
		t.Fatalf("memory = %d, with 32 MiB in use", m)
	}
	_ = ballast[len(ballast)-1]
}
