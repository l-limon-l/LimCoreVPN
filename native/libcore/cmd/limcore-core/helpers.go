package main

import (
	"encoding/json"
	"errors"
	"net"
	"strings"
	"sync"
)

// withoutKey drops a top-level key of a JSON object (the app's own keys Xray doesn't know).
func withoutKey(configJSON, key string) string {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON
	}
	if _, ok := config[key]; !ok {
		return configJSON
	}
	delete(config, key)
	out, err := json.Marshal(config)
	if err != nil {
		return configJSON
	}
	return string(out)
}

func hasTunInbound(config map[string]any) bool {
	inbounds, _ := config["inbounds"].([]any)
	for _, v := range inbounds {
		if inbound, ok := v.(map[string]any); ok && inbound["protocol"] == "tun" {
			return true
		}
	}
	return false
}

// physicalAddress is the local IPv4 address the system picks for the internet. Asked before the
// tunnel exists (the core is stopped first), so it's a real adapter's.
func physicalAddress() (string, error) {
	conn, err := net.Dial("udp4", "1.1.1.1:53")
	if err != nil {
		return "", err
	}
	defer conn.Close()
	ip := conn.LocalAddr().(*net.UDPAddr).IP
	if ip == nil || ip.IsLoopback() || ip.IsUnspecified() {
		return "", errors.New("no route to the internet")
	}
	return ip.String(), nil
}

// tailBuffer keeps the last lines of a helper program's output for an error message.
type tailBuffer struct {
	sync.Mutex
	lines []string
}

func (t *tailBuffer) add(line string) {
	t.Lock()
	defer t.Unlock()
	t.lines = append(t.lines, line)
	if len(t.lines) > 5 {
		t.lines = t.lines[len(t.lines)-5:]
	}
}

func (t *tailBuffer) String() string {
	t.Lock()
	defer t.Unlock()
	if len(t.lines) == 0 {
		return "no output"
	}
	return strings.Join(t.lines, "; ")
}
