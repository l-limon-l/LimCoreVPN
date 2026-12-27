package libcore

import (
	"os"
	"strconv"
	"strings"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all"
)

// TunInboundTag is the tag the app gives Xray's tun inbound. Its traffic counters
// require the stats object and policy.system.statsInboundUplink/Downlink in the config.
const TunInboundTag = "tun-in"

// Keep in sync with XrayConfigBuilder. Only these inbounds carry user traffic.
// Internal probes, loopback dispatch and the local DNS listener are excluded.
var userInbounds = [...]string{TunInboundTag, "local-socks", "local-http"}

func loadXrayConfig(configJSON string) (*core.Config, error) {
	secure, err := dropAllowInsecure(configJSON)
	if err != nil {
		return nil, err
	}
	protected, err := prepareDNSPolicy(secure)
	if err != nil {
		return nil, err
	}
	prepared, restoreIPv6Names, err := prepareIPPolicy(protected)
	if err != nil {
		return nil, err
	}
	cfg, err := serial.LoadJSONConfig(strings.NewReader(prepared))
	if err == nil && restoreIPv6Names {
		wrapIPv6NameDispatcher(cfg)
	}
	return cfg, err
}

func startXray(configJSON string, tunFd int32) (*core.Instance, error) {
	cfg, err := loadXrayConfig(configJSON)
	if err != nil {
		return nil, err
	}
	// Read by Xray's Android tun inbound when it starts. Without a descriptor (the desktop core)
	// it must be unset: Linux's tun inbound takes any value as the TUN to use instead of making one.
	if tunFd > 0 {
		_ = os.Setenv("xray.tun.fd", strconv.Itoa(int(tunFd)))
	} else {
		_ = os.Unsetenv("xray.tun.fd")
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

// CheckConfig validates an Xray JSON config without starting it.
func CheckConfig(configJSON string) error {
	cfg, err := loadXrayConfig(configJSON)
	if err != nil {
		return err
	}
	inst, err := core.New(cfg)
	if err != nil {
		return err
	}
	return inst.Close()
}

type trafficStats struct {
	up, down []stats.Counter
	manager  stats.Manager
}

func (t *trafficStats) bind(inst *core.Instance) {
	*t = trafficStats{}
	if inst == nil {
		return
	}
	manager, ok := inst.GetFeature(stats.ManagerType()).(stats.Manager)
	if !ok {
		return
	}
	t.manager = manager
	for _, tag := range userInbounds {
		prefix := "inbound>>>" + tag + ">>>traffic>>>"
		if c := manager.GetCounter(prefix + "uplink"); c != nil {
			t.up = append(t.up, c)
		}
		if c := manager.GetCounter(prefix + "downlink"); c != nil {
			t.down = append(t.down, c)
		}
	}
}

func (t *trafficStats) outbound(tag, direction string) int64 {
	if t.manager != nil {
		if c := t.manager.GetCounter("outbound>>>" + tag + ">>>traffic>>>" + direction); c != nil {
			return c.Value()
		}
	}
	return 0
}

func total(counters []stats.Counter) (n int64) {
	for _, c := range counters {
		n += c.Value()
	}
	return n
}
