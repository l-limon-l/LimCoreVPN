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
	"os"
	"sync"

	"github.com/xtls/xray-core/core"
)

var (
	mu      sync.Mutex
	current *connection
)

// XrayVersion reports the version of the embedded Xray-core.
func XrayVersion() string {
	return core.Version()
}

// Setup prepares the process environment. assetDir holds geoip.dat/geosite.dat for Xray.
// Must be called before starting a core; called again it switches the geo data (a routing
// profile's own files), which Xray reads on the next start.
//
// Host names (e.g. of the proxy servers) are resolved by Go's cgo resolver, i.e. by
// Android's own DNS with its cache. The app is excluded from the tunnel, so these
// lookups use the underlying network's DNS, as they should.
func Setup(assetDir string) {
	_ = os.Setenv("xray.location.asset", assetDir)
}

// connection is one running VPN connection.
type connection struct {
	health    *failover
	healthTag string
	xray      *core.Instance
	stats     trafficStats
	failover  *failover
	tunFd     int32 // the core's own copy of the VPN descriptor, or ≤ 0
}

func (s *connection) close() error {
	s.health.stop()
	s.failover.stop()
	err := s.xray.Close()
	retireTunFd(s.tunFd)
	return err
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
	fd, err := dupTunFd(tunFd)
	if err != nil {
		return err
	}
	inst, err := startXray(configJSON, fd)
	if err != nil {
		retireTunFd(fd)
		return err
	}
	resetDNSHealth()
	s := &connection{xray: inst, failover: startFailover(inst, configJSON), tunFd: fd}
	if tag := singleServerTag(configJSON); tag != "" {
		ctx, cancel := context.WithCancel(context.Background())
		s.health = &failover{ctx: ctx, cancel: cancel, inst: inst}
		s.healthTag = tag
	}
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

// OutboundTotal returns bytes sent and received through the outbound with this tag since
// start (0 if the config doesn't count outbound traffic).
func OutboundTotal(tag string) int64 {
	mu.Lock()
	defer mu.Unlock()
	if current == nil {
		return 0
	}
	return current.stats.outbound(tag)
}
