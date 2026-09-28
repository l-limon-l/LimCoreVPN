package libcore

import (
	"context"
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

// MeasureDelay runs a temporary Xray instance from configJSON (which must not contain
// a tun inbound) and times HTTP requests (method GET or HEAD) to testURL through it,
// in milliseconds. Requests are routed as if they came from the tun inbound, so the
// config's rules apply exactly as they would while connected. timeoutMs bounds each
// request; mode is one of the DelayMode constants.
func MeasureDelay(configJSON string, testURL string, timeoutMs int32, method string, mode int32) (int64, error) {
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
	defer inst.Close()

	dispatchCtx := session.ContextWithInbound(context.Background(), &session.Inbound{Tag: TunInboundTag})
	transport := &http.Transport{
		DisableKeepAlives: mode != DelayModeKeepAlive,
		DialContext: func(_ context.Context, network, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination(network + ":" + addr)
			if err != nil {
				return nil, err
			}
			return core.Dial(dispatchCtx, inst, dest)
		},
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{Timeout: time.Duration(timeoutMs) * time.Millisecond, Transport: transport}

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
		if err := request(client, method, testURL); err != nil {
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

func request(client *http.Client, method, url string) error {
	req, err := http.NewRequest(method, url, nil)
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
