package libcore

import (
	"bytes"
	"fmt"
	"net"
	"testing"
	"time"

	"github.com/xtls/xray-core/common/protocol/bittorrent"
)

const (
	dhtQuery       = "d1:ad2:id20:abcdefghij0123456789e1:q4:ping1:t2:aa1:y1:qe"
	dhtReply       = "d2:ip6:1234561:rd2:id20:abcdefghij0123456789e1:t2:aa1:y1:re"
	trackerConnect = "\x00\x00\x04\x17\x27\x10\x19\x80\x00\x00\x00\x00abcd"
)

func TestTorrentDatagrams(t *testing.T) {
	for _, tc := range []struct {
		payload string
		want    bool
	}{
		{"d1:ad2:id20:abcdefghij0123456789e1:t2:aa1:y1:qe", false},
		{dhtQuery, true}, {dhtReply, true}, {trackerConnect, true},
		{"\x41" + string(make([]byte, 19)), true}, // existing uTP SYN
		{trackerConnect[:15], false}, {trackerConnect[:11] + "\x01abcd", false},
		{dhtQuery[:len(dhtQuery)-1], false}, {dhtQuery[:len(dhtQuery)-2] + "re", false},
		{"d1:ad2:id20:abcdefghij0123456789e1:q4:ping1:t2:aae", false},
		{"\x01" + string(make([]byte, 147)), false}, {"", false},
	} {
		result, err := bittorrent.SniffUTP([]byte(tc.payload))
		if got := err == nil && result.Protocol() == "bittorrent"; got != tc.want {
			t.Errorf("payload %q: got %v, want %v", tc.payload, got, tc.want)
		}
	}
}

// The default outbound cannot deliver a packet. Only the BitTorrent rule
// can reach the loopback receiver on its OS-assigned port.
func TestTorrentDatagramRouting(t *testing.T) {
	for _, payload := range []string{dhtQuery, dhtReply, trackerConnect} {
		func() {
			sink, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
			if err != nil {
				t.Fatal(err)
			}
			defer sink.Close()
			port := freePort(t)
			instance, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},
				"inbounds":[{"listen":"127.0.0.1","port":%d,"protocol":"dokodemo-door",
				    "settings":{"network":"udp","address":"127.0.0.1","port":%d},
				    "sniffing":{"enabled":true,"routeOnly":true,"destOverride":["http","tls","quic"]}}],
				"outbounds":[{"protocol":"blackhole","tag":"blocked"},
				    {"protocol":"freedom","tag":"direct","settings":{"finalRules":[{"action":"allow","ip":["127.0.0.0/8"]}]}}],
				"routing":{"rules":[{"protocol":["bittorrent"],"outboundTag":"direct"}]}}`, port, sink.LocalAddr().(*net.UDPAddr).Port), 0)
			if err != nil {
				t.Fatal(err)
			}
			defer instance.Close()
			client, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: port})
			if err != nil {
				t.Fatal(err)
			}
			defer client.Close()
			if _, err := client.Write([]byte(payload)); err != nil {
				t.Fatal(err)
			}
			sink.SetReadDeadline(time.Now().Add(3 * time.Second))
			buf := make([]byte, 128)
			if n, err := sink.Read(buf); err != nil || !bytes.Equal(buf[:n], []byte(payload)) {
				t.Fatalf("direct route for %q: read %d bytes, %v", payload, n, err)
			}
		}()
	}
}
