package awg

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"slices"
	"strconv"
	"strings"

	"github.com/sagernet/wireguard-go/device"
)

// Options converts settings.amnezia to device-level UAPI lines. Never pass an
// arbitrary JSON key or a multiline value into the line-oriented control API.
// Validation runs in NewClient, so CheckConfig rejects bad profiles before use.
func Options(raw []byte, mtu int) (string, error) {
	var values map[string]json.RawMessage
	if len(raw) > 65536 || json.Unmarshal(raw, &values) != nil || len(values) == 0 {
		return "", errors.New("invalid or empty AmneziaWG options")
	}
	opts := make(map[string]string, len(values))
	var headers [4]device.UintRange
	for i := range headers {
		headers[i].FromUint32(uint32(i+1), uint32(i+1))
	}
	for k, v := range values {
		k = strings.ToLower(k)
		if _, exists := opts[k]; exists {
			return "", errors.New("duplicate AmneziaWG option")
		}
		value := string(v)
		if len(v) > 0 && v[0] == '"' {
			if err := json.Unmarshal(v, &value); err != nil {
				return "", errors.New("invalid AmneziaWG value")
			}
		}
		if value == "" || strings.ContainsAny(value, "\r\n\x00") {
			return "", errors.New("invalid AmneziaWG value")
		}
		switch k {
		case "jc", "jmin", "jmax", "s1", "s2", "s3", "s4":
			n, err := strconv.ParseUint(value, 10, 16)
			if err != nil || n > 1500 || (k == "jc" && n > 128) {
				return "", fmt.Errorf("invalid AmneziaWG %s", k)
			}
		case "h1", "h2", "h3", "h4", "content_padding_addition", "rekey_after_time",
			"rekey_timeout", "reject_after_time", "keepalive_timeout", "max_handshake_attempts":
			var r device.UintRange
			if r.FromString(value) != nil {
				return "", fmt.Errorf("invalid AmneziaWG %s range", k)
			}
			if k[0] == 'h' {
				headers[k[1]-'1'] = r
			} else if k == "content_padding_addition" && r.Hi() > 1500 {
				return "", errors.New("invalid AmneziaWG content padding")
			}
		case "header_protection_key":
			var key []byte
			var err error
			if len(value) == 64 {
				key, err = hex.DecodeString(value)
			} else {
				encoding := base64.RawStdEncoding
				if strings.ContainsAny(value, "-_") {
					encoding = base64.RawURLEncoding
				}
				key, err = encoding.DecodeString(strings.TrimSuffix(value, "="))
			}
			if err != nil || len(key) != device.HeaderCipherKeySize || !slices.ContainsFunc(key, func(b byte) bool { return b != 0 }) {
				return "", errors.New("invalid AmneziaWG header protection key")
			}
			value = hex.EncodeToString(key)
		case "random_trailers", "disable_cookies":
			b, err := strconv.ParseBool(value)
			if err != nil {
				return "", fmt.Errorf("invalid AmneziaWG %s flag", k)
			}
			value = strconv.FormatBool(b)
		case "i1", "i2", "i3", "i4", "i5":
			if !validPacket(value) {
				return "", fmt.Errorf("invalid AmneziaWG %s packet", k)
			}
		default:
			return "", errors.New("unknown AmneziaWG option")
		}
		opts[k] = value
	}
	for i, h := range headers {
		for _, other := range headers[:i] {
			if h.Overlap(other) {
				return "", errors.New("AmneziaWG header ranges overlap")
			}
		}
	}
	number := func(k string) int { n, _ := strconv.Atoi(opts[k]); return n }
	if number("jmin") > number("jmax") || (number("jc") > 0 && number("jmax") == 0) {
		return "", errors.New("invalid AmneziaWG junk packet sizes")
	}
	// The Windows backend has a 2016-byte packet buffer. Leave enough room
	// for the outer header, transport overhead, padding and alignment.
	if mtu < 576 || mtu > 1900 || mtu+number("s4")+56 > 2016 {
		return "", errors.New("invalid AmneziaWG MTU or S4")
	}
	if opts["header_protection_key"] != "" {
		for _, key := range []string{"s1", "s2", "s3", "s4"} {
			if number(key) < device.HeaderCipherNonceSize {
				return "", errors.New("AmneziaWG header protection requires S1-S4 of at least 12")
			}
		}
	}
	var out strings.Builder
	for _, k := range slices.Sorted(maps.Keys(opts)) {
		fmt.Fprintf(&out, "%s=%s\n", k, opts[k])
	}
	return out.String(), nil
}

// I1-I5 are packet descriptions. The engine allocates their expanded lengths
// during each handshake, so bound the output as well as the input.
func validPacket(s string) bool {
	size := 0
	for s = strings.TrimSpace(s); s != ""; s = strings.TrimSpace(s) {
		if s[0] != '<' {
			return false
		}
		tag, rest, ok := strings.Cut(s[1:], ">")
		parts := strings.Fields(tag)
		if !ok || len(parts) == 0 {
			return false
		}
		switch parts[0] {
		case "c", "t", "d", "ds":
			if len(parts) != 1 {
				return false
			}
			if parts[0] == "c" || parts[0] == "t" {
				size += 4
			}
		case "b":
			if len(parts) != 2 {
				return false
			}
			data, err := hex.DecodeString(strings.TrimPrefix(parts[1], "0x"))
			if err != nil || len(data) == 0 {
				return false
			}
			size += len(data)
		case "r", "rc", "rd", "dz":
			if len(parts) != 2 {
				return false
			}
			n, err := strconv.ParseUint(parts[1], 10, 16)
			if err != nil {
				return false
			}
			size += int(n)
		default:
			return false
		}
		if size > 65507 {
			return false
		}
		s = rest
	}
	return size > 0
}
