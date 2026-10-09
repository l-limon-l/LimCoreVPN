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

// interceptor is one running bypass: Name for the user, Label with the program ("zapret
// (winws.exe)"), the process and, when a system service runs it, that service (stopped instead
// of the process, so it doesn't come back).
type interceptor struct {
	Name    string `json:"name"`
	Label   string `json:"label"`
	PID     int    `json:"pid"`
	Service string `json:"service,omitempty"`
}

func newInterceptor(executable string, pid int, service string) (interceptor, bool) {
	name, ok := interceptorName(executable)
	return interceptor{Name: name, Label: name + " (" + executable + ")", PID: pid, Service: service}, ok
}

// interceptorPrograms maps the executables (lower case, without .exe) to the names shown.
var interceptorPrograms = map[string]string{
	"winws":      "zapret",
	"goodbyedpi": "GoodbyeDPI",
	"nfqws":      "zapret",
	"nfqws2":     "zapret",
	"tpws":       "zapret",
	"dvtws":      "zapret",
	"ciadpi":     "ByeDPI",
	"byedpi":     "ByeDPI",
	"spoofdpi":   "SpoofDPI",
}

func interceptorName(executable string) (string, bool) {
	name, ok := interceptorPrograms[strings.TrimSuffix(strings.ToLower(executable), ".exe")]
	return name, ok
}

// interceptorNames lists the found bypasses once each, in the order found.
func interceptorNames(found []interceptor) []string {
	return unique(found, func(f interceptor) string { return f.Name })
}

// interceptorLabels lists the found programs once each ("zapret (winws.exe)"), for the dialog.
func interceptorLabels(found []interceptor) []string {
	return unique(found, func(f interceptor) string { return f.Label })
}

func unique(found []interceptor, key func(interceptor) string) []string {
	var out []string
	seen := map[string]bool{}
	for _, f := range found {
		if k := key(f); !seen[k] {
			seen[k] = true
			out = append(out, k)
		}
	}
	return out
}

func listInterceptors() (any, error) {
	found, err := findInterceptors()
	if err != nil {
		return nil, err
	}
	return map[string]any{"names": interceptorNames(found), "labels": interceptorLabels(found), "found": found}, nil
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
	if len(found) > 0 {
		afterInterceptors()
	}
	left, _ := findInterceptors()
	if len(left) > 0 && stopErr != nil {
		return nil, stopErr
	}
	return map[string]any{"stopped": interceptorNames(found), "left": interceptorNames(left)}, nil
}
