package main

// byedpi (ciadpi, github.com/hufrea/byedpi, MIT): a local SOCKS5 proxy that splits, reorders and
// fakes the first packets of TLS/HTTP connections so DPI doesn't recognise them. Happ ships it as
// "AntiFilter". With it on, the app's config carries the arguments in "limcoreByedpi" and a socks
// outbound tagged byedpiTag that the proxy outbounds dial through (sockopt.dialerProxy): the core
// runs ciadpi on a free loopback port, points that outbound at it and stops it with the tunnel.
//
// The service runs as SYSTEM, so only desync options are accepted: byedpi's options that read or
// write files (--hosts, --ipset and --fake-data without the ":inline" form, --cache-dump,
// --pidfile, --protect-path) or change where it listens or connects are refused.

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/l-limon-l/limcorevpn/native/libcore"
)

const (
	byedpiKey = "limcoreByedpi"
	byedpiTag = "limcore-byedpi"
)

type byedpiOption struct {
	value bool // takes a value
	data  bool // the value is a file name unless it starts with ':'
}

// byedpiOptions: byedpi 0.17's desync and connection options that are safe to pass on, by long
// name, with their one-letter forms in byedpiShort.
var byedpiOptions = map[string]byedpiOption{
	"no-domain": {}, "no-ipv6": {}, "no-udp": {}, "http-connect": {},
	"buf-size": {value: true}, "max-conn": {value: true}, "debug": {value: true},
	"tfo": {}, "auto": {value: true}, "auto-mode": {value: true}, "cache-ttl": {value: true},
	"timeout": {value: true}, "copy": {value: true}, "proto": {value: true},
	"hosts": {value: true, data: true}, "ipset": {value: true, data: true},
	"pf": {value: true}, "round": {value: true},
	"split": {value: true}, "disorder": {value: true}, "oob": {value: true}, "disoob": {value: true},
	"fake": {value: true}, "md5sig": {}, "fake-sni": {value: true}, "ttl": {value: true},
	"fake-data": {value: true, data: true}, "fake-offset": {value: true}, "fake-tls-mod": {value: true},
	"oob-data": {value: true}, "mod-http": {value: true}, "tlsrec": {value: true}, "tlsminor": {value: true},
	"udp-fake": {value: true}, "def-ttl": {value: true}, "wait-send": {}, "await-int": {value: true},
	"drop-sack": {},
}

var byedpiShort = map[byte]string{
	'N': "no-domain", 'X': "no-ipv6", 'U': "no-udp", 'G': "http-connect",
	'b': "buf-size", 'c': "max-conn", 'x': "debug", 'F': "tfo", 'A': "auto", 'L': "auto-mode",
	'u': "cache-ttl", 'T': "timeout", 'B': "copy", 'K': "proto", 'H': "hosts", 'j': "ipset",
	'V': "pf", 'R': "round", 's': "split", 'd': "disorder", 'o': "oob", 'q': "disoob",
	'f': "fake", 'S': "md5sig", 'n': "fake-sni", 't': "ttl", 'l': "fake-data", 'O': "fake-offset",
	'Q': "fake-tls-mod", 'e': "oob-data", 'M': "mod-http", 'r': "tlsrec", 'm': "tlsminor",
	'a': "udp-fake", 'g': "def-ttl", 'Z': "wait-send", 'W': "await-int", 'Y': "drop-sack",
}

// checkByedpiArgs refuses anything but the options above (long names must be exact: getopt would
// also take a prefix such as --cache for --cache-dump).
func checkByedpiArgs(args []string) error {
	checkValue := func(name, value string) error {
		if byedpiOptions[name].data && !strings.HasPrefix(value, ":") {
			return fmt.Errorf("byedpi --%s: only inline data (\":…\") is allowed, not files", name)
		}
		return nil
	}
	for i := 0; i < len(args); i++ {
		arg := args[i]
		switch {
		case strings.HasPrefix(arg, "--") && len(arg) > 2:
			name, value, hasValue := strings.Cut(arg[2:], "=")
			option, ok := byedpiOptions[name]
			if !ok {
				return fmt.Errorf("byedpi option --%s isn't allowed", name)
			}
			if !option.value {
				if hasValue {
					return fmt.Errorf("byedpi --%s takes no value", name)
				}
				continue
			}
			if !hasValue {
				if i+1 >= len(args) {
					return fmt.Errorf("byedpi --%s needs a value", name)
				}
				i++
				value = args[i]
			}
			if err := checkValue(name, value); err != nil {
				return err
			}
		case strings.HasPrefix(arg, "-") && len(arg) > 1 && arg != "--":
			// A cluster of short options ("-NU"); one that takes a value ends it ("-s1+s" or "-s 1+s").
			for j := 1; j < len(arg); j++ {
				name, ok := byedpiShort[arg[j]]
				if !ok {
					return fmt.Errorf("byedpi option -%c isn't allowed", arg[j])
				}
				if !byedpiOptions[name].value {
					continue
				}
				value := arg[j+1:]
				if value == "" {
					if i+1 >= len(args) {
						return fmt.Errorf("byedpi -%c needs a value", arg[j])
					}
					i++
					value = args[i]
				}
				if err := checkValue(name, value); err != nil {
					return err
				}
				break
			}
		default:
			return fmt.Errorf("byedpi: unexpected argument %q", arg)
		}
	}
	return nil
}

// splitArgs splits a command line the way a shell would for plain words and quotes ("…", '…').
func splitArgs(line string) ([]string, error) {
	var args []string
	var current strings.Builder
	inWord := false
	var quote rune
	for _, r := range line {
		switch {
		case quote != 0:
			if r == quote {
				quote = 0
			} else {
				current.WriteRune(r)
			}
		case r == '"' || r == '\'':
			quote = r
			inWord = true
		case r == ' ' || r == '\t' || r == '\n' || r == '\r':
			if inWord {
				args = append(args, current.String())
				current.Reset()
				inWord = false
			}
		default:
			current.WriteRune(r)
			inWord = true
		}
	}
	if quote != 0 {
		return nil, errors.New("byedpi: unclosed quote")
	}
	if inWord {
		args = append(args, current.String())
	}
	return args, nil
}

var byedpi struct {
	sync.Mutex
	cmd  *exec.Cmd
	done chan struct{}
	port int
	args string
	bind string
}

// byedpiProcess: the running byedpi for the CPU watch.
func byedpiProcess() (watchedProcess, bool) {
	byedpi.Lock()
	defer byedpi.Unlock()
	if byedpi.cmd == nil || byedpi.cmd.Process == nil {
		return watchedProcess{}, false
	}
	args := byedpi.args
	return watchedProcess{
		name:   filepath.Base(byedpi.cmd.Path),
		pid:    byedpi.cmd.Process.Pid,
		detail: func() string { return "byedpi arguments: " + args },
	}, true
}

// byedpiExecutable is ciadpi next to the core (the service's own copy in its install directory).
func byedpiExecutable() (string, error) {
	self, err := os.Executable()
	if err != nil {
		return "", err
	}
	name := "ciadpi"
	if runtime.GOOS == "windows" {
		name = "ciadpi.exe"
	}
	path := filepath.Join(filepath.Dir(self), name)
	if _, err := os.Stat(path); err != nil {
		return "", fmt.Errorf("byedpi isn't installed next to the core (%s)", path)
	}
	return path, nil
}

// prepareByedpi starts (or stops) byedpi as the config asks and returns the config for Xray.
func prepareByedpi(configJSON string) (string, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return "", err
	}
	raw, wanted := config[byedpiKey]
	if !wanted {
		stopByedpi()
		return configJSON, nil
	}
	delete(config, byedpiKey)
	line, _ := raw.(string)
	args, err := splitArgs(line)
	if err != nil {
		return "", err
	}
	if err := checkByedpiArgs(args); err != nil {
		return "", err
	}
	bind := ""
	if _, provider := config[tunKey]; provider || hasTunInbound(config) {
		if runtime.GOOS != "windows" {
			return "", errors.New("byedpi works in TUN mode on Windows only for now; use the system proxy mode")
		}
		// byedpi's own connections must leave through the network, not the tunnel: bound to the
		// physical adapter's address (Windows' strong host model keeps them on that adapter).
		// A running tunnel would answer for the internet itself, so it goes first.
		stopTunProvider()
		if libcore.IsRunning() {
			_ = libcore.Stop()
		}
		ip, err := physicalAddress()
		if err != nil {
			return "", fmt.Errorf("byedpi: no network address to bind to: %w", err)
		}
		bind = ip
	}
	port, err := ensureByedpi(line, args, bind)
	if err != nil {
		return "", err
	}
	if !pointAtByedpi(config, port) {
		return "", fmt.Errorf("byedpi: the config has no %q outbound", byedpiTag)
	}
	out, err := json.Marshal(config)
	return string(out), err
}

// checkByedpiConfig is prepareByedpi for "check": the arguments are checked, nothing starts.
func checkByedpiConfig(configJSON string) (string, error) {
	var config map[string]any
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return "", err
	}
	raw, wanted := config[byedpiKey]
	if !wanted {
		return configJSON, nil
	}
	delete(config, byedpiKey)
	line, _ := raw.(string)
	args, err := splitArgs(line)
	if err != nil {
		return "", err
	}
	if err := checkByedpiArgs(args); err != nil {
		return "", err
	}
	pointAtByedpi(config, 1080)
	out, err := json.Marshal(config)
	return string(out), err
}

// withoutKey drops a top-level key of a JSON object (the app's own keys Xray doesn't know).
func withoutKey(configJSON, key string) string {
	var config map[string]any
	if json.Unmarshal([]byte(configJSON), &config) != nil {
		return configJSON
	}
	if _, ok := config[key]; !ok {
		return configJSON
	}
	delete(config, key)
	out, err := json.Marshal(config)
	if err != nil {
		return configJSON
	}
	return string(out)
}

func hasTunInbound(config map[string]any) bool {
	inbounds, _ := config["inbounds"].([]any)
	for _, v := range inbounds {
		if inbound, ok := v.(map[string]any); ok && inbound["protocol"] == "tun" {
			return true
		}
	}
	return false
}

func pointAtByedpi(config map[string]any, port int) bool {
	outbounds, _ := config["outbounds"].([]any)
	for _, v := range outbounds {
		outbound, ok := v.(map[string]any)
		if !ok || outbound["tag"] != byedpiTag {
			continue
		}
		outbound["protocol"] = "socks"
		outbound["settings"] = map[string]any{"servers": []any{map[string]any{"address": "127.0.0.1", "port": port}}}
		return true
	}
	return false
}

// physicalAddress is the local IPv4 address the system picks for the internet. Asked before the
// tunnel exists (the core is stopped first), so it's a real adapter's.
func physicalAddress() (string, error) {
	conn, err := net.Dial("udp4", "1.1.1.1:53")
	if err != nil {
		return "", err
	}
	defer conn.Close()
	ip := conn.LocalAddr().(*net.UDPAddr).IP
	if ip == nil || ip.IsLoopback() || ip.IsUnspecified() {
		return "", errors.New("no route to the internet")
	}
	return ip.String(), nil
}

// ensureByedpi keeps one byedpi running with these arguments and returns its port.
func ensureByedpi(line string, args []string, bind string) (int, error) {
	byedpi.Lock()
	defer byedpi.Unlock()
	if byedpi.cmd != nil && byedpi.args == line && byedpi.bind == bind {
		select {
		case <-byedpi.done:
		default:
			return byedpi.port, nil
		}
	}
	stopByedpiLocked()
	exe, err := byedpiExecutable()
	if err != nil {
		return 0, err
	}
	port, err := freeLoopbackPort()
	if err != nil {
		return 0, err
	}
	full := append([]string{"--ip", "127.0.0.1", "--port", strconv.Itoa(port)}, args...)
	if bind != "" {
		full = append([]string{"--conn-ip", bind}, full...)
	}
	cmd := exec.Command(exe, full...)
	cmd.Dir = filepath.Dir(exe)
	configureSidecar(cmd)
	output, err := cmd.StdoutPipe()
	if err != nil {
		return 0, err
	}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		return 0, fmt.Errorf("byedpi: %w", err)
	}
	afterSidecarStart(cmd)
	done := make(chan struct{})
	var tail tailBuffer
	go func() {
		scanner := bufio.NewScanner(output)
		for scanner.Scan() {
			line := scanner.Text()
			tail.add(line)
			fmt.Fprintln(os.Stderr, "[byedpi]", line)
			logf("byedpi: %s", line)
		}
		_ = cmd.Wait()
		close(done)
	}()
	// Ready once it accepts connections; it quits at once on bad arguments.
	deadline := time.Now().Add(3 * time.Second)
	for {
		if c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), 200*time.Millisecond); err == nil {
			c.Close()
			break
		}
		select {
		case <-done:
			return 0, fmt.Errorf("byedpi quit: %s", tail.String())
		default:
		}
		if time.Now().After(deadline) {
			_ = cmd.Process.Kill()
			return 0, errors.New("byedpi didn't start listening")
		}
		time.Sleep(50 * time.Millisecond)
	}
	byedpi.cmd, byedpi.done, byedpi.port, byedpi.args, byedpi.bind = cmd, done, port, line, bind
	logf("byedpi started on 127.0.0.1:%d %s", port, line)
	return port, nil
}

func stopByedpi() {
	byedpi.Lock()
	defer byedpi.Unlock()
	stopByedpiLocked()
}

func stopByedpiLocked() {
	if byedpi.cmd == nil {
		return
	}
	_ = byedpi.cmd.Process.Kill()
	select {
	case <-byedpi.done:
	case <-time.After(3 * time.Second):
	}
	byedpi.cmd, byedpi.done = nil, nil
}

func freeLoopbackPort() (int, error) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return 0, err
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port, nil
}

// tailBuffer keeps the last lines of byedpi's output for an error message.
type tailBuffer struct {
	sync.Mutex
	lines []string
}

func (t *tailBuffer) add(line string) {
	t.Lock()
	defer t.Unlock()
	t.lines = append(t.lines, line)
	if len(t.lines) > 5 {
		t.lines = t.lines[len(t.lines)-5:]
	}
}

func (t *tailBuffer) String() string {
	t.Lock()
	defer t.Unlock()
	if len(t.lines) == 0 {
		return "no output"
	}
	return strings.Join(t.lines, "; ")
}
