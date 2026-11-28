#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 *
 * Writes the firewall files that fw4 includes into its table; firewall_rules.uc decides what is in them.
 */
'use strict';

import { readfile, writefile, rename, unlink, mkdir } from 'fs';
import { cursor } from 'uci';
import { settings, build } from 'firewall_rules';
import { addressLists } from 'routing_lists';

const OPTIONS = {
	config: ['routing_mode', 'proxy_mode', 'ipv6_support', 'routing_port', 'proxy_calls', 'main_node', 'main_udp_node',
		'dns_through_vpn', 'intercept_mode', 'rules_wide_ips', 'block_doh'],
	infra: ['common_port', 'redirect_port', 'tproxy_port', 'tproxy_mark', 'self_mark', 'tun_name', 'tun_mark',
		'dns_redirect'],
	control: ['listen_interfaces', 'lan_proxy_mode'],
	routing: ['default_outbound'],
	server: ['enabled']
};
for (let list in ['lan_direct', 'lan_proxy', 'lan_gaming_mode', 'lan_global_proxy', 'wan_proxy', 'wan_direct'])
	for (let kind in ['mac_addrs', 'ipv4_ips', 'ipv6_ips'])
		push(OPTIONS.control, `${list}_${kind}`);

function read_config() {
	const uci = cursor();
	uci.load('limcore');
	uci.load('dhcp');

	let raw = { dhcp: {} };
	for (let section, names in OPTIONS) {
		raw[section] = {};
		for (let name in names)
			raw[section][name] = uci.get('limcore', section, name);
	}
	for (let name in ['dns_redirect', 'port'])
		raw.dhcp[name] = uci.get('dhcp', '@dnsmasq[0]', name);
	for (let key, kind in { devices: 'device', rules: 'proxy_ru_rule', servers: 'server' }) {
		raw[key] = [];
		uci.foreach('limcore', kind, (section) => { push(raw[key], section); });
	}

	/* The cached address lists of the enabled rules, for interception by rules */
	const dir = getenv('LIMCORE_IPLIST_DIR') || '/etc/limcore/iplists';
	let seen = {};
	raw.rule_lists = [];
	for (let rule in raw.rules) {
		if (`${rule.enabled}` !== '1')
			continue;
		for (let source in (type(rule.source) === 'array' ? rule.source : [rule.source]))
			for (let list in addressLists(source)) {
				if (seen[list.path])
					continue;
				seen[list.path] = true;
				const text = readfile(`${dir}/${list.file}`);
				if (text != null)
					push(raw.rule_lists, { name: list.path, wide: list.wide, text });
			}
	}
	return raw;
}

/* Every temporary file is complete before the first rename */
function write_files(dir, files) {
	mkdir(dir);
	const temporary = (name) => `${dir}/.${name}.new`;
	let ok = true;
	for (let name, text in files) {
		writefile(temporary(name), text);
		ok = ok && readfile(temporary(name)) === text;
	}
	for (let name in files) {
		ok = ok && rename(temporary(name), `${dir}/${name}`) === true;
		if (!ok)
			unlink(temporary(name));
	}
	return ok;
}

let problems = [];
const rules = build(settings(read_config(), problems));
for (let problem in problems)
	warn(`firewall: ${problem}\n`);

const dir = getenv('LIMCORE_FW_DIR') || '/var/run/limcore';
if (!write_files(dir, { 'fw4_forward.nft': rules.forward, 'fw4_input.nft': rules.input, 'fw4_post.nft': rules.post })) {
	warn(`firewall: cannot write to ${dir}\n`);
	exit(1);
}
