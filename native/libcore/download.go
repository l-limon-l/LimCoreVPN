package libcore

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"strings"
	"sync/atomic"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

// downloaded counts the bytes of the running Download, for the app's progress bar.
var downloaded atomic.Int64

// Download fetches url through the running core and writes the body to path, returning
// its size. The request is routed as if it came from the tun inbound, so it goes where
// the VPN sends the phone's traffic: the app itself is excluded from the tunnel, and
// without this its own requests (app updates) would bypass the VPN and fail where only
// whitelisted sites are reachable directly. timeoutMs bounds the whole download.
func Download(url string, path string, timeoutMs int32) (int64, error) {
	return DownloadAs(url, path, "", timeoutMs)
}

// DownloadAs is Download with a User-Agent header (geo files of routing profiles are fetched
// with the one chosen in the app's settings); an empty userAgent sends Go's default.
func DownloadAs(url string, path string, userAgent string, timeoutMs int32) (int64, error) {
	client, err := coreClient(timeoutMs)
	if err != nil {
		return 0, err
	}
	return downloadWith(client, url, path, userAgent)
}

// DownloadVia is Download through a temporary core started from configJSON (a server's
// delay-test config) instead of the running one: app updates still come through a server when
// the VPN is off and the site is blocked directly.
func DownloadVia(configJSON string, url string, path string, timeoutMs int32) (int64, error) {
	inst, err := startTemporary(configJSON)
	if err != nil {
		return 0, err
	}
	defer inst.Close()
	return downloadWith(instanceClient(inst, timeoutMs), url, path, "")
}

func downloadWith(client *http.Client, url string, path string, userAgent string) (int64, error) {
	defer client.CloseIdleConnections()
	downloaded.Store(0)

	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return 0, err
	}
	req.Header.Set("Cache-Control", "no-cache")
	if userAgent != "" {
		req.Header.Set("User-Agent", userAgent)
	}
	resp, err := client.Do(req)
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode > 299 {
		return 0, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	file, err := os.Create(path)
	if err != nil {
		return 0, err
	}
	n, err := io.Copy(file, io.TeeReader(resp.Body, progressWriter{}))
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		_ = os.Remove(path)
		return 0, err
	}
	return n, nil
}

// PostForm sends body (application/x-www-form-urlencoded) to url through the running core,
// the way Download fetches files, and returns the response status code.
func PostForm(url string, body string, timeoutMs int32) (int32, error) {
	client, err := coreClient(timeoutMs)
	if err != nil {
		return 0, err
	}
	defer client.CloseIdleConnections()
	resp, err := client.Post(url, "application/x-www-form-urlencoded", strings.NewReader(body))
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	return int32(resp.StatusCode), nil
}

// Post sends body with contentType to url through the running core, like PostForm, and returns
// the response body (up to 64 KiB). A status other than 2xx is the error "HTTP <code>".
func Post(url string, contentType string, body string, timeoutMs int32) (string, error) {
	client, err := coreClient(timeoutMs)
	if err != nil {
		return "", err
	}
	defer client.CloseIdleConnections()
	resp, err := client.Post(url, contentType, strings.NewReader(body))
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	answer, err := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	if err != nil {
		return "", err
	}
	if resp.StatusCode < 200 || resp.StatusCode > 299 {
		return "", fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return string(answer), nil
}

// coreClient is an HTTP client whose connections are dialled through the running core,
// routed as if they came from the tun inbound.
func coreClient(timeoutMs int32) (*http.Client, error) {
	mu.Lock()
	running := current
	mu.Unlock()
	if running == nil {
		return nil, errors.New("the core is not running")
	}
	return instanceClient(running.xray, timeoutMs), nil
}

// instanceClient is an HTTP client whose connections go through inst, routed as if they came
// from the tun inbound.
func instanceClient(inst *core.Instance, timeoutMs int32) *http.Client {
	transport := &http.Transport{
		DialContext: func(_ context.Context, network, addr string) (net.Conn, error) {
			return dialThrough(inst, network, addr)
		},
	}
	return &http.Client{Timeout: time.Duration(timeoutMs) * time.Millisecond, Transport: transport}
}

func dialThrough(inst *core.Instance, network, addr string) (net.Conn, error) {
	dest, err := xnet.ParseDestination(network + ":" + addr)
	if err != nil {
		return nil, err
	}
	dispatchCtx := session.ContextWithInbound(context.Background(), &session.Inbound{Tag: TunInboundTag})
	return core.Dial(dispatchCtx, inst, dest)
}

// startTemporary starts a core from configJSON for one job, as delay tests do.
func startTemporary(configJSON string) (*core.Instance, error) {
	cfg, err := loadXrayConfig(configJSON)
	if err != nil {
		return nil, err
	}
	inst, err := core.New(cfg)
	if err != nil {
		return nil, err
	}
	if err := inst.Start(); err != nil {
		_ = inst.Close()
		return nil, err
	}
	return inst, nil
}

// DownloadedBytes reports how much the running Download has received so far.
func DownloadedBytes() int64 {
	return downloaded.Load()
}

type progressWriter struct{}

func (progressWriter) Write(p []byte) (int, error) {
	downloaded.Add(int64(len(p)))
	return len(p), nil
}
