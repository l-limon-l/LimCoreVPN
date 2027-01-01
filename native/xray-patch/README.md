# Xray-core patches

Whole copies of the Xray-core files LimCore changes, laid over the version `native/libcore/go.mod`
requires. `go run ./cmd/xray-patch` (in native/libcore) builds `native/build/xray-core` from the
module and these files; go.mod's `replace` points at it. The build scripts run it (native/build.sh,
windows/cmake/CoreFiles.cmake, desktop/build.gradle.kts, scripts/build-agent.sh); run it by hand
before `go test`/`go vet` in a fresh checkout.

`originals.sha256` holds the upstream files' checksums. After `go get github.com/xtls/xray-core@<commit>`
cmd/xray-patch stops when one of them changed: port the change marked `LimCore patch` to the new
file, or drop the patch (and its line) once upstream fixes the bug.

- `common/protocol/bittorrent/bittorrent.go` recognises UDP tracker connect requests
  and BitTorrent DHT queries and replies on arbitrary ports. The existing protocol
  rule can then route them with uTP. Covered by `TestTorrentDatagrams` and
  `TestTorrentDatagramRouting` in native/libcore.

- `common/buf/writer.go`, `proxy/dns/dns.go`: the dns outbound answers hijacked A/AAAA queries from
  a goroutine each and wrote them into one `BufferToBytesWriter` at once; they shared its buffer
  cache, one answer was lost and its goroutine spun forever on writes of 0 bytes, a whole CPU core
  (TCP DNS from sing-box/tun2proxy, logs REC9-Z5DY). The writer now takes one MultiBuffer at a time
  and returns `io.ErrShortWrite` instead of looping on 0 bytes; the dns outbound serializes its
  answers. Test: `TestPipelinedTCPDNSAnswersAll` (native/libcore/xraypatch_test.go).

  Upstream: XTLS/Xray-core#7462, fixed in main by 8c7447f ("DNS outbound: Add lock to TCP DNS handler",
  a mutex in `common/protocol/dns/io.go` `TCPWriter.WriteMessage`). Waiting for a release with it; on
  that bump drop the `proxy/dns/dns.go` patch, keep the `writer.go` 0-byte guard (not taken upstream),
  and check `TestPipelinedTCPDNSAnswersAll` passes.

- `proxy/loopback/loopback.go`: a loopback outbound routes its traffic again under its inboundTag;
  rules that send that back to the same loopback made an endless recursion (a delay test of a
  balancer member that is a loopback, whole cores busy, "high CPU in limcore-core" from 2.7.9).
  After 8 passes of one connection it now fails with "routing loop". Test:
  `TestLoopbackLoopEnds` (native/libcore/xraypatch_test.go).

- `proxy/dns/dns.go` (also): `QueryOutcome` learns whether each hijacked A/AAAA query got an answer
  (any answer, an empty one or a server error code counts); libcore's `dnshealth.go` counts them for
  "server dead or DNS blocked" (docs/happ-spec/happ-desktop.md A4). Test: `TestDNSHealthCountsOutcomes`.

- `proxy/socks/temp_udp_listen.go`. Xray creates a dedicated packet socket for SOCKS5
  UDP ASSOCIATE. Only the TCP control connection contributed to inbound traffic totals.
  Accepted datagrams and replies now use its counters. This covers local SOCKS5, sing-box
  and tun2proxy, without counting control probes. See `TestLocalSocksUDPAccounting` in
  `native/libcore/libcore_test.go`. Remove this patch when upstream accounts for the packets.

- `infra/conf/wireguard.go`, `proxy/wireguard/{config.proto,config.pb.go,client.go,bind.go}`
  add the optional WireGuard outbound field `settings.amnezia`. The protobuf stores the options
  with each device. `native/libcore/awg` validates them and connects the AmneziaWG device to
  Xray's userspace TUN and protected packet socket. AWG needs all bytes of an incoming packet.
  Only the stock WireGuard device clears the three reserved bytes. The socket and AWG share
  Xray's resolution of the peer address. Keep the Go dependency pinned in `native/libcore/go.mod`.
  The backend is [wireguard-go](https://github.com/shtorm-7/wireguard-go)
  ([MIT](../libcore/awg/LICENSE-wireguard-go)), also used in the OpenWrt core.

  After editing the protobuf, regenerate the Go file from the repository root with
  `protoc -I native/xray-patch -I native/build/xray-core --go_out=paths=source_relative:native/xray-patch proxy/wireguard/config.proto`.
  `TestAmneziaWGEndToEnd` uses loopback sockets and two in-memory network stacks. It exercises
  TCP and UDP over WireGuard, AWG 1, 2 and 3.1. The Qt and Go tests also read the Kotlin fixture
  `native/libcore/testdata/manual-amneziawg.json`.
