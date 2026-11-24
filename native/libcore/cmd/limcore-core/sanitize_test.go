package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestSanitizeReplacesLogs(t *testing.T) {
	out, err := sanitizeConfig(`{"log":{"loglevel":"info","error":"C:\\Windows\\x.log"},"outbounds":[{"protocol":"freedom"}]}`, `C:\ProgramData\LimCore\logs`)
	if err != nil {
		t.Fatal(err)
	}
	var config map[string]any
	if err := json.Unmarshal([]byte(out), &config); err != nil {
		t.Fatal(err)
	}
	log := config["log"].(map[string]any)
	if log["loglevel"] != "info" || !strings.HasPrefix(log["error"].(string), `C:\ProgramData\LimCore\logs`) {
		t.Fatalf("log not replaced: %v", log)
	}
}

func TestSanitizeRefusesFiles(t *testing.T) {
	bad := []string{
		`{"outbounds":[{"streamSettings":{"tlsSettings":{"certificates":[{"certificateFile":"C:\\secret.pem"}]}}}]}`,
		`{"routing":{"rules":[{"domain":["ext:..\\..\\x.dat:tag"]}]}}`,
		`{"routing":{"rules":[{"ip":["ext:C:/x.dat:tag"]}]}}`,
		`{"outbounds":[{"settings":{"vnext":[{"address":"\\\\.\\pipe\\x"}]}}]}`,
		`{"inbounds":[{"listen":"@abstract"}]}`,
		`{"outbounds":[{"settings":{"servers":[{"address":"/run/x.sock"}]}}]}`,
		`{"outbounds":[{"settings":{"servers":[{"address":"C:/x.sock"}]}}]}`,
	}
	for _, config := range bad {
		if _, err := sanitizeConfig(config, "logs"); err == nil {
			t.Errorf("accepted %s", config)
		}
	}
}

func TestSanitizeKeepsDnsUrls(t *testing.T) {
	for _, address := range []string{
		"https://77.88.8.8/dns-query", "https+local://1.1.1.1/dns-query", "quic+local://dns.adguard.com",
		"tcp://8.8.8.8:53", "localhost", "fakedns", "1.1.1.1", "2606:4700:4700::1111",
	} {
		config := `{"dns":{"servers":[{"address":"` + address + `"}]}}`
		if _, err := sanitizeConfig(config, "logs"); err != nil {
			t.Errorf("%s: %v", address, err)
		}
	}
}

// Every config the app builds (native/libcore/testdata, written by the Kotlin tests) must
// pass: the service refusing a real subscription is worse than useless.
func TestSanitizeKeepsAppConfigs(t *testing.T) {
	files, _ := filepath.Glob("../../testdata/*.json")
	if len(files) == 0 {
		t.Skip("no testdata")
	}
	for _, file := range files {
		data, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := sanitizeConfig(string(data), "logs"); err != nil {
			t.Errorf("%s: %v", filepath.Base(file), err)
		}
	}
}

// LIMCORE_PROFILES=<path to profiles.json> also checks the servers of a real app install.
func TestSanitizeKeepsInstalledProfiles(t *testing.T) {
	path := os.Getenv("LIMCORE_PROFILES")
	if path == "" {
		t.Skip("LIMCORE_PROFILES not set")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var stored struct {
		Profiles []struct {
			Name     string `json:"name"`
			XrayJSON string `json:"xrayJson"`
		} `json:"profiles"`
	}
	if err := json.Unmarshal(data, &stored); err != nil {
		t.Fatal(err)
	}
	for _, p := range stored.Profiles {
		if p.XrayJSON == "" {
			continue
		}
		if _, err := sanitizeConfig(p.XrayJSON, "logs"); err != nil {
			t.Errorf("%s: %v", p.Name, err)
		}
	}
	t.Logf("%d profiles checked", len(stored.Profiles))
}

func TestSanitizeKeepsNormalConfigs(t *testing.T) {
	quic := `{"outbounds":[{"streamSettings":{"finalmask":{"quicParams":{"congestion":"bbr","bbrProfile":"aggressive"}}}}]}`
	if out, err := sanitizeConfig(quic, "logs"); err != nil || !strings.Contains(out, "aggressive") {
		t.Errorf("bbrProfile: %v, %s", err, out)
	}
	keyLog := `{"outbounds":[{"streamSettings":{"tlsSettings":{"serverName":"a.test","MasterKeyLog":"C:\\x.log"}}}]}`
	if out, err := sanitizeConfig(keyLog, "logs"); err != nil || strings.Contains(strings.ToLower(out), "masterkeylog") || !strings.Contains(out, "a.test") {
		t.Errorf("masterKeyLog: %v, %s", err, out)
	}
	good := `{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443}]},` +
		`"streamSettings":{"network":"xhttp","xhttpSettings":{"path":"/api"}}}],` +
		`"routing":{"rules":[{"domain":["geosite:ru","ext:custom.dat:ads"],"outboundTag":"direct"}]}}`
	if _, err := sanitizeConfig(good, "logs"); err != nil {
		t.Fatal(err)
	}
}
