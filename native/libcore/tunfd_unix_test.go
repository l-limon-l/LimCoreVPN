//go:build unix

package libcore

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

// A stopped core's late writes must go nowhere: not into the tunnel, and not into a
// file opened after the app closed its descriptor (the next core's log got packets).
func TestRetiredTunFdDropsLateWrites(t *testing.T) {
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	appFd := int32(w.Fd())
	fd, err := dupTunFd(appFd)
	if err != nil {
		t.Fatal(err)
	}
	if fd == appFd {
		t.Fatal("the core shares the app's descriptor")
	}
	tunFdRetireDelay = time.Hour
	retireTunFd(fd)
	w.Close() // the app closes its descriptor after Libcore.stop

	log, err := os.Create(filepath.Join(t.TempDir(), "error.log"))
	if err != nil {
		t.Fatal(err)
	}
	defer log.Close()
	if int32(log.Fd()) == fd {
		t.Fatal("the retired descriptor's number was reused")
	}
	if _, err := unix.Write(int(fd), []byte("late packet")); err != nil {
		t.Fatalf("late write failed: %v", err)
	}
	if info, _ := log.Stat(); info.Size() != 0 {
		t.Fatalf("late write reached a new file: %d bytes", info.Size())
	}
	_ = r.SetReadDeadline(time.Now().Add(100 * time.Millisecond))
	if n, _ := r.Read(make([]byte, 64)); n > 0 {
		t.Fatalf("late write reached the tunnel: %d bytes", n)
	}
	_ = unix.Close(int(fd))
}
