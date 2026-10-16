package main

import (
	"encoding/json"
	"reflect"
	"strings"
	"testing"
)

func TestByedpiArgsAllowDesyncOptions(t *testing.T) {
	for _, line := range []string{
		"--disorder 1 --auto=torst --tlsrec 1+s",
		"-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As",
		"--fake -1 --ttl 8 --fake-sni www.example.com --fake-data :GET",
		"-NU --split 2 --mod-http=h,d",
		"--hosts :youtube.com --ipset :1.2.3.0/24",
		"-l :\\x16\\x03\\x01",
		"",
	} {
		args, err := splitArgs(line)
		if err != nil {
			t.Fatalf("%q: %v", line, err)
		}
		if err := checkByedpiArgs(args); err != nil {
			t.Errorf("%q refused: %v", line, err)
		}
	}
}

func TestByedpiArgsRefuseFilesAndListening(t *testing.T) {
	for _, line := range []string{
		"--fake-data C:\\Windows\\System32\\config\\SAM",
		"-l /etc/shadow",
		"--hosts=/etc/passwd",
		"-H list.txt",
		"-j ips.txt",
		"--cache-dump out.txt",
		"--cache out.txt", // a getopt prefix of --cache-dump
		"-y out.txt",
		"--pidfile x", "-w x", "--daemon", "-D",
		"--ip 0.0.0.0", "-p 1080", "--port=1", "--conn-ip 1.2.3.4", "-I 1.2.3.4",
		"--protect-path /tmp/s", "--connect-to 1.2.3.4:80", "--transparent",
		"--split", // no value
		"stray",
		"-sl",  // "-s" takes "l" as its value: fine, but…
	} {
		args, _ := splitArgs(line)
		err := checkByedpiArgs(args)
		if line == "-sl" {
			if err != nil {
				t.Errorf("%q: %v", line, err)
			}
			continue
		}
		if err == nil {
			t.Errorf("%q accepted", line)
		}
	}
	// A value-taking letter inside a cluster takes the rest: "-Nl/etc/shadow" is --fake-data with a file.
	if err := checkByedpiArgs([]string{"-Nl/etc/shadow"}); err == nil || !strings.Contains(err.Error(), "fake-data") {
		t.Errorf("-Nl/etc/shadow: %v", err)
	}
}

func TestSplitArgs(t *testing.T) {
	got, err := splitArgs(`--fake-sni "www.example.com" --fake-data ':a b'  -s1`)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"--fake-sni", "www.example.com", "--fake-data", ":a b", "-s1"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %q", got)
	}
	if _, err := splitArgs(`--fake-sni "open`); err == nil {
		t.Error("unclosed quote accepted")
	}
}

func TestByedpiConfigForCheck(t *testing.T) {
	config := `{"limcoreByedpi":"--disorder 1","outbounds":[{"tag":"proxy","protocol":"vless"},{"tag":"limcore-byedpi","protocol":"socks"}]}`
	out, err := checkByedpiConfig(config)
	if err != nil {
		t.Fatal(err)
	}
	var parsed map[string]any
	_ = json.Unmarshal([]byte(out), &parsed)
	if _, ok := parsed[byedpiKey]; ok {
		t.Error("the arguments reached Xray")
	}
	server := parsed["outbounds"].([]any)[1].(map[string]any)["settings"].(map[string]any)["servers"].([]any)[0].(map[string]any)
	if server["address"] != "127.0.0.1" {
		t.Errorf("byedpi outbound: %v", server)
	}
	if _, err := checkByedpiConfig(`{"limcoreByedpi":"--fake-data /etc/shadow","outbounds":[]}`); err == nil {
		t.Error("a file argument passed the check")
	}
	if out, _ := checkByedpiConfig(`{"outbounds":[]}`); out != `{"outbounds":[]}` {
		t.Errorf("a config without byedpi changed: %s", out)
	}
}
