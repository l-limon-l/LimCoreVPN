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

const (
	tunUplinkCounter   = "inbound>>>" + TunInboundTag + ">>>traffic>>>uplink"
	tunDownlinkCounter = "inbound>>>" + TunInboundTag + ">>>traffic>>>downlink"
)

func loadXrayConfig(configJSON string) (*core.Config, error) {
	return serial.LoadJSONConfig(strings.NewReader(configJSON))
}

func startXray(configJSON string, tunFd int32) (*core.Instance, error) {
	cfg, err := loadXrayConfig(configJSON)
	if err != nil {
		return nil, err
	}
	// Read by Xray's Android tun inbound when it starts.
	_ = os.Setenv("xray.tun.fd", strconv.Itoa(int(tunFd)))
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
	up, down stats.Counter
}

func (t *trafficStats) bind(inst *core.Instance) {
	if inst == nil {
		return
	}
	manager, ok := inst.GetFeature(stats.ManagerType()).(stats.Manager)
	if !ok {
		return
	}
	t.up = manager.GetCounter(tunUplinkCounter)
	t.down = manager.GetCounter(tunDownlinkCounter)
}

func (t *trafficStats) uplink() int64 {
	if t.up == nil {
		return 0
	}
	return t.up.Value()
}

func (t *trafficStats) downlink() int64 {
	if t.down == nil {
		return 0
	}
	return t.down.Value()
}
