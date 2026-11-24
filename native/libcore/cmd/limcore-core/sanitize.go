package main

import (
	"encoding/json"
	"fmt"
	"path/filepath"
	"strings"
)

// serviceLogDir is where the service writes Xray's logs; empty outside the service.
var serviceLogDir string

// serviceConfig returns configJSON as the service may run it. Outside the service it is
// returned unchanged. The service runs as SYSTEM, so a config must not make it read or
// write files of the app's choosing: logs go to the service's own directory, and file
// paths (certificateFile, keyFile, …), external geo files outside the asset directory and
// local socket addresses are refused.
func serviceConfig(configJSON string) (string, error) {
	if !serviceMode {
		return configJSON, nil
	}
	return sanitizeConfig(configJSON, serviceLogDir)
}

func sanitizeConfig(configJSON, logDir string) (string, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return "", err
	}
	if err := checkValue("", config); err != nil {
		return "", err
	}
	level := "warning"
	if log, ok := config["log"].(map[string]any); ok {
		if l, ok := log["loglevel"].(string); ok {
			level = l
		}
	}
	config["log"] = map[string]any{
		"loglevel": level,
		"error":    filepath.Join(logDir, "xray-error.log"),
		"access":   filepath.Join(logDir, "xray-access.log"),
	}
	out, err := json.Marshal(config)
	return string(out), err
}

func checkValue(key string, value any) error {
	switch v := value.(type) {
	case map[string]any:
		for k, child := range v {
			// A TLS debugging aid that writes to a file; connections don't need it.
			if strings.EqualFold(k, "masterKeyLog") {
				delete(v, k)
				continue
			}
			if err := checkValue(k, child); err != nil {
				return err
			}
		}
	case []any:
		for _, child := range v {
			if err := checkValue(key, child); err != nil {
				return err
			}
		}
	case string:
		return checkString(key, v)
	}
	return nil
}

func checkString(key, value string) error {
	lower := strings.ToLower(key)
	// certificateFile, keyFile, file, …; "bbrProfile" (Hysteria's quicParams) only ends like them.
	if strings.HasSuffix(lower, "file") && !strings.HasSuffix(lower, "profile") && value != "" {
		return fmt.Errorf("%s: file paths are not allowed", key)
	}
	// geosite/geoip lists from other files: "ext:name.dat:tag" must stay in the asset directory.
	if strings.HasPrefix(value, "ext:") || strings.HasPrefix(value, "ext-") {
		// The tag follows the last colon; a drive letter ("C:") must not slip through as the name.
		name := value[4:]
		if i := strings.LastIndex(name, ":"); i >= 0 {
			name = name[:i]
		}
		if strings.ContainsAny(name, `/\:`) || strings.Contains(name, "..") {
			return fmt.Errorf("%q: only files of the asset directory can be used", value)
		}
	}
	// Unix sockets (a path or "@name") instead of a host. URLs such as DNS servers
	// ("https://1.1.1.1/dns-query") are fine.
	if (lower == "address" || lower == "listen") && isSocketPath(value) {
		return fmt.Errorf("%s %q: local sockets are not allowed", key, value)
	}
	return nil
}

func isSocketPath(value string) bool {
	if strings.Contains(value, "://") {
		return false
	}
	if strings.HasPrefix(value, "/") || strings.HasPrefix(value, "@") || strings.Contains(value, `\`) {
		return true
	}
	// A Windows path: "C:" followed by a separator.
	return len(value) >= 3 && value[1] == ':' && (value[2] == '/' || value[2] == '\\') &&
		(value[0]|0x20 >= 'a' && value[0]|0x20 <= 'z')
}
