package main

import (
	"sort"
	"testing"
)

func TestSplitOnlyPlan(t *testing.T) {
	discord := `C:\Users\u\AppData\Local\Discord\app-1.0.9270\Discord.exe`
	sel := newSplitSelection([]string{
		"C:/Users/u/AppData/Local/Discord/app-1.0.9270/Discord.exe", // as the app stores paths
		"claude.exe", // by name
	}, []string{`C:\Windows`, `C:\Program Files\LimCore`})
	nt := func(p string) string { return `\Device\HarddiskVolume3` + p[2:] }
	img := func(pid, parent uint32, created int64, path string) runningImage {
		return runningImage{pid: pid, parent: parent, created: created, win32: path, nt: nt(path)}
	}
	images := []runningImage{
		img(1, 0, 1, `C:\Windows\explorer.exe`),
		img(2, 1, 2, `C:\Users\u\AppData\Local\Discord\Update.exe`),
		img(3, 2, 3, discord),
		img(4, 3, 4, `C:\Users\u\AppData\Local\Discord\app-1.0.9270\crashpad.exe`),
		img(5, 1, 5, `C:\Program Files (x86)\Steam\steam.exe`),
		img(6, 1, 6, `D:\Launchers\Epic\EpicGamesLauncher.exe`),
		img(7, 6, 7, `C:\Program Files\Epic Games\GTAVEnhanced\GTA5_Enhanced.exe`),
		img(8, 1, 8, `C:\Program Files\LimCore\LimCore.exe`),
		img(9, 1, 9, `D:\Tools\helper.exe`),
		img(10, 9, 10, `D:\Tools\Claude\claude.exe`),       // selected by name: its parent is protected
		img(11, 99, 11, `C:\Windows\System32\svchost.exe`), // no parent known
		img(12, 13, 5, `D:\Old\recycled-parent.exe`),       // parent id reused by a younger process
		img(13, 1, 20, `D:\Young\young.exe`),
		{pid: 14, parent: 1, created: 14}, // a protected process: no path
	}
	known := map[string]string{
		`d:\games\other\other.exe`:                    `\Device\HarddiskVolume4\Games\Other\other.exe`,
		`c:\users\u\appdata\local\discord\update.exe`: nt(`C:\Users\u\AppData\Local\Discord\Update.exe`),
	}
	protected := map[string]bool{}
	got := planSplitOnly(images, sel, known, protected)
	var keys []string
	for k := range got {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	want := []string{
		`c:\program files (x86)\steam\steam.exe`,
		`c:\program files\epic games\gtavenhanced\gta5_enhanced.exe`,
		`d:\games\other\other.exe`,
		`d:\launchers\epic\epicgameslauncher.exe`,
		`d:\old\recycled-parent.exe`,
		`d:\young\young.exe`,
	}
	if len(keys) != len(want) {
		t.Fatalf("listed %q, want %q", keys, want)
	}
	for i := range want {
		if keys[i] != want[i] {
			t.Fatalf("listed %q, want %q", keys, want)
		}
	}
	if got[`c:\program files\epic games\gtavenhanced\gta5_enhanced.exe`] != `\Device\HarddiskVolume3\Program Files\Epic Games\GTAVEnhanced\GTA5_Enhanced.exe` {
		t.Errorf("NT path kept as the driver sees it: %q", got[`c:\program files\epic games\gtavenhanced\gta5_enhanced.exe`])
	}
	if !protected[`d:\tools\helper.exe`] || !protected[`c:\users\u\appdata\local\discord\update.exe`] {
		t.Errorf("ancestors of selected processes are protected: %v", protected)
	}
	if _, ok := known[`c:\users\u\appdata\local\discord\update.exe`]; ok {
		t.Error("a protected ancestor is forgotten")
	}
	// Protection outlives the process: listed programs never include it again in this session.
	again := planSplitOnly([]runningImage{img(20, 1, 30, `D:\Tools\helper.exe`)}, sel, known, protected)
	if _, ok := again[`d:\tools\helper.exe`]; ok {
		t.Error("a protected program came back")
	}
}

func TestSplitSelectionKept(t *testing.T) {
	sel := newSplitSelection([]string{`C:\Program Files\App\app.exe`, `D:\a.exe`}, []string{`C:\Windows\`})
	for path, want := range map[string]bool{
		`c:\program files\app\app.exe`:     true,  // selected
		`c:\program files\app\updater.exe`: true,  // its folder
		`c:\program files\app\res\svc.exe`: true,  // and everything in it
		`c:\program files\other.exe`:       true,  // the folder above
		`c:\program files\other\other.exe`: false, // not the whole tree above
		`d:\b.exe`:                         false, // a selected program at a volume root protects no folder
		`e:\elsewhere\app.exe`:             true,  // a selected program's name, wherever it moved
		`c:\windows\system32\svchost.exe`:  true,
		`c:\windowsapps\x.exe`:             false,
	} {
		if got := sel.kept(path); got != want {
			t.Errorf("kept(%s) = %v, want %v", path, got, want)
		}
	}
}
