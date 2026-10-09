//go:build linux && !android

package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestFindInterceptorsIn(t *testing.T) {
	proc := t.TempDir()
	write := func(pid, comm, cgroup string) {
		dir := filepath.Join(proc, pid)
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
		_ = os.WriteFile(filepath.Join(dir, "comm"), []byte(comm+"\n"), 0o644)
		_ = os.WriteFile(filepath.Join(dir, "cgroup"), []byte(cgroup), 0o644)
	}
	write("101", "nfqws", "0::/system.slice/zapret.service\n")
	write("102", "tpws", "0::/user.slice/user-1000.slice/session-2.scope\n")
	write("103", "firefox", "0::/user.slice\n")
	write("self", "nfqws", "")
	found, err := findInterceptorsIn(proc)
	if err != nil {
		t.Fatal(err)
	}
	if len(found) != 2 {
		t.Fatalf("found %v", found)
	}
	byPID := map[int]interceptor{}
	for _, f := range found {
		byPID[f.PID] = f
	}
	if f := byPID[101]; f.Name != "zapret" || f.Label != "zapret (nfqws)" || f.Service != "zapret.service" {
		t.Fatalf("nfqws: %+v", f)
	}
	if f := byPID[102]; f.Name != "zapret" || f.Service != "" {
		t.Fatalf("tpws: %+v", f)
	}
	if names := interceptorNames(found); len(names) != 1 || names[0] != "zapret" {
		t.Fatalf("names %v", names)
	}
}

func TestInterceptorName(t *testing.T) {
	for exe, want := range map[string]string{"winws.exe": "zapret", "GoodbyeDPI.exe": "GoodbyeDPI", "nfqws": "zapret", "ciadpi.exe": "ByeDPI"} {
		if got, ok := interceptorName(exe); !ok || got != want {
			t.Fatalf("%s: %q %v", exe, got, ok)
		}
	}
	if _, ok := interceptorName("chrome.exe"); ok {
		t.Fatal("chrome.exe counted")
	}
}
