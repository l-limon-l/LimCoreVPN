//go:build unix

package libcore

import (
	"time"

	"golang.org/x/sys/unix"
)

// tunFdRetireDelay is how long a stopped core's descriptor stays pointed at /dev/null
// before its number is freed. Xray's UDP responses go to gVisor's WriteRawPacket, which
// still reaches the descriptor after the instance is closed (gVisor's Stack.Close keeps
// the NIC), until those connections time out (policy connIdle, 300 s by default).
var tunFdRetireDelay = 10 * time.Minute

// dupTunFd gives a core its own copy of the VPN interface's descriptor. The app closes
// its descriptor as soon as the core stops; packets late goroutines of that core write
// must not land in whatever file reuses the number (the next core's log did).
func dupTunFd(fd int32) (int32, error) {
	if fd <= 0 {
		return fd, nil
	}
	d, err := unix.FcntlInt(uintptr(fd), unix.F_DUPFD_CLOEXEC, 0)
	if err != nil {
		return -1, err
	}
	return int32(d), nil
}

// retireTunFd points a stopped core's copy at /dev/null, so late writes are dropped and
// the number stays taken, and closes it later.
func retireTunFd(fd int32) {
	if fd <= 0 {
		return
	}
	null, err := unix.Open("/dev/null", unix.O_RDWR|unix.O_CLOEXEC, 0)
	if err != nil {
		_ = unix.Close(int(fd))
		return
	}
	err = unix.Dup3(null, int(fd), unix.O_CLOEXEC)
	_ = unix.Close(null)
	if err != nil {
		_ = unix.Close(int(fd))
		return
	}
	time.AfterFunc(tunFdRetireDelay, func() { _ = unix.Close(int(fd)) })
}
