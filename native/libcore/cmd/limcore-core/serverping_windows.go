package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	iphlpapi            = windows.NewLazySystemDLL("iphlpapi.dll")
	procIcmpCreateFile  = iphlpapi.NewProc("IcmpCreateFile")
	procIcmpCloseHandle = iphlpapi.NewProc("IcmpCloseHandle")
	procIcmpSendEcho2Ex = iphlpapi.NewProc("IcmpSendEcho2Ex")
)

// icmpEcho uses the ICMP helper API, which needs no administrator rights. While the core runs
// a tun the request leaves from the physical adapter's address: Windows sends a packet from
// the interface that owns its source address, so it doesn't go into the tunnel.
func icmpEcho(ip net.IP, timeoutMs int32) (int64, error) {
	handle, _, err := procIcmpCreateFile.Call()
	if windows.Handle(handle) == windows.InvalidHandle {
		return -1, fmt.Errorf("IcmpCreateFile: %v", err)
	}
	defer procIcmpCloseHandle.Call(handle)
	data := []byte("limcore ping")
	// ICMP_ECHO_REPLY, the echoed data and room for an ICMP error.
	reply := make([]byte, 256)
	destination := binary.LittleEndian.Uint32(ip)
	start := time.Now()
	n, _, err := procIcmpSendEcho2Ex.Call(handle, 0, 0, 0, uintptr(physicalSource4()), uintptr(destination),
		uintptr(unsafe.Pointer(&data[0])), uintptr(len(data)), 0,
		uintptr(unsafe.Pointer(&reply[0])), uintptr(len(reply)), uintptr(timeoutMs))
	if n == 0 {
		if errno, ok := err.(windows.Errno); ok && errno == 11010 { // IP_REQ_TIMED_OUT
			return -1, errors.New("timed out")
		}
		return -1, fmt.Errorf("no reply: %v", err)
	}
	if status := binary.LittleEndian.Uint32(reply[4:8]); status != 0 {
		return -1, fmt.Errorf("ICMP status %d", status)
	}
	rtt := int64(binary.LittleEndian.Uint32(reply[8:12]))
	if rtt == 0 {
		// The API rounds down; under a millisecond counts as one, like the other pings.
		rtt = max(1, time.Since(start).Milliseconds())
	}
	return max(1, rtt), nil
}

// physicalSource4: the dial guard's adapter's IPv4 address as the ICMP API takes it, 0 (any)
// when no tun runs.
func physicalSource4() uint32 {
	if !dialGuard.active.Load() {
		return 0
	}
	index := dialGuard.index4.Load()
	if index == 0 {
		return 0
	}
	iface, err := net.InterfaceByIndex(int(index))
	if err != nil {
		return 0
	}
	addresses, _ := iface.Addrs()
	for _, a := range addresses {
		if prefix, ok := a.(*net.IPNet); ok {
			if v4 := prefix.IP.To4(); v4 != nil && !v4.IsLinkLocalUnicast() {
				return binary.LittleEndian.Uint32(v4)
			}
		}
	}
	return 0
}
