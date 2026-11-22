// Command xray-patch prepares native/build/xray-core: the Xray-core version go.mod requires, with
// LimCore's patched files from native/xray-patch laid over it. go.mod replaces Xray with that
// folder, so run this before any build or test of native/libcore (the build scripts do):
//
//	go run ./cmd/xray-patch        (in native/libcore)
//
// Each original must still have the SHA-256 recorded in native/xray-patch/originals.sha256: after
// an Xray update (go get github.com/xtls/xray-core@<commit>) it stops until the patches are ported
// to the new files, or dropped once upstream fixes them. Go itself checks the module against
// go.sum / the checksum database when it downloads it. The folder is rebuilt only when the version
// or a patch changes.
package main

import (
	"bufio"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
)

const module = "github.com/xtls/xray-core"

func main() {
	dir, err := prepare(".", filepath.Join("..", "xray-patch"), filepath.Join("..", "build", "xray-core"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "xray-patch:", err)
		os.Exit(1)
	}
	fmt.Println(dir)
}

func prepare(moduleRoot, patchDir, target string) (string, error) {
	version, err := requiredVersion(filepath.Join(moduleRoot, "go.mod"))
	if err != nil {
		return "", err
	}
	files, err := originals(filepath.Join(patchDir, "originals.sha256"))
	if err != nil {
		return "", err
	}
	rels := make([]string, 0, len(files))
	for rel := range files {
		rels = append(rels, rel)
	}
	sort.Strings(rels)

	stamp := version + "\n"
	for _, rel := range rels {
		sum, err := fileSum(filepath.Join(patchDir, filepath.FromSlash(rel)))
		if err != nil {
			return "", err
		}
		stamp += sum + "  " + rel + "\n"
	}
	target, err = filepath.Abs(target)
	if err != nil {
		return "", err
	}
	stampFile := filepath.Join(target, ".limcore-patch")
	if old, err := os.ReadFile(stampFile); err == nil && string(old) == stamp {
		return target, nil
	}

	src, err := download(moduleRoot, version)
	if err != nil {
		return "", err
	}
	for _, rel := range rels {
		got, err := fileSum(filepath.Join(src, filepath.FromSlash(rel)))
		if err != nil {
			return "", err
		}
		if got != files[rel] {
			return "", fmt.Errorf("%s changed in Xray %s (sha256 %s): port native/xray-patch/%s to it and update originals.sha256", rel, version, got, rel)
		}
	}

	if err := os.RemoveAll(target); err != nil {
		return "", err
	}
	if err := copyTree(src, target); err != nil {
		return "", err
	}
	for _, rel := range rels {
		if err := copyFile(filepath.Join(patchDir, filepath.FromSlash(rel)), filepath.Join(target, filepath.FromSlash(rel))); err != nil {
			return "", err
		}
	}
	if err := os.WriteFile(stampFile, []byte(stamp), 0o644); err != nil {
		return "", err
	}
	return target, nil
}

// requiredVersion reads Xray's version from go.mod's require lines (not from `go list`, which
// needs the replacement folder this command creates).
func requiredVersion(goMod string) (string, error) {
	data, err := os.ReadFile(goMod)
	if err != nil {
		return "", err
	}
	for _, line := range strings.Split(string(data), "\n") {
		fields := strings.Fields(line)
		if len(fields) > 0 && fields[0] == "require" {
			fields = fields[1:]
		}
		if len(fields) >= 2 && fields[0] == module && strings.HasPrefix(fields[1], "v") {
			return fields[1], nil
		}
	}
	return "", fmt.Errorf("%s: no require line for %s", goMod, module)
}

func download(moduleRoot, version string) (string, error) {
	cmd := exec.Command(goCommand(), "mod", "download", "-json", module+"@"+version)
	cmd.Dir = moduleRoot
	cmd.Stderr = os.Stderr
	raw, err := cmd.Output()
	var info struct{ Dir, Error string }
	if jsonErr := json.Unmarshal(raw, &info); jsonErr != nil && err == nil {
		err = jsonErr
	}
	if info.Error != "" {
		return "", fmt.Errorf("go mod download %s@%s: %s", module, version, info.Error)
	}
	if err != nil {
		return "", fmt.Errorf("go mod download %s@%s: %w", module, version, err)
	}
	if info.Dir == "" {
		return "", fmt.Errorf("go mod download %s@%s: no folder", module, version)
	}
	return info.Dir, nil
}

// goCommand is the go of the toolchain running this command (GOTOOLCHAIN may have switched it).
func goCommand() string {
	exe := filepath.Join(runtime.GOROOT(), "bin", "go")
	if runtime.GOOS == "windows" {
		exe += ".exe"
	}
	if _, err := os.Stat(exe); err == nil {
		return exe
	}
	return "go"
}

func originals(file string) (map[string]string, error) {
	f, err := os.Open(file)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	files := map[string]string{}
	scanner := bufio.NewScanner(f)
	for scanner.Scan() {
		fields := strings.Fields(scanner.Text())
		if len(fields) == 0 || strings.HasPrefix(fields[0], "#") {
			continue
		}
		if len(fields) != 2 {
			return nil, fmt.Errorf("%s: bad line %q", file, scanner.Text())
		}
		files[fields[1]] = fields[0]
	}
	if err := scanner.Err(); err != nil {
		return nil, err
	}
	if len(files) == 0 {
		return nil, fmt.Errorf("%s: no files", file)
	}
	return files, nil
}

func fileSum(file string) (string, error) {
	data, err := os.ReadFile(file)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:]), nil
}

func copyTree(src, dst string) error {
	return filepath.WalkDir(src, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		out := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(out, 0o755)
		}
		if !d.Type().IsRegular() {
			return nil
		}
		return copyFile(path, out)
	})
}

// copyFile writes a writable copy (module cache files are read-only).
func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return err
	}
	out, err := os.OpenFile(dst, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}
