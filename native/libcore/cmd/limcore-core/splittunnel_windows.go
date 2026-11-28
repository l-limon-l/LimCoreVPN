package main

// Per-app split tunnelling through Mullvad's split tunnel driver (github.com/mullvad/win-split-tunnel,
// GPL-3.0 or MPL-2.0, signed by Mullvad; Happ ships the same driver). With "direct for the selected
// apps", the driver moves those programs' sockets (and their children's) to the physical adapter, so
// their traffic never enters the tunnel. Xray's process rules stay in the config as the fallback.
//
// Written from the driver's public interface (src/defs/*.h: IOCTLs, states, buffer layouts) and its
// README. The service installs the driver as the kernel service LimCoreSplitTunnel (demand start) from
// its own install directory, creates two persistent WFP sublayers of its own for the driver's filters,
// and keeps one handle to the device while it runs:
//
//	STARTED --initialize(sublayers)--> INITIALIZED --register processes--> READY
//	READY --configuration + IP addresses--> ENGAGED;  clear configuration --> READY
//
// The internet addresses are re-registered whenever routes or addresses change. Another program
// that loaded the driver (Happ, Mullvad VPN) owns the device: then nothing here touches it.

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

const (
	splitDevice      = `\\.\MULLVADSPLITTUNNEL`
	splitServiceName = "LimCoreSplitTunnel"
	splitDriverFile  = "mullvad-split-tunnel.sys"

	processNameNative = 1 // QueryFullProcessImageName gives NT paths (\Device\HarddiskVolumeN\…)
	volumeNameNT      = 2 // GetFinalPathNameByHandle: the same NT form
)

func splitIoctl(function, method uint32) uint32 { return 0x8000<<16 | function<<2 | method }

var (
	ioctlSplitInitialize        = splitIoctl(1, 0)
	ioctlSplitDequeueEvent      = splitIoctl(2, 0)
	ioctlSplitRegisterProcesses = splitIoctl(3, 0)
	ioctlSplitRegisterIPs       = splitIoctl(4, 0)
	ioctlSplitSetConfiguration  = splitIoctl(6, 0)
	ioctlSplitClearConfiguration = splitIoctl(8, 3)
	ioctlSplitGetState          = splitIoctl(9, 0)
	ioctlSplitReset             = splitIoctl(11, 3)
)

const (
	splitStateStarted     = 1
	splitStateInitialized = 2
	splitStateReady       = 3
	splitStateEngaged     = 4
)

// LimCore's own WFP sublayers the driver puts its filters in (ST_SUBLAYER_GUIDS).
var (
	splitSublayerBaseline = windows.GUID{Data1: 0x6c1d2a5e, Data2: 0x3b7f, Data3: 0x4c19, Data4: [8]byte{0x9a, 0x51, 0x2e, 0x8d, 0x47, 0xc0, 0x13, 0xb6}}
	splitSublayerDNS      = windows.GUID{Data1: 0x6c1d2a5e, Data2: 0x3b7f, Data3: 0x4c19, Data4: [8]byte{0x9a, 0x51, 0x2e, 0x8d, 0x47, 0xc0, 0x13, 0xb7}}
)

var split struct {
	sync.Mutex
	device      windows.Handle
	initialized bool
	tunnel      string // adapter name of the tunnel
	routes      *winipcfg.RouteChangeCallback
	addresses   *winipcfg.UnicastAddressChangeCallback
	refresh     chan struct{}
	quit        chan struct{}
}

// engageSplitTunnel excludes [apps] (full paths) from the tunnel named [tunnel]; no apps: disengage.
func engageSplitTunnel(apps []string, tunnel string) error {
	split.Lock()
	defer split.Unlock()
	stopSplitOnlyLocked()
	if len(apps) == 0 {
		disengageSplitTunnelLocked()
		return nil
	}
	if err := openSplitDriverLocked(); err != nil {
		return err
	}
	var paths []string
	for _, app := range apps {
		path, err := ntPath(app)
		if err != nil {
			logf("split tunnel: skipping %s: %v", app, err)
			continue
		}
		paths = append(paths, path)
	}
	if len(paths) == 0 {
		disengageSplitTunnelLocked()
		return errors.New("none of the selected programs exists")
	}
	if err := applySplitListLocked(paths, tunnel); err != nil {
		return err
	}
	logf("split tunnel: %d program(s) go around %s", len(paths), tunnel)
	return nil
}

// applySplitListLocked gives the driver the programs (NT paths) that go around [tunnel]; none: it
// keeps no configuration (the driver refuses an empty one), so every program enters the tunnel.
func applySplitListLocked(paths []string, tunnel string) error {
	if len(paths) == 0 {
		if err := splitControl(ioctlSplitClearConfiguration, nil, nil); err != nil {
			return fmt.Errorf("split tunnel: clear configuration: %w", err)
		}
	} else if err := splitControl(ioctlSplitSetConfiguration, splitConfigBuffer(paths), nil); err != nil {
		return fmt.Errorf("split tunnel configuration: %w", err)
	}
	// The addresses once per tunnel: the route watcher keeps them current ("proxy only" changes the
	// list every time a program starts).
	if split.routes != nil && split.tunnel == tunnel {
		return nil
	}
	split.tunnel = tunnel
	if err := registerSplitAddressesLocked(); err != nil {
		return err
	}
	if split.routes == nil {
		watchSplitAddressesLocked()
	}
	return nil
}

func disengageSplitTunnel() {
	split.Lock()
	defer split.Unlock()
	disengageSplitTunnelLocked()
}

func disengageSplitTunnelLocked() {
	stopSplitOnlyLocked()
	stopSplitWatchLocked()
	split.tunnel = ""
	if split.device != 0 && split.initialized {
		if err := splitControl(ioctlSplitClearConfiguration, nil, nil); err != nil {
			logf("split tunnel: clear configuration: %v", err)
		}
	}
}

// resetSplitTunnel returns the driver to its loaded state and lets go of it (the service stops).
func resetSplitTunnel() {
	split.Lock()
	defer split.Unlock()
	stopSplitOnlyLocked()
	stopSplitWatchLocked()
	if split.device == 0 {
		return
	}
	if err := splitControl(ioctlSplitReset, nil, nil); err != nil {
		logf("split tunnel: reset: %v", err)
	}
	if split.quit != nil {
		close(split.quit)
		split.quit = nil
	}
	_ = windows.CancelIoEx(split.device, nil)
	_ = windows.CloseHandle(split.device)
	split.device, split.initialized = 0, false
}

func openSplitDriverLocked() error {
	if split.device != 0 && split.initialized {
		return nil
	}
	if err := startSplitDriverService(); err != nil {
		return err
	}
	name, _ := windows.UTF16PtrFromString(splitDevice)
	handle, err := windows.CreateFile(name, windows.GENERIC_READ|windows.GENERIC_WRITE, 0, nil, windows.OPEN_EXISTING,
		windows.FILE_FLAG_OVERLAPPED, 0)
	if err != nil {
		if errors.Is(err, windows.ERROR_SHARING_VIOLATION) || errors.Is(err, windows.ERROR_ACCESS_DENIED) {
			return errors.New("the split tunnel driver is in use by another program (Happ or Mullvad VPN)")
		}
		return fmt.Errorf("split tunnel driver: %w", err)
	}
	split.device = handle
	state, err := splitState()
	if err != nil {
		resetSplitHandleLocked()
		return err
	}
	if state != splitStateStarted {
		if err := splitControl(ioctlSplitReset, nil, nil); err != nil {
			resetSplitHandleLocked()
			return fmt.Errorf("split tunnel reset: %w", err)
		}
	}
	if err := ensureSplitSublayers(); err != nil {
		resetSplitHandleLocked()
		return fmt.Errorf("split tunnel firewall sublayers: %w", err)
	}
	guids := [2]windows.GUID{splitSublayerBaseline, splitSublayerDNS}
	if err := splitControl(ioctlSplitInitialize, unsafe.Slice((*byte)(unsafe.Pointer(&guids)), unsafe.Sizeof(guids)), nil); err != nil {
		resetSplitHandleLocked()
		return fmt.Errorf("split tunnel initialize: %w", err)
	}
	processes, err := splitProcessBuffer()
	if err != nil {
		resetSplitHandleLocked()
		return err
	}
	if err := splitControl(ioctlSplitRegisterProcesses, processes, nil); err != nil {
		resetSplitHandleLocked()
		return fmt.Errorf("split tunnel processes: %w", err)
	}
	split.initialized = true
	split.quit = make(chan struct{})
	go drainSplitEvents(split.device, split.quit)
	return nil
}

func resetSplitHandleLocked() {
	if split.device != 0 {
		_ = windows.CloseHandle(split.device)
	}
	split.device, split.initialized = 0, false
}

// startSplitDriverService installs (or points) the kernel service at the driver next to the core and
// starts it. A device that exists while our service is stopped belongs to someone else.
func startSplitDriverService() error {
	self, err := os.Executable()
	if err != nil {
		return err
	}
	driver := filepath.Join(filepath.Dir(self), splitDriverFile)
	if _, err := os.Stat(driver); err != nil {
		return errors.New("the split tunnel driver isn't installed with the service")
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	for _, other := range []string{"HappVPNSplitTunnel", "mullvad-split-tunnel"} {
		if s, err := m.OpenService(other); err == nil {
			status, qerr := s.Query()
			s.Close()
			if qerr == nil && status.State == svc.Running {
				return fmt.Errorf("the split tunnel driver is loaded by another program (%s)", other)
			}
		}
	}
	s, err := m.OpenService(splitServiceName)
	if err != nil {
		// The kernel loads ImagePath as is: no quotes around a path with spaces.
		name, _ := windows.UTF16PtrFromString(splitServiceName)
		display, _ := windows.UTF16PtrFromString("LimCore Split Tunnel")
		path, _ := windows.UTF16PtrFromString(driver)
		h, cerr := windows.CreateService(m.Handle, name, display, windows.SERVICE_ALL_ACCESS, windows.SERVICE_KERNEL_DRIVER,
			windows.SERVICE_DEMAND_START, windows.SERVICE_ERROR_NORMAL, path, nil, nil, nil, nil, nil)
		if cerr != nil {
			return fmt.Errorf("install the split tunnel driver: %w", cerr)
		}
		s = &mgr.Service{Name: splitServiceName, Handle: h}
	}
	defer s.Close()
	status, err := s.Query()
	if err != nil {
		return err
	}
	if status.State == svc.Running {
		return nil
	}
	if err := s.Start(); err != nil && !errors.Is(err, windows.ERROR_SERVICE_ALREADY_RUNNING) {
		return fmt.Errorf("start the split tunnel driver: %w", err)
	}
	for i := 0; i < 50; i++ {
		if status, err := s.Query(); err == nil && status.State == svc.Running {
			return nil
		}
		time.Sleep(100 * time.Millisecond)
	}
	return errors.New("the split tunnel driver didn't start")
}

// removeSplitDriverService runs on uninstall, after the service stopped (and reset the driver).
// The driver is reset once more in case the service didn't get to it, then unloaded and removed.
func removeSplitDriverService() {
	m, err := mgr.Connect()
	if err != nil {
		return
	}
	defer m.Disconnect()
	s, err := m.OpenService(splitServiceName)
	if err != nil {
		return
	}
	defer s.Close()
	// Only a driver our service loaded is ours to reset (Happ and Mullvad VPN load it too).
	if status, err := s.Query(); err == nil && status.State == svc.Running {
		name, _ := windows.UTF16PtrFromString(splitDevice)
		if h, err := windows.CreateFile(name, windows.GENERIC_READ|windows.GENERIC_WRITE, 0, nil, windows.OPEN_EXISTING,
			windows.FILE_FLAG_OVERLAPPED, 0); err == nil {
			if _, err := splitControlN(h, ioctlSplitReset, nil, nil); err != nil {
				logf("split tunnel: reset before removal: %v", err)
			}
			_ = windows.CloseHandle(h)
		}
		_, _ = s.Control(svc.Stop)
		for i := 0; i < 50; i++ {
			if status, err := s.Query(); err != nil || status.State == svc.Stopped {
				break
			}
			time.Sleep(100 * time.Millisecond)
		}
	}
	_ = s.Delete()
}

// splitControl sends one IOCTL on the overlapped device handle and waits for it.
func splitControl(code uint32, in []byte, out []byte) error {
	_, err := splitControlN(split.device, code, in, out)
	return err
}

func splitControlN(device windows.Handle, code uint32, in []byte, out []byte) (uint32, error) {
	event, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return 0, err
	}
	defer windows.CloseHandle(event)
	overlapped := windows.Overlapped{HEvent: event}
	var inPtr, outPtr *byte
	if len(in) > 0 {
		inPtr = &in[0]
	}
	if len(out) > 0 {
		outPtr = &out[0]
	}
	var done uint32
	err = windows.DeviceIoControl(device, code, inPtr, uint32(len(in)), outPtr, uint32(len(out)), &done, &overlapped)
	if err != nil && !errors.Is(err, windows.ERROR_IO_PENDING) {
		return 0, err
	}
	if err := windows.GetOverlappedResult(device, &overlapped, &done, true); err != nil {
		return 0, err
	}
	return done, nil
}

func splitState() (uint64, error) {
	var out [8]byte
	if err := splitControl(ioctlSplitGetState, nil, out[:]); err != nil {
		return 0, fmt.Errorf("split tunnel state: %w", err)
	}
	return *(*uint64)(unsafe.Pointer(&out[0])), nil
}

// drainSplitEvents takes the driver's events (programs starting/stopping being split, errors) into the log.
func drainSplitEvents(device windows.Handle, quit chan struct{}) {
	buffer := make([]byte, 2048)
	for {
		select {
		case <-quit:
			return
		default:
		}
		n, err := splitControlN(device, ioctlSplitDequeueEvent, nil, buffer)
		if err != nil {
			return
		}
		if n >= 16 {
			id := *(*uint32)(unsafe.Pointer(&buffer[0]))
			if id&0x80000000 != 0 {
				logf("split tunnel: driver error event %#x", id)
			}
		}
	}
}

// splitConfigBuffer: ST_CONFIGURATION_HEADER, ST_CONFIGURATION_ENTRY per path, then the UTF-16 paths.
func splitConfigBuffer(paths []string) []byte {
	const header, entry = 16, 16
	var names [][]uint16
	total := header + entry*len(paths)
	for _, p := range paths {
		u := windows.StringToUTF16(p)
		u = u[:len(u)-1]
		names = append(names, u)
		total += 2 * len(u)
	}
	buf := make([]byte, total)
	putUint64(buf[0:], uint64(len(paths)))
	putUint64(buf[8:], uint64(total))
	offset := 0
	text := buf[header+entry*len(paths):]
	for i, u := range names {
		e := buf[header+entry*i:]
		putUint64(e[0:], uint64(offset))
		putUint16(e[8:], uint16(2*len(u)))
		for j, c := range u {
			putUint16(text[offset+2*j:], c)
		}
		offset += 2 * len(u)
	}
	return buf
}

type splitProcess struct {
	pid, parent uint32
	created     int64
	path        []uint16
}

// splitProcessBuffer: every running process with its parent and NT image path
// (ST_PROCESS_DISCOVERY_HEADER, ST_PROCESS_DISCOVERY_ENTRY per process, then the paths).
func splitProcessBuffer() ([]byte, error) {
	snapshot, err := windows.CreateToolhelp32Snapshot(windows.TH32CS_SNAPPROCESS, 0)
	if err != nil {
		return nil, err
	}
	defer windows.CloseHandle(snapshot)
	byPid := map[uint32]*splitProcess{}
	var entry windows.ProcessEntry32
	entry.Size = uint32(unsafe.Sizeof(entry))
	for err = windows.Process32First(snapshot, &entry); err == nil; err = windows.Process32Next(snapshot, &entry) {
		h, oerr := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, entry.ProcessID)
		if oerr != nil {
			continue // System, Idle, protected processes
		}
		p := &splitProcess{pid: entry.ProcessID, parent: entry.ParentProcessID}
		var creation, exit, kernel, user windows.Filetime
		if windows.GetProcessTimes(h, &creation, &exit, &kernel, &user) == nil {
			p.created = creation.Nanoseconds()
		}
		name := make([]uint16, windows.MAX_LONG_PATH)
		size := uint32(len(name))
		if windows.QueryFullProcessImageName(h, processNameNative, &name[0], &size) == nil {
			p.path = append([]uint16{}, name[:size]...)
		}
		_ = windows.CloseHandle(h)
		byPid[p.pid] = p
	}
	// A recycled parent id: a "parent" younger than the process isn't its parent.
	for _, p := range byPid {
		if parent, ok := byPid[p.parent]; ok && parent.created > p.created {
			p.parent = 0
		}
	}
	const header, entrySize = 16, 32
	total := header + entrySize*len(byPid)
	for _, p := range byPid {
		total += 2 * len(p.path)
	}
	buf := make([]byte, total)
	putUint64(buf[0:], uint64(len(byPid)))
	putUint64(buf[8:], uint64(total))
	stringsAt := header + entrySize*len(byPid)
	offset, i := 0, 0
	for _, p := range byPid {
		e := buf[header+entrySize*i:]
		putUint64(e[0:], uint64(p.pid))
		putUint64(e[8:], uint64(p.parent))
		if len(p.path) > 0 {
			putUint64(e[16:], uint64(offset))
			putUint16(e[24:], uint16(2*len(p.path)))
			for j, c := range p.path {
				putUint16(buf[stringsAt+offset+2*j:], c)
			}
			offset += 2 * len(p.path)
		}
		i++
	}
	return buf, nil
}

// ntPath is the NT path of an existing file (\Device\HarddiskVolume3\Games\game.exe), as the
// driver sees images.
func ntPath(path string) (string, error) {
	path = filepath.FromSlash(path)
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return "", err
	}
	h, err := windows.CreateFile(name, 0, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE|windows.FILE_SHARE_DELETE, nil,
		windows.OPEN_EXISTING, windows.FILE_FLAG_BACKUP_SEMANTICS, 0)
	if err != nil {
		return "", err
	}
	defer windows.CloseHandle(h)
	buf := make([]uint16, windows.MAX_LONG_PATH)
	n, err := windows.GetFinalPathNameByHandle(h, &buf[0], uint32(len(buf)), volumeNameNT)
	if err != nil {
		return "", err
	}
	return windows.UTF16ToString(buf[:n]), nil
}

// registerSplitAddressesLocked tells the driver the tunnel's and the internet adapter's addresses.
func registerSplitAddressesLocked() error {
	if split.tunnel == "" {
		return nil
	}
	tunnel4, tunnel6 := adapterAddresses(split.tunnel)
	tunnelIndex := 0
	if i, err := net.InterfaceByName(split.tunnel); err == nil {
		tunnelIndex = i.Index
	}
	internet4, internet6 := internetAddresses(uint32(tunnelIndex))
	// ST_IP_ADDRESSES: TunnelIpv4, InternetIpv4, TunnelIpv6, InternetIpv6.
	var buf [40]byte
	copyAddr(buf[0:4], tunnel4)
	copyAddr(buf[4:8], internet4)
	copyAddr(buf[8:24], tunnel6)
	copyAddr(buf[24:40], internet6)
	if err := splitControl(ioctlSplitRegisterIPs, buf[:], nil); err != nil {
		return fmt.Errorf("split tunnel addresses: %w", err)
	}
	logf("split tunnel addresses: tunnel %v %v, internet %v %v", tunnel4, tunnel6, internet4, internet6)
	return nil
}

func copyAddr(dst []byte, a netip.Addr) {
	if a.IsValid() {
		copy(dst, a.AsSlice())
	}
}

func adapterAddresses(name string) (v4, v6 netip.Addr) {
	i, err := net.InterfaceByName(name)
	if err != nil {
		return
	}
	return interfaceAddresses(i)
}

func interfaceAddresses(i *net.Interface) (v4, v6 netip.Addr) {
	addrs, _ := i.Addrs()
	for _, a := range addrs {
		n, ok := a.(*net.IPNet)
		if !ok {
			continue
		}
		ip, ok := netip.AddrFromSlice(n.IP)
		if !ok {
			continue
		}
		ip = ip.Unmap()
		switch {
		case ip.Is4() && !v4.IsValid():
			v4 = ip
		case ip.Is6() && !ip.IsLinkLocalUnicast() && !v6.IsValid():
			v6 = ip
		}
	}
	return
}

// internetAddresses: the addresses of the adapter with the best default route that isn't the tunnel.
func internetAddresses(tunnelIndex uint32) (v4, v6 netip.Addr) {
	for _, family := range []winipcfg.AddressFamily{windows.AF_INET, windows.AF_INET6} {
		routes, err := winipcfg.GetIPForwardTable2(family)
		if err != nil {
			continue
		}
		best, bestMetric := uint32(0), ^uint32(0)
		for _, r := range routes {
			if r.DestinationPrefix.PrefixLength != 0 || r.InterfaceIndex == tunnelIndex || r.Loopback {
				continue
			}
			metric := r.Metric
			if row, err := r.InterfaceLUID.IPInterface(family); err == nil {
				metric += row.Metric
			}
			if metric < bestMetric {
				best, bestMetric = r.InterfaceIndex, metric
			}
		}
		if best == 0 {
			continue
		}
		i, err := net.InterfaceByIndex(int(best))
		if err != nil {
			continue
		}
		a4, a6 := interfaceAddresses(i)
		if family == windows.AF_INET {
			v4 = a4
		} else {
			v6 = a6
		}
	}
	return
}

// watchSplitAddressesLocked re-registers the addresses when the network changes (debounced).
func watchSplitAddressesLocked() {
	refresh := make(chan struct{}, 1)
	poke := func() {
		select {
		case refresh <- struct{}{}:
		default:
		}
	}
	routes, err := winipcfg.RegisterRouteChangeCallback(func(_ winipcfg.MibNotificationType, route *winipcfg.MibIPforwardRow2) {
		if route != nil && route.DestinationPrefix.PrefixLength == 0 {
			poke()
		}
	})
	if err != nil {
		logf("split tunnel: route notifications: %v", err)
		return
	}
	addresses, err := winipcfg.RegisterUnicastAddressChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibUnicastIPAddressRow) { poke() })
	if err != nil {
		_ = routes.Unregister()
		logf("split tunnel: address notifications: %v", err)
		return
	}
	split.routes, split.addresses, split.refresh = routes, addresses, refresh
	go func() {
		for range refresh {
			time.Sleep(500 * time.Millisecond)
			split.Lock()
			if split.refresh != refresh {
				split.Unlock()
				return
			}
			if err := registerSplitAddressesLocked(); err != nil {
				logf("%v", err)
			}
			split.Unlock()
		}
	}()
}

func stopSplitWatchLocked() {
	if split.routes != nil {
		_ = split.routes.Unregister()
		split.routes = nil
	}
	if split.addresses != nil {
		_ = split.addresses.Unregister()
		split.addresses = nil
	}
	if split.refresh != nil {
		close(split.refresh)
		split.refresh = nil
	}
}

func putUint64(b []byte, v uint64) {
	for i := 0; i < 8; i++ {
		b[i] = byte(v >> (8 * i))
	}
}

func putUint16(b []byte, v uint16) {
	b[0], b[1] = byte(v), byte(v>>8)
}

// splitApps: the full paths among the per-app entries (names without a folder can't be given to the driver).
func splitApps(entries []string) []string {
	var paths []string
	for _, e := range entries {
		e = strings.TrimSpace(e)
		if strings.ContainsAny(e, `/\`) && filepath.IsAbs(filepath.FromSlash(e)) {
			paths = append(paths, filepath.FromSlash(e))
		}
	}
	return paths
}

func fileExists(path string) bool {
	_, err := os.Stat(path)
	return err == nil
}

// sameFile compares two files' contents (the driver is small).
func sameFile(a, b string) bool {
	x, err := os.ReadFile(a)
	if err != nil {
		return false
	}
	y, err := os.ReadFile(b)
	return err == nil && string(x) == string(y)
}
