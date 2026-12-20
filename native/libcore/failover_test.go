package libcore

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sync"
	"testing"
	"time"
)

// The balancer's observatory only found its dead member (it probes one outbound per
// probeInterval), so leastPing has no live choice and everything goes to the dead
// fallback. The watchdog must find the working member and pin it.
func TestFailoverPinsLiveMember(t *testing.T) {
	interval, timeout := failoverInterval, failoverTimeout
	failoverInterval, failoverTimeout = 200*time.Millisecond, 2*time.Second
	t.Cleanup(func() { failoverInterval, failoverTimeout = interval, timeout })

	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer target.Close()

	Setup(t.TempDir())
	port := freePort(t)
	config := fmt.Sprintf(`{
  "log": {"loglevel": "warning"},
  "stats": {},
  "policy": {"system": {"statsInboundUplink": true, "statsInboundDownlink": true}},
  "inbounds": [{"tag": "tun-in", "listen": "127.0.0.1", "port": %d, "protocol": "socks", "settings": {"udp": true}}],
  "outbounds": [
    {"tag": "proxy-a-dead", "protocol": "socks", "settings": {"servers": [{"address": "127.0.0.1", "port": %d}]}},
    {"tag": "proxy-b-ok", "protocol": "freedom"}
  ],
  "observatory": {"subjectSelector": ["proxy-"], "probeUrl": %q, "probeInterval": "1h"},
  "routing": {
    "balancers": [{"tag": "auto", "selector": ["proxy-"], "strategy": {"type": "leastPing"}, "fallbackTag": "proxy-a-dead"}],
    "rules": [{"inboundTag": ["tun-in"], "balancerTag": "auto"}]
  }
}`, port, freePort(t), target.URL)
	if err := Start(config, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()

	proxy, _ := url.Parse(fmt.Sprintf("socks5://127.0.0.1:%d", port))
	client := &http.Client{Timeout: time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(proxy), DisableKeepAlives: true}}
	deadline := time.Now().Add(15 * time.Second)
	for {
		resp, err := client.Get(target.URL)
		if err == nil {
			resp.Body.Close()
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("traffic still goes to the dead server: %v", err)
		}
		time.Sleep(100 * time.Millisecond)
	}
	mu.Lock()
	f := current.failover
	mu.Unlock()
	if f == nil {
		t.Fatal("no failover watchdog for a config with a balancer")
	}
}

// leastLoad whose maxRTT no server meets has no choice at all (Xray logs "least load: no
// qualified outbound") and without a fallbackTag sends everything to the config's first
// outbound, here a dead one. The watchdog must pin a working member.
func TestFailoverLeastLoadNoQualified(t *testing.T) {
	interval, timeout := failoverInterval, failoverTimeout
	failoverInterval, failoverTimeout = 200*time.Millisecond, 2*time.Second
	t.Cleanup(func() { failoverInterval, failoverTimeout = interval, timeout })
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer target.Close()
	Setup(t.TempDir())
	port := freePort(t)
	config := fmt.Sprintf(`{
  "log": {"loglevel": "warning"},
  "stats": {},
  "policy": {"system": {"statsInboundUplink": true, "statsInboundDownlink": true}},
  "inbounds": [{"tag": "tun-in", "listen": "127.0.0.1", "port": %d, "protocol": "socks", "settings": {"udp": true}}],
  "outbounds": [
    {"tag": "proxy", "protocol": "socks", "settings": {"servers": [{"address": "127.0.0.1", "port": %d}]}},
    {"tag": "proxy-2", "protocol": "freedom"}
  ],
  "burstObservatory": {"subjectSelector": ["proxy"], "pingConfig": {"destination": %q, "interval": "30s", "sampling": 3, "timeout": "3s"}},
  "routing": {
    "balancers": [{"tag": "Main", "selector": ["proxy"], "strategy": {"type": "leastLoad", "settings": {"maxRTT": "1ns", "expected": 2, "baselines": ["1s"]}}}],
    "rules": [{"network": "tcp,udp", "balancerTag": "Main"}]
  }
}`, port, freePort(t), target.URL)
	if err := Start(config, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	proxy, _ := url.Parse(fmt.Sprintf("socks5://127.0.0.1:%d", port))
	client := &http.Client{Timeout: time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(proxy), DisableKeepAlives: true}}
	deadline := time.Now().Add(10 * time.Second)
	for {
		resp, err := client.Get(target.URL)
		if err == nil {
			resp.Body.Close()
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("traffic still takes the default outbound: %v", err)
		}
		time.Sleep(100 * time.Millisecond)
	}
}

func TestFailoverTargets(t *testing.T) {
	balancers, probe := failoverTargets(`{"routing":{"balancers":[{"tag":"auto","selector":["proxy-"]},{"tag":"empty"}]},
		"burstObservatory":{"pingConfig":{"destination":"https://cp.cloudflare.com/"}}}`)
	if len(balancers) != 1 || balancers[0].tag != "auto" || probe != "https://cp.cloudflare.com/" {
		t.Fatalf("got %v %q", balancers, probe)
	}
	if balancers, probe := failoverTargets(`{"outbounds":[]}`); balancers != nil || probe != failoverProbeURL {
		t.Fatalf("got %v %q", balancers, probe)
	}
}

// A balancer spreading connections over many servers gets at most failoverSample probes a check.
func TestFailoverSamplesWideChoice(t *testing.T) {
	old := failoverProbe
	t.Cleanup(func() { failoverProbe = old })
	var mu sync.Mutex
	probed := map[string]int{}
	failoverProbe = func(_ *failover, tag string) (time.Duration, error) {
		mu.Lock()
		defer mu.Unlock()
		probed[tag]++
		return time.Millisecond, nil
	}
	tags := []string{"p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9", "p10", "p11"}
	f := &failover{}
	if !f.anyAlive(tags) {
		t.Fatal("alive members not found")
	}
	if len(probed) != failoverSample {
		t.Fatalf("probed %d servers: %v", len(probed), probed)
	}
	probed = map[string]int{}
	if !f.anyAlive(tags[:2]) || len(probed) != 2 {
		t.Fatalf("a narrow choice is probed whole: %v", probed)
	}
}

func TestSingleServerTag(t *testing.T) {
	for config, want := range map[string]string{
		`{"outbounds":[{"protocol":"dns","tag":"dns"},{"protocol":"vless","tag":"selected"}]}`: "selected",
		`{"outbounds":[{"protocol":"freedom","tag":"direct"}]}`:                                "",
		`{"routing":{"balancers":[{}]},"outbounds":[{"protocol":"vless","tag":"member"}]}`:     "",
	} {
		if got := singleServerTag(config); got != want {
			t.Errorf("got %q, want %q", got, want)
		}
	}
}
