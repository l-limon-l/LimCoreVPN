package libcore

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"

	mdns "github.com/miekg/dns"
	"golang.org/x/net/proxy"
)

// TCP DNS hijacked by the dns outbound, as sing-box (TUN provider) and tun2proxy send it: several
// A/AAAA queries on one connection are answered from concurrent goroutines into the socks
// inbound's socket writer. Unpatched Xray shared that writer's buffer cache between them; one
// answer got lost and its goroutine spun forever at a full core (logs REC9-Z5DY). native/xray-patch
// serializes the answers; every query must get one whole answer.
func TestPipelinedTCPDNSAnswersAll(t *testing.T) {
	const names = 24
	hosts := make([]string, 0, names)
	for i := 0; i < names; i++ {
		hosts = append(hosts, fmt.Sprintf(`"n%d.test":["10.0.0.%d","fd00::%d"]`, i, i+1, i+1))
	}
	port := freePort(t)
	instance, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},
	"dns":{"hosts":{%s},"servers":["localhost"]},
	"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":%d,"settings":{"udp":false}}],
	"outbounds":[{"tag":"direct","protocol":"freedom"},{"tag":"dns-out","protocol":"dns"}],
	"routing":{"rules":[{"port":"53","outboundTag":"dns-out"}]}}`, strings.Join(hosts, ","), port), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer instance.Close()
	dialer, err := proxy.SOCKS5("tcp", fmt.Sprintf("127.0.0.1:%d", port), nil, proxy.Direct)
	if err != nil {
		t.Fatal(err)
	}

	var wg sync.WaitGroup
	errs := make(chan error, 8)
	for c := 0; c < 8; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if err := pipelinedDNS(dialer, names); err != nil {
				errs <- err
			}
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
}

func pipelinedDNS(dialer proxy.Dialer, names int) error {
	raw, err := dialer.Dial("tcp", "1.1.1.1:53")
	if err != nil {
		return err
	}
	defer raw.Close()
	_ = raw.SetDeadline(time.Now().Add(10 * time.Second))
	conn := &mdns.Conn{Conn: raw}
	want := map[uint16]string{}
	for i := 0; i < names; i++ {
		for k, qtype := range []uint16{mdns.TypeA, mdns.TypeAAAA} {
			query := new(mdns.Msg)
			query.SetQuestion(fmt.Sprintf("n%d.test.", i), qtype)
			query.Id = uint16(2*i + k + 1)
			if err := conn.WriteMsg(query); err != nil {
				return err
			}
			want[query.Id] = query.Question[0].Name
		}
	}
	for len(want) > 0 {
		answer, err := conn.ReadMsg()
		if err != nil {
			return fmt.Errorf("%d answers missing: %w", len(want), err)
		}
		name, ok := want[answer.Id]
		if !ok || len(answer.Question) != 1 || answer.Question[0].Name != name || len(answer.Answer) != 1 {
			return fmt.Errorf("bad answer %v", answer)
		}
		delete(want, answer.Id)
	}
	return nil
}

// A loopback outbound whose traffic the rules send back to it (a delay test used to make such a
// config for a balancer member that is a loopback): unpatched Xray recursed until the process ran
// out of stack, at full speed even after the instance was closed. The patched one gives up at once.
func TestLoopbackLoopEnds(t *testing.T) {
	start := time.Now()
	_, err := MeasureDelay(`{"log":{"loglevel":"none"},"outbounds":[
		{"tag":"direct","protocol":"freedom"},
		{"tag":"chain","protocol":"loopback","settings":{"inboundTag":"chain-in"}}],
	"routing":{"rules":[{"network":"tcp,udp","outboundTag":"chain"}]}}`,
		"http://127.0.0.1:9/", 5000, "GET", DelayModeSingle)
	if err == nil {
		t.Fatal("a looping config answered")
	}
	if took := time.Since(start); took > 2*time.Second {
		t.Fatalf("the loop lasted %v", took)
	}
	var mem runtime.MemStats
	runtime.ReadMemStats(&mem)
	if mem.StackInuse > 64<<20 {
		t.Fatalf("%d MB of stacks: something still recurses", mem.StackInuse>>20)
	}
}

// The delay test of a loopback member as the builders make it: the config's rules for the
// loopback's traffic stay, so the test goes through the chain.
func TestLoopbackMemberDelay(t *testing.T) {
	hs := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer hs.Close()
	ms, err := MeasureDelay(`{"log":{"loglevel":"none"},"outbounds":[
		{"tag":"chain","protocol":"loopback","settings":{"inboundTag":"chain-in"}},
		{"tag":"direct","protocol":"freedom","settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}],
	"routing":{"rules":[{"inboundTag":["chain-in"],"outboundTag":"direct"},{"network":"tcp,udp","outboundTag":"chain"}]}}`,
		hs.URL, 5000, "GET", DelayModeSingle)
	if err != nil || ms < 0 {
		t.Fatalf("delay %d, %v", ms, err)
	}
}

// A4: every hijacked A/AAAA query is counted as answered or not (the patched dns outbound's
// QueryOutcome); Start resets the counts.
func TestDNSHealthCountsOutcomes(t *testing.T) {
	port := freePort(t)
	if err := Start(fmt.Sprintf(`{"log":{"loglevel":"none"},
	"dns":{"hosts":{"up.test":["10.0.0.1"]},"servers":[{"address":"tcp+local://127.0.0.1:9","domains":["full:down.test"]},"localhost"]},
	"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":%d,"settings":{"udp":false}}],
	"outbounds":[{"tag":"direct","protocol":"freedom"},{"tag":"dns-out","protocol":"dns"}],
	"routing":{"rules":[{"port":"53","outboundTag":"dns-out"}]}}`, port), 0); err != nil {
		t.Fatal(err)
	}
	defer Stop()
	if DNSAnswered() != 0 || DNSFailed() != 0 {
		t.Fatalf("counts after start: %d/%d", DNSAnswered(), DNSFailed())
	}
	dialer, err := proxy.SOCKS5("tcp", fmt.Sprintf("127.0.0.1:%d", port), nil, proxy.Direct)
	if err != nil {
		t.Fatal(err)
	}
	ask := func(name string) {
		raw, err := dialer.Dial("tcp", "1.1.1.1:53")
		if err != nil {
			t.Fatal(err)
		}
		defer raw.Close()
		_ = raw.SetDeadline(time.Now().Add(10 * time.Second))
		conn := &mdns.Conn{Conn: raw}
		query := new(mdns.Msg)
		query.SetQuestion(name, mdns.TypeA)
		if err := conn.WriteMsg(query); err != nil {
			t.Fatal(err)
		}
		_, _ = conn.ReadMsg()
	}
	ask("up.test.")
	ask("up.test.")
	ask("down.test.")
	deadline := time.Now().Add(15 * time.Second)
	for (DNSAnswered() < 2 || DNSFailed() < 1) && time.Now().Before(deadline) {
		time.Sleep(50 * time.Millisecond)
	}
	if DNSAnswered() != 2 || DNSFailed() != 1 {
		t.Fatalf("answered %d, failed %d; want 2 and 1", DNSAnswered(), DNSFailed())
	}
}
