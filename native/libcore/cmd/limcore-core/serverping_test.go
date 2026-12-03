package main

import (
	"context"
	"encoding/json"
	"net"
	"strings"
	"sync"
	"testing"
)

func TestTCPPingTimesTheHandshake(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			conn.Close()
		}
	}()
	port := listener.Addr().(*net.TCPAddr).Port
	if ms, err := tcpPing("127.0.0.1", port, 2000); err != nil || ms < 1 {
		t.Fatalf("open port: %d %v", ms, err)
	}
	listener.Close()
	if _, err := tcpPing("127.0.0.1", port, 2000); err == nil {
		t.Fatal("closed port answered")
	}
	if _, err := tcpPing("127.0.0.1", 0, 2000); err == nil {
		t.Fatal("port 0 passed")
	}
}

func TestICMPPingAnswersLoopback(t *testing.T) {
	ms, err := icmpPing("127.0.0.1", 2000)
	if err != nil {
		// Linux without root needs net.ipv4.ping_group_range to cover the user's group.
		if strings.Contains(err.Error(), "permission") || strings.Contains(err.Error(), "not permitted") {
			t.Skip(err)
		}
		t.Fatal(err)
	}
	if ms < 1 {
		t.Fatalf("ms = %d", ms)
	}
}

func TestDelayMeasuresEveryAddress(t *testing.T) {
	oldLookup, oldDoH, oldMeasure := lookupAll, dohLookup, measureDelay
	t.Cleanup(func() { lookupAll, dohLookup, measureDelay = oldLookup, oldDoH, oldMeasure })
	lookupAll = func(_ context.Context, host string) ([]net.IP, error) {
		if host != "srv.example.com" {
			t.Errorf("looked up %s", host)
		}
		ips := []net.IP{net.ParseIP("2001:db8::1")}
		for _, a := range []string{"192.0.2.1", "192.0.2.2", "192.0.2.3", "192.0.2.4", "192.0.2.1"} {
			ips = append(ips, net.ParseIP(a))
		}
		return ips, nil
	}
	dohLookup = func(context.Context, string) []net.IP { t.Error("DoH asked"); return nil }
	var mu sync.Mutex
	measured := map[string]string{}
	measureDelay = func(config, _ string, _ int32, _ string, _ int32) (int64, error) {
		var c struct {
			Outbounds []struct {
				Settings struct {
					Vnext []struct {
						Address string `json:"address"`
					} `json:"vnext"`
				} `json:"settings"`
				StreamSettings struct {
					TLSSettings struct {
						ServerName string `json:"serverName"`
					} `json:"tlsSettings"`
				} `json:"streamSettings"`
			} `json:"outbounds"`
		}
		_ = json.Unmarshal([]byte(config), &c)
		address := c.Outbounds[0].Settings.Vnext[0].Address
		mu.Lock()
		measured[address] = c.Outbounds[0].StreamSettings.TLSSettings.ServerName
		mu.Unlock()
		switch address {
		case "192.0.2.2":
			return 40, nil
		case "192.0.2.3":
			return 90, nil
		}
		return -1, net.ErrClosed
	}
	config := `{"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"srv.example.com","port":443}]},"streamSettings":{"security":"tls"}}]}`
	ms, err := delayEveryAddress(config, "", 3000, "GET", 0)
	if err != nil || ms != 40 {
		t.Fatalf("best = %d, %v", ms, err)
	}
	// IPv4 first, duplicates dropped, four at most: the IPv6 address is the fifth.
	if _, v6 := measured["2001:db8::1"]; len(measured) != 4 || v6 {
		t.Fatalf("measured %v", measured)
	}
	for address, sni := range measured {
		if sni != "srv.example.com" {
			t.Errorf("%s: server name %q", address, sni)
		}
	}
}

func TestDelayFallsBackToDoHAndReportsFailure(t *testing.T) {
	oldLookup, oldDoH, oldMeasure := lookupAll, dohLookup, measureDelay
	t.Cleanup(func() { lookupAll, dohLookup, measureDelay = oldLookup, oldDoH, oldMeasure })
	lookupAll = func(context.Context, string) ([]net.IP, error) { return nil, &net.DNSError{IsNotFound: true} }
	asked := false
	dohLookup = func(context.Context, string) []net.IP { asked = true; return []net.IP{net.ParseIP("192.0.2.9")} }
	measureDelay = func(config, _ string, _ int32, _ string, _ int32) (int64, error) {
		if !strings.Contains(config, "192.0.2.9") {
			t.Errorf("config without the DoH address: %s", config)
		}
		return -1, net.ErrClosed
	}
	config := `{"outbounds":[{"tag":"proxy","protocol":"trojan","settings":{"servers":[{"address":"srv.example.com","port":443}]}}]}`
	if _, err := delayEveryAddress(config, "", 3000, "GET", 0); err == nil || !asked {
		t.Fatalf("err = %v, DoH asked = %v", err, asked)
	}
}

func TestParseDoHAnswer(t *testing.T) {
	body := `{"Status":0,"Answer":[{"name":"a.example","type":5,"data":"b.example."},{"type":1,"data":"192.0.2.1"},{"type":28,"data":"2001:db8::2"}]}`
	ips := parseDoHAnswer(strings.NewReader(body))
	if len(ips) != 2 || ips[0].String() != "192.0.2.1" || ips[1].String() != "2001:db8::2" {
		t.Fatalf("ips = %v", ips)
	}
}
