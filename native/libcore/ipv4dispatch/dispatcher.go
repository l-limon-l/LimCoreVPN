// Package ipv4dispatch restores sniffed names for IPv6 tunnel destinations.
package ipv4dispatch

import (
	"context"

	"github.com/xtls/xray-core/app/dispatcher"
	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/features/routing"
	"github.com/xtls/xray-core/transport"
	"google.golang.org/protobuf/proto"
)

type ipv4Dispatcher struct{ routing.Dispatcher }

// With routeOnly, sniffing supplies the routing name but leaves the IPv6 literal as
// the actual destination. The IPv6 block rule then wins, after TCP has already been
// accepted, and curl reports a TLS EOF instead of trying IPv4. Only IPv6 destinations
// need their sniffed name restored; IPv4 literals and ordinary DNS requests stay intact.
// Dual-stack tunnels use the same adjustment without an IPv6 block or IPv4-only
// resolution: the proxy can choose a reachable address for the recognized name.
func ipv4Context(ctx context.Context, dest net.Destination) context.Context {
	if !dest.IsValid() || !dest.Address.Family().IsIPv6() {
		return ctx
	}
	// Keep local IPv6 targets literal: replacing a LAN address with a name
	// could resolve to a different host at the proxy.
	ip := dest.Address.IP()
	if !ip.IsGlobalUnicast() || ip.IsPrivate() {
		return ctx
	}
	content := session.ContentFromContext(ctx)
	if content == nil || !content.SniffingRequest.Enabled || !content.SniffingRequest.RouteOnly {
		return ctx
	}
	copy := *content
	copy.SniffingRequest.RouteOnly = false
	return session.ContextWithContent(ctx, &copy)
}

func (d *ipv4Dispatcher) Dispatch(ctx context.Context, dest net.Destination) (*transport.Link, error) {
	return d.Dispatcher.Dispatch(ipv4Context(ctx, dest), dest)
}

func (d *ipv4Dispatcher) DispatchLink(ctx context.Context, dest net.Destination, link *transport.Link) error {
	return d.Dispatcher.DispatchLink(ipv4Context(ctx, dest), dest, link)
}

func init() {
	common.Must(common.RegisterConfig((*Config)(nil), func(ctx context.Context, raw interface{}) (interface{}, error) {
		var config dispatcher.Config
		if err := proto.Unmarshal(raw.(*Config).DispatcherConfig, &config); err != nil {
			return nil, err
		}
		inner, err := common.CreateObject(ctx, &config)
		if err != nil {
			return nil, err
		}
		return &ipv4Dispatcher{Dispatcher: inner.(routing.Dispatcher)}, nil
	}))
}
