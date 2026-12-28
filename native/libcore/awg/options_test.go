package awg

import (
	"bytes"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"strings"
	"testing"
)

func TestOptions(t *testing.T) {
	key := bytes.Repeat([]byte{0xfb}, 32)
	for _, encoded := range []string{
		base64.StdEncoding.EncodeToString(key),
		base64.RawStdEncoding.EncodeToString(key),
		base64.RawURLEncoding.EncodeToString(key),
		hex.EncodeToString(key),
	} {
		raw := fmt.Sprintf(`{"Jc":2,"jmin":10,"jmax":35,"H1":4294967295,"h2":"5-1000",
            "i2":"<b 0xaaff><r 7><rd 3><rc 1><t><c>","s1":12,"s2":16,"s3":16,"s4":13,
            "header_protection_key":%q,"disable_cookies":false,"random_trailers":true,
            "rekey_after_time":"90-119","rekey_timeout":5,"reject_after_time":"180-200",
            "keepalive_timeout":10,"max_handshake_attempts":"15-18","content_padding_addition":"0-120"}`, encoded)
		out, err := Options([]byte(raw), 1280)
		if err != nil {
			t.Fatal(err)
		}
		for _, line := range []string{
			"jc=2", "h1=4294967295", "h2=5-1000", "header_protection_key=" + hex.EncodeToString(key),
			"i2=<b 0xaaff><r 7><rd 3><rc 1><t><c>", "s4=13", "disable_cookies=false", "random_trailers=true",
			"rekey_after_time=90-119", "keepalive_timeout=10", "rekey_timeout=5", "max_handshake_attempts=15-18",
			"reject_after_time=180-200", "content_padding_addition=0-120",
		} {
			if !strings.Contains("\n"+out, "\n"+line+"\n") {
				t.Fatalf("missing %s", strings.Split(line, "=")[0])
			}
		}
	}
}

func TestInvalidOptions(t *testing.T) {
	for _, raw := range []string{
		"null", "[]", "{}", `{"peer":"hidden"}`, `{"jc":129}`, `{"jc":3,"jmax":0}`,
		`{"jmin":61,"jmax":60}`, `{"s3":-1}`, `{"s4":900}`, `{"S2":1,"s2":2}`,
		`{"h1":"1-3"}`, `{"h3":4294967296}`, `{"h1":"5-7","h2":"7-19"}`,
		`{"h4":"20-10"}`, `{"disable_cookies":"maybe"}`, `{"header_protection_key":"hidden"}`,
		`{"header_protection_key":"` + strings.Repeat("12", 32) + `"}`,
		`{"i1":"<b 0xaa>\nprivate_key=hidden"}`, `{"i3":"<b 0xbad>"}`, `{"i2":"<r -1>"}`,
		`{"i5":"<r 55555><rc 11111>"}`, `{"i2":"hidden"}`, `{"i1":"<bad>"}`,
	} {
		if _, err := Options([]byte(raw), 1280); err == nil || strings.Contains(err.Error(), "hidden") {
			t.Errorf("bad profile accepted or unsanitized error for %s", raw)
		}
	}
}
