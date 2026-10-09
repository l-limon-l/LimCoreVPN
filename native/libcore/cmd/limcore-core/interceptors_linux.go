//go:build linux && !android

package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// findInterceptors looks through /proc for zapret's programs and the systemd unit running each.
func findInterceptors() ([]interceptor, error) {
	return findInterceptorsIn("/proc")
}

func findInterceptorsIn(proc string) ([]interceptor, error) {
	entries, err := os.ReadDir(proc)
	if err != nil {
		return nil, err
	}
	var found []interceptor
	for _, e := range entries {
		pid, err := strconv.Atoi(e.Name())
		if err != nil {
			continue
		}
		comm, err := os.ReadFile(filepath.Join(proc, e.Name(), "comm"))
		if err != nil {
			continue
		}
		name, ok := interceptorName(strings.TrimSpace(string(comm)))
		if !ok {
			continue
		}
		cgroup, _ := os.ReadFile(filepath.Join(proc, e.Name(), "cgroup"))
		found = append(found, interceptor{Name: name, PID: pid, Service: systemUnit(string(cgroup))})
	}
	return found, nil
}

// systemUnit is the system service in a process's cgroup ("0::/system.slice/zapret.service"),
// or "" for a process of a user session or outside systemd.
func systemUnit(cgroup string) string {
	for _, line := range strings.Split(cgroup, "\n") {
		parts := strings.SplitN(line, ":", 3)
		if len(parts) != 3 || !strings.HasPrefix(parts[2], "/system.slice/") {
			continue
		}
		unit := strings.Split(strings.TrimPrefix(parts[2], "/system.slice/"), "/")[0]
		if strings.HasSuffix(unit, ".service") {
			return unit
		}
	}
	return ""
}

func stopInterceptor(f interceptor) error {
	if f.Service != "" {
		if out, err := exec.Command("systemctl", "stop", f.Service).CombinedOutput(); err != nil {
			return fmt.Errorf("systemctl stop %s: %v %s", f.Service, err, strings.TrimSpace(string(out)))
		}
		return nil
	}
	if err := syscall.Kill(f.PID, syscall.SIGTERM); err != nil {
		return fmt.Errorf("stop %s (%d): %w", f.Name, f.PID, err)
	}
	for i := 0; i < 20; i++ {
		if syscall.Kill(f.PID, 0) != nil {
			return nil
		}
		time.Sleep(100 * time.Millisecond)
	}
	return syscall.Kill(f.PID, syscall.SIGKILL)
}
