package libcore

import (
	"context"
	"net"
	"net/http"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

// MeasureDelay runs a temporary Xray instance from configJSON (which must not contain
// a tun inbound) and times an HTTP GET of testURL through it, in milliseconds.
// Requests are routed as if they came from the tun inbound, so the config's rules and
// balancers apply exactly as they would while connected.
//
// A first, untimed request absorbs one-off setup (DoH sessions of the config's DNS,
// resolving the server); the reported delay is a second request over a new connection,
// i.e. proxy handshake plus HTTP round trip. timeoutMs bounds each request.
func MeasureDelay(configJSON string, testURL string, timeoutMs int32) (int64, error) {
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
	client := &http.Client{
		Timeout: time.Duration(timeoutMs) * time.Millisecond,
		Transport: &http.Transport{
			DisableKeepAlives: true,
			DialContext: func(_ context.Context, network, addr string) (net.Conn, error) {
				dest, err := xnet.ParseDestination(network + ":" + addr)
				if err != nil {
					return nil, err
				}
				return core.Dial(dispatchCtx, inst, dest)
			},
		},
	}

	if err := get(client, testURL); err != nil {
		return -1, err
	}
	start := time.Now()
	if err := get(client, testURL); err != nil {
		return -1, err
	}
	return time.Since(start).Milliseconds(), nil
}

func get(client *http.Client, url string) error {
	resp, err := client.Get(url)
	if err != nil {
		return err
	}
	return resp.Body.Close()
}
