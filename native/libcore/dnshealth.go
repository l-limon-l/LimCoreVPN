package libcore

import (
	"sync/atomic"

	xdns "github.com/xtls/xray-core/proxy/dns"
)

// DNS health of the running core (docs/happ-spec/happ-desktop.md A4): how many hijacked A/AAAA
// queries got an answer and how many didn't since the core started. A TUN whose every query
// fails is a dead server or blocked DNS; the app decides from these counts.

var dnsAnswered, dnsFailed atomic.Int64

func init() {
	xdns.QueryOutcome = func(answered bool) {
		if answered {
			dnsAnswered.Add(1)
		} else {
			dnsFailed.Add(1)
		}
	}
}

func resetDNSHealth() {
	dnsAnswered.Store(0)
	dnsFailed.Store(0)
}

// DNSAnswered is the number of DNS queries answered since the core started.
func DNSAnswered() int64 { return dnsAnswered.Load() }

// DNSFailed is the number of DNS queries that got no answer since the core started.
func DNSFailed() int64 { return dnsFailed.Load() }
