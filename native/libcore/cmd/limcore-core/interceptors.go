package main

import (
	"strconv"
	"strings"
)

// DPI bypasses (zapret, GoodbyeDPI) catch the system's packets and send them again themselves.
// The resent packets lose what the VPN set on them (the core's binding to the physical network),
// so they come back into the tunnel: on a Steam Deck zapret's nfqws made the core's direct QUIC
// loop until the network died, and its DoH lookups got no answers. Like Happ, the app warns
// about them while connected and can stop them; stopping needs the service's rights.

// interceptor is one running bypass: Name for the user, the process and, when a system
// service runs it, that service (stopped instead of the process, so it doesn't come back).
type interceptor struct {
	Name    string `json:"name"`
	PID     int    `json:"pid"`
	Service string `json:"service,omitempty"`
}

// interceptorPrograms maps the executables (lower case, without .exe) to the names shown.
var interceptorPrograms = map[string]string{
	"winws":      "zapret",
	"goodbyedpi": "GoodbyeDPI",
	"nfqws":      "zapret",
	"nfqws2":     "zapret",
	"tpws":       "zapret",
	"dvtws":      "zapret",
}

func interceptorName(executable string) (string, bool) {
	name, ok := interceptorPrograms[strings.TrimSuffix(strings.ToLower(executable), ".exe")]
	return name, ok
}

// names lists the found bypasses once each, in the order found.
func interceptorNames(found []interceptor) []string {
	var out []string
	seen := map[string]bool{}
	for _, f := range found {
		if !seen[f.Name] {
			seen[f.Name] = true
			out = append(out, f.Name)
		}
	}
	return out
}

func listInterceptors() (any, error) {
	found, err := findInterceptors()
	if err != nil {
		return nil, err
	}
	return map[string]any{"names": interceptorNames(found), "found": found}, nil
}

// stopAllInterceptors stops what findInterceptors sees and reports what is still running.
func stopAllInterceptors() (any, error) {
	found, err := findInterceptors()
	if err != nil {
		return nil, err
	}
	var stopErr error
	done := map[string]bool{}
	for _, f := range found {
		key := f.Service
		if key == "" {
			key = strconv.Itoa(f.PID)
		}
		if done[key] {
			continue
		}
		done[key] = true
		if err := stopInterceptor(f); err != nil && stopErr == nil {
			stopErr = err
		}
	}
	left, _ := findInterceptors()
	if len(left) > 0 && stopErr != nil {
		return nil, stopErr
	}
	return map[string]any{"stopped": interceptorNames(found), "left": interceptorNames(left)}, nil
}
