// Command limcore-core runs the LimCore core (Xray-core via package libcore) for the
// desktop app. The app talks to it over stdin/stdout, one JSON object per line:
//
//	→ {"id":1,"method":"start","config":"{...}"}
//	← {"id":1,"result":{}}            or  {"id":1,"error":"..."}
//
// Methods: version, hello(client, build) and heartbeat(client, seq) — see heartbeat.go, setup(assetDir), start(config), stop, status, stats(tags), delay(config, url,
// timeoutMs, httpMethod, mode), check(config), geo(id, geoipUrl, geositeUrl, userAgent, dir,
// assetDir, proxy) and geoRemove(id, dir) — a routing profile's own geo files, see geo.go;
// interceptors, stopInterceptors — DPI bypasses that break the VPN, see interceptors.go;
// relay(config) → {id, port, user, password} and relayStop(relay) — a proxy on 127.0.0.1 through
// a temporary core, for app updates when the site is blocked directly (libcore/relay.go).
// Requests are served concurrently, so delay tests don't wait for each other. The core exits
// when stdin closes (the app is gone).
//
// Xray's own console output goes to stderr; stdout carries only responses.
//
// On Windows the same requests are also served by a system service (-service), one per
// named-pipe connection, so the app can run a TUN without administrator rights (see
// service_windows.go); -install and -uninstall set that service up. On Linux the service is
// a systemd unit answering on a unix socket (service_linux.go).
package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"sync"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

type request struct {
	ID         int64    `json:"id"`
	Method     string   `json:"method"`
	AssetDir   string   `json:"assetDir,omitempty"`
	Config     string   `json:"config,omitempty"`
	Tags       []string `json:"tags,omitempty"`
	URL        string   `json:"url,omitempty"`
	TimeoutMs  int32    `json:"timeoutMs,omitempty"`
	HTTPMethod string   `json:"httpMethod,omitempty"`
	Mode       int32    `json:"mode,omitempty"`
	ProfileID  string   `json:"profileId,omitempty"`
	GeoipURL   string   `json:"geoipUrl,omitempty"`
	GeositeURL string   `json:"geositeUrl,omitempty"`
	UserAgent  string   `json:"userAgent,omitempty"`
	Dir        string   `json:"dir,omitempty"`
	Proxy      string   `json:"proxy,omitempty"`
	Relay      string   `json:"relay,omitempty"`
	// tcping / icmp (serverping.go): the server to ping; delay: measure every address of its name.
	Host         string `json:"host,omitempty"`
	Port         int    `json:"port,omitempty"`
	EveryAddress bool   `json:"everyAddress,omitempty"`
	// hello / heartbeat (heartbeat.go): the app's instance, the SHA-256 of the core it ships and
	// the last service event it has seen.
	Client string `json:"client,omitempty"`
	Build  string `json:"build,omitempty"`
	Seq    uint64 `json:"seq,omitempty"`
}

type response struct {
	ID     int64  `json:"id"`
	Result any    `json:"result,omitempty"`
	Error  string `json:"error,omitempty"`
}

func main() {
	if len(os.Args) > 1 {
		if err := runCommand(os.Args[1], os.Args[2:]); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		return
	}
	serveStdio()
}

func serveStdio() {
	out := os.Stdout
	// Anything else that prints (Xray's console log) must not corrupt the protocol.
	os.Stdout = os.Stderr

	var writeMu sync.Mutex
	encoder := json.NewEncoder(out)
	reply := func(r response) {
		writeMu.Lock()
		defer writeMu.Unlock()
		_ = encoder.Encode(r)
	}

	reader := bufio.NewReaderSize(os.Stdin, 1<<20)
	for {
		line, err := reader.ReadBytes('\n')
		if len(line) > 0 {
			var req request
			if jerr := json.Unmarshal(line, &req); jerr != nil {
				reply(response{ID: -1, Error: "bad request: " + jerr.Error()})
			} else {
				go func(req request) { reply(handle(req)) }(req)
			}
		}
		if err == io.EOF {
			_ = stopCore()
			return
		}
		if err != nil {
			fmt.Fprintln(os.Stderr, "stdin:", err)
			_ = stopCore()
			os.Exit(1)
		}
	}
}

// serviceMode: requests come from the app through the service's pipe and are run as
// SYSTEM, so configs are checked and file locations are the service's own.
var serviceMode bool

func handle(req request) (resp response) {
	resp.ID = req.ID
	defer func() {
		if r := recover(); r != nil {
			resp.Result = nil
			resp.Error = fmt.Sprint("panic: ", r)
		}
	}()
	result, err := dispatch(req)
	if err != nil {
		resp.Error = err.Error()
		return resp
	}
	if result == nil {
		result = struct{}{}
	}
	resp.Result = result
	return resp
}

func dispatch(req request) (any, error) {
	switch req.Method {
	case "version":
		return map[string]string{"xray": libcore.XrayVersion()}, nil
	case "hello":
		return hello(req), nil
	case "heartbeat":
		return heartbeat(req), nil
	case "setup":
		setupAssets(req.AssetDir)
		return map[string]bool{"service": serviceMode}, nil
	case "geo":
		return downloadGeo(req)
	case "geoRemove":
		return nil, removeGeo(req)
	case "start":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		config, split := takeSplitOptions(config)
		config, plan, err := prepareTunProvider(config)
		if err != nil {
			return nil, err
		}
		config = resolveServersForTun(config, plan != nil)
		config = prepareStart(config)
		config, split.tunnel, err = startCore(config, split.tunnel)
		if err != nil {
			return nil, err
		}
		dialGuardStart(config)
		if plan != nil && !plan.keep {
			if err := startTunProvider(plan); err != nil {
				_ = stopCore()
				return nil, err
			}
		}
		// The driver needs administrator rights: the service only. Its failure leaves Xray's
		// process rules in charge, so the connection stays.
		if serviceMode && split.wanted() {
			engage := func() error { return engageSplitTunnel(split.apps, split.tunnel) }
			if split.only {
				engage = func() error { return engageSplitTunnelOnly(split.entries, split.tunnel) }
			}
			if err := engage(); err != nil {
				logf("split tunnel: %v", err)
				fmt.Fprintln(os.Stderr, "split tunnel:", err)
			}
		} else {
			disengageSplitTunnel()
		}
		if err := started(config); err != nil {
			_ = stopCore()
			stopped()
			return nil, err
		}
		return nil, nil
	case "interceptors":
		return listInterceptors()
	case "stopInterceptors":
		return stopAllInterceptors()
	case "stop":
		stopped()
		return nil, stopCore()
	case "check":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		config = withoutKey(withoutKey(config, tunKey), splitKey)
		return nil, libcore.CheckConfig(config)
	case "probeActive":
		return map[string]any{"result": libcore.ProbeActiveServer(req.URL)}, nil
	case "stats":
		// Retain the combined counter for older clients. New ones can
		// split the traffic without guessing each outbound's upload ratio.
		outbounds := make(map[string]int64, len(req.Tags))
		uploaded := make(map[string]int64, len(req.Tags))
		for _, tag := range req.Tags {
			uploaded[tag] = libcore.OutboundUplinkTotal(tag)
			outbounds[tag] = uploaded[tag] + libcore.OutboundDownlinkTotal(tag)
		}
		return map[string]any{
			"running":        libcore.IsRunning(),
			"uplink":         libcore.UplinkTotal(),
			"downlink":       libcore.DownlinkTotal(),
			"outbounds":      outbounds,
			"outboundUplink": uploaded,
			"cpuReport":      takeCPUReport(),
			// A4: DNS queries through the tunnel answered / unanswered since the start.
			"dnsAnswered": libcore.DNSAnswered(),
			"dnsFailed":   libcore.DNSFailed(),
			// B11: the core's own memory for the main window's statistics.
			"memory": processMemory(),
		}, nil
	case "delay":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		measure := libcore.MeasureDelay
		if req.EveryAddress {
			measure = delayEveryAddress
		}
		ms, err := measure(config, req.URL, req.TimeoutMs, req.HTTPMethod, req.Mode)
		if err != nil {
			return nil, err
		}
		return map[string]int64{"ms": ms}, nil
	case "tunTemplate":
		body, err := tunTemplate(req.Config)
		if err != nil {
			return nil, err
		}
		return map[string]string{"config": body}, nil
	case "tcping":
		ms, err := tcpPing(req.Host, req.Port, req.TimeoutMs)
		if err != nil {
			return nil, err
		}
		return map[string]int64{"ms": ms}, nil
	case "icmp":
		ms, err := icmpPing(req.Host, req.TimeoutMs)
		if err != nil {
			return nil, err
		}
		return map[string]int64{"ms": ms}, nil
	case "relay":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		answer, err := libcore.StartRelay(config)
		if err != nil {
			return nil, err
		}
		return json.RawMessage(answer), nil
	case "relayStop":
		return nil, libcore.StopRelay(req.Relay)
	default:
		return nil, fmt.Errorf("unknown method %q", req.Method)
	}
}
