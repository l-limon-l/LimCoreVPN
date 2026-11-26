#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l

# fw4 includes of the files the service writes
fw_include() { # <name> <position> [chain]
	local key="firewall.limcore_$1" section

	# Another include of the same file would load it twice
	for section in $(uci -q -X show firewall |
		sed -n "s#^firewall\.\([^.]*\)\.path='\{0,1\}/var/run/limcore/fw4_$1\.nft'\{0,1\}\$#\1#p"); do
		[ "$section" = "limcore_$1" ] || uci -q delete "firewall.$section"
	done

	uci -q batch <<-EOF
		set $key=include
		set $key.type=nftables
		set $key.path=/var/run/limcore/fw4_$1.nft
		set $key.position=$2
	EOF
	if [ -n "$3" ]; then
		uci -q set "$key.chain=$3"
	else
		uci -q delete "$key.chain"
	fi
}

fw_include forward chain-pre forward
fw_include input chain-pre input
fw_include post table-post
uci -q commit firewall
