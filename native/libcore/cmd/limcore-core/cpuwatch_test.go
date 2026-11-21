package main

import (
	"strings"
	"testing"
	"time"
)

func spin(stop <-chan struct{}) {
	x := 0
	for {
		select {
		case <-stop:
			return
		default:
			for i := 0; i < 1000; i++ {
				x += i
			}
		}
	}
}

func TestProcessCPUTime(t *testing.T) {
	before, err := processCPUTime()
	if err != nil {
		t.Fatal(err)
	}
	stop := make(chan struct{})
	go spin(stop)
	time.Sleep(300 * time.Millisecond)
	close(stop)
	after, _ := processCPUTime()
	if after-before < 100*time.Millisecond {
		t.Fatalf("spinning 300 ms counted %v", after-before)
	}
}

// The busy function shows up in the summary.
func TestProfileSummary(t *testing.T) {
	stop := make(chan struct{})
	go spin(stop)
	summary := profileSummary(time.Second)
	close(stop)
	if !strings.Contains(summary, "== flat") || !strings.Contains(summary, "limcore-core.spin") {
		t.Fatalf("summary:\n%s", summary)
	}
	t.Log(summary)
}
