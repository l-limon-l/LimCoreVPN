package libcore

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func freePort(t *testing.T) int {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

// A config without a tun inbound, so it runs on any host.
func socksConfig(port int) string {
	return fmt.Sprintf(`{
  "log": {"loglevel": "warning"},
  "stats": {},
  "policy": {"system": {"statsInboundUplink": true, "statsInboundDownlink": true}},
  "inbounds": [{"tag": "tun-in", "listen": "127.0.0.1", "port": %d, "protocol": "socks", "settings": {"udp": true}}],
  "outbounds": [{"tag": "proxy", "protocol": "freedom"}]
}`, port)
}

func TestXrayVersion(t *testing.T) {
	if !strings.HasPrefix(XrayVersion(), "26.") {
		t.Fatalf("unexpected Xray version %q", XrayVersion())
	}
}

func TestCheckConfig(t *testing.T) {
	if err := CheckConfig(socksConfig(freePort(t))); err != nil {
		t.Fatalf("valid config rejected: %v", err)
	}
	if err := CheckConfig(`{"outbounds": [{"protocol": "no-such-protocol"}]}`); err == nil {
		t.Fatal("invalid config accepted")
	}
}

func TestStartStop(t *testing.T) {
	Setup(t.TempDir())
	port := freePort(t)
	if err := Start(socksConfig(port), 0); err != nil {
		t.Fatal(err)
	}
	if !IsRunning() {
		t.Fatal("core not running after Start")
	}
	conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		t.Fatalf("socks inbound is not listening: %v", err)
	}
	conn.Close()
	if UplinkTotal() != 0 || DownlinkTotal() != 0 {
		t.Fatal("traffic counters should start at zero")
	}
	if err := Stop(); err != nil {
		t.Fatal(err)
	}
	if IsRunning() {
		t.Fatal("core still running after Stop")
	}
}

// The app can expose the local proxies with or without a TUN. Only user
// inbounds contribute to the session; an internal health probe does not.
func TestLocalProxyTraffic(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(w, strings.Repeat("x", 16384))
	}))
	defer server.Close()
	for _, tc := range []struct {
		tag, protocol, scheme string
		count                 bool
	}{
		{TunInboundTag, "socks", "socks5", true},
		{"local-socks", "socks", "socks5", true},
		{"local-http", "http", "http", true},
		{"limcore-watch", "socks", "socks5", false},
	} {
		t.Run(tc.tag, func(t *testing.T) {
			port := freePort(t)
			cfg := fmt.Sprintf(`{
  "stats": {},
  "policy": {"system": {"statsInboundUplink": true, "statsInboundDownlink": true,
    "statsOutboundUplink": true, "statsOutboundDownlink": true}},
  "inbounds": [{"tag": %q, "listen": "127.0.0.1", "port": %d, "protocol": %q}],
  "outbounds": [{"tag":"direct","protocol":"freedom","settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}]
}`, tc.tag, port, tc.protocol)
			if err := Start(cfg, 0); err != nil {
				t.Fatal(err)
			}
			defer Stop()
			proxy, _ := url.Parse(fmt.Sprintf("%s://127.0.0.1:%d", tc.scheme, port))
			client := &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(proxy), DisableKeepAlives: true}, Timeout: 5 * time.Second}
			response, err := client.Get(server.URL)
			if err != nil {
				t.Fatal(err)
			}
			n, err := io.Copy(io.Discard, response.Body)
			response.Body.Close()
			if err != nil || n != 16384 {
				t.Fatalf("local transfer = %d bytes, %v", n, err)
			}
			// Xray's dispatcher records the final write asynchronously.
			deadline := time.Now().Add(2 * time.Second)
			for time.Now().Before(deadline) && (OutboundDownlinkTotal("direct") < 16384 || (tc.count && DownlinkTotal() < 16384)) {
				time.Sleep(5 * time.Millisecond)
			}
			sent, received := OutboundUplinkTotal("direct"), OutboundDownlinkTotal("direct")
			if sent <= 0 || received < 16384 || sent+received != OutboundTotal("direct") {
				t.Fatalf("outbound directions = %d up / %d down", sent, received)
			}
			up, down := UplinkTotal(), DownlinkTotal()
			if (tc.count && (up <= 0 || down < 16384)) || (!tc.count && (up != 0 || down != 0)) {
				t.Fatalf("user counters = %d up / %d down, counted = %t", up, down, tc.count)
			}
		})
	}
}

// The TUN helpers use SOCKS5 UDP ASSOCIATE. A TCP control channel stays
// open while packets travel over a separate per-association UDP socket.
func TestLocalSocksUDPAccounting(t *testing.T) {
	for _, tag := range []string{TunInboundTag, "local-socks", "limcore-watch"} {
		t.Run(tag, func(t *testing.T) {
			echo, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
			if err != nil {
				t.Fatal(err)
			}
			defer echo.Close()
			port := freePort(t)
			cfg := strings.Replace(socksConfig(port), TunInboundTag, tag, 1)
			cfg = strings.Replace(cfg, `"protocol": "freedom"`, `"protocol": "freedom", "settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}`, 1)
			if err := Start(cfg, 0); err != nil {
				t.Fatal(err)
			}
			defer Stop()
			control, err := net.DialTimeout("tcp4", fmt.Sprintf("127.0.0.1:%d", port), 2*time.Second)
			if err != nil {
				t.Fatal(err)
			}
			defer control.Close()
			deadline := time.Now().Add(4 * time.Second)
			control.SetDeadline(deadline)
			echo.SetDeadline(deadline)
			request := func(msg []byte, length int) []byte {
				t.Helper()
				if _, err := control.Write(msg); err != nil {
					t.Fatal(err)
				}
				answer := make([]byte, length)
				if _, err := io.ReadFull(control, answer); err != nil {
					t.Fatal(err)
				}
				if answer[0] != 5 || answer[1] != 0 {
					t.Fatal("SOCKS5 request failed")
				}
				return answer
			}
			request([]byte{5, 1, 0}, 2)
			reply := request([]byte{5, 3, 0, 1, 0, 0, 0, 0, 0, 0}, 10)
			relay := int(binary.BigEndian.Uint16(reply[8:]))
			client, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: relay})
			if err != nil {
				t.Fatal(err)
			}
			defer client.Close()
			client.SetDeadline(deadline)
			baseUp, baseDown := UplinkTotal(), DownlinkTotal()
			head := []byte{0, 0, 0, 1, 127, 0, 0, 1}
			head = binary.BigEndian.AppendUint16(head, uint16(echo.LocalAddr().(*net.UDPAddr).Port))
			total := int64(0)
			for _, size := range []int{512, 1024} {
				want := bytes.Repeat([]byte{42}, size)
				packet := append(head, want...)
				if _, err := client.Write(packet); err != nil {
					t.Fatal(err)
				}
				buf := make([]byte, 2048)
				n, peer, err := echo.ReadFromUDP(buf)
				if err != nil || !bytes.Equal(buf[:n], want) {
					t.Fatalf("local UDP request: %d bytes, %v", n, err)
				}
				if _, err = echo.WriteToUDP(want, peer); err != nil {
					t.Fatal(err)
				}
				n, err = client.Read(buf)
				if err != nil || !bytes.Equal(buf[:n], packet) {
					t.Fatalf("local UDP reply: %d bytes, %v", n, err)
				}
				if tag != "limcore-watch" {
					total += int64(len(packet))
				}
			}
			// A UDP reply can become readable just before the sender records the write.
			until := time.Now().Add(300 * time.Millisecond)
			for DownlinkTotal()-baseDown < total && time.Now().Before(until) {
				time.Sleep(time.Millisecond)
			}
			if up, down := UplinkTotal()-baseUp, DownlinkTotal()-baseDown; up != total || down != total {
				t.Fatalf("UDP deltas = %d up / %d down, want %d each", up, down, total)
			}
		})
	}
}

// Full path through the core: client (socks in, tagged like the tun) -> VLESS -> a second
// Xray acting as the server -> local HTTP server. Also checks the traffic counters.
func TestProxyEndToEnd(t *testing.T) {
	httpServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(w, strings.Repeat("x", 64*1024))
	}))
	defer httpServer.Close()

	const uuid = "b831381d-6324-4d53-ad4f-8cda48b30811"
	serverPort := freePort(t)
	server, err := startXray(fmt.Sprintf(`{
  "inbounds": [{"listen": "127.0.0.1", "port": %d, "protocol": "vless",
    "settings": {"clients": [{"id": %q}], "decryption": "none"}}],
  "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]
}`, serverPort, uuid), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()

	socksPort := freePort(t)
	client := fmt.Sprintf(`{
  "stats": {},
  "policy": {"system": {"statsInboundUplink": true, "statsInboundDownlink": true,
    "statsOutboundUplink": true, "statsOutboundDownlink": true}},
  "inbounds": [{"tag": %q, "listen": "127.0.0.1", "port": %d, "protocol": "socks"}],
  "outbounds": [{"tag": "proxy", "protocol": "vless",
    "settings": {"vnext": [{"address": "127.0.0.1", "port": %d, "users": [{"id": %q, "encryption": "none"}]}]}}]
}`, TunInboundTag, socksPort, serverPort, uuid)
	if err := Start(client, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()

	proxy, _ := url.Parse(fmt.Sprintf("socks5://127.0.0.1:%d", socksPort))
	httpClient := &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(proxy)}, Timeout: 10 * time.Second}
	resp, err := httpClient.Get(httpServer.URL)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if len(body) != 64*1024 {
		t.Fatalf("got %d bytes through the proxy", len(body))
	}
	if DownlinkTotal() < 64*1024 || UplinkTotal() == 0 {
		t.Fatalf("traffic counters not updated: up=%d down=%d", UplinkTotal(), DownlinkTotal())
	}
	if OutboundTotal("proxy") < 64*1024 || OutboundTotal("direct") != 0 {
		t.Fatalf("outbound counters: proxy=%d direct=%d", OutboundTotal("proxy"), OutboundTotal("direct"))
	}

	if result := ProbeActiveServer(httpServer.URL); result != 1 {
		t.Fatalf("active server probe = %d, want healthy", result)
	}

	// Real delay through the same server, routed by an inboundTag rule like subscription configs.
	delayConfig := fmt.Sprintf(`{
  "outbounds": [
    {"tag": "block", "protocol": "blackhole"},
    {"tag": "proxy", "protocol": "vless",
     "settings": {"vnext": [{"address": "127.0.0.1", "port": %d, "users": [{"id": %q, "encryption": "none"}]}]}}],
  "routing": {"rules": [{"inboundTag": [%q], "outboundTag": "proxy"}]}
}`, serverPort, uuid, TunInboundTag)
	delay, err := MeasureDelay(delayConfig, httpServer.URL, 5000, "GET", DelayModeDouble)
	if err != nil || delay < 0 {
		t.Fatalf("MeasureDelay = %d, %v", delay, err)
	}
	// A refused URL is tried once more at fallbackProbeURL; only when that fails too is
	// the server reported dead. Both kept local, so the test doesn't depend on the internet.
	fallback := fallbackProbeURL
	t.Cleanup(func() { fallbackProbeURL = fallback })
	fallbackProbeURL = "http://127.0.0.1:1/fallback"
	if _, err := MeasureDelay(delayConfig, "http://127.0.0.1:1/unreachable", 2000, "HEAD", DelayModeSingle); err == nil {
		t.Fatal("MeasureDelay succeeded for an unreachable URL")
	}
	fallbackProbeURL = httpServer.URL
	if delay, err := MeasureDelay(delayConfig, "http://127.0.0.1:1/unreachable", 2000, "HEAD", DelayModeSingle); err != nil || delay < 0 {
		t.Fatalf("MeasureDelay didn't fall back for a refused URL: %d, %v", delay, err)
	}
}

func TestDelayModes(t *testing.T) {
	var conns atomic.Int32
	hs := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodHead {
			w.Header().Set("X-Head", "1")
		}
		w.WriteHeader(204)
	}))
	hs.Config.ConnState = func(_ net.Conn, s http.ConnState) {
		if s == http.StateNew {
			conns.Add(1)
		}
	}
	hs.Start()
	defer hs.Close()
	cfg := `{"outbounds": [{"tag": "direct", "protocol": "freedom", "settings": {"finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]}`
	for _, tc := range []struct {
		mode  int32
		conns int32
	}{{DelayModeSingle, 1}, {DelayModeDouble, 2}, {DelayModeKeepAlive, 1}} {
		conns.Store(0)
		if d, err := MeasureDelay(cfg, hs.URL, 3000, "HEAD", tc.mode); err != nil || d < 0 {
			t.Fatalf("mode %d: %d, %v", tc.mode, d, err)
		}
		if got := conns.Load(); got != tc.conns {
			t.Errorf("mode %d opened %d connections, want %d", tc.mode, got, tc.conns)
		}
	}
}

func TestDelayFailsFastWithoutRetry(t *testing.T) {
	// Blackhole never answers: one timeout, not two, in double mode.
	cfg := `{"outbounds": [{"protocol": "blackhole"}]}`
	start := time.Now()
	if _, err := MeasureDelay(cfg, "http://example.com/", 500, "GET", DelayModeDouble); err == nil {
		t.Fatal("expected failure")
	}
	if elapsed := time.Since(start); elapsed > 900*time.Millisecond {
		t.Fatalf("failing double test took %v, want about one timeout", elapsed)
	}
}
