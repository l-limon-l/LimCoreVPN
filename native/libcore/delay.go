package libcore

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

// Delay test modes.
const (
	// DelayModeSingle times one request (DNS, proxy handshake and HTTP round trip).
	DelayModeSingle int32 = 0
	// DelayModeDouble makes two requests over separate connections and reports the
	// better one; the second benefits from warmed-up DNS.
	DelayModeDouble int32 = 1
	// DelayModeKeepAlive makes two requests over one connection and reports the better
	// one, i.e. the round trip through an established connection.
	DelayModeKeepAlive int32 = 2
)

// fallbackProbeURL is tried when a server answers but refuses the test URL's host:
// some servers can't reach every site (one could open Google but not gstatic.com),
// and such a server still works. A variable so tests can point it at a local server.
var fallbackProbeURL = "https://cp.cloudflare.com/generate_204"

// refused reports a request that failed without timing out: the connection was
// closed or reset, so the server is up but didn't take that destination.
func refused(err error) bool {
	var netErr net.Error
	return err != nil && !errors.Is(err, context.DeadlineExceeded) && !(errors.As(err, &netErr) && netErr.Timeout())
}

// MeasureDelay runs a temporary Xray instance from configJSON (which must not contain
// a tun inbound) and times HTTP requests (method GET or HEAD) to testURL through it,
// in milliseconds. Requests are routed as if they came from the tun inbound, so the
// config's rules apply exactly as they would while connected. timeoutMs is one shared
// budget for the entire probe, including warm-up and fallback requests.
func MeasureDelay(configJSON string, testURL string, timeoutMs int32, method string, mode int32) (int64, error) {
	return measureDelays(configJSON, testURL, timeoutMs, method, mode, nil)
}

// MeasureDelayGroup measures a balancer's outbound tags concurrently in one temporary
// core. Members share the same deadline; a slow member never adds another timeout.
// targetsJSON is a JSON array of outbound tags (gomobile does not expose string slices).
func MeasureDelayGroup(configJSON string, testURL string, timeoutMs int32, method string, mode int32, targetsJSON string) (int64, error) {
	var targets []string
	if err := json.Unmarshal([]byte(targetsJSON), &targets); err != nil {
		return -1, err
	}
	if len(targets) == 0 {
		return -1, errors.New("no delay targets")
	}
	return measureDelays(configJSON, testURL, timeoutMs, method, mode, targets)
}

func measureDelays(configJSON string, testURL string, timeoutMs int32, method string, mode int32, targets []string) (int64, error) {
	if timeoutMs <= 0 {
		return -1, errors.New("delay timeout must be positive")
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	cfg, err := loadXrayConfig(configJSON)
	if err != nil {
		return -1, err
	}
	inst, err := core.New(cfg)
	if err != nil {
		return -1, err
	}
	if err := inst.Start(); err != nil {
		_ = inst.Close()
		return -1, err
	}
	defer func() {
		// Stop outbound retries before waiting for the temporary core to close.
		cancel()
		_ = inst.Close()
	}()

	if len(targets) == 0 {
		return measureDelayVia(ctx, inst, testURL, method, mode, "")
	}
	// Reject a missing tag instead of silently measuring the first outbound.
	known := make(map[string]bool)
	for _, outbound := range cfg.Outbound {
		known[outbound.Tag] = true
	}
	unique := make(map[string]bool)
	for _, tag := range targets {
		if tag == "" || !known[tag] {
			return -1, errors.New("unknown delay outbound")
		}
		unique[tag] = true
	}
	type result struct {
		ms  int64
		err error
	}
	results := make(chan result, len(unique))
	// Limit network fan-out independently of the number of temporary cores.
	slots := make(chan struct{}, 16)
	for target := range unique {
		go func() {
			select {
			case slots <- struct{}{}:
			case <-ctx.Done():
				results <- result{-1, ctx.Err()}
				return
			}
			defer func() { <-slots }()
			ms, err := measureDelayVia(ctx, inst, testURL, method, mode, target)
			results <- result{ms, err}
		}()
	}
	best := int64(-1)
	var firstErr error
	// Every HTTP request observes ctx, including a worker still waiting for a slot.
	// Collect all results before closing the core, so no worker outlives this call.
	for range unique {
		r := <-results
		if r.err == nil && r.ms >= 0 && (best < 0 || r.ms < best) {
			best = r.ms
		}
		if firstErr == nil {
			firstErr = r.err
		}
	}
	if best >= 0 {
		return best, nil
	}
	return -1, firstErr
}

func measureDelayVia(ctx context.Context, inst *core.Instance, testURL, method string, mode int32, target string) (int64, error) {
	// net/http detaches its dial context from request cancellation for connection reuse.
	// Tie Xray's dispatch to the shared probe deadline, including keep-alive requests.
	transport := &http.Transport{
		DisableKeepAlives: mode != DelayModeKeepAlive,
		DialContext: func(_ context.Context, network, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination(network + ":" + addr)
			if err != nil {
				return nil, err
			}
			dispatchCtx := session.ContextWithInbound(ctx, &session.Inbound{Tag: TunInboundTag})
			if target != "" {
				// Dispatch consumes this attribute; create it afresh for each connection.
				dispatchCtx = session.SetForcedOutboundTagToContext(dispatchCtx, target)
			}
			return core.Dial(dispatchCtx, inst, dest)
		},
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport}

	if method != http.MethodHead {
		method = http.MethodGet
	}
	attempts := 1
	if mode == DelayModeDouble || mode == DelayModeKeepAlive {
		attempts = 2
	}
	best := int64(-1)
	for i := 0; i < attempts; i++ {
		start := time.Now()
		err := request(ctx, client, method, testURL)
		if err != nil && i == 0 && testURL != fallbackProbeURL && refused(err) {
			testURL = fallbackProbeURL
			start = time.Now()
			err = request(ctx, client, method, testURL)
		}
		if err != nil {
			if best < 0 {
				// A server that fails once isn't retried: that would only double the wait.
				return -1, err
			}
			break
		}
		if ms := time.Since(start).Milliseconds(); best < 0 || ms < best {
			best = ms
		}
	}
	return best, nil
}

func request(ctx context.Context, client *http.Client, method, url string) error {
	req, err := http.NewRequestWithContext(ctx, method, url, nil)
	if err != nil {
		return err
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	_, readErr := io.Copy(io.Discard, resp.Body)
	closeErr := resp.Body.Close()
	if readErr != nil {
		return readErr
	}
	return closeErr
}
