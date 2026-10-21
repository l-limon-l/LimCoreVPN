package libcore

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"golang.org/x/net/proxy"
)

// Flathub's AAAA can be reachable by the TUN but unreachable from the proxy.
// The TUN has already accepted TCP, so the application sees a TLS EOF and never
// falls back to its working A record. Reproduce with an IPv4-only VLESS exit.
func TestDualStackRestoresIPv6NameAtProxy(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/repo/objects/test.filez" {
			t.Errorf("unexpected download path %q", r.URL.Path)
		}
		fmt.Fprint(w, "Flathub object")
	}))
	defer server.Close()
	_, portString, _ := net.SplitHostPort(server.Listener.Addr().String())
	port, _ := strconv.Atoi(portString)
	roots := x509.NewCertPool()
	roots.AddCert(server.Certificate())

	exitPort := freePort(t)
	exit, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},
		"inbounds":[{"listen":"127.0.0.1","port":%d,"protocol":"vless",
		"settings":{"clients":[{"id":%q}],"decryption":"none"}}],
		"outbounds":[{"protocol":"blackhole"},
		{"tag":"origin","protocol":"freedom","settings":{"redirect":%q,
		"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}],
		"routing":{"rules":[{"domain":["full:example.com"],"outboundTag":"origin"},
		{"ip":["127.0.0.1"],"outboundTag":"origin"}]}}`, exitPort, testUUID, server.Listener.Addr().String()), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer exit.Close()

	for _, tc := range []struct {
		name                          string
		restore, sniff, socks, wantOK bool
		address                       string
	}{
		{"old-dual-stack-TLS-EOF", false, true, true, false, "2001:db8::1"},
		{"restored-dispatch-link", true, true, true, true, "2001:db8::1"},
		{"restored-dispatch", true, true, false, true, "2001:db8::1"},
		{"sniffing-off", true, false, true, false, "2001:db8::1"},
		{"IPv4-still-works", true, true, true, true, "127.0.0.1"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			socksPort := freePort(t)
			// Only the exit can route example.com to the IPv4 origin. Resolving
			// it at the client would fail; the name must reach the VLESS exit.
			instance, err := startXray(fmt.Sprintf(`{"limcoreRestoreIPv6Names":%t,
				"log":{"loglevel":"none"},"dns":{"hosts":{"example.com":"::1"}},
				"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":%d,
				"sniffing":{"enabled":%t,"routeOnly":true,"destOverride":["tls"]}}],
				"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1",
				"port":%d,"users":[{"id":%q,"encryption":"none"}]}]}}]}`,
				tc.restore, socksPort, tc.sniff, exitPort, testUUID), 0)
			if err != nil {
				t.Fatal(err)
			}
			defer instance.Close()
			var conn net.Conn
			if tc.socks {
				dialer, err := proxy.SOCKS5("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(socksPort)), nil, &net.Dialer{Timeout: 3 * time.Second})
				if err != nil {
					t.Fatal(err)
				}
				conn, err = dialer.Dial("tcp", net.JoinHostPort(tc.address, portString))
				if err != nil {
					t.Fatal(err)
				}
			} else {
				ctx := session.ContextWithContent(context.Background(), &session.Content{SniffingRequest: session.SniffingRequest{
					Enabled: tc.sniff, RouteOnly: true, OverrideDestinationForProtocol: []string{"tls"},
				}})
				conn, err = core.Dial(ctx, instance, xnet.TCPDestination(xnet.ParseAddress(tc.address), xnet.Port(port)))
				if err != nil {
					t.Fatal(err)
				}
			}
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(4 * time.Second))
			// core.Dial uses an in-memory connection whose SetDeadline is a no-op.
			timer := time.AfterFunc(4*time.Second, func() { conn.Close() })
			defer timer.Stop()
			client := tls.Client(conn, &tls.Config{RootCAs: roots, ServerName: "example.com"})
			if err := client.Handshake(); err != nil {
				if tc.wantOK {
					t.Fatalf("TLS failed: %v", err)
				}
				return
			}
			if !tc.wantOK {
				t.Fatal("unreachable IPv6 destination unexpectedly completed TLS")
			}
			fmt.Fprint(client, "GET /repo/objects/test.filez HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n")
			body, err := io.ReadAll(client)
			if err != nil || !strings.Contains(string(body), "Flathub object") {
				t.Fatalf("download: %q, %v", body, err)
			}
		})
	}
}

func TestDualStackNamePolicyPreservesIPFamilies(t *testing.T) {
	raw := `{"limcoreRestoreIPv6Names":true,"dns":{"queryStrategy":"UseIP","servers":[{"address":"1.1.1.1","queryStrategy":"UseIPv6"}]},"inbounds":[{"protocol":"tun"}],"outbounds":[{"protocol":"freedom","settings":{"domainStrategy":"UseIPv6v4"}},{"protocol":"vless","targetStrategy":"UseIP"}],"routing":{"rules":[{"ip":["::/0"],"outboundTag":"proxy"}]}}`
	got, enabled, err := prepareIPPolicy(raw)
	if err != nil || !enabled {
		t.Fatalf("policy: enabled=%t, %v", enabled, err)
	}
	var before, after map[string]any
	if err := json.Unmarshal([]byte(raw), &before); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal([]byte(got), &after); err != nil {
		t.Fatal(err)
	}
	delete(before, "limcoreRestoreIPv6Names")
	if !reflect.DeepEqual(before, after) {
		t.Fatalf("dual-stack DNS, routing or outbounds changed: %s", got)
	}
}
