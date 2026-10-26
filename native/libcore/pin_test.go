package libcore

import (
	"fmt"
	"io"
	"strings"
	"testing"
)

// TestPinnedCertificateLink runs the outbound built from a CDN fronting link (vless ws+tls,
// SNI firefox.com, pcs=...) against a server whose certificate doesn't match the SNI, as a
// CDN edge's doesn't: the pin lets it through, without the pin the handshake fails.
func TestPinnedCertificateLink(t *testing.T) {
	port := freePort(t)
	cert, key, pin := selfSignedCert(t)
	s, err := startXray(fmt.Sprintf(`{"log": {"loglevel": "error"},
  "inbounds": [{"listen": "127.0.0.1", "port": %d, "protocol": "vless",
    "settings": {"clients": [{"id": "f9a9aa1f-75fb-4490-9155-85567af7a0ff"}], "decryption": "none"},
    "streamSettings": {"network": "ws", "security": "tls", "wsSettings": {"path": "/"},
      "tlsSettings": {"certificates": [{"certificate": [%q], "key": [%q]}]}}}],
  "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]}`,
		port, cert, key), 0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	hs := okServer(t)

	outbound := func(pin string) map[string]any {
		ob := fixtureOutbound(t, "vless-ws-tls-pinned.json", "proxy")
		server := ob["settings"].(map[string]any)["vnext"].([]any)[0].(map[string]any)
		server["address"], server["port"] = "127.0.0.1", port
		tls := ob["streamSettings"].(map[string]any)["tlsSettings"].(map[string]any)
		if tls["pinnedPeerCertSha256"] == nil || tls["serverName"] != "firefox.com" {
			t.Fatalf("fixture lost the link's TLS settings: %v", tls)
		}
		if pin == "" {
			delete(tls, "pinnedPeerCertSha256")
		} else {
			tls["pinnedPeerCertSha256"] = pin
		}
		return ob
	}

	t.Run("pinned", func(t *testing.T) {
		resp, err := startClient(t, outbound(strings.ToUpper(pin))).Get(hs.URL)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		if body, _ := io.ReadAll(resp.Body); string(body) != "ok" {
			t.Fatalf("got %q", body)
		}
	})
	t.Run("without pin", func(t *testing.T) {
		if resp, err := startClient(t, outbound("")).Get(hs.URL); err == nil {
			resp.Body.Close()
			t.Fatal("a certificate that doesn't match the SNI was accepted")
		}
	})
}
