package main

import (
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

// Geo files of routing profiles (Happ's Geoipurl/Geositeurl): downloaded into a folder per
// profile and used instead of the bundled ones while that profile applies.

// baseAssetDir holds the bundled geoip.dat/geosite.dat: the app's resources, or the service's
// install directory.
var baseAssetDir string

// geoRoot is where the service keeps profiles' geo files (%ProgramData%\LimCore\geo). The
// service only uses asset directories under it, never one the app names elsewhere.
var geoRoot string

const maxGeoSize = 64 << 20

var profileID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// currentAssetDir is the folder of the last setup, kept with a saved connection.
var currentAssetDir string

// setupAssets points Xray at dir for geoip/geosite. In the service only its own folders are
// accepted; anything else means the bundled data.
func setupAssets(dir string) {
	if !serviceMode {
		if baseAssetDir == "" {
			baseAssetDir = dir
		}
		useAssets(dir)
		return
	}
	if dir != "" && insideGeoRoot(dir) && complete(dir) {
		useAssets(dir)
		return
	}
	useAssets(baseAssetDir)
}

func useAssets(dir string) {
	currentAssetDir = dir
	libcore.Setup(dir)
}

func insideGeoRoot(dir string) bool {
	if geoRoot == "" {
		return false
	}
	rel, err := filepath.Rel(geoRoot, filepath.Clean(dir))
	return err == nil && rel != "." && !strings.HasPrefix(rel, "..") && !filepath.IsAbs(rel) && !strings.ContainsAny(rel, `/\`)
}

func complete(dir string) bool {
	for _, name := range []string{"geoip.dat", "geosite.dat"} {
		if info, err := os.Stat(filepath.Join(dir, name)); err != nil || info.Size() == 0 {
			return false
		}
	}
	return true
}

// downloadGeo fetches a profile's geo files. A file the profile doesn't set is copied from the
// bundled data so the folder is complete. Older files stay if a download fails.
func downloadGeo(req request) (map[string]string, error) {
	if !profileID.MatchString(req.ProfileID) {
		return nil, fmt.Errorf("bad profile id")
	}
	dir := req.Dir
	base := req.AssetDir
	if serviceMode {
		dir = filepath.Join(geoRoot, req.ProfileID)
		base = baseAssetDir
	}
	if dir == "" || base == "" {
		return nil, fmt.Errorf("no folder for geo files")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return nil, err
	}
	client := &http.Client{Timeout: 90 * time.Second}
	for _, f := range []struct{ name, url string }{{"geoip.dat", req.GeoipURL}, {"geosite.dat", req.GeositeURL}} {
		target := filepath.Join(dir, f.name)
		if strings.TrimSpace(f.url) == "" {
			if err := copyAsset(filepath.Join(base, f.name), target); err != nil {
				return nil, fmt.Errorf("%s: %w", f.name, err)
			}
			continue
		}
		if err := fetch(client, strings.TrimSpace(f.url), req.UserAgent, target); err != nil {
			return nil, fmt.Errorf("%s: %w", f.name, err)
		}
	}
	return map[string]string{"dir": dir}, nil
}

func fetch(client *http.Client, url, userAgent, target string) error {
	if !strings.HasPrefix(url, "https://") && !strings.HasPrefix(url, "http://") {
		return fmt.Errorf("only http(s) addresses")
	}
	request, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	if userAgent != "" {
		request.Header.Set("User-Agent", userAgent)
	}
	response, err := client.Do(request)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	if response.StatusCode < 200 || response.StatusCode > 299 {
		return fmt.Errorf("HTTP %d", response.StatusCode)
	}
	tmp := target + ".part"
	out, err := os.Create(tmp)
	if err != nil {
		return err
	}
	n, err := io.Copy(out, io.LimitReader(response.Body, maxGeoSize+1))
	closeErr := out.Close()
	if err == nil {
		err = closeErr
	}
	if err == nil && n > maxGeoSize {
		err = fmt.Errorf("too large")
	}
	if err == nil && n == 0 {
		err = fmt.Errorf("empty")
	}
	if err != nil {
		_ = os.Remove(tmp)
		return err
	}
	_ = os.Remove(target)
	return os.Rename(tmp, target)
}

func copyAsset(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	tmp := dst + ".part"
	out, err := os.Create(tmp)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		_ = os.Remove(tmp)
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}
	_ = os.Remove(dst)
	return os.Rename(tmp, dst)
}
