#!/bin/sh
# Tests of rpcd's methods, core management and imports (module 7). The modules import each other by their paths
# on the router: they are copied into /tmp with the paths of the copy.
# Usage (WSL or a router): sh openwrt/tests/rpc/run_tests.sh [test ...]
here=$(cd "$(dirname "$0")" && pwd)
pkg="$here/../../root"
work=$(mktemp -d /tmp/limcore-rpc.XXXXXX) || exit 1
trap 'rm -rf "$work"' EXIT
mkdir "$work/stub"
cp "$here"/stub/*.uc "$work/stub/"
for f in "$here"/*.uc "$pkg"/etc/limcore/scripts/*.uc "$pkg"/usr/share/limcore/scripts/core_mgmt.uc "$pkg"/usr/share/limcore/scripts/import_conf.uc; do
	sed "s#'/etc/limcore/scripts/\([a-z_]*\.uc\)'#'$work/\1'#" "$f" >"$work/${f##*/}"
done
failed=0
for t in ${*:-$(cd "$work" && ls test_*.uc)}; do
	LIMCORE_TEST_DIR="$work" LIMCORE_TEST_UCI="$work/uci.json" $(command -v timeout >/dev/null && echo timeout 120) ucode -S -L "$work/stub" "$work/$t" || failed=1
done
exit $failed
