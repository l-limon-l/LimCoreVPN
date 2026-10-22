package libcore

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	mdns "github.com/miekg/dns"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/core"
)

func TestDNSRealSubscriptionConfigs(t *testing.T) {
	directory := os.Getenv("LIMCORE_TEST_CONFIG_DIR")
	if directory == "" {
		t.Skip("set LIMCORE_TEST_CONFIG_DIR to check temporary subscription configurations")
	}
	files, err := filepath.Glob(filepath.Join(directory, "server-*.json"))
	if err != nil || len(files) == 0 {
		t.Fatal("no real subscription configurations")
	}
	for _, file := range files {
		raw, err := os.ReadFile(file)
		if err != nil {
			t.Fatal("unable to read subscription configuration")
		}
		if err := CheckConfig(string(raw)); err != nil {
			// A validation error can quote credentials. Keep private configs out of logs.
			t.Fatalf("real subscription configuration %s failed validation (details withheld)", filepath.Base(file))
		}
	}
	t.Logf("validated %d real subscription configurations", len(files))
}

func policyObject(t *testing.T, raw string) map[string]any {
	t.Helper()
	prepared, err := prepareDNSPolicy(raw)
	if err != nil {
		t.Fatal(err)
	}
	var config map[string]any
	if err := json.Unmarshal([]byte(prepared), &config); err != nil {
		t.Fatal(err)
	}
	return config
}

func TestDNSPolicyOptOutAndUnsupported(t *testing.T) {
	for _, raw := range []string{`{"outbounds":[{"protocol":"freedom"}]}`, `{"limcoreDnsThroughVpn":false,"dns":{"servers":["localhost"]}}`} {
		got, err := prepareDNSPolicy(raw)
		if err != nil || got != raw {
			t.Fatalf("disabled policy changed config: %s, %v", got, err)
		}
	}
	if _, err := prepareDNSPolicy(`{"limcoreDnsThroughVpn":true,"outbounds":[{"protocol":"freedom"}]}`); err == nil {
		t.Fatal("protected mode silently accepted a direct-only configuration")
	}
}

func TestDNSPolicyBootstrapAndBalancer(t *testing.T) {
	raw := `{"limcoreDnsThroughVpn":true,"dns":{"servers":["localhost","https+local://9.9.9.9/dns-query"],"hosts":{"static.test":"192.0.2.3"}},
	"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":0}],
	"outbounds":[{"tag":"proxy-a","protocol":"vless","settings":{"vnext":[{"address":"VPN.Example.","port":443,"users":[{"id":"b831381d-6324-4d53-ad4f-8cda48b30811","encryption":"none"}]}]}},
	{"tag":"proxy-b","protocol":"socks","settings":{"servers":[{"address":"backup.example","port":443}]}},
	{"tag":"direct","protocol":"freedom"},{"tag":"limcore-vpn-dns","protocol":"blackhole"}],
	"observatory":{"subjectSelector":["proxy-"],"probeUrl":"http://127.0.0.1:1","probeInterval":"1h"},
	"routing":{"balancers":[{"tag":"auto","selector":["proxy-"],"strategy":{"type":"random"},"fallbackTag":"direct"}],
	"rules":[{"port":"53","outboundTag":"direct"},{"inboundTag":["tun-in"],"balancerTag":"auto"}]}}`
	config := policyObject(t, raw)
	dns := config["dns"].(map[string]any)
	if dns["tag"] == "limcore-vpn-dns" {
		t.Fatal("provider tag collision")
	}
	servers := dns["servers"].([]any)
	for _, value := range servers[:2] {
		server := value.(map[string]any)
		if !strings.HasPrefix(server["address"].(string), "https+local://") || server["skipFallback"] != true {
			t.Fatalf("unsafe bootstrap: %v", server)
		}
		if !reflect.DeepEqual(server["domains"], []any{"full:backup.example", "full:vpn.example"}) {
			t.Fatalf("bootstrap not scoped to endpoints: %v", server)
		}
	}
	if !reflect.DeepEqual(servers[2:], []any{"tcp://1.1.1.1", "tcp://8.8.8.8"}) || dns["disableFallbackIfMatch"] != true {
		t.Fatalf("unexpected resolvers/fallback: %v", dns)
	}
	if dns["hosts"].(map[string]any)["static.test"] != "192.0.2.3" {
		t.Fatal("static hosts lost")
	}
	routing := config["routing"].(map[string]any)
	balancers := routing["balancers"].([]any)
	if balancers[0].(map[string]any)["fallbackTag"] != "direct" || balancers[1].(map[string]any)["fallbackTag"] != "proxy-a" {
		t.Fatalf("DNS balancer failed to isolate direct fallback: %v", balancers)
	}
	rules := routing["rules"].([]any)
	if rules[0].(map[string]any)["balancerTag"] != balancers[1].(map[string]any)["tag"] {
		t.Fatal("DNS is not routed to the protected balancer first")
	}
	if err := CheckConfig(raw); err != nil {
		t.Fatalf("Xray rejected protected config: %v", err)
	}
}

func TestDNSPolicyRejectsUnsafeBalancerMembers(t *testing.T) {
	config := policyObject(t, `{"limcoreDnsThroughVpn":true,"outbounds":[{"tag":"proxy-good","protocol":"socks"},
	{"tag":"proxy-direct","protocol":"freedom"}],"routing":{"balancers":[{"tag":"mixed","selector":["proxy-"]}],
	"rules":[{"balancerTag":"mixed"}]}}`)
	rule := config["routing"].(map[string]any)["rules"].([]any)[0].(map[string]any)
	if rule["outboundTag"] != "proxy-good" {
		t.Fatalf("DNS could use an unsafe balancer: %v", rule)
	}
}

func testDNSUpstream(t *testing.T, rcode int) (string, *atomic.Int32) {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	calls := new(atomic.Int32)
	server := &mdns.Server{Listener: listener, Handler: mdns.HandlerFunc(func(w mdns.ResponseWriter, req *mdns.Msg) {
		calls.Add(1)
		answer := new(mdns.Msg)
		answer.SetReply(req)
		answer.Rcode = rcode
		if rcode != mdns.RcodeSuccess {
			_ = w.WriteMsg(answer)
			return
		}
		q := req.Question[0]
		header := mdns.RR_Header{Name: q.Name, Rrtype: q.Qtype, Class: mdns.ClassINET, Ttl: 60}
		switch q.Qtype {
		case mdns.TypeA:
			answer.Answer = []mdns.RR{&mdns.A{Hdr: header, A: net.ParseIP("192.0.2.123")}}
		case mdns.TypeAAAA:
			answer.Answer = []mdns.RR{&mdns.AAAA{Hdr: header, AAAA: net.ParseIP("2001:db8::123")}}
		case mdns.TypeTXT:
			answer.Answer = []mdns.RR{&mdns.TXT{Hdr: header, Txt: []string{"through-vpn"}}}
		case mdns.TypeHTTPS:
			answer.Answer = []mdns.RR{&mdns.HTTPS{SVCB: mdns.SVCB{Hdr: header, Priority: 1, Target: "."}}}
		}
		_ = w.WriteMsg(answer)
	})}
	go func() { _ = server.ActivateAndServe() }()
	t.Cleanup(func() { _ = server.Shutdown() })
	return listener.Addr().String(), calls
}

// A real local VLESS exit is the only route to the controlled resolver. The
// client has hostile direct DNS/routing rules and no external network is used.
func TestDNSQueriesTravelThroughVPN(t *testing.T) {
	upstream, calls := testDNSUpstream(t, mdns.RcodeSuccess)
	poison, leaks := testDNSUpstream(t, mdns.RcodeSuccess)
	exitPort := freePort(t)
	exit, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},
	"inbounds":[{"protocol":"vless","listen":"127.0.0.1","port":%d,"settings":{"clients":[{"id":%q}],"decryption":"none"}}],
	"outbounds":[{"protocol":"freedom","settings":{"redirect":%q,"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}]}`, exitPort, testUUID, upstream), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer exit.Close()
	clientRaw := fmt.Sprintf(`{"limcoreDnsThroughVpn":true,"log":{"loglevel":"none"},
	"dns":{"servers":["tcp://%s"]},"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":0}],
	"outbounds":[{"tag":"direct","protocol":"freedom","settings":{"redirect":%q,"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}},
	{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":%d,"users":[{"id":%q,"encryption":"none"}]}]}}],
	"observatory":{"subjectSelector":["proxy"],"probeUrl":"http://127.0.0.1:1","probeInterval":"1h"},
	"routing":{"balancers":[{"tag":"auto","selector":["proxy"],"strategy":{"type":"random"},"fallbackTag":"direct"}],
	"rules":[{"port":"53","outboundTag":"direct"},{"inboundTag":["tun-in"],"balancerTag":"auto"}]}}`, poison, poison, exitPort, testUUID)
	client, err := startXray(clientRaw, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	for _, network := range []xnet.Network{xnet.Network_TCP, xnet.Network_UDP} {
		for _, qtype := range []uint16{mdns.TypeA, mdns.TypeAAAA, mdns.TypeTXT, mdns.TypeHTTPS} {
			name := fmt.Sprintf("type-%d-%d.test.", network, qtype)
			conn := dnsTestDial(t, client, network)
			query := new(mdns.Msg)
			query.SetQuestion(name, qtype)
			answer, _, err := (&mdns.Client{Timeout: 3 * time.Second}).ExchangeWithConn(query, &mdns.Conn{Conn: conn})
			conn.Close()
			if err != nil || len(answer.Answer) == 0 || answer.Answer[0].Header().Rrtype != qtype {
				t.Fatalf("%s type %d: %v, %v", network, qtype, answer, err)
			}
		}
	}
	if calls.Load() < 8 || leaks.Load() != 0 {
		t.Fatalf("upstream queries=%d, direct leaks=%d", calls.Load(), leaks.Load())
	}
	// With the exit down, the original balancer's direct fallback must not
	// expose DNS. Use a fresh name to avoid an answer from the DNS cache.
	_ = exit.Close()
	conn := dnsTestDial(t, client, xnet.Network_TCP)
	query := new(mdns.Msg)
	query.SetQuestion("after-vpn-failure.test.", mdns.TypeTXT)
	answer, _, err := (&mdns.Client{Timeout: time.Second}).ExchangeWithConn(query, &mdns.Conn{Conn: conn})
	conn.Close()
	if err == nil && len(answer.Answer) != 0 {
		t.Fatalf("DNS succeeded with the VPN down: %v", answer)
	}
	if leaks.Load() != 0 {
		t.Fatalf("DNS leaked on VPN failure: %d", leaks.Load())
	}
}

func TestDNSResolverFallbackStaysInVPN(t *testing.T) {
	primary, primaryCalls := testDNSUpstream(t, mdns.RcodeServerFailure)
	backup, backupCalls := testDNSUpstream(t, mdns.RcodeSuccess)
	exitPort := freePort(t)
	exit, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},
	"inbounds":[{"protocol":"vless","listen":"127.0.0.1","port":%d,"settings":{"clients":[{"id":%q}],"decryption":"none"}}],
	"outbounds":[{"tag":"backup","protocol":"freedom","settings":{"redirect":%q,"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}},
	{"tag":"primary","protocol":"freedom","settings":{"redirect":%q,"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}],
	"routing":{"rules":[{"ip":["1.1.1.1"],"outboundTag":"primary"}]}}`, exitPort, testUUID, backup, primary), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer exit.Close()
	client, err := startXray(fmt.Sprintf(`{"limcoreDnsThroughVpn":true,"log":{"loglevel":"none"},
	"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":0}],
	"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":%d,"users":[{"id":%q,"encryption":"none"}]}]}}]}`, exitPort, testUUID), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	conn := dnsTestDial(t, client, xnet.Network_TCP)
	defer conn.Close()
	query := new(mdns.Msg)
	query.SetQuestion("fallback.test.", mdns.TypeA)
	answer, _, err := (&mdns.Client{Timeout: 3 * time.Second}).ExchangeWithConn(query, &mdns.Conn{Conn: conn})
	if err != nil || len(answer.Answer) == 0 {
		t.Fatalf("fallback failed: %v, %v", answer, err)
	}
	if primaryCalls.Load() == 0 || backupCalls.Load() == 0 {
		t.Fatalf("did not try both resolvers through the exit: %d, %d", primaryCalls.Load(), backupCalls.Load())
	}
}

func TestDNSPolicyBroadSelectorsDoNotIncludeNewHelpers(t *testing.T) {
	config := policyObject(t, `{"limcoreDnsThroughVpn":true,"outbounds":[{"tag":"limcore","protocol":"socks"}],
	"routing":{"balancers":[{"tag":"auto","selector":[""]}],"rules":[{"balancerTag":"auto"}]}}`)
	for _, value := range config["routing"].(map[string]any)["balancers"].([]any) {
		balancer := value.(map[string]any)
		selectors := balancer["selector"].([]any)
		for _, value := range config["outbounds"].([]any) {
			out := value.(map[string]any)
			for _, value := range selectors {
				if strings.HasPrefix(out["tag"].(string), value.(string)) && out["protocol"] != "socks" {
					t.Fatalf("helper became a balancer candidate: %v", out)
				}
			}
		}
	}
}

func dnsTestDial(t *testing.T, instance *core.Instance, network xnet.Network) net.Conn {
	t.Helper()
	ctx := session.ContextWithInbound(context.Background(), &session.Inbound{Tag: TunInboundTag})
	conn, err := core.Dial(ctx, instance, xnet.Destination{Network: network, Address: xnet.ParseAddress("9.9.9.9"), Port: 53})
	if err != nil {
		t.Fatal(err)
	}
	if network == xnet.Network_UDP {
		return dnsPacketConn{Conn: conn}
	}
	return conn
}

type dnsPacketConn struct{ net.Conn }

func (c dnsPacketConn) ReadFrom(b []byte) (int, net.Addr, error) {
	n, err := c.Read(b)
	return n, c.RemoteAddr(), err
}

func (c dnsPacketConn) WriteTo(b []byte, _ net.Addr) (int, error) { return c.Write(b) }

func TestDNSPolicyAndroidBootstrapFallsBackToSystemForEndpointsOnly(t *testing.T) {
	saved := dnsBootstrapSystemFallback
	dnsBootstrapSystemFallback = true
	defer func() { dnsBootstrapSystemFallback = saved }()
	config := policyObject(t, `{"limcoreDnsThroughVpn":true,"inbounds":[{"tag":"tun-in","protocol":"socks","listen":"127.0.0.1","port":0}],
	"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"vpn.example","port":443,"users":[{"id":"b831381d-6324-4d53-ad4f-8cda48b30811","encryption":"none"}]}]}}]}`)
	servers := config["dns"].(map[string]any)["servers"].([]any)
	if len(servers) != 5 {
		t.Fatalf("servers = %v", servers)
	}
	for _, value := range servers[:2] {
		if value.(map[string]any)["timeoutMs"] != float64(dnsBootstrapTimeoutMs) {
			t.Fatalf("bootstrap without a timeout: %v", value)
		}
	}
	system := servers[2].(map[string]any)
	if system["address"] != "localhost" || system["skipFallback"] != true || !reflect.DeepEqual(system["domains"], []any{"full:vpn.example"}) {
		t.Fatalf("system resolver not limited to the VPN endpoints: %v", system)
	}
	sockopt := config["outbounds"].([]any)[0].(map[string]any)["streamSettings"].(map[string]any)["sockopt"].(map[string]any)
	if sockopt["domainStrategy"] != "ForceIPv4v6" {
		t.Fatalf("endpoint strategy = %v", sockopt["domainStrategy"])
	}
}
