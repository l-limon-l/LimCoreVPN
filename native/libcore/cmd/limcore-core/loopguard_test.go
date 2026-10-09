package main

import (
	"encoding/json"
	"testing"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

func TestWithLoopGuard(t *testing.T) {
	config := `{"inbounds":[{"protocol":"tun","tag":"tun-in","settings":{"name":"LimCore"}}],` +
		`"outbounds":[{"tag":"direct","protocol":"freedom"}],` +
		`"routing":{"rules":[{"port":53,"outboundTag":"direct"}]}}`
	out := withLoopGuard(config, []string{"192.168.3.30", "2001:db8::5"})
	var parsed struct {
		Outbounds []map[string]any `json:"outbounds"`
		Routing   struct {
			Rules []map[string]any `json:"rules"`
		} `json:"routing"`
	}
	if err := json.Unmarshal([]byte(out), &parsed); err != nil {
		t.Fatal(err)
	}
	if len(parsed.Routing.Rules) != 2 || parsed.Routing.Rules[0]["outboundTag"] != loopTag {
		t.Fatalf("rules: %v", parsed.Routing.Rules)
	}
	first := parsed.Routing.Rules[0]
	if src, _ := first["source"].([]any); len(src) != 2 || src[0] != "192.168.3.30" {
		t.Fatalf("source: %v", first["source"])
	}
	if first["network"] != "udp" {
		t.Fatalf("network: %v", first["network"])
	}
	if in, _ := first["inboundTag"].([]any); len(in) != 1 || in[0] != "tun-in" {
		t.Fatalf("inboundTag: %v", first["inboundTag"])
	}
	last := parsed.Outbounds[len(parsed.Outbounds)-1]
	if last["tag"] != loopTag || last["protocol"] != "blackhole" {
		t.Fatalf("outbounds: %v", parsed.Outbounds)
	}
	if err := libcore.CheckConfig(out); err != nil {
		t.Fatalf("xray refuses the config: %v", err)
	}

	for _, c := range []string{
		`{"inbounds":[{"protocol":"socks","tag":"s"}],"outbounds":[{"protocol":"freedom"}]}`,
		`not json`,
	} {
		if got := withLoopGuard(c, []string{"192.168.3.30"}); got != c {
			t.Fatalf("%s changed: %s", c, got)
		}
	}
	if got := withLoopGuard(config, nil); got != config {
		t.Fatalf("no addresses, config changed: %s", got)
	}
}

func TestLocalAddressesSkipTun(t *testing.T) {
	for _, a := range localAddresses(`{"inbounds":[{"protocol":"tun","settings":{"name":"lo"}}]}`) {
		if a == "127.0.0.1" || a == "::1" {
			t.Fatalf("loopback listed: %s", a)
		}
	}
	if names := tunNames(`{"inbounds":[{"protocol":"tun","settings":{"name":"LimCore"}}]}`); !names["LimCore"] {
		t.Fatalf("tun names: %v", names)
	}
}
