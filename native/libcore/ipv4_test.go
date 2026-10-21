package libcore

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
	"golang.org/x/net/proxy"
)

// Reproduce curl's TLS EOF without a privileged TUN or an IPv6 internet route:
// the client has a cached IPv6 destination but the TLS name has a working A record.
func TestIPv4TunnelRestoresCachedIPv6TLSName(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { fmt.Fprint(w, "Flathub OK") }))
	defer server.Close()
	_, portString, _ := net.SplitHostPort(server.Listener.Addr().String())
	port, _ := strconv.Atoi(portString)
	roots := x509.NewCertPool()
	roots.AddCert(server.Certificate())

	for _, tc := range []struct {
		name, tag                  string
		ipv4, socks, sniff, wantOK bool
		vless                      bool
	}{
		{"old-TLS-EOF", "block6-test", false, false, true, false, false},
		{"IPv4-dispatch", "block6-test", true, false, true, true, false},
		{"IPv4-dispatch-link", "block6-test", true, true, true, true, false},
		{"IPv4-VLESS", "block6-test", true, true, true, true, true},
		{"legacy-desktop-client", "limcore-block6", false, false, true, true, false},
		{"no-sniff-still-blocked", "block6-test", true, false, false, false, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			listener, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			socksPort := listener.Addr().(*net.TCPAddr).Port
			listener.Close()
			outbound := `{"tag":"direct","protocol":"freedom"}`
			if tc.vless {
				proxyPort, _ := vlessServer(t, false)
				outbound = fmt.Sprintf(`{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":%d,"users":[{"id":%q,"encryption":"none"}]}]}}`, proxyPort, testUUID)
			}
			config := fmt.Sprintf(`{"limcoreIPv4Only":%t,"log":{"loglevel":"none"},
			"dns":{"hosts":{"example.com":"127.0.0.1"}},
			"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":%d,
			"sniffing":{"enabled":%t,"routeOnly":true,"destOverride":["tls"]}}],
			"outbounds":[%s,{"tag":%q,"protocol":"blackhole"}],
			"routing":{"domainStrategy":"IPIfNonMatch","rules":[{"ip":["::/0"],"outboundTag":%q}]}}`, tc.ipv4, socksPort, tc.sniff, outbound, tc.tag, tc.tag)
			cfg, err := loadXrayConfig(config)
			if err != nil {
				t.Fatal(err)
			}
			instance, err := core.New(cfg)
			if err != nil {
				t.Fatal(err)
			}
			if err := instance.Start(); err != nil {
				instance.Close()
				t.Fatal(err)
			}
			defer instance.Close()
			var conn net.Conn
			if tc.socks {
				dialer, err := proxy.SOCKS5("tcp", fmt.Sprintf("127.0.0.1:%d", socksPort), nil, &net.Dialer{Timeout: 3 * time.Second})
				if err != nil {
					t.Fatal(err)
				}
				conn, err = dialer.Dial("tcp", fmt.Sprintf("[2001:db8::1]:%d", port))
				if err != nil {
					t.Fatal(err)
				}
			} else {
				ctx := session.ContextWithContent(context.Background(), &session.Content{SniffingRequest: session.SniffingRequest{
					Enabled: tc.sniff, RouteOnly: true, OverrideDestinationForProtocol: []string{"tls"},
				}})
				conn, err = core.Dial(ctx, instance, xnet.TCPDestination(xnet.ParseAddress("2001:db8::1"), xnet.Port(port)))
				if err != nil {
					t.Fatal(err)
				}
			}
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(4 * time.Second))
			client := tls.Client(conn, &tls.Config{RootCAs: roots, ServerName: "example.com"})
			err = client.Handshake()
			if !tc.wantOK {
				if err == nil {
					t.Fatal("IPv6 connection unexpectedly escaped the block rule")
				}
				return
			}
			if err != nil {
				t.Fatalf("TLS name was not restored to IPv4: %v", err)
			}
			fmt.Fprint(client, "GET /repo/config HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n")
			body, err := io.ReadAll(client)
			if err != nil || !strings.Contains(string(body), "Flathub OK") {
				t.Fatalf("HTTP response %q, %v", body, err)
			}
		})
	}
}

func TestIPv4PolicyDoesNotAlterDualStackConfigs(t *testing.T) {
	raw := `{"dns":{"queryStrategy":"UseIPv6"},"outbounds":[{"protocol":"freedom"}]}`
	got, enabled, err := prepareIPPolicy(raw)
	if err != nil || enabled || got != raw {
		t.Fatalf("dual-stack config changed: %s, %t, %v", got, enabled, err)
	}
}
