package main

import (
	"encoding/json"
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
	}
	for _, config := range bad {
		if _, err := sanitizeConfig(config, "logs"); err == nil {
			t.Errorf("accepted %s", config)
		}
	}
}

func TestSanitizeKeepsNormalConfigs(t *testing.T) {
	good := `{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443}]},` +
		`"streamSettings":{"network":"xhttp","xhttpSettings":{"path":"/api"}}}],` +
		`"routing":{"rules":[{"domain":["geosite:ru","ext:custom.dat:ads"],"outboundTag":"direct"}]}}`
	if _, err := sanitizeConfig(good, "logs"); err != nil {
		t.Fatal(err)
	}
}
