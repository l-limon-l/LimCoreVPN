#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Keeps the service's logs on tmpfs (RAM) small. Runs until procd kills it.

RUN_DIR="${LIMCORE_RUN_DIR:-/var/run/limcore}"
INTERVAL="${LIMCORE_LOG_INTERVAL:-180}"

# Size of a file in whole KiB (0 when missing).
size_kib() {
	[ -f "$1" ] || { echo 0; return; }
	echo $(( $(wc -c < "$1") / 1024 ))
}

# Rotation copies the log and then empties it in place (": >"). It never
# moves or recreates the file: the core keeps the log open and writes by
# inode, so after a mv its writes would go on into the moved file while the
# new log stayed empty, and nothing would cap the moved one any more.
check_log() {
	log="$1"
	if [ -s "$log" ] && [ "$(size_kib "$log")" -ge 50 ]; then
		cp "$log" "$log.1" && : > "$log"
	fi
	# A big .1 left by an older release whose writer still points at it.
	if [ -s "$log.1" ] && [ "$(size_kib "$log.1")" -ge 500 ]; then
		: > "$log.1"
	fi
}

while :; do
	for name in daemon.log core.log; do
		check_log "$RUN_DIR/$name" 2>/dev/null
	done
	sleep "$INTERVAL"
done
