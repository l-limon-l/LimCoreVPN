//go:build !unix

package libcore

// Only Android passes a VPN descriptor; elsewhere the core gets none.
func dupTunFd(fd int32) (int32, error) { return fd, nil }

func retireTunFd(int32) {}
