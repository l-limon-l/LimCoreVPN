package main

import (
	"testing"
	"unsafe"
)

func TestSplitTunnelLayouts(t *testing.T) {
	if size := unsafe.Sizeof(fwpmSublayer0{}); size != 72 {
		t.Errorf("FWPM_SUBLAYER0 is %d bytes, Windows' is 72", size)
	}
	buf := splitConfigBuffer([]string{`\Device\HarddiskVolume3\Games\a.exe`, `\Device\HarddiskVolume3\b.exe`})
	if n := uint64(buf[0]); n != 2 {
		t.Errorf("entries: %d", n)
	}
	if total := int(buf[8]) | int(buf[9])<<8; total != len(buf) {
		t.Errorf("total length %d, buffer %d", total, len(buf))
	}
	// Second entry: offset after the first name (35 UTF-16 units), its byte length.
	second := buf[16+16:]
	if off := int(second[0]) | int(second[1])<<8; off != 2*35 {
		t.Errorf("second offset %d", off)
	}
	if ln := int(second[8]) | int(second[9])<<8; ln != 2*29 {
		t.Errorf("second length %d", ln)
	}
	if apps := splitApps([]string{"game.exe", "C:/Games/b.exe", `D:\x\y.exe`, "rel/path.exe"}); len(apps) != 2 || apps[0] != `C:\Games\b.exe` {
		t.Errorf("split apps: %q", apps)
	}
}
