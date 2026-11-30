package libcore

import (
	"bytes"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync/atomic"
	"testing"
	"time"
)

// The Qt app's core watchdog (windows/src/core/CoreWatchdog) sends a plain "GET /" to a local
// inbound and counts any answer as "the core is alive". This pins down that every inbound it
// may probe answers at once, without credentials and without dispatching anything outwards:
// SOCKS hands a non-SOCKS first byte to its HTTP parser, which refuses a relative URL (400) or
// a client without credentials (407).
func TestWatchdogProbeGetsAnAnswerFromEveryLocalInbound(t *testing.T) {
	var outbound atomic.Int32
	target := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { outbound.Add(1) })}
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go target.Serve(l)
	defer target.Close()

	socksAuth, socksOpen, httpOpen, httpAuth := freePort(t), freePort(t), freePort(t), freePort(t)
	account := `"accounts": [{"user": "watch", "pass": "secret"}]`
	cfg := fmt.Sprintf(`{"log": {"loglevel": "error"}, "inbounds": [
  {"tag": "limcore-watch", "protocol": "socks", "listen": "127.0.0.1", "port": %d, "settings": {"auth": "password", %s, "udp": false}},
  {"tag": "tun-in", "protocol": "socks", "listen": "127.0.0.1", "port": %d, "settings": {"auth": "noauth", "udp": true}},
  {"tag": "local-http", "protocol": "http", "listen": "127.0.0.1", "port": %d, "settings": {}},
  {"tag": "local-http-auth", "protocol": "http", "listen": "127.0.0.1", "port": %d, "settings": {%s}}],
  "outbounds": [{"protocol": "freedom", "settings": {"redirect": "%s", "finalRules": [{"action": "allow", "ip": ["127.0.0.0/8"]}]}}]}`,
		socksAuth, account, socksOpen, httpOpen, httpAuth, account, l.Addr().String())
	if err := Start(cfg, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()

	probe := func(port int) ([]byte, error) {
		c, err := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", port), 3*time.Second)
		if err != nil {
			return nil, err
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		if _, err := io.WriteString(c, "GET / HTTP/1.1\r\nHost: limcore-watch.invalid\r\nConnection: close\r\n\r\n"); err != nil {
			return nil, err
		}
		buf := make([]byte, 64)
		n, err := c.Read(buf)
		if n > 0 {
			return buf[:n], nil
		}
		return nil, err
	}
	for name, port := range map[string]int{"socks with auth": socksAuth, "socks": socksOpen, "http": httpOpen, "http with auth": httpAuth} {
		answer, err := probe(port)
		if err != nil {
			t.Fatalf("%s: no answer: %v", name, err)
		}
		if !bytes.HasPrefix(answer, []byte("HTTP/1.1 4")) {
			t.Fatalf("%s: unexpected answer %q", name, answer)
		}
	}
	time.Sleep(200 * time.Millisecond)
	if n := outbound.Load(); n != 0 {
		t.Fatalf("the probe reached the outbound %d times", n)
	}
}
