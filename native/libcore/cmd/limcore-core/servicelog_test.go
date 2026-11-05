package main

import (
	"log"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestGoLogReachesServiceLog(t *testing.T) {
	writer, flags := log.Writer(), log.Flags()
	serviceLog.Lock()
	path := serviceLog.path
	serviceLog.Unlock()
	t.Cleanup(func() {
		log.SetOutput(writer)
		log.SetFlags(flags)
		serviceLog.Lock()
		serviceLog.path = path
		serviceLog.Unlock()
	})
	dir := t.TempDir()
	openServiceLog(dir)
	log.Println("Failed to create adapter")
	data, err := os.ReadFile(filepath.Join(dir, "service.log"))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasSuffix(string(data), "] Failed to create adapter\n") {
		t.Fatalf("%q", data)
	}
}
