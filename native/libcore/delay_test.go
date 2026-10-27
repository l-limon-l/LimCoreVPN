package libcore

import (
	"fmt"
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
