package libcore

import (
	"strings"
	"testing"
)

func TestAllowInsecureIsDropped(t *testing.T) {
	// A provider's JSON config with allowInsecure, nested the way xhttp's download settings are.
	config := `{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,
  "users":[{"id":"` + testUUID + `","encryption":"none"}]}]},
  "streamSettings":{"network":"xhttp","security":"tls","tlsSettings":{"serverName":"example.com","allowInsecure":true},
  "xhttpSettings":{"path":"/x","extra":{"downloadSettings":{"address":"d.example.com","port":443,"network":"xhttp",
  "security":"tls","tlsSettings":{"allowInsecure":true}}}}}}]}`
	if err := CheckConfig(config); err != nil {
		t.Fatal(err)
	}
	out, err := dropAllowInsecure(config)
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(out, "allowInsecure") {
		t.Fatalf("allowInsecure left in %s", out)
	}
	plain := `{"outbounds":[{"protocol":"freedom","settings":{"note":"allowInsecure"}}],"port":10808}`
	if out, _ := dropAllowInsecure(plain); out != plain {
		t.Fatalf("a config without the key changed: %s", out)
	}
}
