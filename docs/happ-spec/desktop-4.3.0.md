# Happ Desktop 4.3.0 (Windows): observed behaviour

Clean-room notes for LimCore. Written from the shipped install (`C:\Program Files\FlyFrogLLC\Happ`),
its data folders, its UI texts and Happ's public provider docs
(happ.su/main/dev-docs/app-management). They describe what Happ does and which formats it uses,
never how its code is written; nothing here is copied from Happ's code, and LimCore's
implementations are written from these notes and from the upstream projects named below.

## Layout of the install

| Part | What it is |
|---|---|
| `Happ.exe` | Qt 6 / QML app (QML compiled into the exe), ZXing for QR codes |
| `happd.exe` | Windows service, one named pipe per session (`\\.\pipe\happd-<session>`), state in `C:\ProgramData\Happ\state.db` |
| `core\xray.exe` | Xray-core |
| `tun\sing-box.exe` | sing-box, one of the TUN providers |
| `tun2\tun2proxy-bin.exe`, `udpgw-server.exe` | tun2proxy (MIT), another TUN provider |
| `tun2\mullvad-split-tunnel.sys` | Mullvad's signed split-tunnel driver 1.1.1.0 (GPL-3, github.com/mullvad/win-split-tunnel) |
| `antifilter\antifilter.exe` | byedpi / ciadpi (MIT, github.com/hufrea/byedpi): a local SOCKS5 proxy that desyncs TLS/HTTP for DPI |
| `happ-tcping.exe`, `happ-diag.exe` | TCP ping helper and the diagnostic report tool |

## TUN providers

Settings → Tunnel: provider *Happ TUN* (default), *Xray TUN*, *Sing-box*, *tun2proxy*; mode
System / gVisor / Mixed for the ones that have a stack. Provider header `tun-type`:
`default | xray | singbox | tun2proxy` (desktop only), `tun-mode`: `system | gvisor`,
`custom-tunnel-config`: a full sing-box JSON (then "Not available when using custom sing-box
configuration" greys out the tunnel options).

- sing-box: a tun inbound (`auto_route`, `strict_route`, MTU 1500, chosen stack) whose `final`
  outbound is SOCKS to the core's local inbound (with its user/password, `udp_fragment`),
  DNS through that proxy (8.8.8.8, `prefer_ipv4`), `sniff` + `hijack-dns`, and the core
  processes themselves (`xray`, `sing-box`, `antifilter`) sent `direct` by `process_name`.
- tun2proxy: started with `--setup --proxy socks5://… --dns … --dns-addr …`, excluded routes
  passed as `--bypass <cidr>` (one per CIDR); stopped with CTRL+C sent to its hidden console,
  then killed if it hangs.

## Per-app split tunnelling (Windows)

Two mechanisms:
1. Xray `process` rules (what LimCore does today).
2. With "Direct connection for selected applications", Happ also drives Mullvad's driver: installs
   `mullvad-split-tunnel.sys` as a demand-start kernel service of its own name, opens
   `\\.\MULLVADSPLITTUNNEL`, registers its own WFP sublayer, sends the process tree and the
   configuration (the selected executables as NT device paths, `\Device\HarddiskVolumeN\…`),
   and tells the driver the tunnel's and the physical interface's addresses; the driver then
   moves sockets of those processes (and their children) to the physical interface, so their
   traffic and DNS never enter the TUN. If Mullvad VPN is installed (its own split-tunnel
   service exists), Happ does not touch the driver ("Mullvad Detected - Disabling SplitTunnel").
   The driver protocol is public in Mullvad's sources; implement from there.
   Matching: by full path, or by file name ("By Name" matches regardless of location).

## AntiFilter (byedpi)

A separate log tab, "AntiFilter log". When enabled the app starts `antifilter.exe` with the
arguments of the `advancedfragment` option (provider-delivered, closed beta, no published
syntax; empty means byedpi's defaults) and logs its startup time; on a crash the user is told to
restart it. byedpi's command line is documented in its README (`--split`, `--disorder`, `--oob`,
`--fake`, `--tlsrec`, `--auto`, …; listens on 1080 by default).
LimCore design (own): run byedpi on a random loopback port and chain the proxy outbounds through
it with `sockopt.dialerProxy` to a SOCKS outbound, the same way fragmentation is chained.

## dnstt ("DNSTTv")

Happ's own fallback channel to its own servers (`time-ntp.com` endpoints, Noise NK, dnstt
2020-04-13): when a subscription or provider check fails over HTTP it retries through a DNS
tunnel, probing ~90 public resolvers (`dnstt-probe.json`: blacklist / softFail / success, last
probe time). Tied to Happ's infrastructure, not reusable as is. Only the idea applies (a provider
could publish a dnstt endpoint as a subscription fallback).

## Smaller features

- Clock check: setting `Warnings/timeOutOfSyncWarning`, a popup "the date and time are set
  incorrectly". Trigger not observed statically. LimCore design (own): compare the `Date`
  header of subscription/update responses with the local clock; warn above 3 minutes
  (VMess and REALITY reject clients whose clock is off by more than about 2 minutes).
- QR code: "Select image with QR-Code" (image files) in the add dialog, besides the clipboard.
- UI scale 50–200 % with Ctrl+Wheel.
- `dont-use-filter`: Premium subscriptions may ship "only Wi-Fi"/"only mobile" server filters;
  this option shows every server anyway (mostly mobile).
- Push: `happd` registers with FCM (project `happ-proxy`) so providers can push parameters and
  announcements. Happ's infrastructure, not applicable.

## Desktop provider headers LimCore did not read (as of this note)

`tun-type`, `tun-mode`, `custom-tunnel-config`, `proxy-enable` / `tun-enable`,
`per-app-proxy-mode-windows|-linux|-macos`, `per-app-proxy-list-windows|linux|macos-add|-set`,
`per-app-proxy-list-invert`, `hide-vpn-icon`, `xray-tun-mtu`, `manual-block-user-agent`,
`subscription-alternative-hwid-enabled`, `noises-rand-range`, `dont-use-filter`, `color-profile`,
`no-limit-enabled` / `no-limit-xhttp-enabled`.
