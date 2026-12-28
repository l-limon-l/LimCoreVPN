package libcore

import (
	"bytes"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"io"
	"net"
	"net/netip"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore/awg"
	"github.com/sagernet/wireguard-go/conn"
	"github.com/sagernet/wireguard-go/device"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/proxy/wireguard"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
)

// Keep the server strictly on loopback. Count the I1 and junk datagrams here:
// the peer ignores them, so an echo alone cannot detect missing J/I settings.
type awgTestBind struct {
	socket *net.UDPConn
	prefix atomic.Bool
	junk   atomic.Int32
}

func (b *awgTestBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	s, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(port)})
	if err != nil {
		return nil, 0, err
	}
	b.socket = s
	recv := func(bufs [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
		n, addr, err := s.ReadFromUDPAddrPort(bufs[0])
		if err != nil {
			return 0, err
		}
		if string(bufs[0][:n]) == "LimCore" {
			b.prefix.Store(true)
		}
		if n >= 20 && n <= 24 {
			b.junk.Add(1)
		}
		sizes[0] = n
		eps[0] = &conn.StdNetEndpoint{AddrPort: addr}
		return 1, nil
	}
	return []conn.ReceiveFunc{recv}, uint16(s.LocalAddr().(*net.UDPAddr).Port), nil
}

func (b *awgTestBind) Close() error {
	if b.socket != nil {
		return b.socket.Close()
	}
	return nil
}

func (b *awgTestBind) Send(bufs [][]byte, ep conn.Endpoint, offset int) error {
	for _, buf := range bufs {
		if _, err := b.socket.WriteToUDPAddrPort(buf[offset:], ep.(*conn.StdNetEndpoint).AddrPort); err != nil {
			return err
		}
	}
	return nil
}

func (*awgTestBind) BatchSize() int       { return 1 }
func (*awgTestBind) SetMark(uint32) error { return nil }
func (*awgTestBind) ParseEndpoint(s string) (conn.Endpoint, error) {
	addr, err := netip.ParseAddrPort(s)
	return &conn.StdNetEndpoint{AddrPort: addr}, err
}

// Both application sockets exist only inside gVisor. The server takes its
// configuration directly through UAPI, independently of LimCore's JSON parser.
func TestAmneziaWGEndToEnd(t *testing.T) {
	const peer1 = "s1=32\ns2=24\nh1=1000000000\nh2=2000000000\nh3=3000000000\nh4=4000000000\n"
	const peer2 = "s1=32\ns2=24\ns3=16\ns4=12\nh1=1000000000-1000000009\nh2=2000000000-2000000009\n" +
		"h3=3000000000-3000000009\nh4=4000000000-4000000009\n"
	const junk = `"jc":3,"jmin":20,"jmax":24,"s1":32,"s2":24,`
	const opts1 = junk + `"h1":"1000000000","h2":"2000000000","h3":"3000000000","h4":"4000000000"`
	const opts2 = junk + `"i1":"<b 0x4c696d436f7265>","s3":16,"s4":12,"h1":"1000000000-1000000009",` +
		`"h2":"2000000000-2000000009","h3":"3000000000-3000000009","h4":"4000000000-4000000009"`
	var headerKey [32]byte
	rand.Read(headerKey[:])
	peer3 := peer2 + fmt.Sprintf("header_protection_key=%x\nrandom_trailers=true\ndisable_cookies=true\ncontent_padding_addition=1-13\n", headerKey)
	opts3 := opts2 + fmt.Sprintf(`,"header_protection_key":%q,"random_trailers":true,"disable_cookies":true,"content_padding_addition":"1-13"`, base64.StdEncoding.EncodeToString(headerKey[:]))
	for _, tc := range []struct{ name, peer, options string }{
		{"WireGuard", "", ""},
		{"AWG1", peer1, opts1},
		{"AWG2", peer2, opts2},
		{"AWG3.1", peer3, opts3},
	} {
		t.Run(tc.name, func(t *testing.T) { testAWGTunnel(t, tc.peer, tc.options) })
	}
}

func testAWGTunnel(t *testing.T, serverExtra, options string) {
	key := func() *ecdh.PrivateKey {
		k, err := ecdh.X25519().GenerateKey(rand.Reader)
		if err != nil {
			t.Fatal(err)
		}
		return k
	}
	serverKey, clientKey := key(), key()
	var psk [32]byte
	rand.Read(psk[:])
	b64 := base64.StdEncoding.EncodeToString
	var clientExtra string
	if options != "" {
		clientExtra = `,"amnezia":{` + options + `}`
	}

	ip := netip.MustParseAddr("10.77.0.1")
	tun, _, stack, err := wireguard.CreateNetTUN([]netip.Addr{ip}, nil, 1280, true)
	if err != nil {
		t.Fatal(err)
	}
	bind := new(awgTestBind)
	server := device.NewDevice(t.Context(), awg.NewTUN(tun), bind, device.NewLogger(device.LogLevelSilent, ""), 1, 0, true)
	defer server.Close()
	if err := server.IpcSet(fmt.Sprintf(`private_key=%x
%spublic_key=%x
preshared_key=%x
allowed_ip=10.77.0.2/32
`, serverKey.Bytes(), serverExtra, clientKey.PublicKey().Bytes(), psk)); err != nil {
		t.Fatal(err)
	}
	if err := server.Up(); err != nil {
		t.Fatal(err)
	}

	// For AWG2/3 route the echo through the second peer. Use a static Xray
	// DNS mapping so an attempt to resolve the peer using OS DNS cannot pass.
	var firstPeer string
	if strings.Contains(options, `"i1"`) {
		firstPeer = fmt.Sprintf(`{"publicKey":%q,"endpoint":"awg.invalid:9","allowedIPs":["10.78.0.0/16"]},`, b64(key().PublicKey().Bytes()))
	}
	client, err := startXray(fmt.Sprintf(`{"log":{"loglevel":"none"},"dns":{"hosts":{"awg.invalid":"127.0.0.1"}},
	"outbounds":[{"protocol":"wireguard","settings":{
		"address":["10.77.0.2/32"],"mtu":1280,"noKernelTun":true,"secretKey":%q,
		"peers":[%s{"publicKey":%q,"preSharedKey":%q,"endpoint":%q,"allowedIPs":["10.77.0.1/32"]}]%s
	}}]}`, b64(clientKey.Bytes()), firstPeer, b64(serverKey.PublicKey().Bytes()), b64(psk[:]), bind.socket.LocalAddr().String(), clientExtra), 0)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()

	addr := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(ip.AsSlice()), Port: 9090}
	dial := func(t *testing.T, network xnet.Network) net.Conn {
		t.Helper()
		c, err := core.Dial(t.Context(), client, xnet.Destination{Network: network, Address: xnet.IPAddress(ip.AsSlice()), Port: xnet.Port(addr.Port)})
		if err != nil {
			t.Fatal(err)
		}
		// Xray's in-memory connection ignores SetDeadline.
		timer := time.AfterFunc(5*time.Second, func() { c.Close() })
		t.Cleanup(func() { timer.Stop(); c.Close() })
		return c
	}
	t.Run("TCP", func(t *testing.T) {
		listener, err := gonet.ListenTCP(stack, addr, ipv4.ProtocolNumber)
		if err != nil {
			t.Fatal(err)
		}
		defer listener.Close()
		defer time.AfterFunc(5*time.Second, listener.Shutdown).Stop()
		c := dial(t, xnet.Network_TCP)
		want := bytes.Repeat([]byte("AmneziaWG"), 1024)
		if _, err := c.Write(want); err != nil {
			t.Fatal(err)
		}
		peer, err := listener.Accept()
		if err != nil {
			t.Fatal(err)
		}
		defer peer.Close()
		peer.SetDeadline(time.Now().Add(5 * time.Second))
		if _, err := io.CopyN(peer, peer, int64(len(want))); err != nil {
			t.Fatal(err)
		}
		got := make([]byte, len(want))
		if n, err := io.ReadFull(c, got); err != nil || !bytes.Equal(got, want) {
			t.Fatalf("TCP echo: %d bytes, %v", n, err)
		}
	})
	t.Run("UDP", func(t *testing.T) {
		peer, err := gonet.DialUDP(stack, &addr, nil, ipv4.ProtocolNumber)
		if err != nil {
			t.Fatal(err)
		}
		defer peer.Close()
		peer.SetDeadline(time.Now().Add(5 * time.Second))
		c := dial(t, xnet.Network_UDP)
		want := bytes.Repeat([]byte("AmneziaWG"), 100)
		if _, err := c.Write(want); err != nil {
			t.Fatal(err)
		}
		buf := make([]byte, 1280)
		n, src, err := peer.ReadFrom(buf)
		if err != nil || !bytes.Equal(buf[:n], want) {
			t.Fatalf("UDP request: %d bytes, %v", n, err)
		}
		if _, err = peer.WriteTo(buf[:n], src); err != nil {
			t.Fatal(err)
		}
		clear(buf)
		if n, err = c.Read(buf); err != nil || !bytes.Equal(buf[:n], want) {
			t.Fatalf("UDP echo: %d bytes, %v", n, err)
		}
	})
	if bind.prefix.Load() != strings.Contains(options, `"i1"`) || (bind.junk.Load() >= 3) != (options != "") {
		t.Fatalf("unexpected AWG packets: I1=%t, junk=%d", bind.prefix.Load(), bind.junk.Load())
	}
}
