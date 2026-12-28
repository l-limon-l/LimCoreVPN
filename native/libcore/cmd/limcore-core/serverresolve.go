package main

import (
	"context"
	"encoding/json"
	"net"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// Server names before the tunnel.
//
// On a desktop the system resolver points into the tunnel once it is up (Windows asks the
// TUN adapter's DNS first, systemd-resolved routes everything through its link). Xray dials a
// proxy server by name through that resolver, so the name's lookup went into the tunnel, which
// needed that very server: the query waited for Windows to give up on the adapter and ask the
// network's own DNS, 4-12 s and up to a minute. It happened on every connect and again whenever
// the cached record expired (every TTL, often 60-300 s), stalling every new connection and the
// balancers' health checks with it ("network is down", servers dropped from the balancer).
//
// So before a TUN starts, with the previous tunnel down, the servers' names are looked up by
// the system resolver as it is then (the network's DNS) and the outbounds get the addresses.
// The TLS server name and the transport's Host stay the original name. Configs that send even
// this through the VPN (limcoreDnsThroughVpn: DoH bootstraps instead) are left alone.

var (
	serverLookupTimeout = 4 * time.Second
	lookupServer        = func(ctx context.Context, host string) ([]net.IP, error) {
		return net.DefaultResolver.LookupIP(ctx, "ip4", host)
	}
	stopRunningCore = func() {
		if libcore.IsRunning() {
			_ = libcore.Stop()
		}
	}
)

// resolveServersForTun returns the config with its proxy servers' names replaced by addresses
// when it starts a tunnel (a tun inbound, or a TUN provider in front of it); otherwise as it is.
func resolveServersForTun(configJSON string, provider bool) string {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON
	}
	if through, _ := config["limcoreDnsThroughVpn"].(bool); through || !(provider || hasTunInbound(config)) {
		return configJSON
	}
	names := serverNames(config)
	if len(names) == 0 {
		return configJSON
	}
	// The old tunnel would be asked otherwise.
	stopRunningCore()
	ips := lookupServers(names)
	if len(ips) == 0 {
		logf("server names before the tunnel: none resolved (%s)", strings.Join(names, ", "))
		return configJSON
	}
	applyServerAddresses(config, ips)
	out, err := json.Marshal(config)
	if err != nil {
		return configJSON
	}
	logf("server names before the tunnel: %d of %d resolved", len(ips), len(names))
	return string(out)
}

// serverObjects are the objects holding an outbound's server address.
func serverObjects(outbound map[string]any) []map[string]any {
	settings, _ := outbound["settings"].(map[string]any)
	if settings == nil {
		return nil
	}
	var result []map[string]any
	keys := []string{"vnext", "servers"}
	if outbound["protocol"] == "wireguard" {
		keys = []string{"peers"}
	}
	for _, key := range keys {
		list, _ := settings[key].([]any)
		for _, v := range list {
			if server, ok := v.(map[string]any); ok {
				result = append(result, server)
			}
		}
	}
	if _, ok := settings["address"]; ok && len(result) == 0 {
		if _, ok := settings["port"]; ok {
			result = append(result, settings)
		}
	}
	return result
}

// WireGuard and AmneziaWG store each remote address in peers[].endpoint.
// The top-level address array belongs to the local interface.
func serverAddress(outbound, server map[string]any) (host, port string) {
	if outbound["protocol"] == "wireguard" {
		endpoint, _ := server["endpoint"].(string)
		host, port, err := net.SplitHostPort(endpoint)
		if err != nil || port == "" {
			return "", ""
		}
		return host, port
	}
	host, _ = server["address"].(string)
	return host, ""
}

func isServerName(address string) bool {
	return address != "" && net.ParseIP(address) == nil && strings.Contains(address, ".") &&
		!strings.ContainsAny(address, ":/") && address != "localhost"
}

func serverNames(config map[string]any) []string {
	seen := map[string]bool{}
	outbounds, _ := config["outbounds"].([]any)
	for _, v := range outbounds {
		outbound, _ := v.(map[string]any)
		for _, server := range serverObjects(outbound) {
			if address, _ := serverAddress(outbound, server); isServerName(address) {
				seen[address] = true
			}
		}
	}
	names := make([]string, 0, len(seen))
	for name := range seen {
		names = append(names, name)
	}
	sort.Strings(names)
	return names
}

// lookupServers resolves the names at once; names that fail are left out.
func lookupServers(names []string) map[string]string {
	ctx, cancel := context.WithTimeout(context.Background(), serverLookupTimeout)
	defer cancel()
	var mu sync.Mutex
	var wg sync.WaitGroup
	ips := map[string]string{}
	for _, name := range names {
		wg.Add(1)
		go func(name string) {
			defer wg.Done()
			found, err := lookupServer(ctx, name)
			if err != nil {
				return
			}
			for _, ip := range found {
				if v4 := ip.To4(); v4 != nil && !v4.IsUnspecified() && !v4.IsLoopback() {
					mu.Lock()
					ips[name] = v4.String()
					mu.Unlock()
					return
				}
			}
		}(name)
	}
	wg.Wait()
	return ips
}

func applyServerAddresses(config map[string]any, ips map[string]string) {
	outbounds, _ := config["outbounds"].([]any)
	for _, v := range outbounds {
		outbound, _ := v.(map[string]any)
		name := ""
		for _, server := range serverObjects(outbound) {
			address, port := serverAddress(outbound, server)
			if ip, ok := ips[address]; ok {
				if port != "" {
					server["endpoint"] = net.JoinHostPort(ip, port)
					continue
				}
				if name == "" {
					name = address
				}
				server["address"] = ip
			}
		}
		if name != "" {
			pinServerName(outbound, name)
		}
	}
}

// pinServerName keeps what defaulted to the address (TLS server name, Host) on the name.
func pinServerName(outbound map[string]any, name string) {
	stream, _ := outbound["streamSettings"].(map[string]any)
	if stream == nil {
		stream = map[string]any{}
	}
	sub := func(key string) map[string]any {
		obj, _ := stream[key].(map[string]any)
		if obj == nil {
			obj = map[string]any{}
			stream[key] = obj
		}
		return obj
	}
	security, _ := stream["security"].(string)
	if security == "tls" {
		if tls := sub("tlsSettings"); tls["serverName"] == nil || tls["serverName"] == "" {
			tls["serverName"] = name
		}
	}
	// Xray's transports take the Host from the TLS or REALITY server name when it is empty and
	// only then from the address: with a server name nothing else changes.
	reality, _ := stream["realitySettings"].(map[string]any)
	if security == "tls" || (security == "reality" && reality["serverName"] != nil && reality["serverName"] != "") {
		if len(stream) > 0 {
			outbound["streamSettings"] = stream
		}
		return
	}
	network, _ := stream["network"].(string)
	for _, key := range []string{"wsSettings", "httpupgradeSettings", "xhttpSettings", "splithttpSettings"} {
		transport, ok := stream[key].(map[string]any)
		if !ok {
			if key != network+"Settings" {
				continue
			}
			transport = sub(key)
		}
		if transport["host"] == nil || transport["host"] == "" {
			transport["host"] = name
		}
	}
	if grpc, ok := stream["grpcSettings"].(map[string]any); ok {
		if grpc["authority"] == nil || grpc["authority"] == "" {
			grpc["authority"] = name
		}
	}
	if len(stream) > 0 {
		outbound["streamSettings"] = stream
	}
}
