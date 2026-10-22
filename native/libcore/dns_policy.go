package libcore

import (
	"encoding/json"
	"fmt"
	"net"
	"runtime"
	"sort"
	"strings"
)

// DNS protection is a runtime policy: stored subscriptions remain untouched. Keep
// it here so Android, Qt and Compose use the same rules, after per-app routing.
const dnsPolicyKey = "limcoreDnsThroughVpn"

// dnsBootstrapSystemFallback: on Android the app (and so the core) is outside the tunnel, so the
// system resolver can still find the VPN servers when both DoH bootstraps are blocked (as they
// are on some Russian networks) instead of the connection failing. Only the servers' own names go
// there. On desktops the system resolver points into the tunnel itself, so there is no fallback.
var dnsBootstrapSystemFallback = runtime.GOOS == "android"

// dnsBootstrapTimeoutMs bounds each DoH bootstrap attempt, so a blocked one doesn't stall connecting.
const dnsBootstrapTimeoutMs = 3000

func prepareDNSPolicy(raw string) (string, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(raw), &config); err != nil {
		return raw, err
	}
	if enabled, _ := config[dnsPolicyKey].(bool); !enabled {
		return raw, nil
	}
	delete(config, dnsPolicyKey)
	routing := objectField(config, "routing")
	outbounds, _ := config["outbounds"].([]any)
	rules, _ := routing["rules"].([]any)
	// Avoid collisions even with provider-defined tags.
	used := map[string]bool{}
	for _, field := range []any{config["inbounds"], config["outbounds"], routing["balancers"]} {
		items, _ := field.([]any)
		for _, item := range items {
			obj, _ := item.(map[string]any)
			tag, _ := obj["tag"].(string)
			used[tag] = true
		}
	}
	unique := func(base string) string {
		tag := base
		for {
			conflict := used[tag]
			for _, value := range outbounds {
				out, _ := value.(map[string]any)
				prefix, _ := out["tag"].(string)
				conflict = conflict || (prefix != "" && strings.HasPrefix(tag, prefix))
			}
			if !conflict {
				break
			}
			tag = "_" + tag
		}
		used[tag] = true
		return tag
	}
	dnsTag := unique("limcore-vpn-dns")
	dnsOut := unique("limcore-vpn-dns-out")
	forwardTag := unique("limcore-vpn-dns-forward")

	safe := map[string]bool{}
	var first string
	for _, value := range outbounds {
		out, _ := value.(map[string]any)
		if !dnsProxyProtocol(out["protocol"]) || out["tag"] == "limcore-byedpi" {
			continue
		}
		tag, _ := out["tag"].(string)
		if tag == "" {
			tag = unique("limcore-dns-proxy")
			out["tag"] = tag
		}
		safe[tag] = true
		if first == "" {
			first = tag
		}
		// Resolve transport endpoints with the scoped bootstrap below. Force*
		// prevents an unsuccessful lookup falling back to the OS resolver.
		sockopt := objectField(objectField(out, "streamSettings"), "sockopt")
		// IPv4 first: Xray picks a random address among both families with plain ForceIP, and a
		// network with broken IPv6 then fails every other connection to the server.
		strategy, _ := sockopt["domainStrategy"].(string)
		if !strings.HasPrefix(strategy, "Force") {
			sockopt["domainStrategy"] = "ForceIPv4v6"
		}
	}
	if first == "" {
		return raw, fmt.Errorf("DNS through VPN: no supported proxy outbound; disable DNS through VPN to use the configuration's DNS")
	}
	targetKey, target := "outboundTag", first
	// Follow the subscription's catch-all proxy/balancer. Clone the balancer
	// for DNS: a provider's direct fallback must never carry DNS on failure.
	for i := len(rules) - 1; i >= 0; i-- {
		rule, _ := rules[i].(map[string]any)
		if !dnsCatchAll(rule) {
			continue
		}
		if tag, _ := rule["outboundTag"].(string); safe[tag] {
			target = tag
			break
		}
		balancerTag, _ := rule["balancerTag"].(string)
		balancers, _ := routing["balancers"].([]any)
		found := false
		for _, value := range balancers {
			balancer, _ := value.(map[string]any)
			if balancerTag == "" || balancer["tag"] != balancerTag {
				continue
			}
			selectors, _ := balancer["selector"].([]any)
			var members []any
			// Xray selectors are prefixes, not exact tag matches. Check every
			// resulting member rather than trusting a selector's name.
			valid := true
			for _, value := range outbounds {
				out, _ := value.(map[string]any)
				tag, _ := out["tag"].(string)
				for _, value := range selectors {
					prefix, ok := value.(string)
					if ok && strings.HasPrefix(tag, prefix) {
						valid = valid && safe[tag]
						members = append(members, tag)
						break
					}
				}
			}
			if !valid || len(members) == 0 {
				continue
			}
			clone := map[string]any{}
			for k, v := range balancer {
				clone[k] = v
			}
			clone["tag"] = unique("limcore-vpn-dns-balancer")
			if fallback, _ := clone["fallbackTag"].(string); fallback != "" {
				clone["fallbackTag"] = members[0]
			}
			routing["balancers"] = append(balancers, clone)
			targetKey, target = "balancerTag", clone["tag"].(string)
			found = true
			break
		}
		if found {
			break
		}
	}

	// Freeze prefix selectors to their current members. Otherwise adding our
	// DNS/loopback outbounds could accidentally make them balancer candidates
	// (notably when a provider uses an empty or very broad selector).
	balancers, _ := routing["balancers"].([]any)
	for _, value := range balancers {
		balancer, _ := value.(map[string]any)
		selectors, _ := balancer["selector"].([]any)
		members := []any{}
		for _, value := range outbounds {
			out, _ := value.(map[string]any)
			tag, _ := out["tag"].(string)
			if tag == "" {
				continue
			}
			for _, value := range selectors {
				if prefix, ok := value.(string); ok && strings.HasPrefix(tag, prefix) {
					members = append(members, tag)
					break
				}
			}
		}
		balancer["selector"] = members
	}

	// A/AAAA use the cache and redundant resolvers. Other record types (HTTPS,
	// TXT, MX, ...) are forwarded over TCP through the same protected route.
	outbounds = append(outbounds,
		map[string]any{"tag": forwardTag, "protocol": "loopback", "settings": map[string]any{"inboundTag": dnsTag}},
		map[string]any{"tag": dnsOut, "protocol": "dns",
			"settings": map[string]any{"network": "tcp", "address": "1.1.1.1", "port": 53,
				"rules": []any{map[string]any{"qType": "1,28", "action": "hijack"}, map[string]any{"action": "direct"}}},
			"streamSettings": map[string]any{"sockopt": map[string]any{"dialerProxy": forwardTag}}},
	)
	config["outbounds"] = outbounds
	var inboundTags []any
	inbounds, _ := config["inbounds"].([]any)
	for _, value := range inbounds {
		in, _ := value.(map[string]any)
		if tag, _ := in["tag"].(string); tag != "" {
			inboundTags = append(inboundTags, tag)
		}
	}
	protectedRules := []any{map[string]any{"inboundTag": []any{dnsTag}, targetKey: target}}
	if len(inboundTags) > 0 {
		protectedRules = append(protectedRules, map[string]any{"inboundTag": inboundTags, "port": "53", "outboundTag": dnsOut})
	}
	routing["rules"] = append(protectedRules, rules...)

	servers := []any{}
	if domains := dnsEndpointDomains(outbounds); len(domains) > 0 {
		// The tunnel cannot resolve its own endpoints through itself. Use only
		// encrypted, certificate-checked, IP-addressed DoH for these exact names.
		for _, address := range []string{"https+local://1.1.1.1/dns-query", "https+local://8.8.8.8/dns-query"} {
			servers = append(servers, map[string]any{"address": address, "domains": domains, "skipFallback": true,
				"timeoutMs": dnsBootstrapTimeoutMs})
		}
		if dnsBootstrapSystemFallback {
			servers = append(servers, map[string]any{"address": "localhost", "domains": domains, "skipFallback": true})
		}
	}
	servers = append(servers, "tcp://1.1.1.1", "tcp://8.8.8.8")
	dns := map[string]any{"tag": dnsTag, "servers": servers, "queryStrategy": "UseIP", "disableFallbackIfMatch": true}
	if previous, ok := config["dns"].(map[string]any); ok {
		if hosts, ok := previous["hosts"].(map[string]any); ok {
			dns["hosts"] = hosts
		}
	}
	config["dns"] = dns
	encoded, err := json.Marshal(config)
	return string(encoded), err
}

func dnsProxyProtocol(protocol any) bool {
	switch protocol {
	case "vless", "vmess", "trojan", "shadowsocks", "socks", "http", "hysteria", "wireguard":
		return true
	}
	return false
}

func dnsCatchAll(rule map[string]any) bool {
	if len(rule) == 0 {
		return false
	}
	for key := range rule {
		switch key {
		case "type", "ruleTag", "network", "inboundTag", "outboundTag", "balancerTag":
		default:
			return false
		}
	}
	if tags, ok := rule["inboundTag"].([]any); ok {
		for _, tag := range tags {
			if tag == TunInboundTag {
				return true
			}
		}
		return false
	}
	return true
}

func dnsEndpointDomains(outbounds []any) []string {
	names := map[string]bool{}
	add := func(address any) {
		host, _ := address.(string)
		if h, _, err := net.SplitHostPort(host); err == nil {
			host = h
		}
		host = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(host)), ".")
		if host != "" && net.ParseIP(host) == nil && !strings.ContainsAny(host, ":/ ") {
			names["full:"+host] = true
		}
	}
	for _, value := range outbounds {
		out, _ := value.(map[string]any)
		if !dnsProxyProtocol(out["protocol"]) {
			continue
		}
		settings, _ := out["settings"].(map[string]any)
		add(settings["address"])
		for _, key := range []string{"vnext", "servers", "peers"} {
			servers, _ := settings[key].([]any)
			for _, value := range servers {
				server, _ := value.(map[string]any)
				add(server["address"])
				add(server["endpoint"])
			}
		}
	}
	domains := make([]string, 0, len(names))
	for name := range names {
		domains = append(domains, name)
	}
	sort.Strings(domains)
	return domains
}
