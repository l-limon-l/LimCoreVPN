#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Keeps the service's logs on tmpfs (RAM) small. Runs until procd kills it.

RUN_DIR="${LIMCORE_RUN_DIR:-/var/run/limcore}"
INTERVAL="${LIMCORE_LOG_INTERVAL:-5}"
umask 077
case "$INTERVAL" in ''|0|*[!0-9]*) INTERVAL=5;; esac

# A writer may keep the inode open. Never rename it or copy an unbounded burst.
rotate() {
	local file="$1"
	if [ -s "$file" ] && [ "$(wc -c < "$file")" -ge 51200 ]; then
		tail -c 98304 "$file" > "$file.1" || : > "$file.1"
		: > "$file"
	fi
	if [ -s "$file.1" ] && [ "$(wc -c < "$file.1")" -gt 98304 ]; then
		: > "$file.1"
	fi
}

# One line per 30 s. CPU is the share of all CPU time, not a lifetime average.
sample() {
	local pid ticks total start rss threads avail ct cpu
	pid=$(ubus call service list '{"name":"limcore"}' 2>/dev/null | jsonfilter -e '@.limcore.instances.limcore.pid')
	case "$pid" in ''|*[!0-9]*) return;; esac
	read -r _ user nice sys idle wait irq soft steal _ < /proc/stat || return
	total=$((user+nice+sys+idle+wait+irq+soft+steal))
	read -r statline < "/proc/$pid/stat" || return
	set -- ${statline##*) }
	[ "$#" -ge 20 ] || return
	ticks=$((${12}+${13}))
	start=${20}
	threads=${18}
	cpu=na
	if [ "$start" = "$previous" ] && [ "$total" -gt "$last_total" ] && [ "$ticks" -ge "$last_ticks" ]; then
		cpu=$(( (ticks-last_ticks)*1000/(total-last_total) ))
		cpu="$((cpu/10)).$((cpu%10))"
	fi
	previous=$start last_total=$total last_ticks=$ticks
	rss=$(awk '/^VmRSS:/{print $2}' "/proc/$pid/status")
	avail=$(awk '/^MemAvailable:/{print $2}' /proc/meminfo)
	ct=na
	[ ! -r /proc/sys/net/netfilter/nf_conntrack_count ] || read -r ct < /proc/sys/net/netfilter/nf_conntrack_count
	printf '%s [RUNTIME] pid=%s cpu_pct=%s rss_kib=%s available_kib=%s threads=%s ct=%s\n' \
		"$(date '+%Y-%m-%d %H:%M:%S')" "$pid" "$cpu" "$rss" "$avail" "$threads" "$ct" >> "$RUN_DIR/daemon.log"
}

elapsed=30
while :; do
	if [ "$elapsed" -ge 30 ] && [ "$RUN_DIR" = /var/run/limcore ]; then
		sample 2>/dev/null
		elapsed=0
	fi
	for name in daemon.log core.log; do
		rotate "$RUN_DIR/$name" 2>/dev/null
	done
	sleep "$INTERVAL"
	elapsed=$((elapsed+INTERVAL))
done
