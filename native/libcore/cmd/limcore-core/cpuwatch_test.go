package main

import (
	"fmt"
	"os"
	"os/exec"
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

// The busy function shows up in the summary, under a name the report scrubber leaves alone.
func TestProfileSummary(t *testing.T) {
	stop := make(chan struct{})
	go spin(stop)
	summary := profileSummary(time.Second)
	close(stop)
	if !strings.Contains(summary, "== flat") || !strings.Contains(summary, "limcore-core!spin") {
		t.Fatalf("summary:\n%s", summary)
	}
	t.Log(summary)
}

// A helper that spins (here: this test binary run again as a spinner) is caught by its pid, a
// quiet one isn't, and a program that quit is forgotten.
func TestSampleCPUFindsBusyHelper(t *testing.T) {
	if os.Getenv("LIMCORE_SPIN") == "1" {
		spin(make(chan struct{}))
		return
	}
	cmd := exec.Command(os.Args[0], "-test.run=^TestSampleCPUFindsBusyHelper$")
	cmd.Env = append(os.Environ(), "LIMCORE_SPIN=1")
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer cmd.Process.Kill()
	helper := watchedProcess{name: "spinner", pid: cmd.Process.Pid}
	quiet := watchedProcess{name: "core"} // this test, mostly asleep
	series := map[string]*cpuSeries{}
	start := time.Now()
	var busy []*cpuSeries
	for i := 0; i <= cpuWindow; i++ {
		time.Sleep(250 * time.Millisecond)
		// A window of 1 s instead of a minute: the spinner takes a whole core of it.
		busy = sampleCPU(series, []watchedProcess{quiet, helper}, start.Add(time.Duration(i)*time.Second/4), 0)
	}
	if len(busy) != 1 || busy[0].process.name != "spinner" {
		names := []string{}
		for _, s := range busy {
			names = append(names, fmt.Sprintf("%s %.2f", s.process.name, s.cores))
		}
		t.Fatalf("busy: %v (series %d)", names, len(series))
	}
	report := cpuReport(busy[0], series)
	if !strings.HasPrefix(report, "high CPU in spinner\n") || strings.Contains(report, "== flat") {
		t.Fatalf("report:\n%s", report)
	}
	t.Log(report)
	_ = cmd.Process.Kill()
	_ = cmd.Wait()
	sampleCPU(series, []watchedProcess{quiet, helper}, start.Add(2*time.Second), 0)
	if _, ok := series[fmt.Sprintf("spinner:%d", helper.pid)]; ok {
		t.Fatal("the quit helper is still watched")
	}
}
