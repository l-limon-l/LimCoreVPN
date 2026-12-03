package main

import (
	"encoding/json"
	"net/netip"
	"os/exec"
	"slices"
	"strings"
	"testing"
	"time"
)

func TestProtectedProviderDNSCannotBeBypassed(t *testing.T) {
	options := tunOptions{DNS: "9.9.9.9", Excluded: []string{"1.0.0.0/8", "10.0.0.0/8", "2001:db8::/32"}}
	protectProviderDNS(&options)
	if options.DNS != "1.1.1.1" {
		t.Fatalf("DNS = %s", options.DNS)
	}
	for _, address := range []string{"1.1.1.1", "1.1.1.2", "10.1.2.3", "2001:db8::1"} {
		found := false
		for _, value := range options.Excluded {
			found = found || netip.MustParsePrefix(value).Contains(netip.MustParseAddr(address))
		}
		if found != (address != "1.1.1.1") {
			t.Fatalf("exclusions changed incorrectly for %s: %v", address, options.Excluded)
		}
	}
}

const providerConfig = `{
  "inbounds": [{"tag": "tun-in", "protocol": "socks", "listen": "127.0.0.1", "port": 34567,
                "settings": {"auth": "password", "accounts": [{"user": "u1", "pass": "p@ss"}], "udp": true}}],
  "outbounds": [
    {"tag": "proxy", "protocol": "vless", "streamSettings": {"network": "tcp"}},
    {"tag": "chained", "protocol": "vless", "streamSettings": {"sockopt": {"dialerProxy": "proxy"}}},
    {"tag": "direct", "protocol": "freedom"},
    {"tag": "block", "protocol": "blackhole"}
  ]
}`

func TestTunOptionsCheck(t *testing.T) {
	good := tunOptions{Provider: "singbox", Stack: "gvisor", Name: "LimCore", Address: []string{"172.19.0.1/30"}, DNS: "1.1.1.1",
		Excluded: []string{"10.0.0.0/8"}}
	if err := good.check(); err != nil {
		t.Fatal(err)
	}
	if good.MTU != 1500 {
		t.Errorf("default MTU: %d", good.MTU)
	}
	for name, change := range map[string]func(*tunOptions){
		"provider": func(o *tunOptions) { o.Provider = "wireguard" },
		"stack":    func(o *tunOptions) { o.Stack = "kernel" },
		"name":     func(o *tunOptions) { o.Name = `..\evil` },
		"address":  func(o *tunOptions) { o.Address = []string{"not a cidr"} },
		"excluded": func(o *tunOptions) { o.Excluded = []string{"--setup"} },
		"dns":      func(o *tunOptions) { o.DNS = "1.1.1.1 --bypass 0.0.0.0/0" },
		"per-app":  func(o *tunOptions) { o.PerApp.Mode = "ALL" },
	} {
		o := good
		o.Address = slices.Clone(good.Address)
		change(&o)
		if err := o.check(); err == nil {
			t.Errorf("bad %s accepted", name)
		}
	}
}

func TestTunSocksInboundAndBinding(t *testing.T) {
	var config map[string]any
	if err := json.Unmarshal([]byte(providerConfig), &config); err != nil {
		t.Fatal(err)
	}
	account, err := tunSocksInbound(config)
	if err != nil || account.port != 34567 || account.user != "u1" || account.password != "p@ss" {
		t.Fatalf("account %+v, %v", account, err)
	}
	bindOutbounds(config, "Ethernet 2")
	bound := map[string]string{}
	for _, v := range config["outbounds"].([]any) {
		o := v.(map[string]any)
		if stream, ok := o["streamSettings"].(map[string]any); ok {
			if sockopt, ok := stream["sockopt"].(map[string]any); ok {
				bound[o["tag"].(string)], _ = sockopt["interface"].(string)
			}
		}
	}
	if bound["proxy"] != "Ethernet 2" || bound["direct"] != "Ethernet 2" {
		t.Errorf("outbounds dialing on their own aren't bound: %v", bound)
	}
	for _, tag := range []string{"chained", "block"} {
		if bound[tag] != "" {
			t.Errorf("%s bound: %v", tag, bound)
		}
	}
	if _, err := tunSocksInbound(map[string]any{"inbounds": []any{}}); err == nil {
		t.Error("a config without tun-in passed")
	}
}

func TestSingBoxConfig(t *testing.T) {
	plan := &tunPlan{physical: "Wi-Fi", socks: socksAccount{port: 34567, user: "u1", password: "p"}}
	plan.options = tunOptions{Provider: "singbox", Name: "LimCore", Address: []string{"172.19.0.1/30", "fdfe:dcba:9876::1/126"}, MTU: 1500,
		Excluded: []string{"192.168.0.0/16"}}
	plan.options.PerApp.Mode = "BYPASS"
	plan.options.PerApp.Apps = []string{"game.exe", `C:\Games\launcher.exe`}
	body, _ := json.Marshal(singBoxDefaultConfig(plan))
	text := string(body)
	for _, want := range []string{`"type":"tun"`, `"stack":"system"`, `"strict_route":true`, `"route_exclude_address":["192.168.0.0/16"]`,
		`"server_port":34567`, `"username":"u1"`, `"action":"hijack-dns"`, `"final":"proxy"`, `"bind_interface":"Wi-Fi"`,
		`"process_name":["game.exe"]`, `"process_path":["C:\\Games\\launcher.exe"]`} {
		if !strings.Contains(text, want) {
			t.Errorf("no %s in %s", want, text)
		}
	}
	// The core's own processes go out directly, before anything else.
	rules := singBoxDefaultConfig(plan)["route"].(map[string]any)["rules"].([]any)
	if rules[0].(map[string]any)["outbound"] != "direct" {
		t.Errorf("first rule: %v", rules[0])
	}
	plan.options.PerApp.Mode = "ON"
	if singBoxDefaultConfig(plan)["route"].(map[string]any)["final"] != "direct" {
		t.Error("proxy-only-for-selected must send the rest direct")
	}
}

func TestTun2proxyArgs(t *testing.T) {
	plan := &tunPlan{socks: socksAccount{port: 34567, user: "u1", password: "p@ss"}}
	plan.options = tunOptions{Provider: "tun2proxy", Name: "LimCore", DNS: "9.9.9.9", Excluded: []string{"10.0.0.0/8", "1.2.3.4/32"}}
	args := strings.Join(tun2proxyArgs(plan), " ")
	for _, want := range []string{"--setup", "--proxy socks5://u1:p%40ss@127.0.0.1:34567", "--tun LimCore", "--dns over-tcp",
		"--dns-addr 9.9.9.9", "--bypass 10.0.0.0/8 --bypass 1.2.3.4/32"} {
		if !strings.Contains(args, want) {
			t.Errorf("no %q in %q", want, args)
		}
	}
}

func TestPrepareWithoutProviderKeepsTheConfig(t *testing.T) {
	out, plan, err := prepareTunProvider(providerConfig)
	if err != nil || plan != nil || out != providerConfig {
		t.Errorf("plan %v, err %v", plan, err)
	}
	if got := withoutKey(`{"limcoreTun":{},"a":1}`, tunKey); got != `{"a":1}` {
		t.Errorf("withoutKey: %s", got)
	}
}

// A5: another server through the same tunnel keeps the provider; only Xray restarts.
func TestSamePlanKeepsTheRunningProvider(t *testing.T) {
	withTun := `{"limcoreTun":{"provider":"singbox","stack":"system","name":"LimCore","address":["10.199.36.1/30"],"mtu":1500,"dns":"1.1.1.1"},` + providerConfig[1:]
	_, fresh, err := prepareTunProvider(withTun)
	if err != nil {
		t.Skipf("no adapter here: %v", err)
	}
	if fresh.keep {
		t.Fatal("kept a provider that isn't running")
	}
	if !samePlan(fresh, &tunPlan{options: fresh.options, socks: fresh.socks}) {
		t.Fatal("a plan isn't the same as itself")
	}
	other := *fresh
	other.socks.port++
	if samePlan(fresh, &other) {
		t.Fatal("another SOCKS port counts as the same plan")
	}
	other = *fresh
	other.options.MTU = 1400
	if samePlan(fresh, &other) {
		t.Fatal("other options count as the same plan")
	}

	// Pretend the provider runs with that plan.
	tunProvider.Lock()
	tunProvider.cmd, tunProvider.plan = &exec.Cmd{}, &tunPlan{options: fresh.options, socks: fresh.socks, physical: "Ethernet 9"}
	tunProvider.Unlock()
	t.Cleanup(func() {
		tunProvider.Lock()
		tunProvider.cmd, tunProvider.plan = nil, nil
		tunProvider.Unlock()
	})
	_, kept, err := prepareTunProvider(withTun)
	if err != nil || !kept.keep || kept.physical != "Ethernet 9" {
		t.Fatalf("plan %+v, %v", kept, err)
	}
}

func TestWaitForInterfaceTriesSeveralTimes(t *testing.T) {
	old := interfaceUp
	t.Cleanup(func() { interfaceUp = old })
	asked := 0
	interfaceUp = func(string) bool { asked++; return asked >= 3 }
	start := time.Now()
	waitForInterface("LimCore")
	if asked != 3 || time.Since(start) < time.Second {
		t.Fatalf("asked %d times in %s", asked, time.Since(start))
	}
}

// B7: sing-box rejects the block list's programs before anything else of the per-app rules.
func TestSingBoxRejectsTheBlockList(t *testing.T) {
	plan := &tunPlan{physical: "Ethernet"}
	plan.options.Name = "LimCore"
	plan.options.PerApp.Mode = "BYPASS"
	plan.options.PerApp.Apps = []string{"chrome.exe"}
	plan.options.PerApp.Block = []string{"evil.exe", `C:\Games\cheat.exe`}
	rules := singBoxDefaultConfig(plan)["route"].(map[string]any)["rules"].([]any)
	var rejectAt, appAt = -1, -1
	for i, r := range rules {
		rule := r.(map[string]any)
		if rule["action"] == "reject" && rejectAt < 0 {
			rejectAt = i
		}
		if names, ok := rule["process_name"].([]string); ok && slices.Contains(names, "chrome.exe") {
			appAt = i
		}
	}
	if rejectAt < 0 || appAt < 0 || rejectAt > appAt {
		t.Fatalf("reject at %d, app rule at %d: %v", rejectAt, appAt, rules)
	}
}
