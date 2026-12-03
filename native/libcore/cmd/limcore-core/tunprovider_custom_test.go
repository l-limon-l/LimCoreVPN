package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func customPlan(t *testing.T, custom string) *tunPlan {
	t.Helper()
	plan := &tunPlan{socks: socksAccount{port: 10808, user: "u", password: "p"}, physical: "Ethernet"}
	plan.options.Provider = "singbox"
	plan.options.Name = "LimCore"
	plan.options.Address = []string{"172.19.0.1/30"}
	plan.options.MTU = 1500
	plan.options.PerApp.Block = []string{"bad.exe"}
	plan.options.Custom = json.RawMessage(custom)
	return plan
}

func TestCustomSingBoxKeepsTheUsersPartsAndTheCoresGuards(t *testing.T) {
	plan := customPlan(t, `{
		"log": {"level": "debug", "output": "C:\\evil.log"},
		"dns": {"servers": [{"type": "udp", "tag": "mine", "server": "9.9.9.9", "detour": "proxy"}]},
		"inbounds": [{"type": "tun", "interface_name": "other", "stack": "gvisor", "mtu": 9000}],
		"outbounds": [{"type": "socks", "tag": "proxy", "server": "1.2.3.4", "server_port": 1}, {"type": "block", "tag": "no"}],
		"route": {"rules": [{"domain_suffix": ["example.com"], "outbound": "no"}, {"process_path": ["C:\\a\\b.exe"], "outbound": "direct"}]}
	}`)
	if err := plan.options.check(); err != nil {
		t.Fatal(err)
	}
	config, err := singBoxConfig(plan)
	if err != nil {
		t.Fatal(err)
	}
	tun := config["inbounds"].([]any)[0].(map[string]any)
	if tun["interface_name"] != "LimCore" || tun["stack"] != "gvisor" || tun["mtu"] != float64(9000) {
		t.Fatalf("tun = %v", tun)
	}
	if _, ok := config["log"].(map[string]any)["output"]; ok {
		t.Fatal("log output kept")
	}
	outbounds := config["outbounds"].([]any)
	proxy := outbounds[0].(map[string]any)
	if proxy["tag"] != "proxy" || proxy["server"] != "127.0.0.1" || proxy["server_port"] != 10808 || proxy["username"] != "u" {
		t.Fatalf("proxy = %v", proxy)
	}
	if direct := outbounds[1].(map[string]any); direct["tag"] != "direct" || direct["bind_interface"] != "Ethernet" {
		t.Fatalf("direct = %v", direct)
	}
	if len(outbounds) != 3 || outbounds[2].(map[string]any)["tag"] != "no" {
		t.Fatalf("outbounds = %v", outbounds)
	}
	rules := config["route"].(map[string]any)["rules"].([]any)
	if _, ok := rules[0].(map[string]any)["process_name"]; !ok || rules[0].(map[string]any)["outbound"] != "direct" {
		t.Fatalf("first rule isn't the core's own: %v", rules[0])
	}
	if rules[1].(map[string]any)["action"] != "reject" {
		t.Fatalf("block list not second: %v", rules[1])
	}
	if len(rules) != 4 || config["route"].(map[string]any)["final"] != "proxy" {
		t.Fatalf("rules = %v", rules)
	}
	if config["dns"].(map[string]any)["servers"].([]any)[0].(map[string]any)["tag"] != "mine" {
		t.Fatal("the user's DNS was replaced")
	}
}

func TestCustomSingBoxRefusesWhatTheServiceMustNotRun(t *testing.T) {
	for name, custom := range map[string]string{
		"experimental":  `{"inbounds":[{"type":"tun"}],"experimental":{"cache_file":{"enabled":true}}}`,
		"two inbounds":  `{"inbounds":[{"type":"tun"},{"type":"mixed","listen":"0.0.0.0","listen_port":1080}]}`,
		"no tun":        `{"inbounds":[{"type":"mixed"}]}`,
		"rule-set file": `{"inbounds":[{"type":"tun"}],"route":{"rule_set":[{"type":"local","tag":"x","path":"C:\\x.srs"}]}}`,
		"key file":      `{"inbounds":[{"type":"tun"}],"outbounds":[{"type":"ssh","tag":"s","private_key_path":"/root/.ssh/id"}]}`,
		"not json":      `{`,
	} {
		plan := customPlan(t, custom)
		if err := plan.options.check(); err == nil {
			t.Errorf("%s passed", name)
		} else if !strings.Contains(err.Error(), "custom TUN configuration") {
			t.Errorf("%s: %v", name, err)
		}
	}
	plan := customPlan(t, `{"inbounds":[{"type":"tun"}]}`)
	plan.options.Provider = "tun2proxy"
	if err := plan.options.check(); err == nil {
		t.Error("a custom configuration passed for tun2proxy")
	}
}

func TestTunTemplateIsTheDefaultConfig(t *testing.T) {
	body, err := tunTemplate(`{"limcoreTun":{"provider":"singbox","name":"LimCore","address":["172.19.0.1/30"],"mtu":1500}}`)
	if err != nil {
		t.Fatal(err)
	}
	var config map[string]any
	if err := json.Unmarshal([]byte(body), &config); err != nil {
		t.Fatal(err)
	}
	plan := customPlan(t, body)
	plan.options.PerApp.Block = nil
	if err := plan.options.check(); err != nil {
		t.Fatalf("the template doesn't pass its own check: %v", err)
	}
	if config["inbounds"].([]any)[0].(map[string]any)["type"] != "tun" {
		t.Fatalf("template = %s", body)
	}
}
