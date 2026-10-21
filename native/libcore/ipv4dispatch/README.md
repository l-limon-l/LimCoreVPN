# IPv6 destination names and IPv4-only tunnel policy

The desktop TUN captures IPv6 even when Wi-Fi has IPv6 disabled. An app can therefore
connect to a cached AAAA address. Xray accepts TCP before sniffing TLS; dropping the
connection in an IPv6 blackhole at that point produces curl error 35, rather than a
TCP failure which could trigger Happy Eyeballs.

`limcoreIPv4Only: true` in a runtime config enables `libcore.prepareIPPolicy`. The old
desktop `limcore-block6` tag is also recognized for compatibility with older clients.
Stored subscriptions are unchanged.

The dispatcher delegates to Xray's standard implementation, with one adjustment:
for an IPv6 destination, enabled sniffing may restore the HTTP/TLS/QUIC name as the
actual target. IPv4 destinations retain their original `routeOnly` behavior. DNS
and outbound target resolution are constrained to IPv4. Unknown IPv6 literals
remain blocked; turning sniffing off does not silently turn it back on.

Linux dual-stack TUN configs set `limcoreRestoreIPv6Names: true`. This enables only
name restoration, preserving both IP families and the subscription's DNS and
outbound resolution settings. An IPv6 literal sent to a proxy without IPv6 access
otherwise produces the same TLS EOF after the TUN accepts TCP. Sending the recognized
name lets the proxy resolve a reachable address. IPv4 destinations and unrecognized
IPv6 literals are unchanged. Local IPv6 addresses keep their literal targets, so
LAN traffic is not resolved to another host at the proxy. Explicit IPv6 mode does
not enable this policy.

`ipv4_test.go` reproduces the old TLS EOF and checks the fix both through dispatcher
entry points and through a local VLESS server, without an internet or privileged TUN.
It also checks the no-sniff block and compatibility with the old desktop tag.
`dualstack_test.go` reproduces the dual-stack failure through an IPv4-only VLESS
exit and downloads a mock Flathub object after restoring the name at the exit.

The generated `config.pb.go` is committed. To regenerate with protoc and
protoc-gen-go matching go.mod, run from `native/libcore`:

```sh
protoc --go_out=. --go_opt=paths=source_relative ipv4dispatch/config.proto
go test ./...
go test -race -run 'TestIPv4|TestDualStack|TestOnlyIPv6' ./...
```
