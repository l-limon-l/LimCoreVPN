package main

// TUN providers other than Xray's own tun inbound (Happ's tun-type: singbox, tun2proxy). The app
// then builds a config whose main inbound is SOCKS ("tun-in" on 127.0.0.1 with a random account)
// and adds "limcoreTun" with the tunnel's options. The core:
//   - binds every outbound that dials on its own to the physical adapter (sockopt.interface), so
//     Xray's connections never come back through the tunnel;
//   - starts Xray, then the provider: sing-box with a tun inbound (auto_route, strict_route, DNS
//     hijacked and sent through the proxy, per-app rules by process) or tun2proxy (--setup,
//     virtual DNS so Xray sees domains, excluded routes as --bypass);
//   - stops the provider with the core (stopCore).
// Everything that reaches the provider's command line or config is checked first: the service
// runs it as SYSTEM/root.

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
	"go4.org/netipx"
)

const tunKey = "limcoreTun"

type tunOptions struct {
	Provider string   `json:"provider"` // singbox | tun2proxy
	Stack    string   `json:"stack"`    // system | gvisor | mixed (sing-box)
	Name     string   `json:"name"`
	Address  []string `json:"address"` // CIDRs of the adapter
	MTU      int      `json:"mtu"`
	DNS      string   `json:"dns"`      // asked through the proxy; empty: 1.1.1.1
	Excluded []string `json:"excluded"` // CIDRs that bypass the tunnel
	PerApp   struct {
		Mode string   `json:"mode"` // OFF | BYPASS | ON
		Apps []string `json:"apps"` // executable names or full paths
		// Block: programs whose connections always fail (B7), in every mode.
		Block []string `json:"block"`
	} `json:"perApp"`
	// Custom: the user's own sing-box configuration (tunprovider_custom.go), sing-box only.
	Custom json.RawMessage `json:"custom,omitempty"`
}

// tunPlan: what startTunProvider runs once Xray listens.
type tunPlan struct {
	options  tunOptions
	socks    socksAccount
	physical string // adapter name
	// keep: the running provider already serves this plan (another server, same tunnel): only
	// Xray restarts (docs/happ-spec/happ-desktop.md A5).
	keep bool
}

// samePlan: the provider would run with the same options and the same SOCKS inbound.
func samePlan(a, b *tunPlan) bool {
	if a == nil || b == nil || a.socks != b.socks {
		return false
	}
	x, _ := json.Marshal(a.options)
	y, _ := json.Marshal(b.options)
	return string(x) == string(y)
}

const (
	// A provider that exits by itself is started again this many times (A5).
	maxTunRestarts = 3
	// Attempts to see the provider's interface after it says it started, half a second apart.
	tunInterfaceAttempts = 10
)

type socksAccount struct {
	port           int
	user, password string
}

var tunNamePattern = regexp.MustCompile(`^[A-Za-z0-9 _-]{1,32}$`)

func (o *tunOptions) check() error {
	switch o.Provider {
	case "singbox", "tun2proxy":
	default:
		return fmt.Errorf("unknown TUN provider %q", o.Provider)
	}
	switch o.Stack {
	case "", "system", "gvisor", "mixed":
	default:
		return fmt.Errorf("unknown TUN stack %q", o.Stack)
	}
	if !tunNamePattern.MatchString(o.Name) {
		return fmt.Errorf("bad TUN name %q", o.Name)
	}
	if len(o.Address) == 0 {
		return errors.New("the TUN has no address")
	}
	for _, a := range append(append([]string{}, o.Address...), o.Excluded...) {
		if _, err := netip.ParsePrefix(a); err != nil {
			return fmt.Errorf("bad CIDR %q", a)
		}
	}
	if o.DNS != "" {
		if _, err := netip.ParseAddr(o.DNS); err != nil {
			return fmt.Errorf("bad DNS address %q", o.DNS)
		}
	}
	if o.MTU < 576 || o.MTU > 65535 {
		o.MTU = 1500
	}
	if len(o.Custom) > 0 {
		if o.Provider != "singbox" {
			return errors.New("a custom TUN configuration is for sing-box only")
		}
		var custom map[string]any
		if err := json.Unmarshal(o.Custom, &custom); err != nil {
			return fmt.Errorf("custom TUN configuration: %w", err)
		}
		if err := checkCustomSingBox(custom); err != nil {
			return err
		}
	}
	switch o.PerApp.Mode {
	case "", "OFF", "BYPASS", "ON":
	default:
		return fmt.Errorf("unknown per-app mode %q", o.PerApp.Mode)
	}
	for _, app := range append(append([]string{}, o.PerApp.Apps...), o.PerApp.Block...) {
		if strings.ContainsAny(app, "\x00\r\n") {
			return errors.New("bad app name")
		}
	}
	return nil
}

// prepareTunProvider reads and removes limcoreTun, binds the outbounds and returns the config for
// Xray with the plan for after its start; nil plan: Xray's own TUN (or none).
func prepareTunProvider(configJSON string) (string, *tunPlan, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return "", nil, err
	}
	raw, wanted := config[tunKey]
	if !wanted {
		stopTunProvider()
		return configJSON, nil, nil
	}
	delete(config, tunKey)
	encoded, _ := json.Marshal(raw)
	var options tunOptions
	if err := json.Unmarshal(encoded, &options); err != nil {
		return "", nil, fmt.Errorf("%s: %w", tunKey, err)
	}
	if err := options.check(); err != nil {
		return "", nil, err
	}
	if protected, _ := config["limcoreDnsThroughVpn"].(bool); protected {
		protectProviderDNS(&options)
	}
	socks, err := tunSocksInbound(config)
	if err != nil {
		return "", nil, err
	}
	plan := &tunPlan{options: options, socks: socks}
	// Another server through the same tunnel: the provider stays, only Xray restarts. Its
	// adapter is the one found when the tunnel came up (the tunnel itself is the default route now).
	if running := runningPlan(); samePlan(running, plan) {
		plan.physical, plan.keep = running.physical, true
		if libcore.IsRunning() {
			_ = libcore.Stop()
		}
		logf("TUN provider %s kept, only the core restarts", options.Provider)
	} else {
		// The old tunnel would answer for the internet itself: down first, then find the adapter.
		stopTunProvider()
		if libcore.IsRunning() {
			_ = libcore.Stop()
		}
		name, err := physicalInterface()
		if err != nil {
			return "", nil, fmt.Errorf("no network adapter for the tunnel to leave through: %w", err)
		}
		plan.physical = name
	}
	bindOutbounds(config, plan.physical)
	out, err := json.Marshal(config)
	if err != nil {
		return "", nil, err
	}
	return string(out), plan, nil
}

// A bypass prefix must not send the advertised DNS outside an external TUN.
// Subtract just the DNS host, preserving the rest of the user's exclusions.
func protectProviderDNS(options *tunOptions) {
	options.DNS = "1.1.1.1"
	var builder netipx.IPSetBuilder
	for _, excluded := range options.Excluded {
		if prefix, err := netip.ParsePrefix(excluded); err == nil {
			builder.AddPrefix(prefix)
		}
	}
	builder.Remove(netip.MustParseAddr(options.DNS))
	set, err := builder.IPSet()
	if err != nil {
		return // options.check already validated every prefix.
	}
	options.Excluded = nil
	for _, prefix := range set.Prefixes() {
		options.Excluded = append(options.Excluded, prefix.String())
	}
}

// tunSocksInbound is Xray's SOCKS inbound "tun-in" the provider sends everything to.
func tunSocksInbound(config map[string]any) (socksAccount, error) {
	inbounds, _ := config["inbounds"].([]any)
	for _, v := range inbounds {
		inbound, ok := v.(map[string]any)
		if !ok || inbound["tag"] != "tun-in" || inbound["protocol"] != "socks" {
			continue
		}
		var account socksAccount
		switch port := inbound["port"].(type) {
		case float64:
			account.port = int(port)
		case string:
			account.port, _ = strconv.Atoi(port)
		}
		if account.port <= 0 || account.port > 65535 {
			return account, errors.New("the tun-in SOCKS inbound has no port")
		}
		if settings, ok := inbound["settings"].(map[string]any); ok {
			if accounts, ok := settings["accounts"].([]any); ok && len(accounts) > 0 {
				if a, ok := accounts[0].(map[string]any); ok {
					account.user, _ = a["user"].(string)
					account.password, _ = a["pass"].(string)
				}
			}
		}
		return account, nil
	}
	return socksAccount{}, errors.New("the config has no tun-in SOCKS inbound for the tunnel")
}

// bindOutbounds puts sockopt.interface on every outbound that opens its own connections (not the
// ones dialing through another outbound, not blackholes).
func bindOutbounds(config map[string]any, iface string) {
	outbounds, _ := config["outbounds"].([]any)
	for _, v := range outbounds {
		outbound, ok := v.(map[string]any)
		if !ok || outbound["protocol"] == "blackhole" {
			continue
		}
		stream, _ := outbound["streamSettings"].(map[string]any)
		if stream == nil {
			stream = map[string]any{}
		}
		sockopt, _ := stream["sockopt"].(map[string]any)
		if sockopt == nil {
			sockopt = map[string]any{}
		}
		if proxy, _ := sockopt["dialerProxy"].(string); proxy != "" {
			continue
		}
		sockopt["interface"] = iface
		stream["sockopt"] = sockopt
		outbound["streamSettings"] = stream
	}
}

// physicalInterface is the adapter the system uses for the internet (asked with no tunnel up).
func physicalInterface() (string, error) {
	address, err := physicalAddress()
	if err != nil {
		return "", err
	}
	ip := net.ParseIP(address)
	interfaces, err := net.Interfaces()
	if err != nil {
		return "", err
	}
	for _, i := range interfaces {
		addrs, _ := i.Addrs()
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && n.IP.Equal(ip) {
				return i.Name, nil
			}
		}
	}
	return "", fmt.Errorf("no adapter has %s", address)
}

var tunProvider struct {
	sync.Mutex
	cmd    *exec.Cmd
	done   chan struct{}
	config string // sing-box's config file, removed on stop
	about  string // provider and options, for the CPU watch's report
	tail   *tailBuffer
	plan   *tunPlan
	// restarts after the provider exited by itself since the last start the app asked for; gen
	// counts starts and stops, so a pending restart for an older one gives up.
	restarts int
	gen      uint64
}

// runningPlan is the plan of the provider running now (nil if none).
func runningPlan() *tunPlan {
	tunProvider.Lock()
	defer tunProvider.Unlock()
	if tunProvider.cmd == nil {
		return nil
	}
	return tunProvider.plan
}

// tunProviderProcess: the running provider for the CPU watch.
func tunProviderProcess() (watchedProcess, bool) {
	tunProvider.Lock()
	defer tunProvider.Unlock()
	if tunProvider.cmd == nil || tunProvider.cmd.Process == nil {
		return watchedProcess{}, false
	}
	about, tail := tunProvider.about, tunProvider.tail
	return watchedProcess{
		name: filepath.Base(tunProvider.cmd.Path),
		pid:  tunProvider.cmd.Process.Pid,
		detail: func() string {
			return about + "\nlast output: " + tail.String()
		},
	}, true
}

func helperExecutable(base string) (string, error) {
	self, err := os.Executable()
	if err != nil {
		return "", err
	}
	name := base
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	path := filepath.Join(filepath.Dir(self), name)
	if _, err := os.Stat(path); err != nil {
		return "", fmt.Errorf("%s isn't installed next to the core", name)
	}
	return path, nil
}

// startTunProvider runs sing-box or tun2proxy for a plan; Xray already listens on its SOCKS port.
func startTunProvider(plan *tunPlan) error {
	tunProvider.Lock()
	defer tunProvider.Unlock()
	tunProvider.restarts = 0
	return startTunProviderLocked(plan)
}

// restartTunProvider starts the provider of [gen] again after it exited by itself, unless
// something started or stopped it meanwhile.
func restartTunProvider(gen uint64, plan *tunPlan, attempt int) {
	time.Sleep(time.Second)
	tunProvider.Lock()
	defer tunProvider.Unlock()
	if tunProvider.gen != gen || !libcore.IsRunning() {
		return
	}
	logf("TUN restarted, attempt %d/%d, interface %s", attempt, maxTunRestarts, plan.options.Name)
	if err := startTunProviderLocked(plan); err != nil {
		logf("TUN restart failed: %v", err)
		pushEvent(eventTunnelDied, err.Error())
	}
}

func startTunProviderLocked(plan *tunPlan) error {
	stopTunProviderLocked()
	tunProvider.gen++
	gen := tunProvider.gen
	var cmd *exec.Cmd
	configFile := ""
	switch plan.options.Provider {
	case "singbox":
		exe, err := helperExecutable("sing-box")
		if err != nil {
			return err
		}
		config, err := singBoxConfig(plan)
		if err != nil {
			return err
		}
		body, err := json.Marshal(config)
		if err != nil {
			return err
		}
		f, err := os.CreateTemp(helperDataDir(), "sing-box-*.json")
		if err != nil {
			return err
		}
		configFile = f.Name()
		_, werr := f.Write(body)
		if cerr := f.Close(); werr == nil {
			werr = cerr
		}
		if werr != nil {
			_ = os.Remove(configFile)
			return werr
		}
		cmd = exec.Command(exe, "run", "-c", configFile, "--disable-color")
	case "tun2proxy":
		exe, err := helperExecutable("tun2proxy-bin")
		if err != nil {
			return err
		}
		cmd = exec.Command(exe, tun2proxyArgs(plan)...)
	}
	cmd.Dir = filepath.Dir(cmd.Path)
	configureSidecar(cmd)
	output, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		if configFile != "" {
			_ = os.Remove(configFile)
		}
		return fmt.Errorf("%s: %w", plan.options.Provider, err)
	}
	afterSidecarStart(cmd)
	done := make(chan struct{})
	ready := make(chan struct{}, 1)
	var tail tailBuffer
	label := plan.options.Provider
	go func() {
		scanner := bufio.NewScanner(output)
		for scanner.Scan() {
			line := scanner.Text()
			tail.add(line)
			fmt.Fprintf(os.Stderr, "[%s] %s\n", label, line)
			// Info lines name every connection and domain: not for the service's log.
			if !strings.Contains(line, " INFO ") && !strings.Contains(line, "INFO  ") {
				logf("%s: %s", label, line)
			}
			// sing-box: "sing-box started"; tun2proxy logs its proxy and DNS once the device is up.
			if strings.Contains(line, "started") || strings.Contains(line, "Proxy ") {
				select {
				case ready <- struct{}{}:
				default:
				}
			}
		}
		_ = cmd.Wait()
		close(done)
		// Not stopped by us (stopTunProviderLocked clears done under the lock first): it died.
		tunProvider.Lock()
		died := tunProvider.done == done && tunProvider.gen == gen
		attempt := 0
		if died {
			tunProvider.restarts++
			attempt = tunProvider.restarts
		}
		tunProvider.Unlock()
		if !died {
			return
		}
		logf("%s exited by itself: %s", label, tail.String())
		if attempt <= maxTunRestarts {
			go restartTunProvider(gen, plan, attempt)
			return
		}
		pushEvent(eventTunnelDied, fmt.Sprintf("%s exited: %s", label, tail.String()))
	}()
	// Up once it says so (or after a few quiet seconds still running); a bad setup quits at once.
	select {
	case <-ready:
	case <-time.After(6 * time.Second):
	case <-done:
		if configFile != "" {
			_ = os.Remove(configFile)
		}
		return fmt.Errorf("%s quit: %s", label, tail.String())
	}
	tunProvider.cmd, tunProvider.done, tunProvider.config = cmd, done, configFile
	tunProvider.tail, tunProvider.plan = &tail, plan
	waitForInterface(plan.options.Name)
	tunProvider.about = fmt.Sprintf("TUN provider %s: stack %q, MTU %d, per-app %s (%d apps), %d excluded routes",
		label, plan.options.Stack, plan.options.MTU, plan.options.PerApp.Mode, len(plan.options.PerApp.Apps), len(plan.options.Excluded))
	logf("%s started (via %s)", label, plan.physical)
	return nil
}

func stopTunProvider() {
	tunProvider.Lock()
	defer tunProvider.Unlock()
	stopTunProviderLocked()
}

func stopTunProviderLocked() {
	tunProvider.gen++
	if tunProvider.cmd == nil {
		return
	}
	// Gently first (its routes and DNS go back), then for sure.
	stopped := false
	if softStop(tunProvider.cmd) {
		select {
		case <-tunProvider.done:
			stopped = true
		case <-time.After(3 * time.Second):
			logf("TUN provider didn't stop in 3 s, killing it")
		}
	}
	if !stopped {
		_ = tunProvider.cmd.Process.Kill()
		select {
		case <-tunProvider.done:
		case <-time.After(5 * time.Second):
		}
	}
	if tunProvider.config != "" {
		_ = os.Remove(tunProvider.config)
	}
	tunProvider.cmd, tunProvider.done, tunProvider.config = nil, nil, ""
	tunProvider.about, tunProvider.tail, tunProvider.plan = "", nil, nil
}

// waitForInterface waits (a few seconds at most) for the provider's adapter to appear, so that
// the connection reports success only with the tunnel there.
func waitForInterface(name string) {
	for attempt := 1; attempt <= tunInterfaceAttempts; attempt++ {
		if interfaceUp(name) {
			return
		}
		logf("waiting for interface %s (attempt %d of %d)", name, attempt, tunInterfaceAttempts)
		time.Sleep(500 * time.Millisecond)
	}
	logf("interface %s didn't appear; going on", name)
}

var interfaceUp = func(name string) bool {
	i, err := net.InterfaceByName(name)
	return err == nil && i.Flags&net.FlagUp != 0
}

// helperDataDir: the service's own directory (not a folder other users can write to), else temp.
func helperDataDir() string {
	if serviceLogDir != "" {
		return filepath.Dir(serviceLogDir)
	}
	return os.TempDir()
}

// coreProcesses go straight out: Xray and the provider itself.
func coreProcesses() []string {
	names := []string{"limcore-core", "sing-box"}
	if runtime.GOOS == "windows" {
		for i, n := range names {
			names[i] = n + ".exe"
		}
	}
	return names
}

func singBoxConfig(plan *tunPlan) (map[string]any, error) {
	if len(plan.options.Custom) > 0 {
		return customSingBoxConfig(plan)
	}
	return singBoxDefaultConfig(plan), nil
}

func singBoxDefaultConfig(plan *tunPlan) map[string]any {
	o := plan.options
	dns := o.DNS
	if dns == "" {
		dns = "1.1.1.1"
	}
	stack := o.Stack
	if stack == "" {
		stack = "system"
	}
	tun := map[string]any{
		"type":           "tun",
		"tag":            "tun-in",
		"interface_name": o.Name,
		"address":        o.Address,
		"mtu":            o.MTU,
		"auto_route":     true,
		"strict_route":   true,
		"stack":          stack,
	}
	if len(o.Excluded) > 0 {
		tun["route_exclude_address"] = o.Excluded
	}
	proxy := map[string]any{
		"type":        "socks",
		"tag":         "proxy",
		"server":      "127.0.0.1",
		"server_port": plan.socks.port,
		"version":     "5",
	}
	if plan.socks.user != "" {
		proxy["username"] = plan.socks.user
		proxy["password"] = plan.socks.password
	}
	rules := []any{
		map[string]any{"process_name": coreProcesses(), "outbound": "direct"},
		map[string]any{"action": "sniff"},
		map[string]any{"protocol": "dns", "action": "hijack-dns"},
	}
	// B7: the block list first, whatever the mode.
	var blockNames, blockPaths []string
	for _, app := range o.PerApp.Block {
		if strings.ContainsAny(app, `/\`) {
			blockPaths = append(blockPaths, app)
		} else if app != "" {
			blockNames = append(blockNames, app)
		}
	}
	if len(blockNames) > 0 {
		rules = append(rules, map[string]any{"process_name": blockNames, "action": "reject"})
	}
	if len(blockPaths) > 0 {
		rules = append(rules, map[string]any{"process_path": blockPaths, "action": "reject"})
	}
	final := "proxy"
	if mode := o.PerApp.Mode; mode == "BYPASS" || mode == "ON" {
		var names, paths []string
		for _, app := range o.PerApp.Apps {
			if strings.ContainsAny(app, `/\`) {
				paths = append(paths, app)
			} else if app != "" {
				names = append(names, app)
			}
		}
		target := "direct"
		if mode == "ON" {
			target = "proxy"
			final = "direct"
		}
		if len(names) > 0 {
			rules = append(rules, map[string]any{"process_name": names, "outbound": target})
		}
		if len(paths) > 0 {
			rules = append(rules, map[string]any{"process_path": paths, "outbound": target})
		}
	}
	return map[string]any{
		"log": map[string]any{"level": "info", "timestamp": true},
		"dns": map[string]any{
			"servers": []any{map[string]any{"type": "tcp", "tag": "dns-proxy", "server": dns, "detour": "proxy"}},
		},
		"inbounds": []any{tun},
		"outbounds": []any{
			proxy,
			map[string]any{"type": "direct", "tag": "direct", "bind_interface": plan.physical},
		},
		"route": map[string]any{
			"rules":                   rules,
			"final":                   final,
			"auto_detect_interface":   true,
			"default_domain_resolver": "dns-proxy",
		},
	}
}

func tun2proxyArgs(plan *tunPlan) []string {
	o := plan.options
	proxy := url.URL{Scheme: "socks5", Host: net.JoinHostPort("127.0.0.1", strconv.Itoa(plan.socks.port))}
	if plan.socks.user != "" {
		proxy.User = url.UserPassword(plan.socks.user, plan.socks.password)
	}
	dns := o.DNS
	if dns == "" {
		dns = "1.1.1.1"
	}
	args := []string{
		"--setup", "--proxy", proxy.String(), "--tun", o.Name,
		// DNS over TCP through the proxy: real answers. ("virtual" hands out placeholder addresses, and
		// Xray's own lookups through the system, e.g. its DoH server's name, would get them too.)
		"--dns", "over-tcp", "--dns-addr", dns, "--ipv6-enabled",
		"--exit-on-fatal-error", "--verbosity", "info",
	}
	for _, cidr := range o.Excluded {
		args = append(args, "--bypass", cidr)
	}
	return args
}

const splitKey = "limcoreSplit"

// splitOptions: what limcoreSplit asks of the split tunnel driver (splittunnel_windows.go).
type splitOptions struct {
	only    bool     // "proxy only for the selected apps": every other program goes around the tunnel
	entries []string // the per-app entries as given: full paths and bare file names
	apps    []string // bypass mode: the full paths among them, sent around the tunnel
	tunnel  string   // the tunnel adapter's name
}

func (s splitOptions) wanted() bool { return s.only || len(s.apps) > 0 }

// takeSplitOptions reads and removes limcoreSplit: {"mode": "bypass" (default) or "only",
// "apps": [entries], "tunnel": adapter name}.
func takeSplitOptions(configJSON string) (string, splitOptions) {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON, splitOptions{}
	}
	raw, ok := config[splitKey].(map[string]any)
	if !ok {
		return configJSON, splitOptions{}
	}
	var options splitOptions
	if list, ok := raw["apps"].([]any); ok {
		for _, v := range list {
			if s, ok := v.(string); ok && strings.TrimSpace(s) != "" {
				options.entries = append(options.entries, strings.TrimSpace(s))
			}
		}
	}
	options.only = raw["mode"] == "only"
	if !options.only {
		options.apps = splitApps(options.entries)
	}
	options.tunnel, _ = raw["tunnel"].(string)
	if !tunNamePattern.MatchString(options.tunnel) {
		options.tunnel = ""
	}
	return withoutKey(configJSON, splitKey), options
}
