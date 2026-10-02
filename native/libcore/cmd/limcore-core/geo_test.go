package main

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestDownloadGeoFetchesAndFillsFromBundled(t *testing.T) {
	base := t.TempDir()
	if err := os.WriteFile(filepath.Join(base, "geosite.dat"), []byte("bundled-site"), 0o644); err != nil {
		t.Fatal(err)
	}
	var agent string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		agent = r.Header.Get("User-Agent")
		_, _ = w.Write([]byte("profile-ip"))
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
	if string(ip) != "profile-ip" || string(site) != "bundled-site" {
		t.Fatalf("geoip %q, geosite %q", ip, site)
	}
}

func TestDownloadGeoRefusesBadInput(t *testing.T) {
	if _, err := downloadGeo(request{ProfileID: "../x", Dir: t.TempDir(), AssetDir: t.TempDir()}); err == nil {
		t.Fatal("a path as the profile id was accepted")
	}
	if _, err := downloadGeo(request{ProfileID: "p", GeoipURL: "file:///etc/passwd", Dir: t.TempDir(), AssetDir: t.TempDir()}); err == nil {
		t.Fatal("a file: URL was accepted")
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
