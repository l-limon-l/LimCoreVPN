package libcore

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

const delayDirectConfig = `{"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}]}`

func TestDelayTotalBudget(t *testing.T) {
	for _, mode := range []int32{DelayModeDouble, DelayModeKeepAlive} {
		t.Run(fmt.Sprint(mode), func(t *testing.T) {
			var calls atomic.Int32
			hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if calls.Add(1) == 1 {
					time.Sleep(600 * time.Millisecond)
					w.WriteHeader(http.StatusNoContent)
					return
				}
				<-r.Context().Done()
			}))
			defer hs.Close()
			start := time.Now()
			ms, err := MeasureDelay(delayDirectConfig, hs.URL, 800, "HEAD", mode)
			elapsed := time.Since(start)
			if err != nil || ms < 0 {
				t.Fatalf("lost first successful measurement: %d, %v", ms, err)
			}
			if calls.Load() != 2 {
				t.Fatalf("requests = %d, want 2", calls.Load())
			}
			if elapsed > 1150*time.Millisecond {
				t.Fatalf("probe took %v, exceeded shared 800ms budget", elapsed)
			}
		})
	}
}

func TestDelayBodyTimeoutIsFailure(t *testing.T) {
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Length", "1024")
		w.WriteHeader(http.StatusOK)
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	}))
	defer hs.Close()
	start := time.Now()
	if ms, err := MeasureDelay(delayDirectConfig, hs.URL, 250, "GET", DelayModeSingle); err == nil || ms >= 0 {
		t.Fatalf("incomplete response reported as success: %d, %v", ms, err)
	}
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatalf("body timeout took %v", elapsed)
	}
}

// A blocked proxy accepts TCP but never completes the proxy/TLS handshake.
func TestDelaySilentProxyDeadline(t *testing.T) {
	for _, tls := range []bool{false, true} {
		t.Run(fmt.Sprint(tls), func(t *testing.T) {
			listener, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer listener.Close()
			stop := make(chan struct{})
			defer close(stop)
			go func() {
				for {
					c, err := listener.Accept()
					if err != nil {
						return
					}
					go func() {
						defer c.Close()
						go func() { <-stop; c.Close() }()
						io.Copy(io.Discard, c)
					}()
				}
			}()
			stream := `{"network":"tcp"}`
			if tls {
				stream = `{"network":"tcp","security":"tls","tlsSettings":{"serverName":"localhost","allowInsecure":true}}`
			}
			cfg := fmt.Sprintf(`{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":%d,"users":[{"id":"b831381d-6324-4d53-ad4f-8cda48b30811","encryption":"none"}]}]},"streamSettings":%s}]}`, listener.Addr().(*net.TCPAddr).Port, stream)
			start := time.Now()
			ms, err := MeasureDelay(cfg, "https://example.com/", 250, "HEAD", DelayModeDouble)
			elapsed := time.Since(start)
			if err == nil || ms >= 0 {
				t.Fatalf("silent proxy succeeded: %d, %v", ms, err)
			}
			if elapsed > time.Second {
				t.Fatalf("silent proxy took %v for a 250ms limit", elapsed)
			}
			t.Logf("silent proxy: %v", elapsed)
		})
	}
}

func TestDelayGroupStartsAllSixteenMembers(t *testing.T) {
	var calls atomic.Int32
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		<-r.Context().Done()
	}))
	defer hs.Close()
	outbounds := []map[string]any{{"tag": "default-block", "protocol": "blackhole"}}
	var targets []string
	for i := 0; i < 16; i++ {
		tag := fmt.Sprintf("member-%d", i)
		targets = append(targets, tag)
		outbounds = append(outbounds, map[string]any{"tag": tag, "protocol": "freedom", "settings": map[string]any{"finalRules": []any{map[string]any{"action": "allow", "ip": []string{"127.0.0.0/8"}}}}})
	}
	config, _ := json.Marshal(map[string]any{"outbounds": outbounds})
	tags, _ := json.Marshal(targets)
	start := time.Now()
	ms, err := MeasureDelayGroup(string(config), hs.URL, 400, "HEAD", DelayModeDouble, string(tags))
	elapsed := time.Since(start)
	if err == nil || ms >= 0 {
		t.Fatalf("silent group succeeded: %d, %v", ms, err)
	}
	if elapsed > time.Second {
		t.Fatalf("16-member group took %v; want one 400ms deadline", elapsed)
	}
	if got := calls.Load(); got != 16 {
		t.Fatalf("only %d of 16 members were actually probed", got)
	}
	t.Logf("16 silent members: %v", elapsed)
}

func TestDelayGroupKeepsWorkingMember(t *testing.T) {
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) }))
	defer hs.Close()
	old := fallbackProbeURL
	fallbackProbeURL = hs.URL
	defer func() { fallbackProbeURL = old }()
	cfg := `{"outbounds":[{"tag":"default-block","protocol":"blackhole"},{"tag":"good","protocol":"freedom","settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}},{"tag":"bad","protocol":"blackhole"}]}`
	for _, mode := range []int32{DelayModeSingle, DelayModeDouble, DelayModeKeepAlive} {
		ms, err := MeasureDelayGroup(cfg, hs.URL, 500, "HEAD", mode, `["good","bad"]`)
		if err != nil || ms < 0 {
			t.Fatalf("mode %d: working member lost: %d, %v", mode, ms, err)
		}
	}
	if _, err := MeasureDelayGroup(cfg, hs.URL, 100, "HEAD", DelayModeSingle, `["missing"]`); err == nil {
		t.Fatal("unknown outbound silently accepted")
	}
}
