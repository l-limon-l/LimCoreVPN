package libcore

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"testing"
)

func TestDownloadVia(t *testing.T) {
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("release"))
	}))
	defer hs.Close()
	path := filepath.Join(t.TempDir(), "file")
	n, err := DownloadVia(delayDirectConfig, hs.URL+"/update.json", path, 5000)
	if err != nil || n != 7 {
		t.Fatalf("DownloadVia = %d, %v", n, err)
	}
	if body, _ := os.ReadFile(path); string(body) != "release" {
		t.Fatalf("body %q", body)
	}
}

func TestRelay(t *testing.T) {
	// A TLS server, so the client has to tunnel with CONNECT as it does for the real site.
	hs := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("installer"))
	}))
	defer hs.Close()
	answer, err := StartRelay(delayDirectConfig)
	if err != nil {
		t.Fatal(err)
	}
	var r struct {
		ID       string `json:"id"`
		Port     int    `json:"port"`
		User     string `json:"user"`
		Password string `json:"password"`
	}
	if err := json.Unmarshal([]byte(answer), &r); err != nil || r.Port == 0 {
		t.Fatalf("answer %s: %v", answer, err)
	}
	defer StopRelay(r.ID)
	get := func(user *url.Userinfo) (*http.Response, error) {
		proxy := &url.URL{Scheme: "http", Host: "127.0.0.1:" + itoa(r.Port), User: user}
		transport := hs.Client().Transport.(*http.Transport).Clone()
		transport.Proxy = http.ProxyURL(proxy)
		return (&http.Client{Transport: transport}).Get(hs.URL)
	}
	if _, err := get(url.UserPassword(r.User, "wrong")); err == nil {
		t.Fatal("a wrong password went through")
	}
	resp, err := get(url.UserPassword(r.User, r.Password))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	buf := make([]byte, 32)
	n, _ := resp.Body.Read(buf)
	if string(buf[:n]) != "installer" {
		t.Fatalf("body %q", buf[:n])
	}
	_ = StopRelay(r.ID)
	if _, err := get(url.UserPassword(r.User, r.Password)); err == nil {
		t.Fatal("the relay still answers after StopRelay")
	}
}

func itoa(n int) string { b, _ := json.Marshal(n); return string(b) }
