package main

import (
	"github.com/tailscale/wf"
	"testing"
)

// Pure policy test. No session is opened against the machine firewall.
func TestWindowsLockdownPolicy(t *testing.T) {
	for _, test := range []struct {
		luid  uint64
		lan   bool
		count int
	}{{0, false, 8}, {42, false, 10}, {42, true, 16}} {
		rules := guardRules("service", test.luid, test.lan)
		if len(rules) != test.count {
			t.Fatal(len(rules))
		}
		seen := map[wf.RuleID]bool{}
		blocks := map[wf.LayerID]int{}
		for _, r := range rules {
			if seen[r.ID] || !r.Persistent || r.Provider != guardProvider || r.Sublayer != guardLayer {
				t.Fatal("identity")
			}
			seen[r.ID] = true
			if r.Action == wf.ActionBlock {
				blocks[r.Layer]++
				if r.Weight != 1 || len(r.Conditions) != 0 {
					t.Fatal("default deny")
				}
			} else if len(r.Conditions) == 0 || r.Weight <= 1 {
				t.Fatal("unconditional permit")
			}
		}
		if blocks[wf.LayerALEAuthConnectV4] != 1 || blocks[wf.LayerALEAuthConnectV6] != 1 {
			t.Fatal("dual-stack")
		}
	}
}
