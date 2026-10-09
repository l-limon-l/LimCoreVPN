package main

import (
	"encoding/json"
	"net"
)

// loopTag is the blackhole that takes UDP which comes into the tunnel from the machine's own
// network addresses.
const loopTag = "limcore-loop"

// Apps sending through the tunnel get its own address as the source. A UDP packet from an
// address of a physical interface is one of the core's own direct packets the system routed
// back into the tunnel: sent on again, it comes back again, each time from a new socket, until
// the ports run out and the whole network stops (seen on a Steam Deck with QUIC sent direct).
// Otherwise it comes from a socket opened before the tunnel came up (QUIC then falls back to
// TCP). TCP from such addresses is left alone: apps bound to the Wi-Fi address keep working.

// withLoopGuard puts a first rule into config sending UDP that reaches its tun inbound from one
// of addrs to a blackhole. Without a tun inbound or addresses the config stays as it is.
func withLoopGuard(configJSON string, addrs []string) string {
	if len(addrs) == 0 {
		return configJSON
	}
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON
	}
	var tags []any
	inbounds, _ := config["inbounds"].([]any)
	for _, v := range inbounds {
		if in, ok := v.(map[string]any); ok && in["protocol"] == "tun" {
			if tag, ok := in["tag"].(string); ok && tag != "" {
				tags = append(tags, tag)
			}
		}
	}
	if len(tags) == 0 {
		return configJSON
	}
	sources := make([]any, len(addrs))
	for i, a := range addrs {
		sources[i] = a
	}
	routing, _ := config["routing"].(map[string]any)
	if routing == nil {
		routing = map[string]any{}
	}
	rules, _ := routing["rules"].([]any)
	rule := map[string]any{"inboundTag": tags, "source": sources, "network": "udp", "outboundTag": loopTag}
	routing["rules"] = append([]any{rule}, rules...)
	config["routing"] = routing
	outbounds, _ := config["outbounds"].([]any)
	config["outbounds"] = append(outbounds, map[string]any{"tag": loopTag, "protocol": "blackhole"})
	out, err := json.Marshal(config)
	if err != nil {
		return configJSON
	}
	return string(out)
}

// tunNames are the names of the config's tun interfaces (their addresses are the tunnel's own).
func tunNames(configJSON string) map[string]bool {
	var parsed struct {
		Inbounds []struct {
			Protocol string `json:"protocol"`
			Settings struct {
				Name string `json:"name"`
			} `json:"settings"`
		} `json:"inbounds"`
	}
	names := map[string]bool{}
	if json.Unmarshal([]byte(configJSON), &parsed) == nil {
		for _, in := range parsed.Inbounds {
			if in.Protocol == "tun" && in.Settings.Name != "" {
				names[in.Settings.Name] = true
			}
		}
	}
	return names
}

// localAddresses lists the unicast addresses of the machine's interfaces except loopback,
// link-local ones and the config's tun.
func localAddresses(configJSON string) []string {
	skip := tunNames(configJSON)
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	var out []string
	for _, iface := range ifaces {
		if skip[iface.Name] || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			ipNet, ok := a.(*net.IPNet)
			if !ok || ipNet.IP.IsLoopback() || ipNet.IP.IsLinkLocalUnicast() || ipNet.IP.IsUnspecified() {
				continue
			}
			out = append(out, ipNet.IP.String())
		}
	}
	return out
}
