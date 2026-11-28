//go:build windows

package main

// "Proxy only for the selected apps" in TUN through the split tunnel driver. The driver can only take
// programs out of the tunnel (by exact image path), so here every other program seen running is
// listed: games, launchers and the rest never enter the tunnel, and their UDP leaves from the physical
// adapter with its own ports, as without the VPN. In the tunnel Xray re-sent it from ports of its own,
// one per peer, and dropped the idle ones: GTA Online's peer-to-peer sessions fell apart every few
// minutes although only Discord was meant to use the VPN.
//
// The driver's rules (mullvad/win-split-tunnel: ioctl.cpp UpdateTargetSplitSetting and
// PropagateApplyTargetSettings, procmgmt.cpp EvaluateSplitting): a process is split when its image is
// listed or any ancestor of it is split, and a new list re-evaluates every running process. So never
// listed are programs under %SystemRoot% (explorer, svchost and services start the selected apps),
// LimCore itself, programs in a selected program's folder or the folder above it (Discord's
// Update.exe starts Discord.exe), every running ancestor of a selected process and every descendant
// of one. What isn't listed enters the tunnel, where Xray's process rules decide as before.
//
// A program started after the last scan stays in the tunnel until the next one (a second), unless its
// parent is listed: then it is split from its start (a game started by its launcher). Listed programs
// are remembered in %ProgramData%\LimCore\split-only.txt, so the next connection lists them before
// they start.

import (
	"bufio"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	splitOnlyScan     = time.Second
	splitOnlyRemember = 2000
	processNameWin32  = 0
)

var splitOnly struct {
	quit      chan struct{}
	selection splitSelection
	listed    []string          // the NT paths the driver has now, sorted
	known     map[string]string // lower Win32 path -> NT path of every program listed so far
	protected map[string]bool   // lower Win32 paths of the selected processes' ancestors
	tunnel    string
}

// splitSelection is the per-app list of "proxy only for the selected apps".
type splitSelection struct {
	paths map[string]bool // lower Win32 paths
	names map[string]bool // lower file names (entries without a folder)
	dirs  map[string]bool // lower folders (with a trailing \) whose own programs are never listed
	never []string        // lower prefixes never listed: %SystemRoot%, LimCore's folder, the selected programs' folders
}

type runningImage struct {
	pid, parent uint32
	created     int64
	win32, nt   string
}

func newSplitSelection(entries []string, never []string) splitSelection {
	s := splitSelection{paths: map[string]bool{}, names: map[string]bool{}, dirs: map[string]bool{}}
	for _, e := range entries {
		e = filepath.FromSlash(strings.TrimSpace(e))
		if e == "" {
			continue
		}
		if !strings.Contains(e, `\`) {
			s.names[strings.ToLower(e)] = true
			continue
		}
		if !filepath.IsAbs(e) {
			continue
		}
		lower := strings.ToLower(filepath.Clean(e))
		s.paths[lower] = true
		// Its name too: an update moves Discord.exe to app-<new version>\, and a selected program
		// sent around the tunnel is worse than another program of the same name kept in it.
		s.names[filepath.Base(lower)] = true
		dir := filepath.Dir(lower)
		if isVolumeRoot(dir) {
			continue
		}
		// The selected program's folder with everything in it (Discord's modules\…\DiscordSystemHelper.exe,
		// Claude's resources\cowork-svc.exe), the folder above only by itself.
		s.never = append(s.never, withSlash(dir))
		if parent := filepath.Dir(dir); parent != dir && !isVolumeRoot(parent) {
			s.dirs[withSlash(parent)] = true
		}
	}
	for _, n := range never {
		if n = strings.TrimSpace(n); n != "" {
			s.never = append(s.never, withSlash(strings.ToLower(filepath.Clean(n))))
		}
	}
	return s
}

func withSlash(dir string) string {
	if strings.HasSuffix(dir, `\`) {
		return dir
	}
	return dir + `\`
}

func isVolumeRoot(dir string) bool { return len(strings.TrimRight(dir, `\`)) <= 2 }

func (s splitSelection) selected(lowerWin32 string) bool {
	return s.paths[lowerWin32] || s.names[strings.ToLower(filepath.Base(lowerWin32))]
}

// kept: a program that never goes around the tunnel by its own path.
func (s splitSelection) kept(lowerWin32 string) bool {
	if s.selected(lowerWin32) || s.dirs[withSlash(filepath.Dir(lowerWin32))] {
		return true
	}
	for _, prefix := range s.never {
		if strings.HasPrefix(lowerWin32, prefix) {
			return true
		}
	}
	return false
}

// planSplitOnly: the programs to list (lower Win32 path -> NT path) for these running ones. It adds
// the ancestors of selected processes to [protected] and drops them from [known].
func planSplitOnly(images []runningImage, s splitSelection, known map[string]string, protected map[string]bool) map[string]string {
	byPid := make(map[uint32]*runningImage, len(images))
	for i := range images {
		byPid[images[i].pid] = &images[i]
	}
	// parent: the process's parent, unless the id was recycled (a "parent" younger than the child).
	parent := func(p *runningImage) *runningImage {
		q := byPid[p.parent]
		if q == nil || q == p || q.created > p.created {
			return nil
		}
		return q
	}
	nearSelected := map[uint32]bool{} // descendants of a selected process
	for i := range images {
		p := &images[i]
		if p.win32 == "" || !s.selected(strings.ToLower(p.win32)) {
			continue
		}
		for q, n := parent(p), 0; q != nil && n < 64; q, n = parent(q), n+1 {
			if q.win32 != "" {
				lower := strings.ToLower(q.win32)
				protected[lower] = true
				delete(known, lower)
			}
		}
	}
	for i := range images {
		p := &images[i]
		for q, n := parent(p), 0; q != nil && n < 64; q, n = parent(q), n+1 {
			if q.win32 != "" && s.selected(strings.ToLower(q.win32)) {
				nearSelected[p.pid] = true
				if p.win32 != "" {
					delete(known, strings.ToLower(p.win32))
				}
				break
			}
		}
	}
	list := map[string]string{}
	add := func(lower, nt string) {
		if nt != "" && !protected[lower] && !s.kept(lower) {
			list[lower] = nt
		}
	}
	for lower, nt := range known {
		add(lower, nt)
	}
	for i := range images {
		p := &images[i]
		if p.win32 == "" || nearSelected[p.pid] {
			continue
		}
		add(strings.ToLower(p.win32), p.nt)
	}
	return list
}

// engageSplitTunnelOnly sends every program but the [entries] (full paths or file names) around
// [tunnel], and keeps doing so for programs that start later.
func engageSplitTunnelOnly(entries []string, tunnel string) error {
	split.Lock()
	defer split.Unlock()
	stopSplitOnlyLocked()
	if err := openSplitDriverLocked(); err != nil {
		return err
	}
	var never []string
	if root := os.Getenv("SystemRoot"); root != "" {
		never = append(never, root)
	} else {
		never = append(never, `C:\Windows`)
	}
	if self, err := os.Executable(); err == nil {
		// The core lives in <LimCore>\core: LimCore's own programs stay in the tunnel's rules.
		never = append(never, filepath.Dir(filepath.Dir(self)))
	}
	splitOnly.selection = newSplitSelection(entries, never)
	splitOnly.known = loadSplitOnly()
	splitOnly.protected = map[string]bool{}
	splitOnly.listed = nil
	splitOnly.tunnel = tunnel
	if err := refreshSplitOnlyLocked(); err != nil {
		return err
	}
	quit := make(chan struct{})
	splitOnly.quit = quit
	go func() {
		ticker := time.NewTicker(splitOnlyScan)
		defer ticker.Stop()
		for {
			select {
			case <-quit:
				return
			case <-ticker.C:
			}
			split.Lock()
			if splitOnly.quit == quit {
				if err := refreshSplitOnlyLocked(); err != nil {
					logf("%v", err)
				}
			}
			split.Unlock()
		}
	}()
	return nil
}

func stopSplitOnlyLocked() {
	if splitOnly.quit != nil {
		close(splitOnly.quit)
		splitOnly.quit = nil
	}
	splitOnly.listed = nil
}

// refreshSplitOnlyLocked lists the programs running now (and those listed before) with the driver.
func refreshSplitOnlyLocked() error {
	list := planSplitOnly(runningImages(), splitOnly.selection, splitOnly.known, splitOnly.protected)
	paths := make([]string, 0, len(list))
	var added []string
	grew := false
	for lower, nt := range list {
		paths = append(paths, nt)
		if _, ok := splitOnly.known[lower]; !ok && len(splitOnly.known) < splitOnlyRemember {
			splitOnly.known[lower] = nt
			grew = true
			added = append(added, filepath.Base(lower))
		}
	}
	sort.Strings(paths)
	if equalStrings(paths, splitOnly.listed) {
		return nil
	}
	first := splitOnly.listed == nil
	if err := applySplitListLocked(paths, splitOnly.tunnel); err != nil {
		return err
	}
	splitOnly.listed = paths
	if grew {
		saveSplitOnly(splitOnly.known)
	}
	switch {
	case first:
		logf("split tunnel: only the selected programs use %s; %d other program(s) go around it", splitOnly.tunnel, len(paths))
	case len(added) > 0:
		sort.Strings(added)
		if len(added) > 5 {
			added = append(added[:5], "…")
		}
		logf("split tunnel: %d program(s) go around the tunnel, new: %s", len(paths), strings.Join(added, ", "))
	}
	return nil
}

func equalStrings(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// runningImages: every process this service can open, with its parent, start time and both forms
// of its image path (NT, as the driver matches, and Win32).
func runningImages() []runningImage {
	snapshot, err := windows.CreateToolhelp32Snapshot(windows.TH32CS_SNAPPROCESS, 0)
	if err != nil {
		return nil
	}
	defer windows.CloseHandle(snapshot)
	self := uint32(os.Getpid())
	var images []runningImage
	var entry windows.ProcessEntry32
	entry.Size = uint32(unsafe.Sizeof(entry))
	name := make([]uint16, windows.MAX_LONG_PATH)
	for err = windows.Process32First(snapshot, &entry); err == nil; err = windows.Process32Next(snapshot, &entry) {
		if entry.ProcessID == 0 || entry.ProcessID == 4 || entry.ProcessID == self {
			continue
		}
		h, oerr := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, entry.ProcessID)
		if oerr != nil {
			continue
		}
		p := runningImage{pid: entry.ProcessID, parent: entry.ParentProcessID}
		var creation, exit, kernel, user windows.Filetime
		if windows.GetProcessTimes(h, &creation, &exit, &kernel, &user) == nil {
			p.created = creation.Nanoseconds()
		}
		size := uint32(len(name))
		if windows.QueryFullProcessImageName(h, processNameWin32, &name[0], &size) == nil {
			p.win32 = windows.UTF16ToString(name[:size])
		}
		size = uint32(len(name))
		if windows.QueryFullProcessImageName(h, processNameNative, &name[0], &size) == nil {
			p.nt = windows.UTF16ToString(name[:size])
		}
		_ = windows.CloseHandle(h)
		images = append(images, p)
	}
	return images
}

func splitOnlyFile() string {
	base := os.Getenv("ProgramData")
	if base == "" {
		base = `C:\ProgramData`
	}
	return filepath.Join(base, "LimCore", "split-only.txt")
}

// loadSplitOnly: the programs listed before ("Win32 path<TAB>NT path" lines) that still exist.
func loadSplitOnly() map[string]string {
	known := map[string]string{}
	f, err := os.Open(splitOnlyFile())
	if err != nil {
		return known
	}
	defer f.Close()
	scanner := bufio.NewScanner(f)
	for scanner.Scan() && len(known) < splitOnlyRemember {
		win32, nt, ok := strings.Cut(scanner.Text(), "\t")
		if !ok || !filepath.IsAbs(win32) || !strings.HasPrefix(nt, `\`) || !fileExists(win32) {
			continue
		}
		known[strings.ToLower(win32)] = nt
	}
	return known
}

func saveSplitOnly(known map[string]string) {
	lines := make([]string, 0, len(known))
	for win32, nt := range known {
		lines = append(lines, win32+"\t"+nt)
	}
	sort.Strings(lines)
	path := splitOnlyFile()
	_ = os.MkdirAll(filepath.Dir(path), 0o755)
	temp := path + ".tmp"
	if err := os.WriteFile(temp, []byte(strings.Join(lines, "\n")+"\n"), 0o644); err != nil {
		logf("split tunnel: remember programs: %v", err)
		return
	}
	if err := os.Rename(temp, path); err != nil {
		logf("split tunnel: remember programs: %v", err)
	}
}
