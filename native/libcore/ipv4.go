package libcore

import (
	"encoding/json"

	"github.com/l-limon-l/limcorevpn/native/libcore/ipv4dispatch"
	"github.com/xtls/xray-core/app/dispatcher"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/core"
)

// prepareIPPolicy applies the app's IP-family policy to the running config, never to
// the stored subscription. Recognize the old desktop block tag too, so an updated
// service fixes clients which still emit the earlier config format. The returned
// bool enables name restoration in the dispatcher, including dual-stack mode.
func prepareIPPolicy(raw string) (string, bool, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(raw), &config); err != nil {
		return raw, false, err
	}
	enabled, _ := config["limcoreIPv4Only"].(bool)
	restoreNames, _ := config["limcoreRestoreIPv6Names"].(bool)
	outbounds, _ := config["outbounds"].([]any)
	for _, value := range outbounds {
		if out, ok := value.(map[string]any); ok && out["tag"] == "limcore-block6" && out["protocol"] == "blackhole" {
			enabled = true
		}
	}
	if !enabled {
		if restoreNames {
			// Dual-stack TUN: let the outbound resolve a sniffed name instead of
			// pinning the request to an IPv6 literal the proxy cannot reach.
			// Keep DNS strategies and both address families intact.
			delete(config, "limcoreRestoreIPv6Names")
			encoded, err := json.Marshal(config)
			return string(encoded), true, err
		}
		return raw, false, nil
	}
	delete(config, "limcoreIPv4Only")
	delete(config, "limcoreRestoreIPv6Names")
	// Android normally excludes IPv6 at VpnService level. Keep the same guard
	// for its local SOCKS/HTTP inputs and for externally supplied runtime configs.
	var tags []any
	inbounds, _ := config["inbounds"].([]any)
	for _, value := range inbounds {
		if in, ok := value.(map[string]any); ok {
			if tag, ok := in["tag"].(string); ok && tag != "" {
				tags = append(tags, tag)
			}
		}
	}
	if len(tags) > 0 {
		const guardTag = "limcore-ipv4-block"
		routing := objectField(config, "routing")
		rules, _ := routing["rules"].([]any)
		routing["rules"] = append([]any{map[string]any{"inboundTag": tags, "ip": []any{"::/0"}, "outboundTag": guardTag}}, rules...)
		outbounds = append(outbounds, map[string]any{"tag": guardTag, "protocol": "blackhole"})
		config["outbounds"] = outbounds
	}
	dns := objectField(config, "dns")
	dns["queryStrategy"] = "UseIPv4"
	// Per-server strategies override the global one in Xray.
	servers, _ := dns["servers"].([]any)
	for _, value := range servers {
		if server, ok := value.(map[string]any); ok {
			server["queryStrategy"] = "UseIPv4"
		}
	}
	for _, value := range outbounds {
		out, ok := value.(map[string]any)
		if !ok {
			continue
		}
		switch out["protocol"] {
		case "blackhole", "dns", "loopback":
			continue
		case "freedom":
			// Deprecated freedom settings otherwise override sockopt on load.
			if settings, ok := out["settings"].(map[string]any); ok {
				delete(settings, "domainStrategy")
				delete(settings, "targetStrategy")
			}
			delete(out, "targetStrategy")
			objectField(objectField(out, "streamSettings"), "sockopt")["domainStrategy"] = "ForceIPv4"
		default:
			// Resolve the restored name here, rather than letting a proxy server
			// choose IPv6 again. ForceIPv4 also prevents a DNS-failure fallback.
			out["targetStrategy"] = "ForceIPv4"
		}
	}
	encoded, err := json.Marshal(config)
	return string(encoded), true, err
}

func objectField(parent map[string]any, key string) map[string]any {
	obj, _ := parent[key].(map[string]any)
	if obj == nil {
		obj = map[string]any{}
		parent[key] = obj
	}
	return obj
}

func wrapIPv6NameDispatcher(config *core.Config) {
	for i, app := range config.App {
		if app.Type == serial.GetMessageType(&dispatcher.Config{}) {
			config.App[i] = serial.ToTypedMessage(&ipv4dispatch.Config{DispatcherConfig: app.Value})
		}
	}
}
