package ipv4dispatch

import (
	"context"
	"testing"

	"github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
)

func TestOnlyIPv6SniffingChangesAndContextIsNotMutated(t *testing.T) {
	content := &session.Content{SniffingRequest: session.SniffingRequest{Enabled: true, RouteOnly: true}}
	ctx := session.ContextWithContent(context.Background(), content)
	for _, address := range []string{"192.0.2.1", "example.com", "::1", "fd6c:696d:636f::1", "fe80::1", "ff02::1"} {
		if ipv4Context(ctx, net.TCPDestination(net.ParseAddress(address), 443)) != ctx {
			t.Fatalf("changed %s", address)
		}
	}
	changed := ipv4Context(ctx, net.TCPDestination(net.ParseAddress("2001:db8::1"), 443))
	if session.ContentFromContext(changed).SniffingRequest.RouteOnly {
		t.Fatal("IPv6 target stays a literal")
	}
	if !content.SniffingRequest.RouteOnly {
		t.Fatal("shared inbound context was mutated")
	}
}
