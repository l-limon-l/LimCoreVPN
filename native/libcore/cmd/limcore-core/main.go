// Command limcore-core runs the LimCore core (Xray-core via package libcore) for the
// desktop app. The app talks to it over stdin/stdout, one JSON object per line:
//
//	→ {"id":1,"method":"start","config":"{...}"}
//	← {"id":1,"result":{}}            or  {"id":1,"error":"..."}
//
// Methods: version, setup(assetDir), start(config), stop, status, stats(tags), delay(config, url,
// timeoutMs, httpMethod, mode), check(config), geo(id, geoipUrl, geositeUrl, userAgent, dir,
// assetDir) — a routing profile's own geo files, see geo.go. Requests are served concurrently, so delay
// tests don't wait for each other. The core exits when stdin closes (the app is gone).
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
	// start on Linux: Persist keeps the tunnel up after the app is gone (Steam Deck's Game
	// Mode ends the desktop session), Boot brings it back when the service starts; Meta is
	// the app's own note about the connection (server name, mode), given back by status.
	Persist bool   `json:"persist,omitempty"`
	Boot    bool   `json:"boot,omitempty"`
	Meta    string `json:"meta,omitempty"`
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
			_ = libcore.Stop()
			return
		}
		if err != nil {
			fmt.Fprintln(os.Stderr, "stdin:", err)
			_ = libcore.Stop()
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
	case "setup":
		setupAssets(req.AssetDir)
		return map[string]bool{"service": serviceMode}, nil
	case "geo":
		return downloadGeo(req)
	case "start":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		if err := libcore.Start(config, 0); err != nil {
			return nil, err
		}
		started(req, config)
		return nil, nil
	case "stop":
		stopped()
		return nil, libcore.Stop()
	case "status":
		return status(), nil
	case "check":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		return nil, libcore.CheckConfig(config)
	case "stats":
		outbounds := make(map[string]int64, len(req.Tags))
		for _, tag := range req.Tags {
			outbounds[tag] = libcore.OutboundTotal(tag)
		}
		return map[string]any{
			"running":   libcore.IsRunning(),
			"uplink":    libcore.UplinkTotal(),
			"downlink":  libcore.DownlinkTotal(),
			"outbounds": outbounds,
		}, nil
	case "delay":
		config, err := serviceConfig(req.Config)
		if err != nil {
			return nil, err
		}
		ms, err := libcore.MeasureDelay(config, req.URL, req.TimeoutMs, req.HTTPMethod, req.Mode)
		if err != nil {
			return nil, err
		}
		return map[string]int64{"ms": ms}, nil
	default:
		return nil, fmt.Errorf("unknown method %q", req.Method)
	}
}
