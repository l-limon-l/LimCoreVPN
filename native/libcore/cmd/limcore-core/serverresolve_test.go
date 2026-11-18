package main

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"testing"
)

const resolveConfig = `{"inbounds":[{"tag":"tun-in","protocol":"tun","settings":{"name":"LimCore"}}],
"outbounds":[
 {"tag":"ws","protocol":"vless","settings":{"vnext":[{"address":"a.example.com","port":443,"users":[{"id":"x"}]}]},
  "streamSettings":{"network":"ws","security":"tls","tlsSettings":{},"wsSettings":{"path":"/w"}}},
 {"tag":"reality","protocol":"vless","settings":{"vnext":[{"address":"b.example.com","port":443,"users":[{"id":"x"}]}]},
  "streamSettings":{"network":"xhttp","security":"reality","realitySettings":{"serverName":"cover.example.net"}}},
 {"tag":"named","protocol":"trojan","settings":{"servers":[{"address":"a.example.com","port":8443,"password":"p"}]},
  "streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"serverName":"sni.example.org"}}},
 {"tag":"plain","protocol":"vless","settings":{"vnext":[{"address":"b.example.com","port":80,"users":[{"id":"x"}]}]},
  "streamSettings":{"network":"httpupgrade"}},
 {"tag":"dead","protocol":"vless","settings":{"vnext":[{"address":"dead.example.com","port":443,"users":[{"id":"x"}]}]}},
 {"tag":"ip","protocol":"vless","settings":{"vnext":[{"address":"203.0.113.9","port":443,"users":[{"id":"x"}]}]}},
 {"tag":"direct","protocol":"freedom"}]}`

func stubLookups(t *testing.T) *int {
	t.Helper()
	oldLookup, oldStop := lookupServer, stopRunningCore
	t.Cleanup(func() { lookupServer, stopRunningCore = oldLookup, oldStop })
	stops := new(int)
	stopRunningCore = func() { *stops++ }
	lookupServer = func(_ context.Context, host string) ([]net.IP, error) {
		switch host {
		case "a.example.com":
			return []net.IP{net.ParseIP("198.51.100.1")}, nil
		case "b.example.com":
			return []net.IP{net.ParseIP("198.51.100.2")}, nil
		}
		return nil, errors.New("no such host")
	}
	return stops
}

func outboundByTag(t *testing.T, raw, tag string) map[string]any {
	t.Helper()
	var config map[string]any
	if err := json.Unmarshal([]byte(raw), &config); err != nil {
		t.Fatal(err)
	}
	for _, v := range config["outbounds"].([]any) {
		if o := v.(map[string]any); o["tag"] == tag {
			return o
		}
	}
	t.Fatalf("no outbound %s", tag)
	return nil
}

func address(o map[string]any) string {
	return serverObjects(o)[0]["address"].(string)
}

func TestResolveServersForTun(t *testing.T) {
	stops := stubLookups(t)
	out := resolveServersForTun(resolveConfig, false)
	if *stops != 1 {
		t.Fatalf("the old core should stop before the lookups, stops %d", *stops)
	}

	ws := outboundByTag(t, out, "ws")
	stream := ws["streamSettings"].(map[string]any)
	// Host stays empty: Xray takes it from the TLS server name, which is now the name.
	if address(ws) != "198.51.100.1" || stream["tlsSettings"].(map[string]any)["serverName"] != "a.example.com" ||
		stream["wsSettings"].(map[string]any)["host"] != nil || stream["wsSettings"].(map[string]any)["path"] != "/w" {
		t.Fatalf("ws: %v", ws)
	}

	reality := outboundByTag(t, out, "reality")
	stream = reality["streamSettings"].(map[string]any)
	if address(reality) != "198.51.100.2" || stream["realitySettings"].(map[string]any)["serverName"] != "cover.example.net" ||
		stream["xhttpSettings"] != nil {
		t.Fatalf("reality: %v", reality)
	}

	named := outboundByTag(t, out, "named")
	if address(named) != "198.51.100.1" || named["streamSettings"].(map[string]any)["tlsSettings"].(map[string]any)["serverName"] != "sni.example.org" {
		t.Fatalf("a set server name must stay: %v", named)
	}
	plain := outboundByTag(t, out, "plain")
	if address(plain) != "198.51.100.2" || plain["streamSettings"].(map[string]any)["httpupgradeSettings"].(map[string]any)["host"] != "b.example.com" {
		t.Fatalf("without TLS the Host must keep the name: %v", plain)
	}
	if got := address(outboundByTag(t, out, "dead")); got != "dead.example.com" {
		t.Fatalf("an unresolved name stays: %s", got)
	}
	if got := address(outboundByTag(t, out, "ip")); got != "203.0.113.9" {
		t.Fatalf("an address stays: %s", got)
	}
}

func TestResolveServersOnlyForTunnels(t *testing.T) {
	stops := stubLookups(t)
	proxyOnly := `{"inbounds":[{"tag":"socks","protocol":"socks","port":10808}],"outbounds":[{"tag":"p","protocol":"vless","settings":{"vnext":[{"address":"a.example.com","port":443}]}}]}`
	if out := resolveServersForTun(proxyOnly, false); out != proxyOnly {
		t.Fatalf("a proxy-only config changed: %s", out)
	}
	if out := resolveServersForTun(proxyOnly, true); address(outboundByTag(t, out, "p")) != "198.51.100.1" {
		t.Fatalf("a TUN provider's config should be resolved: %s", out)
	}
	through := `{"limcoreDnsThroughVpn":true,"inbounds":[{"protocol":"tun"}],"outbounds":[{"tag":"p","protocol":"vless","settings":{"vnext":[{"address":"a.example.com","port":443}]}}]}`
	if out := resolveServersForTun(through, false); out != through {
		t.Fatalf("DNS through the VPN must be left to its bootstraps: %s", out)
	}
	if *stops != 1 {
		t.Fatalf("stops %d", *stops)
	}
}
