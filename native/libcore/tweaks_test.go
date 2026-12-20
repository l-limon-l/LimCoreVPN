package libcore

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

const testUUID = "b831381d-6324-4d53-ad4f-8cda48b30811"

// fixtureOutbound returns an outbound (by tag) or an outbound field from an app-generated
// config in testdata, so these tests exercise exactly what XrayConfigBuilder emits.
func fixtureOutbound(t *testing.T, file, tag string) map[string]any {
	t.Helper()
	raw, err := os.ReadFile("testdata/" + file)
	if err != nil {
		t.Fatal(err)
	}
	var cfg map[string]any
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatal(err)
	}
	for _, o := range cfg["outbounds"].([]any) {
		if ob := o.(map[string]any); ob["tag"] == tag {
			return ob
		}
	}
	t.Fatalf("no outbound %q in %s", tag, file)
	return nil
}

func mustJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

// recorder is a TCP relay that records what the client sends on each connection.
type recorder struct {
	conns  atomic.Int32
	mu     sync.Mutex
	prefix []byte // beginning of the first client stream, across TCP reads
}

func startRecorder(t *testing.T, target string) int {
	t.Helper()
	r := &recorder{}
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	t.Cleanup(func() { recorders.Delete(t.Name()) })
	recorders.Store(t.Name(), r)
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			idx := int(r.conns.Add(1)) - 1
			go func() {
				defer c.Close()
				s, err := net.Dial("tcp", target)
				if err != nil {
					return
				}
				defer s.Close()
				go io.Copy(c, s)
				buf := make([]byte, 64<<10)
				for {
					n, err := c.Read(buf)
					if n > 0 {
						if idx == 0 {
							r.mu.Lock()
							remaining := (64 << 10) - len(r.prefix)
							r.prefix = append(r.prefix, buf[:min(n, remaining)]...)
							r.mu.Unlock()
						}
						s.Write(buf[:n])
					}
					if err != nil {
						return
					}
				}
			}()
		}
	}()
	return l.Addr().(*net.TCPAddr).Port
}

var recorders sync.Map

func recorderOf(t *testing.T) *recorder {
	v, _ := recorders.Load(t.Name())
	return v.(*recorder)
}

func selfSignedCert(t *testing.T) (certPEM, keyPEM, sha string) {
	t.Helper()
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "test.local"},
		DNSNames: []string{"test.local"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	kb, _ := x509.MarshalECPrivateKey(key)
	sum := sha256.Sum256(der)
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})),
		string(pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: kb})), hex.EncodeToString(sum[:])
}

// vlessServer starts a VLESS server (optionally TLS) whose freedom reaches loopback.
func vlessServer(t *testing.T, tls bool) (port int, pin string) {
	t.Helper()
	port = freePort(t)
	stream := `{"network": "tcp"}`
	if tls {
		cert, key, sum := selfSignedCert(t)
		pin = sum
		stream = fmt.Sprintf(`{"network": "tcp", "security": "tls", "tlsSettings": {"certificates": [{"certificate": [%q], "key": [%q]}]}}`, cert, key)
	}
	s, err := startXray(fmt.Sprintf(`{"log": {"loglevel": "error"},
  "inbounds": [{"listen": "127.0.0.1", "port": %d, "protocol": "vless",
    "settings": {"clients": [{"id": %q}], "decryption": "none"}, "streamSettings": %s}],
  "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]}`,
		port, testUUID, stream), 0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	return port, pin
}

// startClient runs the client core with a SOCKS inbound and the given outbounds.
func startClient(t *testing.T, outbounds ...any) *http.Client {
	t.Helper()
	socksPort := freePort(t)
	cfg := fmt.Sprintf(`{"log": {"loglevel": "error"},
  "inbounds": [{"tag": %q, "listen": "127.0.0.1", "port": %d, "protocol": "socks"}],
  "outbounds": %s}`, TunInboundTag, socksPort, mustJSON(outbounds))
	if err := Start(cfg, 0); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { Stop() })
	proxy, _ := url.Parse(fmt.Sprintf("socks5://127.0.0.1:%d", socksPort))
	return &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(proxy), DisableKeepAlives: true}}
}

func okServer(t *testing.T) *httptest.Server {
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { io.WriteString(w, "ok") }))
	t.Cleanup(hs.Close)
	return hs
}

func vlessOutbound(port int, tlsPin string) map[string]any {
	ob := map[string]any{
		"tag": "proxy", "protocol": "vless",
		"settings": map[string]any{"vnext": []any{map[string]any{"address": "127.0.0.1", "port": port,
			"users": []any{map[string]any{"id": testUUID, "encryption": "none"}}}}},
		"streamSettings": map[string]any{"network": "tcp"},
	}
	if tlsPin != "" {
		ob["streamSettings"] = map[string]any{"network": "tcp", "security": "tls",
			"tlsSettings": map[string]any{"serverName": "test.local", "pinnedPeerCertSha256": tlsPin}}
	}
	return ob
}

// TCP reads can split or combine records. Count only TLS payload bytes until
// the complete first handshake message has been received.
func clientHelloFragments(t *testing.T) []int {
	t.Helper()
	r := recorderOf(t)
	r.mu.Lock()
	defer r.mu.Unlock()
	stream := r.prefix
	var sizes []int
	var hello []byte
	for {
		if len(stream) < 5 || stream[0] != 22 {
			t.Fatalf("missing TLS handshake record after %v", sizes)
		}
		n := int(binary.BigEndian.Uint16(stream[3:5]))
		stream = stream[5:]
		if n == 0 || n > len(stream) {
			t.Fatalf("invalid TLS payload length %d with %d bytes captured", n, len(stream))
		}
		sizes = append(sizes, n)
		hello = append(hello, stream[:n]...)
		stream = stream[n:]
		if len(hello) < 4 {
			continue
		}
		if hello[0] != 1 {
			t.Fatalf("expected ClientHello, got handshake type %d", hello[0])
		}
		length := 4 + int(binary.BigEndian.Uint32(hello[:4])&0xffffff)
		if len(hello) >= length {
			return sizes
		}
	}
}

func TestFragmentSplitsClientHello(t *testing.T) {
	hs := okServer(t)
	serverPort, pin := vlessServer(t, true)
	relay := startRecorder(t, fmt.Sprintf("127.0.0.1:%d", serverPort))

	proxy := vlessOutbound(relay, pin)
	proxy["streamSettings"].(map[string]any)["sockopt"] = map[string]any{"dialerProxy": "fragment"}
	fragment := fixtureOutbound(t, "tweaks-reality-vision.json", "fragment")
	client := startClient(t, proxy, fragment)

	resp, err := client.Get(hs.URL)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()

	sizes := clientHelloFragments(t)
	if len(sizes) < 2 {
		t.Fatalf("ClientHello not fragmented: %v", sizes)
	}
	for i, n := range sizes {
		// Only the final remainder may be shorter than the minimum.
		if n > 100 || (n < 50 && i != len(sizes)-1) {
			t.Fatalf("unexpected ClientHello payload length %d: %v", n, sizes)
		}
	}
}

func TestNoFragmentBaseline(t *testing.T) {
	hs := okServer(t)
	serverPort, pin := vlessServer(t, true)
	relay := startRecorder(t, fmt.Sprintf("127.0.0.1:%d", serverPort))
	client := startClient(t, vlessOutbound(relay, pin))
	resp, err := client.Get(hs.URL)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if sizes := clientHelloFragments(t); len(sizes) != 1 {
		t.Fatalf("expected one ClientHello record, got %v", sizes)
	}
}

// Mux must carry parallel requests over a single connection to the server.
func TestMuxSharesOneConnection(t *testing.T) {
	hs := okServer(t)
	serverPort, _ := vlessServer(t, false)
	relay := startRecorder(t, fmt.Sprintf("127.0.0.1:%d", serverPort))

	proxy := vlessOutbound(relay, "")
	proxy["mux"] = fixtureOutbound(t, "tweaks-grpc-tls.json", "proxy")["mux"]
	client := startClient(t, proxy)

	var wg sync.WaitGroup
	errs := make(chan error, 6)
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			resp, err := client.Get(hs.URL)
			if err != nil {
				errs <- err
				return
			}
			resp.Body.Close()
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if n := recorderOf(t).conns.Load(); n != 1 {
		t.Fatalf("6 requests used %d connections to the server, want 1 with mux", n)
	}
}

// Noise: before a UDP transport's first packet, freedom sends random 10-20 byte packets.
func TestNoiseBeforeUDPTransport(t *testing.T) {
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	udpPort := pc.LocalAddr().(*net.UDPAddr).Port

	// VLESS over mKCP (UDP) through the fragment outbound, which carries the noise.
	proxy := vlessOutbound(udpPort, "")
	proxy["streamSettings"] = map[string]any{"network": "kcp", "sockopt": map[string]any{"dialerProxy": "fragment"}}
	fragment := fixtureOutbound(t, "tweaks-reality-vision.json", "fragment")
	client := startClient(t, proxy, fragment)

	go func() {
		c := *client
		c.Timeout = 2 * time.Second
		if resp, err := c.Get("http://127.0.0.1:1/"); err == nil {
			resp.Body.Close()
		}
	}()

	pc.SetReadDeadline(time.Now().Add(5 * time.Second))
	buf := make([]byte, 2048)
	var sizes []int
	for len(sizes) < 3 {
		n, _, err := pc.ReadFrom(buf)
		if err != nil {
			break
		}
		sizes = append(sizes, n)
	}
	if len(sizes) == 0 || sizes[0] < 10 || sizes[0] > 20 {
		t.Fatalf("expected a 10-20 byte noise packet first, got packet sizes %v", sizes)
	}
	t.Logf("first UDP packets: %v", sizes)
}

func fixtureInbound(t *testing.T, file, tag string) map[string]any {
	t.Helper()
	raw, err := os.ReadFile("testdata/" + file)
	if err != nil {
		t.Fatal(err)
	}
	var cfg map[string]any
	json.Unmarshal(raw, &cfg)
	for _, in := range cfg["inbounds"].([]any) {
		if ib := in.(map[string]any); ib["tag"] == tag {
			return ib
		}
	}
	t.Fatalf("no inbound %q in %s", tag, file)
	return nil
}

// The local proxy inbounds (as the app generates them) serve other apps and require auth.
func TestLocalProxyInbounds(t *testing.T) {
	hs := okServer(t)
	socks := fixtureInbound(t, "tweaks-local-proxy.json", "local-socks")
	httpIn := fixtureInbound(t, "tweaks-local-proxy.json", "local-http")
	socksPort, httpPort := freePort(t), freePort(t)
	socks["port"], httpIn["port"] = socksPort, httpPort
	socks["listen"], httpIn["listen"] = "127.0.0.1", "127.0.0.1"
	cfg := fmt.Sprintf(`{"log": {"loglevel": "error"}, "inbounds": %s,
  "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]}`,
		mustJSON([]any{socks, httpIn}))
	if err := Start(cfg, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()

	get := func(proxy string) error {
		u, _ := url.Parse(proxy)
		c := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(u)}}
		resp, err := c.Get(hs.URL)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		if resp.StatusCode != 200 {
			return fmt.Errorf("status %d", resp.StatusCode)
		}
		return nil
	}
	if err := get(fmt.Sprintf("socks5://user:pass@127.0.0.1:%d", socksPort)); err != nil {
		t.Fatalf("socks with credentials: %v", err)
	}
	if err := get(fmt.Sprintf("http://user:pass@127.0.0.1:%d", httpPort)); err != nil {
		t.Fatalf("http with credentials: %v", err)
	}
	if get(fmt.Sprintf("socks5://127.0.0.1:%d", socksPort)) == nil {
		t.Fatal("socks accepted a client without credentials")
	}
	if get(fmt.Sprintf("http://127.0.0.1:%d", httpPort)) == nil {
		t.Fatal("http accepted a client without credentials")
	}
}
