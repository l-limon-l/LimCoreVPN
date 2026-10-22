//go:build linux && !android

package main

import (
	"bufio"
	"errors"
	"net"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

func TestProtectedDNSRoutesRootDomainToTun(t *testing.T) {
	commands := dnsCommands("LimCore", "1.1.1.1", true)
	want := [][]string{{"dns", "LimCore", "1.1.1.1"}, {"default-route", "LimCore", "yes"}, {"domain", "LimCore", "~."}}
	if !reflect.DeepEqual(commands, want) {
		t.Fatalf("commands = %v", commands)
	}
	if len(dnsCommands("LimCore", "1.1.1.1", false)) != 2 {
		t.Fatal("legacy DNS behavior changed")
	}
}

func TestProtectedDNSFailsWithoutSystemResolverOrOnPartialSetup(t *testing.T) {
	config := `{"limcoreDnsThroughVpn":true,"inbounds":[{"protocol":"tun","settings":{"name":"LimCore","dns":["1.1.1.1"]}}]}`
	var calls [][]string
	run := func(args ...string) ([]byte, error) {
		calls = append(calls, args)
		if len(calls) == 2 {
			return nil, errors.New("configuration failed")
		}
		return nil, nil
	}
	if err := configureDNS(config, "", run); err == nil || len(calls) != 0 {
		t.Fatal("missing resolver accepted")
	}
	if err := configureDNS(config, "resolvectl", run); err == nil {
		t.Fatal("partial DNS setup accepted")
	}
	dnsState.Lock()
	link := dnsState.link
	dnsState.link = ""
	dnsState.Unlock()
	if link != "LimCore" {
		t.Fatal("partially configured link was not saved for rollback")
	}
}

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

func TestHoldEndsWithTheApp(t *testing.T) {
	path := filepath.Join(t.TempDir(), "s.sock")
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	done := make(chan struct{})
	go func() {
		conn, err := listener.AcceptUnix()
		if err == nil {
			hold(conn, 7)
			conn.Close()
		}
		close(done)
	}()
	app, err := net.Dial("unix", path)
	if err != nil {
		t.Fatal(err)
	}
	line, err := bufio.NewReader(app).ReadString('\n')
	if err != nil || !strings.Contains(line, `"id":7`) {
		t.Fatalf("hold answered %q, %v", line, err)
	}
	if n := holders.Load(); n != 1 {
		t.Fatalf("holders = %d while the app holds", n)
	}
	app.Close()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("hold didn't end when the app went away")
	}
	if n := holders.Load(); n != 0 {
		t.Fatalf("holders = %d after the app left", n)
	}
}
