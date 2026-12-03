package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/transport/internet"
)

// Pings for the app's server list (happ-desktop.md B9).
//
// TCP and ICMP pings are done here rather than by the app: while a tunnel runs, the app's own
// sockets (and ping.exe) go into it, so the "ping" measured the way through the tunnel, or
// nothing at all for ICMP. The core dials with Xray's system dialer, which carries the tun's
// binding to the physical adapter (and on Windows the dial guard's), and sends ICMP from the
// physical adapter too.
//
// A proxy ping of a server whose name has several addresses measures each address in its own
// temporary core, at once, and reports the best: a round-robin name is otherwise measured at
// whichever address the resolver gave first.

// maxPingAddresses caps the temporary cores of one ping: four addresses cover the usual
// round-robin sets, and every core is a whole Xray instance.
const maxPingAddresses = 4

var (
	// lookupAll is the system resolver, every family (a variable for the tests).
	lookupAll = func(ctx context.Context, host string) ([]net.IP, error) {
		return net.DefaultResolver.LookupIP(ctx, "ip", host)
	}
	// dohLookup asks public DoH servers when the system resolver has nothing.
	dohLookup = lookupOverDoH
	// measureDelay runs one temporary core (a variable for the tests).
	measureDelay = libcore.MeasureDelay
)

// serverAddresses: the name's addresses, IPv4 first, at most maxPingAddresses.
func serverAddresses(ctx context.Context, name string) []net.IP {
	found, err := lookupAll(ctx, name)
	if err != nil || len(found) == 0 {
		found = dohLookup(ctx, name)
	}
	var v4, v6 []net.IP
	seen := map[string]bool{}
	for _, ip := range found {
		if ip == nil || ip.IsUnspecified() || ip.IsLoopback() || seen[ip.String()] {
			continue
		}
		seen[ip.String()] = true
		if ip.To4() != nil {
			v4 = append(v4, ip.To4())
		} else {
			v6 = append(v6, ip)
		}
	}
	all := append(v4, v6...)
	if len(all) > maxPingAddresses {
		all = all[:maxPingAddresses]
	}
	return all
}

// delayEveryAddress is "delay" with the server's every address measured (see above).
func delayEveryAddress(configJSON, testURL string, timeoutMs int32, method string, mode int32) (int64, error) {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return measureDelay(configJSON, testURL, timeoutMs, method, mode)
	}
	names := serverNames(config)
	if len(names) != 1 {
		return measureDelay(configJSON, testURL, timeoutMs, method, mode)
	}
	name := names[0]
	ctx, cancel := context.WithTimeout(context.Background(), min(serverLookupTimeout, time.Duration(timeoutMs)*time.Millisecond))
	addresses := serverAddresses(ctx, name)
	cancel()
	if len(addresses) == 0 {
		// Xray tries itself and says what failed.
		return measureDelay(configJSON, testURL, timeoutMs, method, mode)
	}
	type result struct {
		ms  int64
		err error
	}
	results := make([]result, len(addresses))
	var wg sync.WaitGroup
	for i, ip := range addresses {
		wg.Add(1)
		go func(i int, ip net.IP) {
			defer wg.Done()
			var copyOf map[string]any
			_ = json.Unmarshal([]byte(configJSON), &copyOf)
			applyServerAddresses(copyOf, map[string]string{name: ip.String()})
			out, err := json.Marshal(copyOf)
			if err != nil {
				results[i] = result{-1, err}
				return
			}
			ms, err := measureDelay(string(out), testURL, timeoutMs, method, mode)
			results[i] = result{ms, err}
		}(i, ip)
	}
	wg.Wait()
	best, bestAt := int64(-1), -1
	var firstErr error
	for i, r := range results {
		if r.err == nil && r.ms >= 0 && (best < 0 || r.ms < best) {
			best, bestAt = r.ms, i
		} else if r.err != nil && firstErr == nil {
			firstErr = r.err
		}
	}
	if len(addresses) > 1 {
		if bestAt >= 0 {
			logf("ping %s: %d addresses, best %s (%d ms)", name, len(addresses), addresses[bestAt], best)
		} else {
			logf("ping %s: %d addresses, none answered", name, len(addresses))
		}
	}
	if bestAt < 0 {
		if firstErr == nil {
			firstErr = errors.New("no answer")
		}
		return -1, firstErr
	}
	return best, nil
}

// pingAddress: [host] as an address, IPv4 preferred.
func pingAddress(ctx context.Context, host string) (net.IP, error) {
	if ip := net.ParseIP(strings.Trim(host, "[]")); ip != nil {
		return ip, nil
	}
	addresses := serverAddresses(ctx, host)
	if len(addresses) == 0 {
		return nil, fmt.Errorf("%s: no address", host)
	}
	return addresses[0], nil
}

// tcpPing times the TCP handshake with host:port (the lookup is not timed).
func tcpPing(host string, port int, timeoutMs int32) (int64, error) {
	if port <= 0 || port > 65535 {
		return -1, errors.New("bad port")
	}
	timeoutMs = pingTimeout(timeoutMs)
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	ip, err := pingAddress(ctx, host)
	if err != nil {
		return -1, err
	}
	start := time.Now()
	conn, err := internet.DialSystem(ctx, xnet.TCPDestination(xnet.IPAddress(ip), xnet.Port(port)), nil)
	if err != nil {
		return -1, err
	}
	ms := max(1, time.Since(start).Milliseconds())
	_ = conn.Close()
	return ms, nil
}

// icmpPing sends one echo request to host.
func icmpPing(host string, timeoutMs int32) (int64, error) {
	timeoutMs = pingTimeout(timeoutMs)
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	ip, err := pingAddress(ctx, host)
	cancel()
	if err != nil {
		return -1, err
	}
	if ip.To4() == nil {
		return -1, errors.New("ICMP ping takes IPv4 addresses")
	}
	return icmpEcho(ip.To4(), timeoutMs)
}

// dohServers answer Google's JSON API (Cloudflare's too) at their addresses, so a blocked
// name of the resolver itself doesn't matter.
var dohServers = []string{"https://1.1.1.1/dns-query", "https://8.8.8.8/resolve"}

func lookupOverDoH(ctx context.Context, name string) []net.IP {
	client := &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			dest, err := xnet.ParseDestination("tcp:" + address)
			if err != nil {
				return nil, err
			}
			return internet.DialSystem(ctx, dest, nil)
		},
	}}
	defer client.CloseIdleConnections()
	for _, server := range dohServers {
		var ips []net.IP
		for _, kind := range []string{"A", "AAAA"} {
			ips = append(ips, dohQuery(ctx, client, server, name, kind)...)
		}
		if len(ips) > 0 {
			return ips
		}
	}
	return nil
}

func dohQuery(ctx context.Context, client *http.Client, server, name, kind string) []net.IP {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, server+"?name="+url.QueryEscape(name)+"&type="+kind, nil)
	if err != nil {
		return nil
	}
	request.Header.Set("Accept", "application/dns-json")
	response, err := client.Do(request)
	if err != nil {
		return nil
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return nil
	}
	return parseDoHAnswer(response.Body)
}

// parseDoHAnswer takes the A and AAAA records of a JSON DoH answer.
func parseDoHAnswer(body interface{ Read([]byte) (int, error) }) []net.IP {
	var answer struct {
		Answer []struct {
			Type int    `json:"type"`
			Data string `json:"data"`
		} `json:"Answer"`
	}
	if json.NewDecoder(body).Decode(&answer) != nil {
		return nil
	}
	var ips []net.IP
	for _, record := range answer.Answer {
		if record.Type != 1 && record.Type != 28 {
			continue
		}
		if ip := net.ParseIP(record.Data); ip != nil {
			ips = append(ips, ip)
		}
	}
	return ips
}

// pingTimeout: the app always sends one; 5 s otherwise.
func pingTimeout(timeoutMs int32) int32 {
	if timeoutMs <= 0 {
		return 5000
	}
	return timeoutMs
}
