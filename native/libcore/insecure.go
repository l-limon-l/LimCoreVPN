package libcore

import (
	"bytes"
	"encoding/json"
)

// dropAllowInsecure removes "allowInsecure": true from every tlsSettings. This Xray refuses the
// whole config over it (it moved to pinnedPeerCertSha256/verifyPeerCertByName), and providers'
// JSON configs and share links still carry it; without it the certificate is checked as usual.
func dropAllowInsecure(raw string) (string, error) {
	if !bytes.Contains([]byte(raw), []byte("allowInsecure")) {
		return raw, nil
	}
	dec := json.NewDecoder(bytes.NewReader([]byte(raw)))
	dec.UseNumber()
	var config any
	if err := dec.Decode(&config); err != nil {
		return raw, err
	}
	if !stripAllowInsecure(config) {
		return raw, nil
	}
	out, err := json.Marshal(config)
	if err != nil {
		return raw, err
	}
	return string(out), nil
}

func stripAllowInsecure(v any) bool {
	changed := false
	switch v := v.(type) {
	case map[string]any:
		for key, value := range v {
			if tls, ok := value.(map[string]any); ok && key == "tlsSettings" {
				if insecure, _ := tls["allowInsecure"].(bool); insecure {
					delete(tls, "allowInsecure")
					changed = true
				}
			}
			changed = stripAllowInsecure(value) || changed
		}
	case []any:
		for _, item := range v {
			changed = stripAllowInsecure(item) || changed
		}
	}
	return changed
}
