package main

import (
	"encoding/json"
	"fmt"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// A stuck Wintun adapter: Windows sometimes stops bringing up the adapter of a given GUID, and
// every start then waits 15 s and fails until a reboot. Xray derives the GUID from the adapter's
// name, so a start that fails that way is tried once more under the next name ("LimCore 2", ...).
// The name that worked stays for the life of the process, so later connections skip the wait.

const maxTunNames = 9

var (
	coreStart = func(config string) error { return libcore.Start(config, 0) }
	// tunNameTry: 0 is the app's own name, n the name with n+1 after it. Only "start" changes it.
	tunNameTry int
)

// startCore starts Xray and returns the config it runs and the split tunnel's adapter.
func startCore(config, splitTunnel string) (string, string, error) {
	running, name := withTunName(config, tunNameTry)
	err := coreStart(running)
	if err != nil && name != "" && tunAdapterFailed(err) {
		tunNameTry = (tunNameTry + 1) % maxTunNames
		var next string
		running, next = withTunName(config, tunNameTry)
		logf("TUN adapter %s didn't start (%v), trying %s", name, err, next)
		name = next
		err = coreStart(running)
	}
	if name != "" && splitTunnel != "" {
		splitTunnel = name
	}
	return running, splitTunnel, err
}

// withTunName gives the config's tun inbound the try's name and returns that name; a config
// without a tun inbound comes back as it is, with no name.
func withTunName(configJSON string, try int) (string, string) {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON, ""
	}
	inbounds, _ := config["inbounds"].([]any)
	for _, v := range inbounds {
		inbound, _ := v.(map[string]any)
		if inbound["protocol"] != "tun" {
			continue
		}
		settings, _ := inbound["settings"].(map[string]any)
		name, _ := settings["name"].(string)
		if name == "" {
			return configJSON, ""
		}
		if try == 0 {
			return configJSON, name
		}
		name = fmt.Sprintf("%s %d", name, try+1)
		settings["name"] = name
		out, err := json.Marshal(config)
		if err != nil {
			return configJSON, ""
		}
		return string(out), name
	}
	return configJSON, ""
}
