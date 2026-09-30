//go:build windows

package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"sync"
	"testing"
	"time"
)

// pipeRequest does what the app's ServicePipe does: one request line, one response line.
func pipeRequest(t *testing.T, pipe, request string) response {
	t.Helper()
	var f *os.File
	var err error
	for i := 0; i < 50; i++ {
		if f, err = os.OpenFile(pipe, os.O_RDWR, 0); err == nil {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if _, err := f.Write([]byte(request + "\n")); err != nil {
		t.Fatal(err)
	}
	line, err := bufio.NewReader(f).ReadBytes('\n')
	if err != nil {
		t.Fatal(err)
	}
	var resp response
	if err := json.Unmarshal(line, &resp); err != nil {
		t.Fatalf("%s: %v", line, err)
	}
	return resp
}

func TestPipeServesRequests(t *testing.T) {
	pipe := fmt.Sprintf(`\\.\pipe\limcore-test-%d`, time.Now().UnixNano())
	serviceMode = true
	serviceLogDir = t.TempDir()
	defer func() { serviceMode = false }()
	go func() { _ = servePipe(pipe) }()

	if resp := pipeRequest(t, pipe, `{"id":1,"method":"version"}`); resp.Error != "" || resp.ID != 1 {
		t.Fatalf("version: %+v", resp)
	}
	// Configs are checked on the service's side.
	bad := `{"id":2,"method":"check","config":"{\"outbounds\":[{\"protocol\":\"freedom\",\"streamSettings\":{\"tlsSettings\":{\"certificates\":[{\"keyFile\":\"C:\\x\"}]}}}]}"}`
	if resp := pipeRequest(t, pipe, bad); resp.Error == "" {
		t.Fatal("a config with a file path was accepted")
	}
	good := `{"id":3,"method":"check","config":"{\"outbounds\":[{\"protocol\":\"freedom\"}]}"}`
	if resp := pipeRequest(t, pipe, good); resp.Error != "" {
		t.Fatalf("check: %s", resp.Error)
	}

	// Many clients at once (stats every second while delay tests run).
	var wg sync.WaitGroup
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			resp := pipeRequest(t, pipe, fmt.Sprintf(`{"id":%d,"method":"stats"}`, 100+id))
			if resp.Error != "" || resp.ID != int64(100+id) {
				t.Errorf("stats %d: %+v", id, resp)
			}
		}(i)
	}
	wg.Wait()
}

func TestPipeRefusesSecondServer(t *testing.T) {
	pipe := fmt.Sprintf(`\\.\pipe\limcore-test-dup-%d`, time.Now().UnixNano())
	go func() { _ = servePipe(pipe) }()
	pipeRequest(t, pipe, `{"id":1,"method":"version"}`)
	// FILE_FLAG_FIRST_PIPE_INSTANCE: nobody can squat on the service's pipe name.
	if err := servePipe(pipe); err == nil {
		t.Fatal("a second server took the same pipe name")
	}
}
