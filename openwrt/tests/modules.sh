#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-only
# Imports every ucode module of the package in the real ucode runtime. Some ucode
# releases (OpenWrt 25.12's) refuse an `export function` without the `;` after its
# body, which took down every script importing dns_policy.uc and support.uc.
# Run from the repository root on OpenWrt (or with ucode and its uci/ubus/fs modules).
dir=openwrt/root/etc/limcore/scripts
fail=0
for f in "$dir"/*.uc; do
	grep -q '^export ' "$f" || continue
	name=$(basename "$f" .uc)
	if ! out=$(ucode -L "$dir" -e "import * as m from '$name';" 2>&1); then
		echo "FAIL $f"; echo "$out" | head -8; fail=1
	fi
done
[ $fail = 0 ] && echo "modules: all import"
exit $fail
