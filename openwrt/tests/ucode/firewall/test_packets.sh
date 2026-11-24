#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Real packets through the generated firewall, in network namespaces of its own (root, nft, ip, python3,
# ucode). ONLY=<part of a title> runs some of the configurations.

cd "$(dirname "$0")" || exit 1
PREFIX="lcfw$$"
NAMES="router internet guest plain direct node gaming global listed unproxied"

cleanup() {
	for name in $NAMES; do
		ip netns pids "$PREFIX-$name" 2>/dev/null | xargs -r kill -9 2>/dev/null
		ip netns del "$PREFIX-$name" 2>/dev/null
	done
}
trap cleanup EXIT
trap 'exit 130' INT TERM

timeout -k 5 900 python3 -I test_packets.py main "$PREFIX"
code=$?

cat <<'EOF'
Not tested here: the nft of the router (this one is below 1.0.8; nft -c on the router has to accept the files),
fw4 itself (its base chains are imitated), interfaces without Ethernet (PPP, WireGuard), flow offloading;
in mode tun and for UDP in redirect_tun the row "already going to the tun", whose outcome is the same either way.
EOF
exit $code
