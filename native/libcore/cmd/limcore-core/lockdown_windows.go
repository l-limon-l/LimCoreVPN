package main

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"sync"
	"syscall"
	"time"

	"github.com/tailscale/wf"
	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

// Dedicated persistent objects, independent of the split driver and its sublayers.
// The service installs the deny policy before starting Xray, then binds the
// tunnel exemption to the actual adapter LUID. Updates commit atomically.
var (
	guardProvider = wf.ProviderID{Data1: 0x7ab41b28, Data2: 0xe727, Data3: 0x435f, Data4: [8]byte{0x9a, 0x24, 0x82, 0x9d, 0xf5, 0xa6, 0xc0, 1}}
	guardLayer    = wf.SublayerID{Data1: 0xb718eb8c, Data2: 0xdbf8, Data3: 0x40b8, Data4: [8]byte{0x99, 0xe5, 0x91, 0x4c, 0x61, 0xe4, 0xb0, 1}}
	guardMu       sync.Mutex
	guardMode     int32
)

func guardID(family, number byte) wf.RuleID {
	id := wf.RuleID(guardProvider)
	id.Data4[6], id.Data4[7] = family, number
	return id
}

func guardRules(app string, luid uint64, lan bool) []*wf.Rule {
	var rules []*wf.Rule
	eq := func(field wf.FieldID, value any) *wf.Match {
		return &wf.Match{Field: field, Op: wf.MatchTypeEqual, Value: value}
	}
	for _, family := range []byte{4, 6} {
		layer := wf.LayerALEAuthConnectV4
		local, remote := uint16(68), uint16(67)
		networks := []string{"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16"}
		if family == 6 {
			layer = wf.LayerALEAuthConnectV6
			local, remote = 546, 547
			networks = []string{"fc00::/7", "fe80::/10"}
		}
		add := func(n byte, name string, conditions ...*wf.Match) {
			action := wf.ActionPermit
			if n == 0 {
				action = wf.ActionBlock
			}
			rules = append(rules, &wf.Rule{
				ID: guardID(family, n), Name: "LimCore VPN " + name, Provider: guardProvider,
				Sublayer: guardLayer, Layer: layer, Persistent: true, Action: action,
				Conditions: conditions, Weight: uint64(n) + 1,
			})
		}
		add(0, "lockdown")
		add(1, "loopback", &wf.Match{Field: wf.FieldFlags, Op: wf.MatchTypeFlagsAllSet, Value: uint32(1)})
		add(2, "service", eq(wf.FieldALEAppID, app))
		if luid != 0 {
			add(3, "tunnel", eq(wf.FieldIPLocalInterface, luid))
		}
		add(4, "DHCP", eq(wf.FieldIPProtocol, uint8(17)), eq(wf.FieldIPLocalPort, local), eq(wf.FieldIPRemotePort, remote))
		if lan {
			for i, cidr := range networks {
				add(byte(i+5), "LAN", eq(wf.FieldIPRemoteAddress, netip.MustParsePrefix(cidr)))
			}
		}
	}
	return rules
}

func updateGuard(mode int32, luid uint64) (bool, error) {
	if mode < 0 || mode > 3 {
		return false, errors.New("invalid lockdown mode")
	}
	session, err := wf.New(&wf.Options{Name: "LimCore VPN", TransactionStartTimeout: 3 * time.Second})
	if err != nil {
		return false, err
	}
	defer session.Close()
	tx, err := session.BeginTransaction()
	if err != nil {
		return false, err
	}
	defer tx.Abort()
	layers, err := session.Sublayers()
	if err != nil {
		return false, err
	}
	active := false
	for _, layer := range layers {
		if layer.ID == guardLayer && layer.Provider == guardProvider {
			active = true
		}
	}
	if mode == 3 || (!active && mode == 0) {
		return active, nil
	}
	if active {
		for _, r := range guardRules("", 1, true) {
			err := session.DeleteRule(r.ID)
			if err != nil && !errors.Is(err, syscall.Errno(windows.FWP_E_FILTER_NOT_FOUND)) {
				return active, err
			}
		}
	}
	if mode == 0 {
		if err := session.DeleteSublayer(guardLayer); err != nil {
			return active, err
		}
		if err := session.DeleteProvider(guardProvider); err != nil {
			return active, err
		}
	} else {
		if !active {
			if err := session.AddProvider(&wf.Provider{ID: guardProvider, Name: "LimCore VPN lockdown", Persistent: true}); err != nil {
				return false, err
			}
			if err := session.AddSublayer(&wf.Sublayer{ID: guardLayer, Name: "LimCore VPN lockdown", Persistent: true, Provider: guardProvider, Weight: 0xfff0}); err != nil {
				return false, err
			}
		}
		path, err := os.Executable()
		if err != nil {
			return active, err
		}
		app, err := wf.AppID(path)
		if err != nil {
			return active, err
		}
		for _, r := range guardRules(app, luid, mode == 2) {
			if err := session.AddRule(r); err != nil {
				return active, fmt.Errorf("%s: %w", r.Name, err)
			}
		}
	}
	if err := tx.Commit(); err != nil {
		return active, err
	}
	return mode != 0, nil
}

func windowsLockdown(mode int32) (bool, error) {
	guardMu.Lock()
	defer guardMu.Unlock()
	active, err := updateGuard(mode, 0)
	if err == nil && mode != 3 {
		guardMode = mode
	}
	return active, err
}

func allowRunningTunnel(config string) error {
	guardMu.Lock()
	defer guardMu.Unlock()
	if guardMode == 0 {
		return nil
	}
	if tunInboundName(config) != "LimCore" {
		return errors.New("VPN lockdown requires LimCore TUN")
	}
	iface, err := net.InterfaceByName("LimCore")
	if err != nil {
		return err
	}
	luid, err := winipcfg.LUIDFromIndex(uint32(iface.Index))
	if err != nil {
		return err
	}
	_, err = updateGuard(guardMode, uint64(luid))
	return err
}
