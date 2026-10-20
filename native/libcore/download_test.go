package libcore

import (
	"bytes"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

// The download goes through the running core, routed like tun traffic: with a rule that
// sends tun-in to a blackhole it must fail, with freedom it must arrive intact.
func TestDownloadThroughCore(t *testing.T) {
	body := bytes.Repeat([]byte("LimCore"), 100_000)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write(body)
	}))
	defer server.Close()
	path := filepath.Join(t.TempDir(), "update.apk")

	if _, err := Download(server.URL, path, 5000); err == nil {
		t.Fatal("download without a running core should fail")
	}

	Setup(t.TempDir())
	if err := Start(socksConfig(freePort(t)), 0); err != nil {
		t.Fatal(err)
	}
	n, err := Download(server.URL, path, 5000)
	if err != nil {
		t.Fatal(err)
	}
	got, _ := os.ReadFile(path)
	if n != int64(len(body)) || !bytes.Equal(got, body) || DownloadedBytes() != n {
		t.Fatalf("got %d bytes (progress %d), want %d", n, DownloadedBytes(), len(body))
	}

	blocked := fmt.Sprintf(`{
  "inbounds": [{"tag": "tun-in", "listen": "127.0.0.1", "port": %d, "protocol": "socks"}],
  "outbounds": [{"tag": "proxy", "protocol": "freedom"}, {"tag": "block", "protocol": "blackhole"}],
  "routing": {"rules": [{"inboundTag": ["tun-in"], "outboundTag": "block"}]}
}`, freePort(t))
	if err := Start(blocked, 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	if _, err := Download(server.URL, path, 3000); err == nil {
		t.Fatal("download ignored the core's routing")
	}
}

// Post goes through the core too, and gives the answer or the HTTP status as an error.
func TestPostThroughCore(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		if r.Header.Get("Content-Type") != "application/json" || string(body) != `{"a":1}` {
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		_, _ = w.Write([]byte(`{"code":"K7M2-Q9XA"}`))
	}))
	defer server.Close()

	if _, err := Post(server.URL, "application/json", `{"a":1}`, 5000); err == nil {
		t.Fatal("post without a running core should fail")
	}
	Setup(t.TempDir())
	if err := Start(socksConfig(freePort(t)), 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	answer, err := Post(server.URL, "application/json", `{"a":1}`, 5000)
	if err != nil || answer != `{"code":"K7M2-Q9XA"}` {
		t.Fatalf("got %q, %v", answer, err)
	}
	if _, err := Post(server.URL, "text/plain", "x", 5000); err == nil || err.Error() != "HTTP 429" {
		t.Fatalf("want HTTP 429, got %v", err)
	}
}
