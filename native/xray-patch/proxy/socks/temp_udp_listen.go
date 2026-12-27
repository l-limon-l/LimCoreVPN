package socks

import (
	"context"
	"net"
	"sync/atomic"
	"time"

	"github.com/xtls/xray-core/common/signal"
	"github.com/xtls/xray-core/transport/internet/stat"
)

func NewTempUDPConn(udpConn net.PacketConn, tcpConn net.Conn, expectedRemote *net.UDPAddr) *TempUDPConn {
	t := &TempUDPConn{
		PacketConn:        udpConn,
		AssociatedTCPConn: tcpConn,
	}
	t.ExpectedRemote.Store(expectedRemote)
	return t
}

// TempUDPConn wait for the first packet to determine the remote address
// SetTimeout MUST be called before any read/write operation
type TempUDPConn struct {
	net.PacketConn
	AssociatedTCPConn net.Conn
	ExpectedRemote    atomic.Pointer[net.UDPAddr]
	Timer             *signal.ActivityTimer
}

func (c *TempUDPConn) Read(b []byte) (n int, err error) {
	var remote net.Addr
	for {
		n, remote, err = c.PacketConn.ReadFrom(b)
		if err != nil {
			return
		}
		remote := remote.(*net.UDPAddr)
		expected := c.ExpectedRemote.Load()
		if remote.IP.Equal(expected.IP) {
			if remote.Port == expected.Port {
				break
			}
			if expected.Port == 0 {
				c.ExpectedRemote.Store(remote)
				break
			}
		}
	}
	c.Timer.Update()
	// LimCore patch: UDP ASSOCIATE uses a separate socket. Count accepted
	// datagrams on the same inbound as the TCP control channel.
	if ctrl, ok := c.AssociatedTCPConn.(*stat.CounterConnection); ok && ctrl.ReadCounter != nil {
		ctrl.ReadCounter.Add(int64(n))
	}
	return
}

func (c *TempUDPConn) Write(b []byte) (n int, err error) {
	c.Timer.Update()
	n, err = c.PacketConn.WriteTo(b, c.ExpectedRemote.Load())
	if ctrl, ok := c.AssociatedTCPConn.(*stat.CounterConnection); ok && ctrl.WriteCounter != nil {
		ctrl.WriteCounter.Add(int64(n))
	}
	return
}

func (c *TempUDPConn) RemoteAddr() net.Addr {
	return c.ExpectedRemote.Load()
}

func (c *TempUDPConn) SetTimeout(d time.Duration) {
	c.Timer = signal.CancelAfterInactivity(context.Background(), func() {
		c.Close()
	}, d)
}

func (c *TempUDPConn) Close() error {
	c.Timer.SetTimeout(0)
	c.AssociatedTCPConn.Close()
	return c.PacketConn.Close()
}
