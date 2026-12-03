package main

import (
	"errors"
	"fmt"
	"testing"

	"golang.org/x/sys/windows"
)

func TestTunAdapterFailedCodes(t *testing.T) {
	wrap := func(err error) error { return fmt.Errorf("app/proxyman/inbound: failed to start proxy > %w", err) }
	for _, code := range []windows.Errno{windows.ERROR_FILE_NOT_FOUND, windows.ERROR_DEVICE_NOT_AVAILABLE, windows.ERROR_NOT_READY} {
		if !tunAdapterFailed(wrap(code)) {
			t.Errorf("%v (%#x) not taken for a stuck adapter", code, uint32(code))
		}
	}
	if tunAdapterFailed(wrap(windows.ERROR_ACCESS_DENIED)) || tunAdapterFailed(errors.New("The device is not ready for use.")) {
		t.Error("other errors are not retried")
	}
}

func TestStartCoreRetriesTheNotReadyAdapter(t *testing.T) {
	tried := fakeCoreStart(t, func(config string) error {
		if _, name := withTunName(config, 0); name == "LimCore" {
			return fmt.Errorf("failed to start proxy > %w", windows.ERROR_DEVICE_NOT_AVAILABLE)
		}
		return nil
	})
	if _, _, err := startCore(tunConfig, ""); err != nil || len(*tried) != 2 || (*tried)[1] != "LimCore 2" {
		t.Fatalf("err %v, tried %v", err, *tried)
	}
}
