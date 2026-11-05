package main

import (
	"strings"
	"testing"

	xerrors "github.com/xtls/xray-core/common/errors"
	"golang.org/x/sys/windows"
)

func stuckAdapter(name string) func(string) error {
	return func(config string) error {
		if strings.Contains(config, `"name":"`+name+`"`) {
			return xerrors.New("failed to start proxy").Base(windows.ERROR_FILE_NOT_FOUND)
		}
		return nil
	}
}

func TestStartCoreMovesOffAStuckAdapter(t *testing.T) {
	tried := fakeCoreStart(t, stuckAdapter("LimCore"))
	config, split, err := startCore(tunConfig, "LimCore")
	if err != nil {
		t.Fatal(err)
	}
	if strings.Join(*tried, ",") != "LimCore,LimCore 2" || split != "LimCore 2" || !strings.Contains(config, "LimCore 2") {
		t.Fatalf("tried %v, split %q, config %s", *tried, split, config)
	}
	// The next connection goes straight to the name that worked.
	*tried = nil
	if _, _, err := startCore(tunConfig, ""); err != nil || strings.Join(*tried, ",") != "LimCore 2" {
		t.Fatalf("err %v, tried %v", err, *tried)
	}
}

func TestStartCoreTriesOnlyOneMoreName(t *testing.T) {
	tried := fakeCoreStart(t, func(string) error { return windows.ERROR_FILE_NOT_FOUND })
	if _, _, err := startCore(tunConfig, ""); err == nil || len(*tried) != 2 {
		t.Fatalf("err %v, tried %v", err, *tried)
	}
	// Without a tun inbound the error isn't the adapter's.
	*tried = nil
	if _, _, err := startCore(`{"inbounds":[]}`, ""); err == nil || len(*tried) != 1 {
		t.Fatalf("err %v, tried %v", err, *tried)
	}
}
