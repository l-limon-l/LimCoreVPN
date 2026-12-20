//go:build windows

package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sync/atomic"
	"time"
	"unsafe"

	"github.com/l-limon-l/limcorevpn/native/libcore"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

const (
	serviceName = "LimCoreService"
	pipeName    = `\\.\pipe\limcore`

	// Local SYSTEM and administrators get full access, the interactive user (the one
	// running the app) may read and write; network logons are refused outright.
	pipeSDDL = "D:P(D;;GA;;;NU)(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)"
)

// Files the service runs from; copied into its protected directory by -install.
var serviceFiles = []string{"limcore-core.exe", "wintun.dll", "geoip.dat", "geosite.dat"}

func runCommand(command string, args []string) error {
	switch command {
	case "-service":
		return svc.Run(serviceName, &service{})
	case "-install":
		if len(args) < 1 {
			return errors.New("usage: -install <directory with the core files>")
		}
		return install(args[0])
	case "-uninstall":
		return uninstall()
	case "-restart":
		return restartAfterStop()
	case "-reset":
		return runReset()
	default:
		return fmt.Errorf("unknown command %q", command)
	}
}

// installDir is %ProgramFiles%\LimCore\core: only administrators can change files there,
// so the executable a SYSTEM service runs can't be swapped by an ordinary program.
func installDir() string {
	base := os.Getenv("ProgramFiles")
	if base == "" {
		base = `C:\Program Files`
	}
	return filepath.Join(base, "LimCore", "core")
}

func dataDir() string {
	base := os.Getenv("ProgramData")
	if base == "" {
		base = `C:\ProgramData`
	}
	return filepath.Join(base, "LimCore")
}

type service struct{}

var lastRequest atomic.Int64

// restartRequested ends Execute so that the -restart helper can start the service again.
var restartRequested = make(chan struct{}, 1)

func elevated() bool { return windows.GetCurrentProcessToken().IsElevated() }

func (s *service) Execute(_ []string, requests <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	status <- svc.Status{State: svc.StartPending}
	exe, _ := os.Executable()
	baseAssetDir = filepath.Dir(exe)
	libcore.Setup(baseAssetDir)
	geoRoot = filepath.Join(dataDir(), "geo")
	_ = os.MkdirAll(geoRoot, 0o755)
	serviceMode = true
	serviceLogDir = filepath.Join(dataDir(), "logs")
	_ = os.MkdirAll(serviceLogDir, 0o755)
	openServiceLog(serviceLogDir)
	logf("service started: %s, Xray %s", exe, libcore.XrayVersion())

	go func() {
		if err := servePipe(pipeName); err != nil {
			logf("pipe %s: %v", pipeName, err)
		}
	}()
	startBuild()
	restartForUpdate = func() {
		// A helper outside the service waits for it to stop and starts it again from the new file.
		cmd := exec.Command(exe, "-restart")
		cmd.SysProcAttr = &windows.SysProcAttr{CreationFlags: windows.DETACHED_PROCESS | windows.CREATE_NEW_PROCESS_GROUP, HideWindow: true}
		if err := cmd.Start(); err != nil {
			logf("restart for update: %v", err)
			return
		}
		select {
		case restartRequested <- struct{}{}:
		default:
		}
	}
	go serviceWatchdog(func() time.Time { return time.Unix(0, lastRequest.Load()) }, func() int32 { return 0 })
	status <- svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptShutdown}
	shut := func(why string) (bool, uint32) {
		status <- svc.Status{State: svc.StopPending, WaitHint: 10_000}
		logf("service stopping (%s)", why)
		// An app that is pulsing learns why its connection ends before the pipe goes away.
		now := wallNow()
		pushEvent(eventShutdown, why)
		if why != "restart for update" { // the app asked for that one and waits for the new service
			awaitPulseAfter(now, 2500*time.Millisecond)
		}
		_ = stopCore()
		// The split tunnel driver goes back to its loaded state before anyone may unload it.
		resetSplitTunnel()
		return false, 0
	}
	for {
		select {
		case <-restartRequested:
			return shut("restart for update")
		case req, ok := <-requests:
			if !ok {
				return false, 0
			}
			switch req.Cmd {
			case svc.Interrogate:
				status <- req.CurrentStatus
			case svc.Stop:
				return shut("stopped")
			case svc.Shutdown:
				return shut("system shutdown")
			}
		}
	}
}

// restartAfterStop is the -restart helper: it waits (up to half a minute) for the service to
// stop and starts it again.
func restartAfterStop() error {
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	s, err := m.OpenService(serviceName)
	if err != nil {
		return err
	}
	defer s.Close()
	for deadline := time.Now().Add(30 * time.Second); time.Now().Before(deadline); time.Sleep(250 * time.Millisecond) {
		st, err := s.Query()
		if err != nil {
			return err
		}
		if st.State == svc.Stopped {
			// The process may still hold its files for a moment after reporting Stopped.
			time.Sleep(300 * time.Millisecond)
			return s.Start()
		}
	}
	return errors.New("the service didn't stop")
}

// servePipe answers one request per pipe connection: the app writes a line and reads the
// response line. Every connection is served on its own goroutine.
func servePipe(pipe string) error {
	sd, err := windows.SecurityDescriptorFromString(pipeSDDL)
	if err != nil {
		return err
	}
	sa := &windows.SecurityAttributes{Length: uint32(unsafe.Sizeof(windows.SecurityAttributes{})), SecurityDescriptor: sd}
	name, _ := windows.UTF16PtrFromString(pipe)
	first := true
	for {
		flags := uint32(windows.PIPE_ACCESS_DUPLEX)
		if first {
			// Fails if someone else already made a pipe of this name.
			flags |= windows.FILE_FLAG_FIRST_PIPE_INSTANCE
		}
		h, err := windows.CreateNamedPipe(
			name, flags,
			windows.PIPE_TYPE_BYTE|windows.PIPE_READMODE_BYTE|windows.PIPE_WAIT|windows.PIPE_REJECT_REMOTE_CLIENTS,
			windows.PIPE_UNLIMITED_INSTANCES, 64*1024, 64*1024, 0, sa,
		)
		if err != nil {
			if first {
				return err
			}
			time.Sleep(100 * time.Millisecond)
			continue
		}
		first = false
		if err := windows.ConnectNamedPipe(h, nil); err != nil && !errors.Is(err, windows.ERROR_PIPE_CONNECTED) {
			_ = windows.CloseHandle(h)
			continue
		}
		go serveConnection(h)
	}
}

func serveConnection(h windows.Handle) {
	f := os.NewFile(uintptr(h), "pipe")
	defer func() {
		_ = windows.FlushFileBuffers(h)
		_ = windows.DisconnectNamedPipe(h)
		_ = f.Close()
	}()
	line, err := bufio.NewReaderSize(f, 1<<20).ReadBytes('\n')
	if err != nil && !(errors.Is(err, io.EOF) && len(line) > 0) {
		return
	}
	lastRequest.Store(time.Now().UnixNano())
	var req request
	var resp response
	if err := json.Unmarshal(line, &req); err != nil {
		resp = response{ID: -1, Error: "bad request: " + err.Error()}
		logf("bad request: %v", err)
	} else {
		if req.Method == "killswitch" {
			resp.ID = req.ID
			active, err := windowsLockdown(req.Mode)
			if err != nil {
				resp.Error = err.Error()
			} else {
				resp.Result = map[string]bool{"active": active}
			}
		} else {
			resp = handle(req)
			if req.Method == "start" && resp.Error == "" {
				if err := allowRunningTunnel(req.Config); err != nil {
					_ = stopCore()
					resp = response{ID: req.ID, Error: err.Error()}
				}
			}
		}
		// Stats come every second and delay tests by the dozen: only what changes the state.
		switch {
		case req.Method == "start" || req.Method == "stop":
			if resp.Error != "" {
				logf("%s: %s", req.Method, resp.Error)
			} else {
				logf("%s: ok", req.Method)
			}
		case resp.Error != "" && req.Method != "delay":
			logf("%s: %s", req.Method, resp.Error)
		}
	}
	out, _ := json.Marshal(resp)
	_, _ = f.Write(append(out, '\n'))
}

// install copies the core files from srcDir into installDir and (re)registers the service
// to start with Windows. Needs administrator rights.
func install(srcDir string) (err error) {
	_ = os.MkdirAll(filepath.Join(dataDir(), "logs"), 0o755)
	openServiceLog(filepath.Join(dataDir(), "logs"))
	defer func() {
		if err != nil {
			logf("install from %s failed: %v", srcDir, err)
		} else {
			logf("installed from %s into %s", srcDir, installDir())
		}
	}()
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	if s, err := m.OpenService(serviceName); err == nil {
		stopService(s)
		s.Close()
	}
	dir := installDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	for _, name := range serviceFiles {
		if err := copyFile(filepath.Join(srcDir, name), filepath.Join(dir, name)); err != nil {
			return fmt.Errorf("copy %s: %w", name, err)
		}
	}
	// Helpers, when the build has them: the TUN providers (tunprovider.go).
	// byedpi ("AntiFilter") was dropped in 2026-11; its copy from older versions goes.
	_ = os.Remove(filepath.Join(dir, "ciadpi.exe"))
	for _, name := range []string{"sing-box.exe", "tun2proxy-bin.exe"} {
		if _, err := os.Stat(filepath.Join(srcDir, name)); err != nil {
			continue
		}
		if err := copyFile(filepath.Join(srcDir, name), filepath.Join(dir, name)); err != nil {
			return fmt.Errorf("copy %s: %w", name, err)
		}
	}
	// The split tunnel driver (splittunnel_windows.go): a loaded driver's file can't be replaced, and
	// the same file needn't be, so only a different one is copied and a failure is only logged.
	if src := filepath.Join(srcDir, splitDriverFile); fileExists(src) && !sameFile(src, filepath.Join(dir, splitDriverFile)) {
		if err := copyFile(src, filepath.Join(dir, splitDriverFile)); err != nil {
			logf("copy %s: %v (the loaded driver keeps it; it's replaced after a restart)", splitDriverFile, err)
		}
	}
	exe := filepath.Join(dir, "limcore-core.exe")
	s, err := m.OpenService(serviceName)
	if err == nil {
		cfg, err := s.Config()
		if err != nil {
			s.Close()
			return err
		}
		cfg.BinaryPathName = fmt.Sprintf(`"%s" -service`, exe)
		cfg.StartType = mgr.StartAutomatic
		if err := s.UpdateConfig(cfg); err != nil {
			s.Close()
			return err
		}
	} else {
		s, err = m.CreateService(serviceName, exe, mgr.Config{
			DisplayName: "LimCore Service",
			Description: "Runs LimCore's TUN mode (Xray core, Wintun adapter and routes) for the LimCore app.",
			StartType:   mgr.StartAutomatic,
		}, "-service")
		if err != nil {
			return err
		}
	}
	defer s.Close()
	_ = s.SetRecoveryActions([]mgr.RecoveryAction{
		{Type: mgr.ServiceRestart, Delay: 2 * time.Second},
		{Type: mgr.ServiceRestart, Delay: 5 * time.Second},
		{Type: mgr.ServiceRestart, Delay: 30 * time.Second},
	}, 86400)
	return s.Start()
}

func uninstall() error {
	openServiceLog(filepath.Join(dataDir(), "logs"))
	logf("uninstalling")
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	s, err := m.OpenService(serviceName)
	if err != nil {
		return nil
	}
	stopService(s)
	if _, err := windowsLockdown(0); err != nil {
		s.Close()
		return fmt.Errorf("remove VPN lockdown before uninstalling: %w", err)
	}
	err = s.Delete()
	s.Close()
	// The split tunnel driver holds its file while loaded.
	removeSplitDriverService()
	// Only the service's own copy: the app itself may be installed next to it, in Program Files\LimCore.
	_ = os.RemoveAll(installDir())
	return err
}

func stopService(s *mgr.Service) {
	st, err := s.Control(svc.Stop)
	if err != nil {
		return
	}
	for deadline := time.Now().Add(15 * time.Second); st.State != svc.Stopped && time.Now().Before(deadline); {
		time.Sleep(200 * time.Millisecond)
		if st, err = s.Query(); err != nil {
			return
		}
	}
	// The process may still hold its files for a moment after reporting Stopped.
	time.Sleep(500 * time.Millisecond)
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	tmp := dst + ".new"
	out, err := os.Create(tmp)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}
	return os.Rename(tmp, dst)
}

// winServiceControl: the Windows service manager for -reset (servicereset.go).
type winServiceControl struct {
	m *mgr.Mgr
	s *mgr.Service
}

func systemServiceControl() (serviceControl, error) {
	openServiceLog(filepath.Join(dataDir(), "logs"))
	logf("reset requested")
	m, err := mgr.Connect()
	if err != nil {
		return nil, err
	}
	s, err := m.OpenService(serviceName)
	if err != nil {
		m.Disconnect()
		return nil, err
	}
	return &winServiceControl{m: m, s: s}, nil
}

func (c *winServiceControl) stop() error {
	_, err := c.s.Control(svc.Stop)
	return err
}

func (c *winServiceControl) stopped() (bool, error) {
	st, err := c.s.Query()
	return err == nil && st.State == svc.Stopped, err
}

func (c *winServiceControl) kill() error {
	st, err := c.s.Query()
	if err != nil {
		return err
	}
	if st.ProcessId == 0 {
		return nil
	}
	process, err := windows.OpenProcess(windows.PROCESS_TERMINATE, false, st.ProcessId)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(process)
	return windows.TerminateProcess(process, 1)
}

func (c *winServiceControl) start() error { return c.s.Start() }
