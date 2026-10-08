//go:build linux && !android

package main

import (
	"strings"
	"testing"
)

func TestTunDNS(t *testing.T) {
	config := `{"inbounds":[{"protocol":"socks","tag":"x"},{"protocol":"tun","tag":"tun-in","settings":{"name":"LimCore","dns":[" 1.1.1.1 "]}}]}`
	if name, server := tunDNS(config); name != "LimCore" || server != "1.1.1.1" {
		t.Fatalf("got %q %q", name, server)
	}
	for _, c := range []string{
		`{"inbounds":[{"protocol":"tun","settings":{"name":"LimCore"}}]}`,
		`{"inbounds":[{"protocol":"tun","settings":{"name":"LimCore","dns":["not an ip"]}}]}`,
		`{"inbounds":[{"protocol":"tun","settings":{"dns":["1.1.1.1"]}}]}`,
		`not json`,
	} {
		if name, server := tunDNS(c); name != "" || server != "" {
			t.Fatalf("%s: got %q %q", c, name, server)
		}
	}
}

func TestUnit(t *testing.T) {
	text := unit("/var/lib/limcore/bin/limcore-core")
	for _, line := range []string{"ExecStart=/var/lib/limcore/bin/limcore-core -service", "WantedBy=multi-user.target", "Restart=on-failure"} {
		if !strings.Contains(text, line) {
			t.Fatalf("unit has no %q in %s", line, text)
		}
	}
}
