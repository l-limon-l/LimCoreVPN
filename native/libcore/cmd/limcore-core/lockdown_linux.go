package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/netip"
	"os"
	"os/exec"
	"strings"
	"sync"
	"time"
)

// The kernel owns this table. It must outlive the tunnel, the UI and service restarts.
// Use a single nft transaction, with no user-controlled text in the rules.
const lockTable = "inet limcore_ks"

var lockdownMu sync.Mutex

func lockdownRules(lan bool, endpoints ...netip.Addr) string {
	rules := []string{
		"add table " + lockTable,
		"delete table " + lockTable,
		"add table " + lockTable,
		"add chain " + lockTable + " output { type filter hook output priority -10; policy drop; }",
	}
	allow := func(expr string) { rules = append(rules, "add rule "+lockTable+" output "+expr+" accept") }
	allow(`oifname { "lo", "LimCore" }`)
	// Only the systemd service (including its helper processes), never all root sockets.
	if len(endpoints) == 0 {
		allow(`socket cgroupv2 level 2 "system.slice/limcore.service"`)
	} else {
		for _, ip := range endpoints {
			family := "ip"
			if ip.Is6() {
				family = "ip6"
			}
			allow("meta skuid 0 " + family + " daddr " + ip.String())
		}
	}
	allow("udp sport 68 udp dport 67")
	allow("udp sport 546 udp dport 547")
	allow("icmpv6 type { nd-router-solicit, nd-neighbor-solicit, nd-neighbor-advert } ip6 hoplimit 255")
	if lan {
		allow("ip daddr { 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16 }")
		allow("ip6 daddr { fc00::/7, fe80::/10 }")
	}
	return strings.Join(rules, "\n") + "\n"
}

// Kernels without CONFIG_NFT_SOCKET can restrict service-uid sockets to literal
// server addresses instead. Never interpolate a hostname or arbitrary config text.
func lockdownAddresses(config string) ([]netip.Addr, error) {
	var parsed map[string]any
	if err := json.Unmarshal([]byte(config), &parsed); err != nil {
		return nil, err
	}
	var result []netip.Addr
	outbounds, _ := parsed["outbounds"].([]any)
	for _, v := range outbounds {
		outbound, _ := v.(map[string]any)
		for _, server := range serverObjects(outbound) {
			address, _ := serverAddress(outbound, server)
			ip, err := netip.ParseAddr(address)
			if err != nil || ip.Zone() != "" || !ip.IsGlobalUnicast() {
				return nil, errors.New("lockdown requires resolved server IPs on this kernel")
			}
			result = append(result, ip.Unmap())
		}
	}
	if len(result) == 0 {
		return nil, errors.New("no resolved VPN server addresses")
	}
	return result, nil
}

func linuxLockdown(mode int32, config string) (bool, error) {
	lockdownMu.Lock()
	defer lockdownMu.Unlock()
	nft, err := exec.LookPath("nft")
	if err != nil {
		if mode == 0 && !lockdownMarker() {
			return false, nil
		}
		return false, errors.New("VPN lockdown requires nftables")
	}
	run := func(input string, args ...string) (string, error) {
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		defer cancel()
		cmd := exec.CommandContext(ctx, nft, args...)
		cmd.Stdin = strings.NewReader(input)
		out, err := cmd.CombinedOutput()
		if err != nil {
			return "", fmt.Errorf("nft: %w: %.300s", err, out)
		}
		return string(out), nil
	}
	const marker = stateRoot + "/lockdown"
	switch mode {
	case 0:
		if !lockdownMarker() {
			return false, nil
		}
		_, err = run("add table "+lockTable+"\ndelete table "+lockTable+"\n", "-f", "-")
		if err == nil {
			_ = os.Remove(marker)
		}
		return err != nil, err
	case 1, 2:
		if !serviceMode {
			return false, errors.New("lockdown requires the service")
		}
		if err = os.WriteFile(marker, []byte("1"), 0600); err != nil {
			return false, err
		}
		_, err = run(lockdownRules(mode == 2), "-f", "-")
		if err != nil {
			ips, lookupErr := lockdownAddresses(config)
			if lookupErr != nil {
				return false, lookupErr
			}
			_, err = run(lockdownRules(mode == 2, ips...), "-f", "-")
		}
		return err == nil, err
	case 3:
		if !lockdownMarker() {
			return false, nil
		}
		tables, err := run("", "list", "tables")
		return strings.Contains("\n"+tables, "\ntable "+lockTable+"\n"), err
	default:
		return false, errors.New("invalid lockdown mode")
	}
}

func lockdownMarker() bool {
	_, err := os.Stat(stateRoot + "/lockdown")
	return !os.IsNotExist(err)
}
