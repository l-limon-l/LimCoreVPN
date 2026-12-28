package main

import (
	"os"
	"os/exec"
	"strings"
	"testing"
)

func TestLockdownRules(t *testing.T) {
	for _, lan := range []bool{false, true} {
		rules := lockdownRules(lan)
		for _, required := range []string{"policy drop", "hook output", "system.slice/limcore.service", "LimCore", "udp sport 68", "udp sport 546", "delete table inet limcore_ks"} {
			if !strings.Contains(rules, required) {
				t.Errorf("missing %s", required)
			}
		}
		for _, network := range []string{"192.168.0.0/16", "fc00::/7"} {
			if strings.Contains(rules, network) != lan {
				t.Errorf("LAN mismatch: %s", network)
			}
		}
		if strings.Contains(rules, "skuid 0") || strings.Contains(rules, "flush ruleset") {
			t.Fatal("unsafe exemption or table scope")
		}
	}
}

// Opt-in: use a throwaway network namespace. The host tables are never modified.
func TestLockdownNetns(t *testing.T) {
	if os.Getenv("LIMCORE_TEST_NETNS") != "1" {
		t.Skip("requires nft, cgroup v2 and unshare -n")
	}
	ips, err := lockdownAddresses(`{"outbounds":[{"settings":{"vnext":[{"address":"192.0.2.1"},{"address":"2001:db8::1"}]}}]}`)
	if err != nil {
		t.Fatal(err)
	}
	rules := lockdownRules(false, ips...) + lockdownRules(true, ips...)
	cmd := exec.Command("unshare", "-n", "sh", "-ec", "nft -f -; nft list table inet limcore_ks; nft delete table inet limcore_ks; nft list tables")
	cmd.Stdin = strings.NewReader(rules)
	output, err := cmd.CombinedOutput()
	if err != nil || strings.Count(string(output), "policy drop") != 1 {
		t.Fatalf("%v: %s", err, output)
	}
}

func TestLockdownAmneziaPeers(t *testing.T) {
	const config = `{"outbounds":[{"protocol":"wireguard","settings":{"address":["10.0.0.7/32"],
		"amnezia":{"s1":12},"peers":[{"endpoint":"192.0.2.1:321"},{"endpoint":"[2001:db8::1]:777"}]}}]}`
	ips, err := lockdownAddresses(config)
	if err != nil || len(ips) != 2 || ips[0].String() != "192.0.2.1" || ips[1].String() != "2001:db8::1" {
		t.Fatalf("expected only remote peer IPs, got %v (%v)", ips, err)
	}
	if _, err := lockdownAddresses(strings.Replace(config, "192.0.2.1", "host.example", 1)); err == nil {
		t.Fatal("unresolved peer in lockdown")
	}
}

func TestLockdownRejectsUnresolvedOrScopedAddresses(t *testing.T) {
	for _, address := range []string{"example.org", "::1", "fe80::1%eth0", "1.2.3.4; flush ruleset"} {
		if _, err := lockdownAddresses(`{"outbounds":[{"settings":{"servers":[{"address":"` + address + `"}]}}]}`); err == nil {
			t.Errorf("accepted %q", address)
		}
	}
}
