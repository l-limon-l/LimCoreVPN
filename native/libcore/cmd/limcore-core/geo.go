package main

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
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

// geoTimeout is how long one geo file may take (Happ: three minutes).
const geoTimeout = 3 * time.Minute

// downloadGeo fetches a profile's geo files. A file the profile doesn't set is copied from the
// bundled data so the folder is complete. A download only replaces the older file when it parses
// as a geo list, so a failed or damaged one leaves the older file in place. req.Proxy (the
// running core's own SOCKS inbound on loopback) carries the requests through the VPN.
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
	client := &http.Client{Timeout: geoTimeout}
	if req.Proxy != "" {
		proxy, err := loopbackProxy(req.Proxy)
		if err != nil {
			return nil, err
		}
		client.Transport = &http.Transport{Proxy: http.ProxyURL(proxy)}
	}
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

// loopbackProxy accepts only a socks5:// or http:// proxy on this machine: the service must not
// be pointed at other hosts.
func loopbackProxy(raw string) (*url.URL, error) {
	proxy, err := url.Parse(raw)
	if err != nil || (proxy.Scheme != "socks5" && proxy.Scheme != "http") {
		return nil, fmt.Errorf("bad proxy")
	}
	if ip := net.ParseIP(proxy.Hostname()); ip == nil || !ip.IsLoopback() {
		return nil, fmt.Errorf("bad proxy")
	}
	return proxy, nil
}

// removeGeo deletes a profile's geo folder (the profile was deleted).
func removeGeo(req request) error {
	if !profileID.MatchString(req.ProfileID) {
		return fmt.Errorf("bad profile id")
	}
	dir := req.Dir
	if serviceMode {
		dir = filepath.Join(geoRoot, req.ProfileID)
	}
	if dir == "" {
		return fmt.Errorf("no folder for geo files")
	}
	return os.RemoveAll(dir)
}

func fetch(client *http.Client, address, userAgent, target string) error {
	if !strings.HasPrefix(address, "https://") && !strings.HasPrefix(address, "http://") {
		return fmt.Errorf("only http(s) addresses")
	}
	request, err := http.NewRequest(http.MethodGet, address, nil)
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
	if err == nil {
		err = validGeoFile(tmp)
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

// validGeoFile checks that a file is a geoip/geosite list: protobuf entries in field 1, each with
// its code string in field 1 (the format of v2ray's GeoIPList and GeoSiteList).
func validGeoFile(path string) error {
	data, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	bad := fmt.Errorf("not a geo file")
	entries := 0
	for len(data) > 0 {
		key, n := protoVarint(data)
		if n == 0 {
			return bad
		}
		data = data[n:]
		field, wire := key>>3, key&7
		body, rest, ok := protoField(data, wire)
		if !ok {
			return bad
		}
		data = rest
		if field != 1 || wire != 2 {
			continue
		}
		code := false
		for len(body) > 0 {
			k, m := protoVarint(body)
			if m == 0 {
				return bad
			}
			body = body[m:]
			value, more, ok := protoField(body, k&7)
			if !ok {
				return bad
			}
			body = more
			if k>>3 == 1 && k&7 == 2 && len(value) > 0 {
				code = true
			}
		}
		if !code {
			return bad
		}
		entries++
	}
	if entries == 0 {
		return bad
	}
	return nil
}

func protoVarint(b []byte) (uint64, int) {
	var v uint64
	for i := 0; i < len(b) && i < 10; i++ {
		v |= uint64(b[i]&0x7f) << (7 * i)
		if b[i]&0x80 == 0 {
			return v, i + 1
		}
	}
	return 0, 0
}

// protoField splits off one field of wire type [wire]: its bytes (for length-delimited ones) and the rest.
func protoField(b []byte, wire uint64) (value, rest []byte, ok bool) {
	switch wire {
	case 0:
		_, n := protoVarint(b)
		return nil, b[n:], n > 0
	case 1:
		if len(b) < 8 {
			return nil, nil, false
		}
		return nil, b[8:], true
	case 2:
		length, n := protoVarint(b)
		if n == 0 || length > uint64(len(b)-n) {
			return nil, nil, false
		}
		end := n + int(length)
		return b[n:end], b[end:], true
	case 5:
		if len(b) < 4 {
			return nil, nil, false
		}
		return nil, b[4:], true
	}
	return nil, nil, false
}
