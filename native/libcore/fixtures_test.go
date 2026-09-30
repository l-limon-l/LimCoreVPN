package libcore

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// The testdata configs are produced by the app's XrayConfigBuilder (Kotlin). Loading them
// here catches mismatches between what the app generates and what this Xray accepts.
func TestAppGeneratedConfigs(t *testing.T) {
	geoDir, _ := filepath.Abs("../../app/build/generated/geoData/xray")
	if !fileExists(filepath.Join(geoDir, "geosite.dat")) {
		// The desktop build downloads the same pinned files.
		geoDir, _ = filepath.Abs("../../desktop/build/geo")
	}
	hasGeo := fileExists(filepath.Join(geoDir, "geosite.dat"))
	if hasGeo {
		t.Setenv("xray.location.asset", geoDir)
	}

	files, err := filepath.Glob("testdata/*.json")
	if err != nil || len(files) == 0 {
		t.Fatal("no testdata configs")
	}
	for _, file := range files {
		t.Run(strings.TrimSuffix(filepath.Base(file), ".json"), func(t *testing.T) {
			raw, err := os.ReadFile(file)
			if err != nil {
				t.Fatal(err)
			}
			if strings.Contains(string(raw), "geosite:") && !hasGeo {
				t.Skip("geo data not downloaded; run ./gradlew :app:downloadGeoData")
			}
			// The config as the app runs it must parse, tun settings included (the Windows
			// app's gateway, routes and outbound binding); only starting it needs a device.
			if _, err := loadXrayConfig(string(raw)); err != nil {
				t.Fatalf("Xray can't parse %s: %v", file, err)
			}
			if err := CheckConfig(withoutTun(t, raw)); err != nil {
				t.Fatalf("Xray rejected %s: %v", file, err)
			}
		})
	}
}

// withoutTun swaps the tun inbound for a socks one: a tun device can't be opened here.
func withoutTun(t *testing.T, raw []byte) string {
	t.Helper()
	var config map[string]any
	if err := json.Unmarshal(raw, &config); err != nil {
		t.Fatal(err)
	}
	inbounds := config["inbounds"].([]any)
	for i, in := range inbounds {
		inbound := in.(map[string]any)
		if inbound["protocol"] == "tun" {
			inbounds[i] = map[string]any{
				"tag": inbound["tag"], "protocol": "socks", "listen": "127.0.0.1", "port": 0,
				"sniffing": inbound["sniffing"],
			}
		}
	}
	out, _ := json.Marshal(config)
	return string(out)
}

func fileExists(path string) bool {
	_, err := os.Stat(path)
	return err == nil
}
