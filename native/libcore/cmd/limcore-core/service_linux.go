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
// Unlike on Windows the tunnel may outlive the app: on a Steam Deck switching to Game Mode
// ends the desktop session and the app with it. A connection started with persist isn't
// taken down by the watchdog, and with boot it is saved and started again with the service.

const (
	unitName   = "limcore.service"
	unitPath   = "/etc/systemd/system/" + unitName
	socketDir  = "/run/limcore"
	socketPath = socketDir + "/core.sock"
	// Everything the service keeps: logs, geo files, the saved connection, the allowed users.
	stateRoot = "/var/lib/limcore"

	watchdogTimeout = 20 * time.Second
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
	default:
		return fmt.Errorf("unknown command %q", command)
	}
}

var lastRequest atomic.Int64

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

	onStarted = linuxStarted
	onStopped = linuxStopped
	restoreDNS()

	listener, err := listen()
	if err != nil {
		logf("socket %s: %v", socketPath, err)
		return err
	}
	resumeSaved()
	go watchdog()

	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGTERM, syscall.SIGINT)
	go func() {
		sig := <-signals
		logf("service stopping (%v)", sig)
		_ = listener.Close()
		// A saved connection stays saved: the next start of the service brings it back.
		if libcore.IsRunning() {
			_ = libcore.Stop()
			restoreDNS()
		}
		os.Exit(0)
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

func watchdog() {
	for range time.Tick(5 * time.Second) {
		idle := time.Since(time.Unix(0, lastRequest.Load()))
		if libcore.IsRunning() && !persistent() && idle > watchdogTimeout {
			logf("watchdog: no requests for %s, the app is gone; stopping the tunnel", idle.Round(time.Second))
			stopped()
			_ = libcore.Stop()
		}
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
		if req.Method == "start" {
			requestUID.Store(int64(uid))
			prepareLogs(int(uid))
		}
		resp = handle(req)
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

// The saved connection (start with boot): started again when the service starts.
type savedConnection struct {
	Config   string `json:"config"`
	AssetDir string `json:"assetDir"`
	Meta     string `json:"meta"`
	UID      int64  `json:"uid"`
}

func savedPath() string { return filepath.Join(dataDir(), "connection.json") }

func linuxStarted(req request, config string) {
	if req.Boot {
		data, _ := json.Marshal(savedConnection{Config: config, AssetDir: currentAssetDir, Meta: req.Meta, UID: requestUID.Load()})
		if err := writeFile(savedPath(), data, 0o600); err != nil {
			logf("save the connection: %v", err)
		}
	} else {
		_ = os.Remove(savedPath())
	}
	applyDNS(config)
}

func linuxStopped() {
	_ = os.Remove(savedPath())
	restoreDNS()
}

func resumeSaved() {
	data, err := os.ReadFile(savedPath())
	if err != nil {
		return
	}
	var saved savedConnection
	if err := json.Unmarshal(data, &saved); err != nil || saved.Config == "" {
		_ = os.Remove(savedPath())
		return
	}
	// The network may come up after the service; Xray follows the default route as it changes.
	setupAssets(saved.AssetDir)
	if err := libcore.Start(saved.Config, 0); err != nil {
		logf("resume the saved connection: %v", err)
		return
	}
	requestUID.Store(saved.UID)
	started(request{Meta: saved.Meta, Persist: true, Boot: true}, saved.Config)
	logf("resumed the saved connection")
}

// System DNS. Xray's tun inbound sets addresses and routes on Linux but no DNS; like on
// Windows the tunnel's DNS server is added to the system's (systemd-resolved, per link): name
// lookups then go into the tunnel as well as to the network's own servers, so the core's
// lookups of its servers never wait for the tunnel they make. Without systemd-resolved the
// system's DNS stays as it is.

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

func applyDNS(config string) {
	link, server := tunDNS(config)
	if link == "" {
		return
	}
	tool := resolvectl()
	if tool == "" {
		logf("dns: systemd-resolved isn't running, the system DNS stays as it is")
		return
	}
	for _, args := range [][]string{{"dns", link, server}, {"default-route", link, "yes"}} {
		if out, err := exec.Command(tool, args...).CombinedOutput(); err != nil {
			logf("dns: resolvectl %s: %v %s", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
			return
		}
	}
	_ = exec.Command(tool, "flush-caches").Run()
	dnsState.Lock()
	dnsState.link = link
	dnsState.Unlock()
	logf("dns: %s on %s", server, link)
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
	_ = os.Remove(unitPath)
	_ = exec.Command("systemctl", "daemon-reload").Run()
	if dir != "" && dir != "/" {
		_ = os.RemoveAll(dir)
	}
	// Logs, geo files, the saved connection and the users.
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
