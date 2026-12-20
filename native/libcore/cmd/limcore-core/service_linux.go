//go:build linux && !android

package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
	"golang.org/x/sys/unix"
)

// The Linux service: a systemd unit (limcore.service) running limcore-core -service as root,
// so the app can bring up a TUN (Xray's tun inbound: interface, addresses and routes need
// CAP_NET_ADMIN) without root itself. It answers the same requests as the Windows service,
// one per connection on a unix socket that only root and the users who installed it may use.
//
// The tunnel lives only as long as the app: while connected the app keeps a "hold"
// connection open, and when it closes (the app quit, crashed or was killed, a Steam Deck
// switched to Game Mode and ended the desktop session) the tunnel stops at once. The
// watchdog covers an app that never held (an older version).

const (
	unitName   = "limcore.service"
	unitPath   = "/etc/systemd/system/" + unitName
	socketDir  = "/run/limcore"
	socketPath = socketDir + "/core.sock"
	// Everything the service keeps: logs, geo files, the allowed users.
	stateRoot = "/var/lib/limcore"
)

// Files the service runs from; copied into its own directory by -install.
var serviceFiles = []string{"limcore-core", "geoip.dat", "geosite.dat"}

func dataDir() string { return stateRoot }

func runCommand(command string, args []string) error {
	switch command {
	case "-service":
		return runService()
	case "-install":
		if len(args) < 1 {
			return errors.New("usage: -install <directory with the core files> [uid[,uid…]]")
		}
		uid := ""
		if len(args) > 1 {
			uid = args[1]
		}
		return install(args[0], uid)
	case "-uninstall":
		return uninstall()
	case "-reset":
		return runReset()
	default:
		return fmt.Errorf("unknown command %q", command)
	}
}

var lastRequest atomic.Int64

func elevated() bool { return os.Geteuid() == 0 }

func runService() error {
	if os.Geteuid() != 0 {
		return errors.New("the service runs as root")
	}
	exe, _ := os.Executable()
	baseAssetDir = filepath.Dir(exe)
	useAssets(baseAssetDir)
	geoRoot = filepath.Join(dataDir(), "geo")
	_ = os.MkdirAll(geoRoot, 0o755)
	serviceMode = true
	serviceLogDir = filepath.Join(dataDir(), "logs")
	_ = os.MkdirAll(serviceLogDir, 0o755)
	_ = os.Chmod(serviceLogDir, 0o755)
	openServiceLog(serviceLogDir)
	logf("service started: %s, Xray %s", exe, libcore.XrayVersion())

	prepareStart = func(config string) string { return withLoopGuard(config, localAddresses(config)) }
	onStarted = linuxStarted
	onStopped = linuxStopped
	restoreDNS()

	// Older versions saved a connection to start again with the service; nothing comes back now.
	_ = os.Remove(filepath.Join(dataDir(), "connection.json"))

	listener, err := listen()
	if err != nil {
		logf("socket %s: %v", socketPath, err)
		return err
	}
	startBuild()
	go serviceWatchdog(func() time.Time { return time.Unix(0, lastRequest.Load()) }, holders.Load)

	shut := func(why string, code int) {
		logf("service stopping (%s)", why)
		// An app that is pulsing learns why its connection ends before the socket goes away.
		now := wallNow()
		pushEvent(eventShutdown, why)
		if why != "restart for update" { // the app asked for that one and waits for the new service
			awaitPulseAfter(now, 2500*time.Millisecond)
		}
		_ = listener.Close()
		if libcore.IsRunning() {
			_ = stopCore()
			restoreDNS()
		}
		os.Exit(code)
	}
	// systemd starts it again from the new file (Restart=on-failure).
	restartForUpdate = func() { shut("restart for update", 3) }

	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGTERM, syscall.SIGINT)
	go func() {
		sig := <-signals
		why := "stopped"
		if sig == syscall.SIGINT {
			why = "interrupted"
		}
		shut(why, 0)
	}()

	for {
		conn, err := listener.AcceptUnix()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return nil
			}
			time.Sleep(100 * time.Millisecond)
			continue
		}
		go serveConnection(conn)
	}
}

func listen() (*net.UnixListener, error) {
	if err := os.MkdirAll(socketDir, 0o755); err != nil {
		return nil, err
	}
	_ = os.Remove(socketPath)
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: socketPath, Net: "unix"})
	if err != nil {
		return nil, err
	}
	// Anyone may connect; who may talk is checked per connection (peerAllowed).
	if err := os.Chmod(socketPath, 0o666); err != nil {
		_ = listener.Close()
		return nil, err
	}
	return listener, nil
}

// holders counts the apps holding the tunnel (open hold connections).
var holders atomic.Int32

// hold keeps the connection open until the app on the other end closes it or dies (the kernel
// closes its socket even after SIGKILL); when the last holder is gone the tunnel stops.
func hold(conn *net.UnixConn, id int64) {
	holders.Add(1)
	_ = conn.SetDeadline(time.Time{})
	out, _ := json.Marshal(response{ID: id, Result: struct{}{}})
	_, _ = conn.Write(append(out, '\n'))
	_, _ = io.Copy(io.Discard, conn)
	if holders.Add(-1) == 0 && libcore.IsRunning() {
		logf("the app is gone; stopping the tunnel")
		stopped()
		_ = stopCore()
	}
}

// peer is the user on the other end of a connection.
func peer(conn *net.UnixConn) (uid uint32, ok bool) {
	raw, err := conn.SyscallConn()
	if err != nil {
		return 0, false
	}
	var cred *unix.Ucred
	_ = raw.Control(func(fd uintptr) {
		cred, err = unix.GetsockoptUcred(int(fd), unix.SOL_SOCKET, unix.SO_PEERCRED)
	})
	if err != nil || cred == nil {
		return 0, false
	}
	return cred.Uid, true
}

func usersPath() string { return filepath.Join(dataDir(), "users") }

// allowedUsers are root and the users who installed the service (one uid per line).
func allowedUsers() map[uint32]bool {
	users := map[uint32]bool{0: true}
	data, _ := os.ReadFile(usersPath())
	for _, line := range strings.Split(string(data), "\n") {
		if uid, err := strconv.ParseUint(strings.TrimSpace(line), 10, 32); err == nil {
			users[uint32(uid)] = true
		}
	}
	return users
}

// requestUID is who asked for the request being served (log files are handed to them).
var requestUID atomic.Int64

func serveConnection(conn *net.UnixConn) {
	defer conn.Close()
	uid, ok := peer(conn)
	if !ok || !allowedUsers()[uid] {
		logf("refused a connection from uid %d", uid)
		return
	}
	_ = conn.SetDeadline(time.Now().Add(5 * time.Minute))
	line, err := bufio.NewReaderSize(conn, 1<<20).ReadBytes('\n')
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
		if req.Method == "hold" {
			hold(conn, req.ID)
			return
		}
		if req.Method == "start" {
			requestUID.Store(int64(uid))
			prepareLogs(int(uid))
		}
		if req.Method == "killswitch" {
			resp.ID = req.ID
			result, err := linuxLockdown(req.Mode, req.Config)
			if err != nil {
				resp.Error = err.Error()
			} else {
				resp.Result = map[string]bool{"active": result}
			}
		} else {
			resp = handle(req)
		}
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
	_, _ = conn.Write(append(out, '\n'))
}

// prepareLogs makes Xray's log files belong to the user (Xray creates them readable by root
// only), so the app's log screen can show them.
func prepareLogs(uid int) {
	for _, name := range []string{"xray-error.log", "xray-access.log"} {
		path := filepath.Join(serviceLogDir, name)
		f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
		if err != nil {
			continue
		}
		_ = f.Close()
		_ = os.Chown(path, uid, -1)
	}
}

func linuxStarted(config string) error { return applyDNS(config) }

func linuxStopped() { restoreDNS() }

// Xray's Linux TUN sets routes but no system DNS. Protected mode uses the
// systemd-resolved root routing domain (~.) to prefer the tunnel over ordinary
// physical-link DNS. Endpoint bootstrap uses IP-addressed DoH in libcore.

var dnsState struct {
	sync.Mutex
	link string
}

func tunDNS(config string) (name, server string) {
	var parsed struct {
		Inbounds []struct {
			Protocol string `json:"protocol"`
			Settings struct {
				Name string   `json:"name"`
				DNS  []string `json:"dns"`
			} `json:"settings"`
		} `json:"inbounds"`
	}
	if json.Unmarshal([]byte(config), &parsed) != nil {
		return "", ""
	}
	for _, in := range parsed.Inbounds {
		if in.Protocol != "tun" || in.Settings.Name == "" || len(in.Settings.DNS) == 0 {
			continue
		}
		if ip := net.ParseIP(strings.TrimSpace(in.Settings.DNS[0])); ip != nil {
			return in.Settings.Name, ip.String()
		}
	}
	return "", ""
}

func resolvectl() string {
	if _, err := os.Stat("/run/systemd/resolve"); err != nil {
		return ""
	}
	path, err := exec.LookPath("resolvectl")
	if err != nil {
		return ""
	}
	return path
}

func applyDNS(config string) error {
	return configureDNS(config, resolvectl(), func(args ...string) ([]byte, error) {
		return exec.Command(args[0], args[1:]...).CombinedOutput()
	})
}

func configureDNS(config, tool string, run func(...string) ([]byte, error)) error {
	link, server := tunDNS(config)
	if link == "" {
		return nil
	}
	var policy struct {
		Protected bool `json:"limcoreDnsThroughVpn"`
	}
	_ = json.Unmarshal([]byte(config), &policy)
	if tool == "" {
		if policy.Protected {
			return fmt.Errorf("DNS through VPN requires systemd-resolved and resolvectl for the Linux Xray TUN")
		}
		logf("dns: systemd-resolved isn't running, the system DNS stays as it is")
		return nil
	}
	// Remember the link before changing it, so a partially failed setup is reverted.
	dnsState.Lock()
	dnsState.link = link
	dnsState.Unlock()
	for _, args := range dnsCommands(link, server, policy.Protected) {
		if out, err := run(append([]string{tool}, args...)...); err != nil {
			if policy.Protected {
				return fmt.Errorf("DNS through VPN: resolvectl %s: %w %s", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
			}
			logf("dns: resolvectl %s: %v %s", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
			return nil
		}
	}
	_, _ = run(tool, "flush-caches")
	logf("dns: %s on %s", server, link)
	return nil
}

func dnsCommands(link, server string, protected bool) [][]string {
	commands := [][]string{{"dns", link, server}, {"default-route", link, "yes"}}
	if protected {
		commands = append(commands, []string{"domain", link, "~."})
	}
	return commands
}

func restoreDNS() {
	dnsState.Lock()
	link := dnsState.link
	dnsState.link = ""
	dnsState.Unlock()
	if link == "" {
		return
	}
	// The link is gone with the tunnel, and its DNS with it; revert covers a link left behind.
	if tool := resolvectl(); tool != "" {
		_ = exec.Command(tool, "revert", link).Run()
		_ = exec.Command(tool, "flush-caches").Run()
	}
}

// Installing.

// installDir picks where the service's copy of the core lives: a root-owned folder an ordinary
// program can't change. SteamOS replaces /usr and /opt with each update, so there it is under
// /var/lib, which updates keep, as they keep /etc/systemd/system.
func installDir() string {
	if osRelease("ID") == "steamos" {
		return filepath.Join(stateRoot, "bin")
	}
	for _, dir := range []string{"/usr/local/lib/limcore", "/opt/limcore"} {
		if writable(dir) {
			return dir
		}
	}
	return filepath.Join(stateRoot, "bin")
}

func writable(dir string) bool {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return false
	}
	probe := filepath.Join(dir, ".probe")
	if err := os.WriteFile(probe, nil, 0o600); err != nil {
		return false
	}
	_ = os.Remove(probe)
	return true
}

func osRelease(key string) string {
	for _, path := range []string{"/etc/os-release", "/usr/lib/os-release"} {
		data, err := os.ReadFile(path)
		if err != nil {
			continue
		}
		for _, line := range strings.Split(string(data), "\n") {
			if v, ok := strings.CutPrefix(strings.TrimSpace(line), key+"="); ok {
				return strings.Trim(v, `"'`)
			}
		}
	}
	return ""
}

// installedDir is the folder the unit runs the core from, or "".
func installedDir() string {
	data, err := os.ReadFile(unitPath)
	if err != nil {
		return ""
	}
	for _, line := range strings.Split(string(data), "\n") {
		if v, ok := strings.CutPrefix(strings.TrimSpace(line), "ExecStart="); ok {
			return filepath.Dir(strings.Fields(v)[0])
		}
	}
	return ""
}

func unit(exe string) string {
	return `[Unit]
Description=LimCore Service (TUN mode of the LimCore app)
After=network.target

[Service]
Type=simple
ExecStart=` + exe + ` -service
Restart=on-failure
RestartSec=2
NoNewPrivileges=yes
ProtectHome=yes
PrivateTmp=yes

[Install]
WantedBy=multi-user.target
`
}

// install copies the core files from srcDir into installDir, allows uid (or the user pkexec /
// sudo ran this for; a .deb or .rpm names several, "1000,1001") to use the service, writes the
// unit and (re)starts it. Needs root.
func install(srcDir, uid string) (err error) {
	if os.Geteuid() != 0 {
		return errors.New("installing the service needs root")
	}
	_ = os.MkdirAll(filepath.Join(dataDir(), "logs"), 0o755)
	openServiceLog(filepath.Join(dataDir(), "logs"))
	dir := installDir()
	defer func() {
		if err != nil {
			logf("install from %s failed: %v", srcDir, err)
		} else {
			logf("installed from %s into %s", srcDir, dir)
		}
	}()
	if uid == "" {
		uid = os.Getenv("PKEXEC_UID")
	}
	if uid == "" {
		uid = os.Getenv("SUDO_UID")
	}
	var uids []uint32
	for _, part := range strings.Split(uid, ",") {
		n, err := strconv.ParseUint(strings.TrimSpace(part), 10, 32)
		if err != nil {
			return errors.New("no user to allow (run through pkexec or sudo, or name the uid)")
		}
		uids = append(uids, uint32(n))
	}

	_ = exec.Command("systemctl", "stop", unitName).Run()
	if old := installedDir(); old != "" && old != dir {
		_ = os.RemoveAll(old)
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	_ = os.Chmod(dir, 0o755)
	for _, name := range serviceFiles {
		mode := os.FileMode(0o644)
		if name == "limcore-core" {
			mode = 0o755
		}
		if err := copyFile(filepath.Join(srcDir, name), filepath.Join(dir, name), mode); err != nil {
			return fmt.Errorf("copy %s: %w", name, err)
		}
	}
	// Helpers, when the build has them: the TUN providers (tunprovider.go).
	// byedpi ("AntiFilter") was dropped in 2026-11; its copy from older versions goes.
	_ = os.Remove(filepath.Join(dir, "ciadpi"))
	for _, name := range []string{"sing-box", "tun2proxy-bin"} {
		if _, err := os.Stat(filepath.Join(srcDir, name)); err != nil {
			continue
		}
		if err := copyFile(filepath.Join(srcDir, name), filepath.Join(dir, name), 0o755); err != nil {
			return fmt.Errorf("copy %s: %w", name, err)
		}
	}
	exe := filepath.Join(dir, "limcore-core")
	// SELinux (Fedora, Bazzite) runs only programs labelled as such from a unit.
	if _, err := os.Stat("/sys/fs/selinux/enforce"); err == nil {
		_ = exec.Command("chcon", "-t", "bin_t", exe).Run()
	}

	users := allowedUsers()
	for _, n := range uids {
		users[n] = true
	}
	var lines []string
	for u := range users {
		if u != 0 {
			lines = append(lines, strconv.FormatUint(uint64(u), 10))
		}
	}
	if err := writeFile(usersPath(), []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		return err
	}
	if err := writeFile(unitPath, []byte(unit(exe)), 0o644); err != nil {
		return err
	}
	for _, args := range [][]string{{"daemon-reload"}, {"enable", unitName}, {"restart", unitName}} {
		if out, err := exec.Command("systemctl", args...).CombinedOutput(); err != nil {
			return fmt.Errorf("systemctl %s: %v %s", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
		}
	}
	return nil
}

func uninstall() error {
	if os.Geteuid() != 0 {
		return errors.New("removing the service needs root")
	}
	openServiceLog(filepath.Join(dataDir(), "logs"))
	logf("uninstalling")
	dir := installedDir()
	_ = exec.Command("systemctl", "disable", "--now", unitName).Run()
	if _, err := linuxLockdown(0, ""); err != nil {
		return fmt.Errorf("remove VPN lockdown before uninstalling: %w", err)
	}
	_ = os.Remove(unitPath)
	_ = exec.Command("systemctl", "daemon-reload").Run()
	if dir != "" && dir != "/" {
		_ = os.RemoveAll(dir)
	}
	// Logs, geo files and the users.
	return os.RemoveAll(stateRoot)
}

func copyFile(src, dst string, mode os.FileMode) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	tmp := dst + ".new"
	out, err := os.OpenFile(tmp, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, mode)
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
	_ = os.Chmod(tmp, mode)
	_ = os.Chown(tmp, 0, 0)
	return os.Rename(tmp, dst)
}

func writeFile(path string, data []byte, mode os.FileMode) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	tmp := path + ".new"
	if err := os.WriteFile(tmp, data, mode); err != nil {
		return err
	}
	_ = os.Chmod(tmp, mode)
	return os.Rename(tmp, path)
}

// systemdControl: systemd for -reset (servicereset.go).
type systemdControl struct{}

func systemServiceControl() (serviceControl, error) {
	if os.Geteuid() != 0 {
		return nil, errors.New("resetting the service needs root")
	}
	openServiceLog(filepath.Join(dataDir(), "logs"))
	logf("reset requested")
	return systemdControl{}, nil
}

func (systemdControl) stop() error { return exec.Command("systemctl", "stop", "--no-block", unitName).Run() }

func (systemdControl) stopped() (bool, error) {
	out, _ := exec.Command("systemctl", "is-active", unitName).Output()
	state := strings.TrimSpace(string(out))
	return state != "active" && state != "deactivating" && state != "activating", nil
}

func (systemdControl) kill() error {
	return exec.Command("systemctl", "kill", "--signal=SIGKILL", unitName).Run()
}

func (systemdControl) start() error { return exec.Command("systemctl", "start", unitName).Run() }
