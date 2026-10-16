# Mullvad split tunnel driver

`mullvad-split-tunnel.sys` 1.3.0.0, Mullvad's kernel driver for per-app split tunnelling, signed by
Mullvad VPN AB (the same file as `x86_64-pc-windows-msvc/split-tunnel/` in
github.com/mullvad/mullvadvpn-app-binaries, "Update binaries for win-split-tunnel to 1.3.0.0").

- Source: https://github.com/mullvad/win-split-tunnel (tag 1.3.0.0)
- License: GPL-3.0-or-later or MPL-2.0, at the recipient's option (LimCore uses it under MPL-2.0)
- SHA-256: `10cf25bbcfe51fd663a1fec88a98e9b858f3a579589bb2ec496b66e4fdd1b201`

LimCore's service installs it as the kernel service `LimCoreSplitTunnel` and drives it through its
public interface (`native/libcore/cmd/limcore-core/splittunnel_windows.go`). The file is checked by
SHA-256 when it's staged (`windows/cmake/CoreFiles.cmake`); replace both together.
