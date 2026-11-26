#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Runs the tests in tests/ucode/<module>/test_*.uc beside the package's scripts. Works in WSL and on the
# router itself (copy openwrt/tests and openwrt/root there); do both: their ucode differs in regexes.
#   openwrt/tests/ucode.sh [module...]
here=$(cd "$(dirname "$0")" && pwd)
scripts="$here/../root/etc/limcore/scripts"
tmp=$(mktemp -d) || exit 1
trap 'rm -rf "$tmp"' EXIT
[ $# -gt 0 ] || set -- $(ls "$here/ucode")
failed=0
for module; do
	rm -rf "$tmp/t"; mkdir "$tmp/t"
	for f in "$scripts"/*.uc $(find "$here/ucode/$module" -type f); do
		case "$f" in
			"$scripts"/*) to="$tmp/t/${f##*/}" ;;
			*) to="$tmp/t/${f#"$here/ucode/$module/"}" ;;
		esac
		mkdir -p "${to%/*}"
		tr -d '\r' < "$f" > "$to"
	done
	for t in "$tmp"/t/test_*.uc; do
		echo "== $module: ${t##*/}"
		# The stubs replace uci and ubus for the modules that import them.
		(cd "$tmp/t" && ucode -L "$tmp/t/stub" -L "$tmp/t" "$t" "$tmp/t" > "$tmp/out" 2>&1) || failed=1
		tail -n "${TAIL:-3}" "$tmp/out"
	done
done
exit $failed
