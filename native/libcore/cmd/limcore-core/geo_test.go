package main

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

// geoList is a geo file with these codes: entries in field 1, each with its code in field 1
// and one empty rule in field 2.
func geoList(codes ...string) []byte {
	var out []byte
	for _, code := range codes {
		entry := append([]byte{0x0a, byte(len(code))}, code...)
		entry = append(entry, 0x12, 0x00)
		out = append(out, 0x0a, byte(len(entry)))
		out = append(out, entry...)
	}
	return out
}

func TestDownloadGeoFetchesAndFillsFromBundled(t *testing.T) {
	base := t.TempDir()
	if err := os.WriteFile(filepath.Join(base, "geosite.dat"), []byte("bundled-site"), 0o644); err != nil {
		t.Fatal(err)
	}
	var agent string
	profileIP := geoList("RU", "PRIVATE")
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		agent = r.Header.Get("User-Agent")
		_, _ = w.Write(profileIP)
	}))
	defer server.Close()

	dir := filepath.Join(t.TempDir(), "p1")
	result, err := downloadGeo(request{ProfileID: "p1", GeoipURL: server.URL, UserAgent: "UA", Dir: dir, AssetDir: base})
	if err != nil {
		t.Fatal(err)
	}
	if result["dir"] != dir || agent != "UA" {
		t.Fatalf("dir %q, user agent %q", result["dir"], agent)
	}
	ip, _ := os.ReadFile(filepath.Join(dir, "geoip.dat"))
	site, _ := os.ReadFile(filepath.Join(dir, "geosite.dat"))
	if string(ip) != string(profileIP) || string(site) != "bundled-site" {
		t.Fatalf("geoip %q, geosite %q", ip, site)
	}
}

func TestDownloadGeoKeepsTheOldFileWhenTheNewOneIsDamaged(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("<html>blocked</html>"))
	}))
	defer server.Close()
	dir := t.TempDir()
	old := geoList("CN")
	if err := os.WriteFile(filepath.Join(dir, "geoip.dat"), old, 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := downloadGeo(request{ProfileID: "p2", GeoipURL: server.URL, Dir: dir, AssetDir: t.TempDir()}); err == nil {
		t.Fatal("a page that isn't a geo file was accepted")
	}
	kept, _ := os.ReadFile(filepath.Join(dir, "geoip.dat"))
	if string(kept) != string(old) {
		t.Fatalf("the old file was replaced: %q", kept)
	}
}

func TestValidGeoFile(t *testing.T) {
	dir := t.TempDir()
	for name, data := range map[string][]byte{"good": geoList("RU", "CATEGORY-ADS-ALL"), "truncated": geoList("RU")[:4], "empty": {}, "text": []byte("hello world")} {
		path := filepath.Join(dir, name)
		if err := os.WriteFile(path, data, 0o644); err != nil {
			t.Fatal(err)
		}
		if err := validGeoFile(path); (err == nil) != (name == "good") {
			t.Fatalf("%s: %v", name, err)
		}
	}
}

func TestDownloadGeoRefusesBadInput(t *testing.T) {
	if _, err := downloadGeo(request{ProfileID: "../x", Dir: t.TempDir(), AssetDir: t.TempDir()}); err == nil {
		t.Fatal("a path as the profile id was accepted")
	}
	if _, err := downloadGeo(request{ProfileID: "p", GeoipURL: "file:///etc/passwd", Dir: t.TempDir(), AssetDir: t.TempDir()}); err == nil {
		t.Fatal("a file: URL was accepted")
	}
	for _, proxy := range []string{"socks5://10.0.0.1:1080", "ftp://127.0.0.1:21", "::"} {
		if _, err := downloadGeo(request{ProfileID: "p", Proxy: proxy, Dir: t.TempDir(), AssetDir: t.TempDir()}); err == nil {
			t.Fatalf("proxy %s was accepted", proxy)
		}
	}
	if _, err := loopbackProxy("socks5://user:pass@127.0.0.1:10808"); err != nil {
		t.Fatal(err)
	}
}

func TestRemoveGeo(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "p3")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := removeGeo(request{ProfileID: "p3", Dir: dir}); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatal("the folder is still there")
	}
	if err := removeGeo(request{ProfileID: "../x", Dir: dir}); err == nil {
		t.Fatal("a path as the profile id was accepted")
	}
}

func TestServiceUsesOnlyItsOwnGeoFolders(t *testing.T) {
	root := t.TempDir()
	geoRoot = filepath.Join(root, "geo")
	defer func() { geoRoot = "" }()
	if !insideGeoRoot(filepath.Join(geoRoot, "abc")) {
		t.Fatal("a profile folder was refused")
	}
	for _, dir := range []string{geoRoot, filepath.Join(geoRoot, "..", "x"), filepath.Join(geoRoot, "a", "b"), filepath.Join(root, "other")} {
		if insideGeoRoot(dir) {
			t.Fatalf("%s was accepted", dir)
		}
	}
}
