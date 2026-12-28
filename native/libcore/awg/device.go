// Package awg adapts the AmneziaWG engine to Xray's userspace WireGuard outbound.
// Keep Xray in charge of DNS, socket protection, counters and outbound selection.
package awg

import (
	"context"
	"io"

	"github.com/sagernet/wireguard-go/conn"
	"github.com/sagernet/wireguard-go/device"
	"github.com/sagernet/wireguard-go/tun"
	wgconn "golang.zx2c4.com/wireguard/conn"
	wgdevice "golang.zx2c4.com/wireguard/device"
	wgtun "golang.zx2c4.com/wireguard/tun"
)

// Device is the lifecycle shared with Xray's unmodified WireGuard engine.
type Device interface {
	IpcSet(string) error
	Up() error
	Down() error
	Close()
}

func NewDevice(t wgtun.Device, b wgconn.Bind, log *wgdevice.Logger) Device {
	logger := &device.Logger{Verbosef: log.Verbosef, Errorf: log.Errorf}
	return device.NewDevice(context.Background(), NewTUN(t), bind{b}, logger, 0, 0, true)
}

// Xray's in-memory TUN has a fixed MTU and sends one unsolicited EventUp.
// The client calls Up explicitly after binding the socket callbacks and loading
// all options. Starting on EventUp would race that setup.
type netTUN struct {
	wgtun.Device
	events <-chan tun.Event
}

func NewTUN(t wgtun.Device) tun.Device {
	events := make(chan tun.Event)
	close(events)
	return netTUN{t, events}
}

func (t netTUN) Events() <-chan tun.Event { return t.events }

// Both libraries have structurally identical Endpoint interfaces, but different
// ReceiveFunc slice types. Xray's bind has a batch size of one.
type bind struct{ wgconn.Bind }

func (b bind) ParseEndpoint(s string) (conn.Endpoint, error) {
	return b.Bind.ParseEndpoint(s)
}

func (b bind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	readers, port, err := b.Bind.Open(port)
	if err != nil {
		return nil, 0, err
	}
	out := make([]conn.ReceiveFunc, len(readers))
	for i, read := range readers {
		endpoints := make([]wgconn.Endpoint, b.BatchSize())
		out[i] = func(packets [][]byte, sizes []int, eps []conn.Endpoint) (int, error) {
			n, err := read(packets, sizes, endpoints)
			for j := 0; j < n; j++ {
				eps[j] = endpoints[j]
			}
			return n, err
		}
	}
	return out, port, nil
}

func (b bind) Send(bufs [][]byte, ep conn.Endpoint, offset int) error {
	// The AWG fork prepends space for the transport. Do not send that space or
	// change the caller's slices: the device owns and recycles its buffers.
	for _, buf := range bufs {
		if offset < 0 || offset > len(buf) {
			return io.ErrShortBuffer
		}
		if err := b.Bind.Send([][]byte{buf[offset:]}, ep); err != nil {
			return err
		}
	}
	return nil
}
