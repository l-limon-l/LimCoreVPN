package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"
)

// A user's own sing-box configuration for the TUN provider (happ-desktop.md C4: «Конфигурация
// TUN → Пользовательская»). The user edits everything but what keeps the tunnel working and
// LimCore safe:
//   - the tun inbound keeps LimCore's adapter name (the core waits for that adapter);
//   - the outbound "proxy" is the core's SOCKS inbound with its one-time account;
//   - the outbound "direct" leaves through the physical adapter;
//   - the first rules send LimCore's own processes direct (else the core's traffic would loop
//     back into the tunnel) and reject the block list (B7).
// The service runs sing-box as SYSTEM / root, so nothing that names a file or folder passes
// (log files, caches, rule-set files, keys read from disk), and no inbound but the tun.

// customSingBoxConfig builds the provider's config from the user's.
func customSingBoxConfig(plan *tunPlan) (map[string]any, error) {
	var config map[string]any
	if err := json.Unmarshal(plan.options.Custom, &config); err != nil {
		return nil, fmt.Errorf("custom TUN configuration: %w", err)
	}
	if err := checkCustomSingBox(config); err != nil {
		return nil, err
	}
	defaults := singBoxDefaultConfig(plan)

	inbounds, _ := config["inbounds"].([]any)
	tun, _ := inbounds[0].(map[string]any)
	tun["interface_name"] = plan.options.Name
	tun["tag"] = "tun-in"
	if _, ok := tun["address"]; !ok {
		tun["address"] = plan.options.Address
	}

	proxy := defaults["outbounds"].([]any)[0].(map[string]any)
	direct := defaults["outbounds"].([]any)[1].(map[string]any)
	outbounds, _ := config["outbounds"].([]any)
	var kept []any
	for _, v := range outbounds {
		if o, ok := v.(map[string]any); ok && (o["tag"] == "proxy" || o["tag"] == "direct") {
			continue
		}
		kept = append(kept, v)
	}
	config["outbounds"] = append([]any{proxy, direct}, kept...)

	route, _ := config["route"].(map[string]any)
	if route == nil {
		route = map[string]any{}
		config["route"] = route
	}
	rules, _ := route["rules"].([]any)
	// The core's own rules: its processes direct, then the block list.
	guard := defaults["route"].(map[string]any)["rules"].([]any)
	var first []any
	for _, r := range guard {
		rule := r.(map[string]any)
		if _, ok := rule["process_name"]; ok && rule["outbound"] == "direct" && len(first) == 0 {
			first = append(first, rule)
			continue
		}
		if rule["action"] == "reject" {
			first = append(first, rule)
		}
	}
	route["rules"] = append(first, rules...)
	if _, ok := route["final"]; !ok {
		route["final"] = "proxy"
	}
	return config, nil
}

// checkCustomSingBox refuses what the service must not run (see above).
func checkCustomSingBox(config map[string]any) error {
	if _, ok := config["experimental"]; ok {
		return errors.New("custom TUN configuration: \"experimental\" is not allowed")
	}
	if log, ok := config["log"].(map[string]any); ok {
		delete(log, "output")
	}
	inbounds, _ := config["inbounds"].([]any)
	if len(inbounds) != 1 {
		return errors.New("custom TUN configuration: exactly one inbound, of type tun")
	}
	if tun, _ := inbounds[0].(map[string]any); tun == nil || tun["type"] != "tun" {
		return errors.New("custom TUN configuration: the inbound must be of type tun")
	}
	return refuseFileKeys(config, "")
}

func refuseFileKeys(v any, at string) error {
	switch value := v.(type) {
	case map[string]any:
		for key, child := range value {
			lower := strings.ToLower(key)
			matchesProcess := lower == "process_path" || lower == "process_path_regex"
			if !matchesProcess && (strings.Contains(lower, "path") || strings.Contains(lower, "file") || strings.Contains(lower, "directory")) {
				return fmt.Errorf("custom TUN configuration: %s%s names a file, which is not allowed", at, key)
			}
			if err := refuseFileKeys(child, at+key+"."); err != nil {
				return err
			}
		}
	case []any:
		for _, child := range value {
			if err := refuseFileKeys(child, at); err != nil {
				return err
			}
		}
	}
	return nil
}

// tunTemplate: the default sing-box configuration for the app's limcoreTun options, as the
// starting point of a custom one. The core fills the SOCKS account and the adapter at start.
func tunTemplate(configJSON string) (string, error) {
	var config map[string]json.RawMessage
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return "", err
	}
	var options tunOptions
	if err := json.Unmarshal(config[tunKey], &options); err != nil {
		return "", fmt.Errorf("%s: %w", tunKey, err)
	}
	options.Provider = "singbox"
	options.Custom = nil
	options.PerApp.Mode, options.PerApp.Apps, options.PerApp.Block = "OFF", nil, nil
	if err := options.check(); err != nil {
		return "", err
	}
	template := singBoxDefaultConfig(&tunPlan{options: options})
	out, err := json.MarshalIndent(template, "", "  ")
	return string(out), err
}
