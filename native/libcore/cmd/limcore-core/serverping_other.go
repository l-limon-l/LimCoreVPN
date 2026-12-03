//go:build !windows

package main

import (
	"context"
	"errors"
	"math/rand/v2"
	"net"
	"os"
	"syscall"
	"time"

	"github.com/xtls/xray-core/transport/internet"
	"golang.org/x/net/icmp"
	"golang.org/x/net/ipv4"
)

// icmpEcho: as root (the service, the only one that runs a tun) a raw socket with the
// controllers Xray's tun registered, which bind it to the physical interface; otherwise the
// unprivileged ICMP socket (net.ipv4.ping_group_range), where no tun of ours is in the way.
func icmpEcho(ip net.IP, timeoutMs int32) (int64, error) {
	var conn net.PacketConn
	var target net.Addr
	var err error
	if os.Geteuid() == 0 {
		config := net.ListenConfig{Control: func(network, address string, c syscall.RawConn) error {
			internet.ControllersLock.Lock()
			controllers := append([]func(string, string, syscall.RawConn) error(nil), internet.Controllers...)
			internet.ControllersLock.Unlock()
			for _, control := range controllers {
				_ = control(network, address, c)
			}
			return nil
		}}
		conn, err = config.ListenPacket(context.Background(), "ip4:icmp", "0.0.0.0")
		target = &net.IPAddr{IP: ip}
	} else {
		conn, err = icmp.ListenPacket("udp4", "0.0.0.0")
		target = &net.UDPAddr{IP: ip}
	}
	if err != nil {
		return -1, err
	}
	defer conn.Close()
	seq := rand.IntN(0xffff)
	id := os.Getpid() & 0xffff
	message := icmp.Message{Type: ipv4.ICMPTypeEcho, Body: &icmp.Echo{ID: id, Seq: seq, Data: []byte("limcore ping")}}
	packet, err := message.Marshal(nil)
	if err != nil {
		return -1, err
	}
	deadline := time.Now().Add(time.Duration(timeoutMs) * time.Millisecond)
	_ = conn.SetDeadline(deadline)
	start := time.Now()
	if _, err := conn.WriteTo(packet, target); err != nil {
		return -1, err
	}
	buffer := make([]byte, 1500)
	for {
		n, from, err := conn.ReadFrom(buffer)
		if err != nil {
			if errors.Is(err, os.ErrDeadlineExceeded) {
				return -1, errors.New("timed out")
			}
			return -1, err
		}
		if !sameHost(from, ip) {
			continue
		}
		reply, err := icmp.ParseMessage(1, buffer[:n])
		if err != nil || reply.Type != ipv4.ICMPTypeEchoReply {
			continue
		}
		// The unprivileged socket's id is the kernel's: the sequence tells our reply apart.
		if echo, ok := reply.Body.(*icmp.Echo); ok && echo.Seq == seq {
			return max(1, time.Since(start).Milliseconds()), nil
		}
	}
}

func sameHost(addr net.Addr, ip net.IP) bool {
	switch a := addr.(type) {
	case *net.IPAddr:
		return a.IP.Equal(ip)
	case *net.UDPAddr:
		return a.IP.Equal(ip)
	}
	return false
}
