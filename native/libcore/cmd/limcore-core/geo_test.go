package main

import (
	"encoding/binary"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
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

func TestFetchLargeGeo(t *testing.T) {
	// A list with a large length-delimited field, streamed without a Content-Length.
	// Keep the fixture small in memory even though it exceeds the old 64 MiB limit.
	const size = 65 << 20
	header := binary.AppendUvarint(append(geoList("RU"), 0x12), size)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write(header)
		block := make([]byte, 64<<10)
		for i := 0; i < size; i += len(block) {
			if _, err := w.Write(block); err != nil {
				return
			}
		}
		_, _ = w.Write(geoList("PRIVATE"))
	}))
	defer server.Close()
	path := filepath.Join(t.TempDir(), "geosite.dat")
	if err := fetch(server.Client(), server.URL, "", path); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil || info.Size() != int64(len(header)+size+len(geoList("PRIVATE"))) {
		t.Fatalf("incomplete geo list: %v, %v", info, err)
	}
}

func TestFetchRefusesOversizeGeoBeforeReadingBody(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Length", fmt.Sprint(maxGeoSize+1))
		w.WriteHeader(http.StatusOK)
	}))
	defer server.Close()
	path := filepath.Join(t.TempDir(), "geoip.dat")
	if err := os.WriteFile(path, geoList("RU"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := fetch(server.Client(), server.URL, "", path); err == nil || !strings.Contains(err.Error(), "too large") {
		t.Fatalf("expected size error, got %v", err)
	}
	if err := validGeoFile(path); err != nil {
		t.Fatalf("previous file lost: %v", err)
	}
	if _, err := os.Stat(path + ".part"); !os.IsNotExist(err) {
		t.Fatal("partial file left behind")
	}
}

func TestValidGeoFile(t *testing.T) {
	dir := t.TempDir()
	for name, data := range map[string][]byte{
		"good":                   geoList("RU", "CATEGORY-ADS-ALL"),
		"truncated":              geoList("RU")[:4],
		"empty":                  {},
		"text":                   []byte("hello world"),
		"short entry":            {0x0a, 0x05, 0x0a, 0x02, 'R', 'U'},
		"missing code":           {0x0a, 0x02, 0x12, 0},
		"crosses entry boundary": append([]byte{0x0a, 0x03, 0x0a, 0x02, 'R'}, geoList("CN")...),
		"short field":            append(geoList("CN"), 0x12, 0x02, 0),
		"short varint":           append(geoList("CN"), 0x80),
	} {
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
