package main

import (
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// serviceLog writes the service's own log (the app's "Лог службы" tab):
// %ProgramData%\LimCore\logs\service.log. Configs are never written, only what happened.
var serviceLog struct {
	sync.Mutex
	path string
}

func logf(format string, args ...any) {
	serviceLog.Lock()
	defer serviceLog.Unlock()
	if serviceLog.path == "" {
		return
	}
	if info, err := os.Stat(serviceLog.path); err == nil && info.Size() > 2<<20 {
		_ = os.Rename(serviceLog.path, serviceLog.path+".1")
	}
	f, err := os.OpenFile(serviceLog.path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		return
	}
	defer f.Close()
	fmt.Fprintf(f, "[%s] %s\n", time.Now().Format("02.01 15:04:05"), fmt.Sprintf(format, args...))
}

func openServiceLog(dir string) {
	serviceLog.Lock()
	serviceLog.path = filepath.Join(dir, "service.log")
	serviceLog.Unlock()
	// Wintun says why an adapter failed only through Go's log, and a service has no stderr.
	log.SetFlags(0)
	log.SetOutput(serviceLogWriter{})
}

type serviceLogWriter struct{}

func (serviceLogWriter) Write(p []byte) (int, error) {
	logf("%s", strings.TrimRight(string(p), "\r\n"))
	return len(p), nil
}
