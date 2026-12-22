#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Tests clean_log.sh and update_crond.sh. No root needed.

HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPTS="${LIMCORE_TEST_SCRIPTS:-$HERE/../../root/etc/limcore/scripts}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAIL=0

ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; FAIL=1; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }
kib() { echo $(( $(wc -c < "$1") / 1024 )); }
fill() { dd if=/dev/zero of="$1" bs=1024 count="$2" 2>/dev/null; }
inode() { ls -i "$1" | awk '{print $1}'; }

# Runs the cleaner for about two cycles of one second.
run_cleaner() {
	LIMCORE_RUN_DIR="$TMP/run" LIMCORE_LOG_INTERVAL=1 sh "$SCRIPTS/clean_log.sh" &
	pid=$!
	sleep 2
	kill "$pid" 2>/dev/null
	wait "$pid" 2>/dev/null
}

mkdir -p "$TMP/run"
D="$TMP/run/daemon.log"
C="$TMP/run/core.log"

# Missing files: the cleaner keeps running and creates nothing.
LIMCORE_RUN_DIR="$TMP/run" LIMCORE_LOG_INTERVAL=1 sh "$SCRIPTS/clean_log.sh" &
pid=$!
sleep 2
check "keeps running with missing files" 'kill -0 $pid 2>/dev/null'
kill "$pid" 2>/dev/null; wait "$pid" 2>/dev/null
check "missing files not created" '[ ! -e "$D" ] && [ ! -e "$C" ] && [ ! -e "$D.1" ]'

# Rotation at 50 KiB keeps the inode; a writer holding the log writes into it.
fill "$C" 50
ino="$(inode "$C")"
exec 3>>"$C"
echo small > "$D"
run_cleaner
check "core.log rotated to .1" '[ "$(kib "$C.1")" -eq 50 ]'
check "core.log emptied" '[ ! -s "$C" ]'
check "core.log inode kept" '[ "$(inode "$C")" = "$ino" ]'
echo after-rotation >&3
check "held writer lands in log" 'grep -q after-rotation "$C"'
check "held writer not in .1" '! grep -q after-rotation "$C.1"'
check "small log untouched" '[ "$(cat "$D")" = small ] && [ ! -e "$D.1" ]'

# .1 replaced on the next rotation.
: > "$C"
dd if=/dev/zero bs=1024 count=60 2>/dev/null >&3
run_cleaner
check ".1 replaced on next rotation" '[ "$(kib "$C.1")" -eq 60 ]'
check "log emptied again" '[ ! -s "$C" ]'
exec 3>&-

# 49 KiB is not rotated.
fill "$D" 49
run_cleaner
check "49 KiB log untouched" '[ "$(kib "$D")" -eq 49 ] && [ ! -e "$D.1" ]'

# A runaway .1 is emptied in place, even with the log missing.
rm -f "$D"
fill "$D.1" 500
ino="$(inode "$D.1")"
fill "$C.1" 96
run_cleaner
check "runaway .1 emptied" '[ -e "$D.1" ] && [ ! -s "$D.1" ]'
check "runaway .1 inode kept" '[ "$(inode "$D.1")" = "$ino" ]'
check "96 KiB .1 kept" '[ "$(kib "$C.1")" -eq 96 ]'
check "missing log not created" '[ ! -e "$D" ]'

fill "$C" 1024
run_cleaner
check "burst retains just 96 KiB" '[ ! -s "$C" ] && [ "$(kib "$C.1")" -eq 96 ]'

# update_crond.sh passes the exit code of update_subscriptions.uc.
mkdir -p "$TMP/scripts"
for code in 0 3; do
	printf '#!/bin/sh\necho ran "$#" > "%s/ran"\nexit %s\n' "$TMP" "$code" > "$TMP/scripts/update_subscriptions.uc"
	chmod +x "$TMP/scripts/update_subscriptions.uc"
	rm -f "$TMP/ran"
	LIMCORE_SCRIPTS_DIR="$TMP/scripts" sh "$SCRIPTS/update_crond.sh"
	rc=$?
	check "update_crond.sh exit code $code" '[ "$rc" -eq "$code" ]'
	check "update_subscriptions.uc ran without arguments" '[ "$(cat "$TMP/ran")" = "ran 0" ]'
done

[ "$FAIL" -eq 0 ] && echo "all tests passed"
exit "$FAIL"
