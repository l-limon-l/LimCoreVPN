package main

import (
	"encoding/binary"
	"encoding/json"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"syscall"
	"unsafe"

	"github.com/xtls/xray-core/transport/internet"
	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

// The dial guard keeps the core's own connections out of its own tunnel.
//
// Xray's tun inbound binds every outbound socket to the physical adapter it found
// ("autoOutboundsInterface"). When it has none — the adapter went away (sleep, a cable, Wi-Fi
// reconnecting, a USB modem, another VPN) and the new one isn't up yet, or its lookup failed — it
// lets the socket go unbound, and Windows routes it by the tunnel's own routes back into the
// tunnel. The core takes that connection in, dials it out again, and it comes back again: a
// loop that burns several CPU cores with no traffic at all, until the ports run out (seen on the
// owner's PC: 260 000 log lines in three minutes after an adapter change).
//
// So while a tun inbound runs the guard binds every outbound socket to the best physical adapter
// itself (kept current from the system's route and interface notifications), and when there is
// none at all it makes the socket fail at once: without a network the connection can't work
// anyway, and failing fast is what stops the loop. Xray's own binding, when it has one, is
// applied after the guard's and wins.

const (
	ipUnicastIf   = 31 // IP_UNICAST_IF
	ipv6UnicastIf = 31 // IPV6_UNICAST_IF
)

var dialGuard struct {
	sync.Mutex
	active   atomic.Bool
	tunIndex uint32
	index4   atomic.Uint32
	index6   atomic.Uint32
	offline  bool
	routes   *winipcfg.RouteChangeCallback
	ifaces   *winipcfg.InterfaceChangeCallback
}

func init() {
	_ = internet.RegisterDialerController(dialGuardControl)
}

// dialGuardStart turns the guard on when the running config has a tun inbound.
func dialGuardStart(configJSON string) {
	dialGuardStop()
	name := tunInboundName(configJSON)
	if name == "" {
		return
	}
	tun, err := net.InterfaceByName(name)
	if err != nil {
		logf("dial guard: no adapter %s: %v", name, err)
		return
	}
	dialGuard.Lock()
	dialGuard.tunIndex = uint32(tun.Index)
	dialGuard.offline = false
	dialGuard.Unlock()
	// Registered outside the lock: winipcfg runs callbacks under its own lock, and they take ours.
	routes, _ := winipcfg.RegisterRouteChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibIPforwardRow2) {
		refreshDialGuard()
	})
	ifaces, _ := winipcfg.RegisterInterfaceChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibIPInterfaceRow) {
		refreshDialGuard()
	})
	dialGuard.Lock()
	dialGuard.routes, dialGuard.ifaces = routes, ifaces
	refreshDialGuardLocked()
	dialGuard.active.Store(true)
	dialGuard.Unlock()
}

func dialGuardStop() {
	dialGuard.Lock()
	dialGuard.active.Store(false)
	routes, ifaces := dialGuard.routes, dialGuard.ifaces
	dialGuard.routes, dialGuard.ifaces = nil, nil
	dialGuard.Unlock()
	// Outside the lock: unregistering waits for running callbacks, which take it.
	if routes != nil {
		_ = routes.Unregister()
	}
	if ifaces != nil {
		_ = ifaces.Unregister()
	}
}

func refreshDialGuard() {
	dialGuard.Lock()
	defer dialGuard.Unlock()
	if dialGuard.routes != nil || dialGuard.ifaces != nil {
		refreshDialGuardLocked()
	}
}

func refreshDialGuardLocked() {
	i4 := physicalIndex(windows.AF_INET, dialGuard.tunIndex)
	i6 := physicalIndex(windows.AF_INET6, dialGuard.tunIndex)
	dialGuard.index4.Store(i4)
	dialGuard.index6.Store(i6)
	offline := i4 == 0 && i6 == 0
	if offline != dialGuard.offline {
		dialGuard.offline = offline
		if offline {
			logf("dial guard: no physical network, the core's connections fail until one is up")
		} else {
			logf("dial guard: physical network back (interface %d)", max(i4, i6))
		}
	}
}

// physicalIndex: the interface with the best default route of family that is up and isn't the tunnel
// (as Xray's own lookup does), 0 when there is none.
func physicalIndex(family winipcfg.AddressFamily, tunIndex uint32) uint32 {
	routes, err := winipcfg.GetIPForwardTable2(family)
	if err != nil {
		return 0
	}
	best, bestMetric := uint32(0), ^uint32(0)
	for _, r := range routes {
		if r.DestinationPrefix.PrefixLength != 0 || r.InterfaceIndex == tunIndex || r.Loopback {
			continue
		}
		row, err := r.InterfaceLUID.Interface()
		if err != nil || row.OperStatus != winipcfg.IfOperStatusUp {
			continue
		}
		metric := r.Metric
		if ip, err := r.InterfaceLUID.IPInterface(family); err == nil {
			metric += ip.Metric
		}
		if metric < bestMetric {
			best, bestMetric = r.InterfaceIndex, metric
		}
	}
	return best
}

func dialGuardControl(network, address string, c syscall.RawConn) error {
	if !dialGuard.active.Load() {
		return nil
	}
	if host, _, err := net.SplitHostPort(address); err == nil {
		if ip, err := netip.ParseAddr(host); err == nil && ip.Unmap().IsLoopback() {
			return nil
		}
	}
	i4, i6 := dialGuard.index4.Load(), dialGuard.index6.Load()
	v6 := network == "tcp6" || network == "udp6" || network == "ip6"
	var err error
	cerr := c.Control(func(fd uintptr) {
		h := windows.Handle(fd)
		if i4 == 0 && i6 == 0 {
			// Bound to loopback, the socket can't reach anything outside, and Go's own bind (or
			// connect) fails at once instead of the connection going round through the tunnel.
			if v6 {
				err = windows.Bind(h, &windows.SockaddrInet6{Addr: [16]byte{15: 1}})
			} else {
				err = windows.Bind(h, &windows.SockaddrInet4{Addr: [4]byte{127, 0, 0, 1}})
			}
			return
		}
		if i4 == 0 {
			i4 = i6
		}
		if i6 == 0 {
			i6 = i4
		}
		if v6 {
			err = windows.SetsockoptInt(h, windows.IPPROTO_IPV6, ipv6UnicastIf, int(i6))
		}
		// IP_UNICAST_IF takes the index in network byte order; a dual-stack socket needs both.
		var index [4]byte
		binary.BigEndian.PutUint32(index[:], i4)
		if e := windows.SetsockoptInt(h, windows.IPPROTO_IP, ipUnicastIf, int(*(*int32)(unsafe.Pointer(&index[0])))); e != nil && !v6 {
			err = e
		}
	})
	if cerr != nil {
		return cerr
	}
	return err
}

// tunInboundName is the adapter name of the config's tun inbound, empty without one.
func tunInboundName(configJSON string) string {
	var config struct {
		Inbounds []struct {
			Protocol string `json:"protocol"`
			Settings struct {
				Name string `json:"name"`
			} `json:"settings"`
		} `json:"inbounds"`
	}
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return ""
	}
	for _, in := range config.Inbounds {
		if in.Protocol == "tun" {
			// Without a name Xray picks a free one; the app always names its adapter.
			return in.Settings.Name
		}
	}
	return ""
}
