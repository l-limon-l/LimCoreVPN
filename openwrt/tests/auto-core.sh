#!/bin/sh
set -eu
src="$(dirname "$0")/../root/usr/bin/limcore-update"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
sed -n '/^core_newer()/,/^}/p' "$src" > "$work/comparison"
. "$work/comparison"
v=1.14.10-extended-2.7.
core_newer "$v"6 "$v"10
core_newer "$v"6-lite "$v"7-lite
for other in "$v"6 "$v"5 "$v"7-lite invalid; do
	if core_newer "$v"6 "$other"; then exit 1; fi
done
# Exercise the cron dispatch without touching any installed package.
sed -n '/^if .*--if-newer.*then$/,$p' "$src" > "$work/dispatch"
installed_version() { echo 2.5.13; }
latest_version() { echo 2.5.13; }
core_pending() { CORE_NOW="$v"6; CORE_NEXT="$v"7; }
ucode() {
	test "$1" = /usr/share/limcore/scripts/auto_core.uc
	test "$2" = "$v"6 && test "$3" = "$v"7
	echo dispatched
}
C= N= G=
set -- --if-newer
( . "$work/dispatch" ) > "$work/result"
grep -q '^dispatched$' "$work/result"
grep -q '^LIMCORE_UPDATE_RC=0$' "$work/result"
echo "auto core passed"
