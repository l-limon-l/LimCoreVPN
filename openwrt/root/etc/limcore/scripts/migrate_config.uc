#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * Brings the settings of an older LimCore to the current ones.
 */

'use strict';

import { cursor } from 'uci';

const CONF = 'limcore';

const REMOVED = {
	subscription: [ 'filter_nodes', 'filter_keywords' ],
	config: [
		'byedpi_enabled', 'byedpi_cmd_opts', 'byedpi_block_quic', 'byedpi_udp_over_tcp',
		'zapret_enabled', 'zapret_cmd_opts', 'zapret_qnum', 'zapret_mark', 'zapret_voice',
		'app_auto_update', 'app_auto_update_days', 'app_auto_update_hour',
		'china_dns_server', 'iran_dns_server',
		/* Russia intercepts by rules since 2.5.5: ports and calls are not looked at there */
		'proxy_calls', 'intercept_mode'
	],
	routing: [ 'bypass_cn_traffic' ],
	infra: [ 'byedpi_gid' ]
};

const COMSS = 'https://dns.comss.one/dns-query';
const REPLACED = {
	russia_dns_server: {
		'83.220.169.155': COMSS,
		'212.109.195.93': COMSS,
		'https://xbox-dns.ru/dns-query': COMSS
	},
	ping_url: {
		'https://limcore.org/ping/': 'https://www.gstatic.com/generate_204'
	}
};

const GONE = [ 'byedpi-out', 'zapret-out' ];

const uci = cursor();
let changed = false;

function attempt(step) {
	try {
		step();
	} catch (e) {
		warn(`limcore migration: ${e}\n`);
	}
}

function store(section, option, value) {
	attempt(() => {
		if (uci.set(CONF, section, option, value))
			changed = true;
	});
}

function remove(section, option) {
	attempt(() => {
		if (uci.get(CONF, section, option) != null && uci.delete(CONF, section, option))
			changed = true;
	});
}

function sections() {
	let list = [];
	uci.foreach(CONF, null, (s) => { push(list, s); });
	return list;
}

function add_migration() {
	if (uci.get(CONF, 'migration') == null && uci.set(CONF, 'migration', 'limcore'))
		changed = true;
}

function fix_log_levels() {
	for (let section in [ 'config', 'server' ])
		if (uci.get(CONF, section) != null && uci.get(CONF, section, 'log_level') == null)
			store(section, 'log_level', section == 'config' ? 'debug' : 'warn');
}

function drop_all_ports() {
	if (uci.get(CONF, 'config', 'routing_port') == 'all')
		remove('config', 'routing_port');
}

/* China and Iran were dropped in 2.5.3: their routers keep the VPN for everything (Global), the
 * closest of the modes left (both sent all but the home country through the proxy). */
function drop_countries() {
	let mode = uci.get(CONF, 'config', 'routing_mode');
	if (mode == 'bypass_cn' || mode == 'bypass_ir')
		store('config', 'routing_mode', 'global');
}

function drop_removed() {
	for (let section, options in REMOVED)
		for (let option in options)
			remove(section, option);
}

function replace_addresses() {
	for (let s in sections())
		for (let option, values in REPLACED)
			if (s['.type'] == 'limcore' && type(s[option]) == 'string' && values[s[option]])
				store(s['.name'], option, values[s[option]]);
}

function main_node(s) {
	if (length(s.main_urltest_nodes))
		return 'urltest';

	for (let node in sections())
		if (node['.type'] == 'node' && !length(node.member_of))
			return node['.name'];

	return 'nil';
}

function substitute(s, option) {
	if (s['.type'] == 'limcore' && option == 'main_node')
		return main_node(s);
	if (s['.type'] == 'limcore' && option == 'main_udp_node')
		return 'same';
	if (s['.type'] == 'proxy_ru_rule' && option == 'node')
		return 'main-out';
	return 'direct-out';
}

function replace_gone(s, option, value) {
	if (type(value) != 'array') {
		if (value in GONE)
			store(s['.name'], option, substitute(s, option));
	} else if (length(filter(value, (v) => v in GONE))) {
		let other = substitute(s, option);
		store(s['.name'], option, uniq(map(value, (v) => (v in GONE) ? other : v)));
	}
}

function fix_outbounds() {
	for (let s in sections())
		for (let option, value in s)
			if (substr(option, 0, 1) != '.')
				attempt(() => replace_gone(s, option, value));
}

if (uci.load(CONF)) {
	for (let step in [ add_migration, fix_log_levels, drop_all_ports, drop_countries, drop_removed, replace_addresses, fix_outbounds ])
		attempt(step);

	if (changed)
		attempt(() => uci.commit(CONF));
}
