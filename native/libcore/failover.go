package libcore

import (
	"context"
	"encoding/json"
	"io"
	"math/rand"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/xtls/xray-core/common/errors"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/outbound"
	"github.com/xtls/xray-core/features/routing"
	"github.com/xtls/xray-core/features/stats"
)

// Balancer failover.
//
// Xray's balancers only learn that a server died from their observatory, and that is slow:
// the plain observatory probes one outbound per probeInterval (ten servers with "1m" means
// each one is checked every ten minutes), and burstObservatory keeps a server alive while
// any of its last samples (up to interval × sampling × 2 back) succeeded. Until then the
// balancer keeps sending new connections into a dead server, and only a restart helps.
//
// The watchdog checks the server a balancer currently uses while traffic flows. After
// failoverStrikes failed checks in a row it probes every member at once and pins the
// fastest live one with the balancer override (Xray's own API for that). A pinned server
// that dies is replaced the same way; once the balancer's own choice works again the pin
// is dropped. When no member answers the network is probably down: the pin is cleared and
// the balancer (with its fallbackTag) decides as usual.

var (
	failoverInterval = 15 * time.Second
	failoverTimeout  = 5 * time.Second
	// The pin is re-checked against the balancer's own choice every this many checks.
	failoverRecheck = 20
	// failoverProbe is replaced in tests.
	failoverProbe = (*failover).probe
)

const (
	failoverStrikes  = 2
	failoverSample   = 3
	failoverProbeURL = "https://www.gstatic.com/generate_204"
)

type balancerInfo struct {
	tag       string
	selectors []string
}

type failover struct {
	ctx       context.Context
	cancel    context.CancelFunc
	wg        sync.WaitGroup
	balancers []balancerInfo
	probeURL  string
	inst      *core.Instance
	router    routing.Router
	handlers  outbound.HandlerSelector
	stats     stats.Manager
}

// startFailover watches the balancers of a running core; nil if the config has none
// that can switch (fewer than two members, or a core without the needed features).
func startFailover(inst *core.Instance, configJSON string) *failover {
	balancers, probeURL := failoverTargets(configJSON)
	if len(balancers) == 0 {
		return nil
	}
	router, _ := inst.GetFeature(routing.RouterType()).(routing.Router)
	ohm, _ := inst.GetFeature(outbound.ManagerType()).(outbound.Manager)
	handlers, _ := ohm.(outbound.HandlerSelector)
	if router == nil || handlers == nil {
		return nil
	}
	if _, ok := router.(routing.BalancerOverrider); !ok {
		return nil
	}
	if _, ok := router.(routing.BalancerPrincipleTarget); !ok {
		return nil
	}
	f := &failover{
		balancers: balancers,
		probeURL:  probeURL,
		inst:      inst,
		router:    router,
		handlers:  handlers,
	}
	f.stats, _ = inst.GetFeature(stats.ManagerType()).(stats.Manager)
	f.ctx, f.cancel = context.WithCancel(context.Background())
	f.wg.Add(1)
	go f.run()
	return f
}

func (f *failover) stop() {
	if f == nil {
		return
	}
	f.cancel()
	f.wg.Wait()
}

// failoverTargets reads the balancers and the probe URL (the observatory's, so the check
// asks the same server the provider trusts) from the config.
func failoverTargets(configJSON string) ([]balancerInfo, string) {
	var cfg struct {
		Routing struct {
			Balancers []struct {
				Tag      string   `json:"tag"`
				Selector []string `json:"selector"`
			} `json:"balancers"`
		} `json:"routing"`
		Observatory struct {
			ProbeURL string `json:"probeUrl"`
		} `json:"observatory"`
		BurstObservatory struct {
			PingConfig struct {
				Destination string `json:"destination"`
			} `json:"pingConfig"`
		} `json:"burstObservatory"`
	}
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return nil, ""
	}
	var balancers []balancerInfo
	for _, b := range cfg.Routing.Balancers {
		if b.Tag != "" && len(b.Selector) > 0 {
			balancers = append(balancers, balancerInfo{tag: b.Tag, selectors: b.Selector})
		}
	}
	probeURL := failoverProbeURL
	for _, u := range []string{cfg.Observatory.ProbeURL, cfg.BurstObservatory.PingConfig.Destination} {
		if strings.HasPrefix(u, "http://") || strings.HasPrefix(u, "https://") {
			probeURL = u
			break
		}
	}
	return balancers, probeURL
}

type balancerState struct {
	strikes int
	checks  int
}

func (f *failover) run() {
	defer f.wg.Done()
	states := make(map[string]*balancerState, len(f.balancers))
	for _, b := range f.balancers {
		states[b.tag] = &balancerState{}
	}
	lastUplink := int64(-1)
	ticker := time.NewTicker(failoverInterval)
	defer ticker.Stop()
	for {
		select {
		case <-f.ctx.Done():
			return
		case <-ticker.C:
		}
		// Nothing sent since the last check: nobody notices a dead server, and an idle
		// phone shouldn't wake its radio for probes.
		if uplink, counted := f.uplink(); counted {
			idle := uplink == lastUplink
			lastUplink = uplink
			if idle {
				continue
			}
		}
		for _, b := range f.balancers {
			f.check(b, states[b.tag])
			if f.ctx.Err() != nil {
				return
			}
		}
	}
}

// uplink sums the inbounds' uplink counters; counted is false when the config has none.
func (f *failover) uplink() (sum int64, counted bool) {
	if f.stats == nil {
		return 0, false
	}
	f.stats.VisitCounters(func(name string, c stats.Counter) bool {
		if strings.HasPrefix(name, "inbound>>>") && strings.HasSuffix(name, ">>>uplink") {
			sum += c.Value()
			counted = true
		}
		return true
	})
	return sum, counted
}

func (f *failover) check(b balancerInfo, state *balancerState) {
	members := f.handlers.Select(b.selectors)
	if len(members) < 2 {
		return
	}
	overrider := f.router.(routing.BalancerOverrider)
	pinned, _ := overrider.GetOverrideTarget(b.tag)
	chosen := f.principal(b.tag)

	if pinned != "" {
		state.checks++
		if state.checks%failoverRecheck == 0 && len(chosen) > 0 && !contains(chosen, pinned) && f.anyAlive(chosen) {
			// The balancer's own choice works again: let its strategy decide.
			_ = overrider.SetOverrideTarget(b.tag, "")
			state.strikes = 0
			errors.LogWarning(f.ctx, "failover: ", b.tag, " back to its own choice ", strings.Join(chosen, ", "))
			return
		}
		chosen = []string{pinned}
	}
	// No choice yet (leastPing before its observatory found a live server) means the
	// balancer is on its fallback: pick a member at once instead of waiting.
	if len(chosen) > 0 {
		if f.anyAlive(chosen) {
			state.strikes = 0
			return
		}
		state.strikes++
		if state.strikes < failoverStrikes {
			return
		}
	}
	state.strikes = 0
	best := f.fastest(members)
	if best == "" {
		if pinned != "" {
			_ = overrider.SetOverrideTarget(b.tag, "")
		}
		errors.LogWarning(f.ctx, "failover: no server of ", b.tag, " answers, leaving it to the balancer")
		return
	}
	if best != pinned {
		_ = overrider.SetOverrideTarget(b.tag, best)
		state.checks = 0
		from := strings.Join(chosen, ", ")
		if from == "" {
			from = "its fallback"
		}
		errors.LogWarning(f.ctx, "failover: ", b.tag, " switched from ", from, " to ", best)
	}
}

// principal is what the balancer's strategy picks (empty when it has nothing alive).
func (f *failover) principal(tag string) []string {
	targets, err := f.router.(routing.BalancerPrincipleTarget).GetPrincipleTarget(tag)
	if err != nil {
		return nil
	}
	var out []string
	for _, t := range targets {
		if t != "" {
			out = append(out, t)
		}
	}
	return out
}

// anyAlive probes at most failoverSample of the tags. A balancer that spreads connections over
// many servers (leastLoad with a wide baseline picks all of them) would otherwise get a new
// connection to each of them every check, as many again as the observatory itself makes;
// when the sampled ones all fail twice in a row the balancer's choice is as good as dead.
func (f *failover) anyAlive(tags []string) bool {
	if len(tags) > failoverSample {
		shuffled := append([]string(nil), tags...)
		rand.Shuffle(len(shuffled), func(i, j int) { shuffled[i], shuffled[j] = shuffled[j], shuffled[i] })
		tags = shuffled[:failoverSample]
	}
	return f.fastest(tags) != ""
}

// fastest probes the outbounds at once and returns the quickest that answered.
func (f *failover) fastest(tags []string) string {
	type result struct {
		tag   string
		delay time.Duration
	}
	results := make(chan result, len(tags))
	for _, tag := range tags {
		go func(tag string) {
			delay, err := failoverProbe(f, tag)
			if err != nil {
				delay = -1
			}
			results <- result{tag, delay}
		}(tag)
	}
	best := ""
	bestDelay := time.Duration(-1)
	for range tags {
		r := <-results
		if r.delay >= 0 && (bestDelay < 0 || r.delay < bestDelay) {
			best, bestDelay = r.tag, r.delay
		}
	}
	return best
}

// probe makes one request through the outbound over a new connection, as a new
// connection of an app would go.
func (f *failover) probe(tag string) (time.Duration, error) {
	ctx, cancel := context.WithTimeout(f.ctx, failoverTimeout)
	defer cancel()
	transport := &http.Transport{
		DisableKeepAlives: true,
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination(network + ":" + addr)
			if err != nil {
				return nil, err
			}
			ctx = session.ContextWithContent(ctx, &session.Content{SkipDNSResolve: true})
			return core.Dial(session.SetForcedOutboundTagToContext(ctx, tag), f.inst, dest)
		},
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport}
	start := time.Now()
	err := headRequest(ctx, client, f.probeURL)
	if err != nil && f.probeURL != fallbackProbeURL && refused(err) {
		start = time.Now()
		err = headRequest(ctx, client, fallbackProbeURL)
	}
	if err != nil {
		return 0, err
	}
	return time.Since(start), nil
}

func headRequest(ctx context.Context, client *http.Client, url string) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodHead, url, nil)
	if err != nil {
		return err
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	_, _ = io.Copy(io.Discard, resp.Body)
	return resp.Body.Close()
}

func contains(list []string, s string) bool {
	for _, v := range list {
		if v == s {
			return true
		}
	}
	return false
}

// Use the same live outbound and request path as balancer failover. Checks are
// initiated by the clients only when the user opted in and there was traffic.
// Returns 1 for a response, 0 for a failure and -1 for no applicable connection.
func ProbeActiveServer(url string) int32 {
	mu.Lock()
	s := current
	if s == nil || s.health == nil {
		mu.Unlock()
		return -1
	}
	health := s.health
	health.wg.Add(1)
	mu.Unlock()
	defer health.wg.Done()
	if !strings.HasPrefix(url, "https://") && !strings.HasPrefix(url, "http://") {
		url = failoverProbeURL
	}
	probe := &failover{ctx: health.ctx, inst: health.inst, probeURL: url}
	_, err := failoverProbe(probe, s.healthTag)
	if health.ctx.Err() != nil {
		return -1
	}
	if err != nil {
		return 0
	}
	return 1
}

func singleServerTag(configJSON string) string {
	var cfg struct {
		Outbounds []struct{ Tag, Protocol string }
		Routing   struct{ Balancers []json.RawMessage }
	}
	if json.Unmarshal([]byte(configJSON), &cfg) != nil || len(cfg.Routing.Balancers) != 0 {
		return ""
	}
	for _, out := range cfg.Outbounds {
		switch strings.ToLower(out.Protocol) {
		case "vless", "vmess", "trojan", "shadowsocks", "hysteria", "hysteria2", "wireguard", "socks", "http":
			return out.Tag
		}
	}
	return ""
}
