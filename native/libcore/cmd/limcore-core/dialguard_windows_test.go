package main

import (
	"context"
	"net"
	"testing"
	"time"

	"golang.org/x/sys/windows"
)

func withDialGuard(t *testing.T, i4, i6 uint32) {
	t.Helper()
	dialGuard.index4.Store(i4)
	dialGuard.index6.Store(i6)
	dialGuard.active.Store(true)
	t.Cleanup(func() { dialGuard.active.Store(false) })
}

func TestTunInboundName(t *testing.T) {
	config := `{"inbounds":[{"protocol":"socks","tag":"socks"},{"protocol":"tun","tag":"tun-in","settings":{"name":"LimCore"}}]}`
	if got := tunInboundName(config); got != "LimCore" {
		t.Fatalf("got %q", got)
	}
	if got := tunInboundName(`{"inbounds":[{"protocol":"socks"}]}`); got != "" {
		t.Fatalf("no tun inbound: got %q", got)
	}
}

// Without any physical network the core's sockets fail at once instead of going round through the tunnel.
func TestDialGuardOfflineFailsFast(t *testing.T) {
	withDialGuard(t, 0, 0)
	d := net.Dialer{Control: dialGuardControl, Timeout: 5 * time.Second}
	start := time.Now()
	if conn, err := d.Dial("tcp4", "192.0.2.1:443"); err == nil {
		conn.Close()
		t.Fatal("tcp4 dial went through")
	}
	if conn, err := d.Dial("tcp", "[2001:db8::1]:443"); err == nil {
		conn.Close()
		t.Fatal("tcp6 dial went through")
	}
	lc := net.ListenConfig{Control: dialGuardControl}
	for _, network := range []string{"udp4", "udp"} {
		if pc, err := lc.ListenPacket(context.Background(), network, ":0"); err == nil {
			pc.Close()
			t.Fatalf("%s socket opened", network)
		}
	}
	if took := time.Since(start); took > time.Second {
		t.Fatalf("failing took %v", took)
	}
	// Loopback stays reachable.
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	conn, err := d.Dial("tcp4", l.Addr().String())
	if err != nil {
		t.Fatalf("loopback: %v", err)
	}
	conn.Close()
}

// With a network the sockets are bound to it and open normally.
func TestDialGuardBindsToPhysical(t *testing.T) {
	i4, i6 := physicalIndex(windows.AF_INET, 0), physicalIndex(windows.AF_INET6, 0)
	if i4 == 0 && i6 == 0 {
		t.Skip("no network on this machine")
	}
	withDialGuard(t, i4, i6)
	lc := net.ListenConfig{Control: dialGuardControl}
	for _, network := range []string{"udp4", "udp"} {
		pc, err := lc.ListenPacket(context.Background(), network, ":0")
		if err != nil {
			t.Fatalf("%s: %v", network, err)
		}
		pc.Close()
	}
	if i4 != 0 {
		d := net.Dialer{Control: dialGuardControl, Timeout: 5 * time.Second}
		conn, err := d.Dial("udp4", "192.0.2.1:53")
		if err != nil {
			t.Fatalf("udp4 dial: %v", err)
		}
		conn.Close()
	}
}
