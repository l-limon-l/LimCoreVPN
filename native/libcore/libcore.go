// Package libcore is the native core of LimCoreVPN, exported to Android via gomobile.
//
// It embeds Xray-core. The VPN TUN device is served by Xray's own tun inbound, which
// reads the file descriptor handed over by Android's VpnService.
//
// Only gomobile-compatible types (string, bool, int32, int64, error) may appear in
// exported signatures.
package libcore

import (
	"context"
	"net"
	"os"
	"runtime"
	"sync"

	"github.com/xtls/xray-core/core"
)

var (
	envOnce sync.Once
	mu      sync.Mutex
	current *connection
)

// XrayVersion reports the version of the embedded Xray-core.
func XrayVersion() string {
	return core.Version()
}

// Setup prepares the process environment. assetDir holds geoip.dat/geosite.dat for Xray.
// Must be called once before starting a core.
func Setup(assetDir string) {
	envOnce.Do(func() {
		_ = os.Setenv("xray.location.asset", assetDir)
		if runtime.GOOS == "android" {
			// Android has no /etc/resolv.conf, so Go's resolver would query [::1]:53.
			// The app itself is excluded from the VPN, so a public resolver is reachable.
			net.DefaultResolver = &net.Resolver{
				PreferGo: true,
				Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
					var d net.Dialer
					return d.DialContext(ctx, network, "1.1.1.1:53")
				},
			}
		}
	})
}

// connection is one running VPN connection.
type connection struct {
	xray  *core.Instance
	stats trafficStats
}

func (s *connection) close() error {
	return s.xray.Close()
}

// Start starts Xray with configJSON, replacing a running instance.
// Its tun inbound (if any) reads packets from tunFd.
func Start(configJSON string, tunFd int32) error {
	mu.Lock()
	defer mu.Unlock()
	if current != nil {
		_ = current.close()
		current = nil
	}
	inst, err := startXray(configJSON, tunFd)
	if err != nil {
		return err
	}
	s := &connection{xray: inst}
	s.stats.bind(inst)
	current = s
	return nil
}

// Stop stops the running core, if any.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()
	if current == nil {
		return nil
	}
	err := current.close()
	current = nil
	return err
}

// IsRunning reports whether a core is running.
func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return current != nil
}

// UplinkTotal returns bytes sent through the tun inbound since start.
func UplinkTotal() int64 {
	mu.Lock()
	defer mu.Unlock()
	if current == nil {
		return 0
	}
	return current.stats.uplink()
}

// DownlinkTotal returns bytes received through the tun inbound since start.
func DownlinkTotal() int64 {
	mu.Lock()
	defer mu.Unlock()
	if current == nil {
		return 0
	}
	return current.stats.downlink()
}
