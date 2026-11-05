package main

import (
	"errors"
	"strings"
	"testing"
)

const tunConfig = `{"inbounds":[{"protocol":"socks","tag":"a"},{"protocol":"tun","tag":"tun-in","settings":{"name":"LimCore","mtu":1500}}]}`

func TestWithTunName(t *testing.T) {
	if config, name := withTunName(tunConfig, 0); config != tunConfig || name != "LimCore" {
		t.Fatalf("first name: %q %q", config, name)
	}
	config, name := withTunName(tunConfig, 2)
	if name != "LimCore 3" || !strings.Contains(config, `"name":"LimCore 3"`) || !strings.Contains(config, `"mtu":1500`) {
		t.Fatalf("third name: %q %q", config, name)
	}
	plain := `{"inbounds":[{"protocol":"socks"}]}`
	if config, name := withTunName(plain, 2); config != plain || name != "" {
		t.Fatalf("no tun: %q %q", config, name)
	}
}

func fakeCoreStart(t *testing.T, fail func(config string) error) *[]string {
	t.Helper()
	oldStart, oldTry := coreStart, tunNameTry
	t.Cleanup(func() { coreStart, tunNameTry = oldStart, oldTry })
	tunNameTry = 0
	var tried []string
	coreStart = func(config string) error {
		_, name := withTunName(config, 0)
		tried = append(tried, name)
		return fail(config)
	}
	return &tried
}

func TestStartCoreOtherErrorIsNotRetried(t *testing.T) {
	tried := fakeCoreStart(t, func(string) error { return errors.New("bad config") })
	if _, _, err := startCore(tunConfig, ""); err == nil || len(*tried) != 1 {
		t.Fatalf("err %v, tried %v", err, *tried)
	}
	if tunNameTry != 0 {
		t.Fatalf("name changed: %d", tunNameTry)
	}
}
