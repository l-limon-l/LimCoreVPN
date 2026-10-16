package main

import (
	"fmt"
	"unsafe"

	"golang.org/x/sys/windows"
)

// The Windows Filtering Platform calls the split tunnel needs: two persistent sublayers of
// LimCore's own that the driver adds its filters to (it's told their GUIDs on initialize).

var (
	fwpuclnt            = windows.NewLazySystemDLL("fwpuclnt.dll")
	procFwpmEngineOpen0 = fwpuclnt.NewProc("FwpmEngineOpen0")
	procFwpmEngineClose = fwpuclnt.NewProc("FwpmEngineClose0")
	procFwpmSubLayerAdd = fwpuclnt.NewProc("FwpmSubLayerAdd0")
)

const (
	rpcAuthnWinNT          = 10
	fwpmSublayerPersistent = 0x1
	fwpErrAlreadyExists    = 0x80320009
)

// fwpmSublayer0 mirrors FWPM_SUBLAYER0 (x64 layout: 72 bytes).
type fwpmSublayer0 struct {
	key              windows.GUID
	name             *uint16
	description      *uint16
	flags            uint32
	providerKey      *windows.GUID
	providerDataSize uint32
	providerData     *byte
	weight           uint16
}

func ensureSplitSublayers() error {
	if err := fwpuclnt.Load(); err != nil {
		return err
	}
	var engine windows.Handle
	if r, _, _ := procFwpmEngineOpen0.Call(0, rpcAuthnWinNT, 0, 0, uintptr(unsafe.Pointer(&engine))); r != 0 {
		return fmt.Errorf("FwpmEngineOpen0: %#x", r)
	}
	defer procFwpmEngineClose.Call(uintptr(engine))
	for _, s := range []struct {
		key         windows.GUID
		name, about string
	}{
		{splitSublayerBaseline, "LimCore split tunnel", "Filters of the split tunnel driver for programs going around LimCore's tunnel"},
		{splitSublayerDNS, "LimCore split tunnel DNS", "DNS filters of the split tunnel driver"},
	} {
		name, _ := windows.UTF16PtrFromString(s.name)
		about, _ := windows.UTF16PtrFromString(s.about)
		sublayer := fwpmSublayer0{key: s.key, name: name, description: about, flags: fwpmSublayerPersistent, weight: 0x7fff}
		r, _, _ := procFwpmSubLayerAdd.Call(uintptr(engine), uintptr(unsafe.Pointer(&sublayer)), 0)
		if r != 0 && r != fwpErrAlreadyExists {
			return fmt.Errorf("FwpmSubLayerAdd0 %s: %#x", s.name, r)
		}
	}
	return nil
}
