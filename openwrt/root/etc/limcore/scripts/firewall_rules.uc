/* SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 *
 * The firewall as pure functions: settings() checks raw options, decision() says what happens to
 * which traffic, build() prints it as nft rules. No uci and no files here.
 */
'use strict';

import { device_mode, device_mac } from 'device_routes';

const MODES = {
	redirect: { tcp: 'redirect' },
	redirect_tproxy: { tcp: 'redirect', udp: 'tproxy' },
	redirect_tun: { tcp: 'redirect', udp: 'tun' },
	tun: { all: 'tun' }
};

const LAN_MODES = ['disabled', 'listed_only', 'except_listed'];
const LAN_LISTS = ['lan_direct', 'lan_proxy', 'lan_gaming_mode', 'lan_global_proxy'];
const WAN_LISTS = ['wan_proxy', 'wan_direct'];

const COMMON_PORTS = '22,53,80,143,443,465,587,853,873,993,995,8080,8443,9418';
const MEDIA_PORTS = '2053,2083,2087,2096';

const TELEGRAM = ['91.108.4.0/22', '91.108.8.0/22', '91.108.12.0/22', '91.108.16.0/22', '91.108.20.0/22',
	'91.108.56.0/22', '95.161.64.0/20', '149.154.160.0/20', '185.76.151.0/24'];

/* Interception by rules: names of the rules come back as these addresses from the core's DNS */
const FAKEIP_V4 = ['198.18.0.0/15'];
const FAKEIP_V6 = ['fc00::/18'];

/* Public resolvers whose DoH and DoT would go around FakeIP. Browsers reach Cloudflare's by name: cloudflare-dns.com
 * (104.16.248-249.249) and its chrome./mozilla. names (162.159.61.3-4, 172.64.41.3-4), not 1.1.1.1. */
const DOH_V4 = ['1.1.1.1', '1.0.0.1', '104.16.248.249', '104.16.249.249', '162.159.61.3', '162.159.61.4', '172.64.41.3',
	'172.64.41.4', '8.8.8.8', '8.8.4.4', '9.9.9.9', '149.112.112.112', '94.140.14.14', '94.140.15.15',
	'208.67.222.222', '208.67.220.220', '77.88.8.8', '77.88.8.1', '45.90.28.0/24', '45.90.30.0/24', '76.76.2.0/24', '76.76.10.0/24'];
const DOH_V6 = ['2606:4700:4700::1111', '2606:4700:4700::1001', '2606:4700::6810:f8f9', '2606:4700::6810:f9f9',
	'2a06:98c1:52::3', '2a06:98c1:52::4', '2803:f800:53::3', '2803:f800:53::4', '2001:4860:4860::8888', '2001:4860:4860::8844',
	'2620:fe::fe', '2620:fe::9', '2a10:50c0::ad1:ff', '2a10:50c0::ad2:ff', '2a02:6b8::feed:ff', '2a02:6b8:0:1::feed:ff'];

const MAX_LIST_ENTRIES = 100000;
/* The ports of a wide list's line without its own (TCP and UDP, so QUIC too): one set, not one per protocol */
const WIDE_PORTS = [['both', '80,443']];

const RESERVED_V4 = ['0.0.0.0/8', '10.0.0.0/8', '100.64.0.0/10', '127.0.0.0/8', '169.254.0.0/16', '172.16.0.0/12',
	'192.0.0.0/24', '192.0.2.0/24', '192.31.196.0/24', '192.52.193.0/24', '192.88.99.0/24', '192.168.0.0/16',
	'192.175.48.0/24', '198.18.0.0/15', '198.51.100.0/24', '203.0.113.0/24', '224.0.0.0/4', '240.0.0.0/4'];
const RESERVED_V6 = ['::/128', '::1/128', '::ffff:0:0/96', '100::/64', '64:ff9b::/96', '2001::/32', '2001:10::/28',
	'2001:20::/28', '2001:db8::/32', '2002::/16', 'fc00::/7', 'fe80::/10', 'ff00::/8'];

/* ---- Values. Each check returns the value rebuilt from what it recognised, or null. ---- */

function number(text, max) {
	const m = match(text, /^0*([1-9][0-9]{0,9})$/);	// leading zeros would mean octal
	const n = m ? +m[1] : null;
	return (n && n <= max) ? n : null;
}

function port(text) {
	return number(trim(text), 65535);
}

function port_range(text) {
	const m = match(trim(text), /^([0-9]+)(-([0-9]+))?$/);
	const from = m ? port(m[1]) : null;
	const to = length(m?.[3]) ? port(m[3]) : from;
	if (!from || !to || to < from)
		return null;
	return to > from ? `${from}-${to}` : `${from}`;
}

function mark_word(text) {
	if (match(text, /^0[xX][0-9a-fA-F]{1,8}$/))
		return hex(substr(text, 2));
	return text === '0' ? 0 : number(text, 0xffffffff);
}

/* fw4's `value` or `value/mask`. A mark that leaves no bit set would match all traffic. */
function mark(text) {
	const m = match(trim(text), /^([0-9a-fA-FxX]+)(\/([0-9a-fA-FxX]+))?$/);
	const value = m ? mark_word(m[1]) : null;
	const mask = length(m?.[3]) ? mark_word(m[3]) : 0xffffffff;
	return (value == null || !mask || !(value & mask)) ? null : { value: value & mask, mask };
}

function device_name(text) {
	return match(text, /^[A-Za-z0-9_.+-]{1,15}$/)?.[0];
}

function mac(text) {
	return device_mac({ mac: text });
}

/* The length of a mask that is a prefix, else null */
function prefix_of(mask) {
	let end = null;
	for (let i = 0; i < length(mask) * 8; i++) {
		const bit = mask[int(i / 8)] & (0x80 >> (i % 8));
		if (!bit)
			end ??= i;
		else if (end != null)
			return null;
	}
	return end ?? length(mask) * 8;
}

/* size: 4 or 16 bytes. { element } for a set, or { value, mask } for an IPv6 mask that is no prefix. */
function address(text, size) {
	const m = match(trim(text), /^([0-9a-fA-F.:]+)(\/([0-9a-fA-F.:]+))?$/);
	const bytes = m ? iptoarr(m[1]) : null;
	if (length(bytes) !== size)
		return null;

	let prefix = size * 8;
	if (length(m[3])) {
		if (match(m[3], /^(0|[1-9][0-9]{0,2})$/)) {
			prefix = +m[3];
			if (prefix > size * 8)
				return null;
		} else {
			const mask = iptoarr(m[3]);
			if (size !== 16 || length(mask) !== 16)
				return null;
			prefix = prefix_of(mask);
			if (prefix == null)
				return { value: arrtoip(map(bytes, (b, i) => b & mask[i])), mask: arrtoip(mask) };
		}
	}

	const net = map(bytes, (b, i) => b & (0xff << (8 - min(max(prefix - i * 8, 0), 8))) & 0xff);
	return { element: arrtoip(net) + (prefix < size * 8 ? `/${prefix}` : '') };
}

/* A text list of a rule (firewall.md, section 3a): { groups: [{ key, proto, ports, ip4, ip6 }], count, bad }.
 * A line is `address`, or `address tcp|udp ports`; # starts a comment. bare: [[proto, ports]] that a line without
 * ports stands for (the wide lists), null for every port. */
function address_list(text, bare) {
	let out = { groups: [], count: 0, bad: 0 }, by_key = {};
	for (let line in split(type(text) === 'string' ? text : '', '\n')) {
		line = trim(split(line, '#')[0]);
		if (line === '')
			continue;
		const m = !match(line, /[[:cntrl:]]/) && match(line, /^([0-9a-fA-F.:\/]+)([ \t]+(tcp|udp)[ \t]+([0-9,-]+))?$/);
		const a = m ? address(m[1], index(m[1], ':') >= 0 ? 16 : 4) : null;
		let ports = null;
		if (m && length(m[3])) {
			const ranges = map(split(m[4], ','), port_range);
			ports = (length(ranges) && !length(filter(ranges, (r) => r == null))) ? join(',', uniq(ranges)) : null;
		}
		if (!a?.element || (m && length(m[3]) && !ports) || out.count >= MAX_LIST_ENTRIES) {
			out.bad++;
			continue;
		}
		for (let pair in (ports ? [[m[3], ports]] : (bare ?? [[null, null]]))) {
			const proto = pair[0], list = pair[1];
			const key = list ? `${proto} ${list}` : '';
			let group = by_key[key];
			if (!group)
				push(out.groups, group = by_key[key] = { key, proto: list ? proto : null, ports: list, ip4: [], ip6: [] });
			push(index(a.element, ':') >= 0 ? group.ip6 : group.ip4, a.element);
		}
		out.count++;
	}
	return out;
}

/* ---- Settings ---- */

const is_node = (id) => !!length(id) && id !== 'nil';
const items = (value) => (value == null || value === '') ? [] : (type(value) === 'array' ? value : [value]);
const one_of = (list) => ((text) => (text in list) ? text : null);

/* raw: { config, infra, control, routing, server, dhcp: { option: value }, devices, rules, servers: [section] }.
 * problems receives a line for each value that was refused. */
function settings(raw, problems) {
	const checked = (what, value, check) => {
		/* Whether ^ and $ match at line breaks differs between ucode versions, so none may get past here */
		const good = ((type(value) in ['string', 'int']) && !match(`${value}`, /[[:cntrl:]]/)) ? check(`${value}`) : null;
		if (good == null)
			push(problems, sprintf('%s: ignoring invalid value %J', what, value));
		return good;
	};
	const option = (section, name, fallback, check) => {
		const value = raw[section]?.[name];
		return ((value ?? '') === '' ? null : checked(`${section}.${name}`, value, check)) ?? fallback;
	};
	const string = (section, name, fallback) => option(section, name, fallback ?? '', (text) => text);
	const list = (what, values, check) =>
		filter(map(items(values), (value) => checked(what, value, check)), (good) => good != null);
	const port_list = (what, values) => {
		let words = [];
		for (let item in items(values))
			push(words, ...(type(item) === 'string' ? filter(split(item, /[, ]+/), length) : [item]));
		return uniq(list(what, words, port_range));
	};
	const addresses = (what, v4, v6, macs) => {
		const four = list(`${what}_ipv4_ips`, v4, (text) => address(text, 4));
		const six = list(`${what}_ipv6_ips`, v6, (text) => address(text, 16));
		return {
			mac: uniq(list(`${what}_mac_addrs`, macs, mac)),
			ip4: uniq(map(four, (a) => a.element)),
			ip6: uniq(map(filter(six, (a) => a.element), (a) => a.element)),
			masked: filter(six, (a) => a.mask)
		};
	};

	const proxy_mode = option('config', 'proxy_mode', 'redirect_tproxy', one_of(keys(MODES)));
	const routing_mode = string('config', 'routing_mode', 'proxy_banned_ru');
	const custom = routing_mode === 'custom';
	/* Russia: only what a rule sends through the proxy reaches the core (section 3a). A game relayed by the core from
	 * its own ports split GTA Online's sessions. */
	const by_rules = routing_mode === 'proxy_banned_ru';

	let cfg = {
		custom,
		rules: by_rules,
		torrents: (by_rules || routing_mode === 'global') && string('config', 'no_proxy_torrents') === '1',
		doh: by_rules && string('config', 'block_doh', '1') === '1',
		groups: [],
		mechanisms: { ...MODES[proxy_mode] },
		tun_mode: proxy_mode in ['redirect_tun', 'tun'],
		ipv6: string('config', 'ipv6_support') === '1',
		redirect_port: option('infra', 'redirect_port', 5331, port),
		tproxy_port: option('infra', 'tproxy_port', 5332, port),
		tproxy_mark: option('infra', 'tproxy_mark', mark('101'), mark),
		self_mark: option('infra', 'self_mark', mark('100'), mark),
		tun_mark: option('infra', 'tun_mark', mark('102'), mark),
		tun_name: option('infra', 'tun_name', 'singtun0', device_name),
		lan_mode: option('control', 'lan_proxy_mode', 'disabled', one_of(LAN_MODES)),
		listen: null, ports: null, dns_port: null, lists: {}, servers: []
	};
	cfg.tun_accept = cfg.tun_mode && is_node(custom ? string('routing', 'default_outbound') : string('config', 'main_node'));

	if (cfg.mechanisms.udp === 'tproxy' && !is_node(string('config', 'main_udp_node')) &&
	    !(routing_mode in ['custom', 'proxy_banned_ru']))
		delete cfg.mechanisms.udp;

	const interfaces = raw.control?.listen_interfaces;
	if (length(items(interfaces)))
		cfg.listen = uniq(list('control.listen_interfaces', interfaces, device_name));

	for (let name in [...LAN_LISTS, ...WAN_LISTS])
		cfg.lists[name] = addresses(name, raw.control?.[`${name}_ipv4_ips`], raw.control?.[`${name}_ipv6_ips`],
			(name in LAN_LISTS) ? raw.control?.[`${name}_mac_addrs`] : null);
	for (let mode in ['direct', 'node'])
		cfg.lists[`device_${mode}`] = addresses('device', null, null,
			map(filter(raw.devices ?? [], (device) => device_mode(device) === mode), (device) => device.mac));
	cfg.lists.reserved = addresses('reserved', RESERVED_V4, RESERVED_V6);
	cfg.lists.telegram = addresses('telegram', TELEGRAM);
	cfg.lists.fakeip = addresses('fakeip', FAKEIP_V4, FAKEIP_V6);
	cfg.lists.doh = addresses('doh', DOH_V4, DOH_V6);

	if (by_rules) {
		const enabled = filter(raw.rules ?? [], (rule) => `${rule.enabled}` === '1');
		let lists = [];
		if (length(filter(enabled, (rule) => 'telegram' in items(rule.source))))
			push(lists, { name: 'telegram', text: join('\n', TELEGRAM) });
		const wide = string('config', 'rules_wide_ips') === '1';
		for (let list in raw.rule_lists ?? [])
			if (type(list) === 'object' && (wide || !list.wide))
				push(lists, list);
		let by_key = {};
		for (let list in lists) {
			/* A wide list is whole hosting networks: only their web ports are taken. Torrent peers on seedboxes there
			 * came through the proxy (the core does not see every BitTorrent flow as one) and the provider flagged it. */
			const parsed = address_list(list.text, list.wide ? WIDE_PORTS : null);
			if (parsed.bad)
				push(problems, sprintf('IP list %s: ignoring %d invalid lines', match(`${list.name}`, /^[A-Za-z0-9_.\/-]{1,128}$/) ? list.name : '?', parsed.bad));
			for (let group in parsed.groups) {
				let mine = by_key[group.key];
				if (!mine) {
					const name = `rules${length(cfg.groups) + 1}`;
					push(cfg.groups, mine = by_key[group.key] = { name, proto: group.proto, ports: group.ports });
					cfg.lists[name] = { mac: [], ip4: [], ip6: [], masked: [] };
				}
				push(cfg.lists[mine.name].ip4, ...group.ip4);
				push(cfg.lists[mine.name].ip6, ...group.ip6);
			}
		}
		for (let group in cfg.groups)
			for (let family in ['ip4', 'ip6'])
				cfg.lists[group.name][family] = uniq(cfg.lists[group.name][family]);
	}

	const wanted = raw.config?.routing_port;
	if (!by_rules && length(items(wanted)) && wanted !== 'all') {
		let ports;
		if (wanted in ['common', 'common_media']) {
			ports = port_list('infra.common_port', raw.infra?.common_port);
			if (!length(ports))
				ports = split(COMMON_PORTS, ',');
			if (wanted === 'common_media')
				push(ports, ...split(MEDIA_PORTS, ','));
		} else {
			ports = port_list('config.routing_port', wanted);
		}
		cfg.ports = { both: uniq(ports) };
	}

	/* dnsmasq's port 0 means it answers no DNS at all. By rules FakeIP needs every name asked of the core. */
	if ((by_rules || string('config', 'dns_through_vpn') === '1' || string('infra', 'dns_redirect', '1') === '1') &&
	    string('dhcp', 'dns_redirect') !== '1' && string('dhcp', 'port') !== '0')
		cfg.dns_port = option('dhcp', 'port', 53, port);

	for (let server in (string('server', 'enabled') === '1' ? (raw.servers ?? []) : [])) {
		if (`${server.enabled}` !== '1' || `${server.firewall}` !== '1')
			continue;
		const name = match(`${server['.name']}`, /[^A-Za-z0-9_-]|[[:cntrl:]]/) ? 'unnamed' : substr(`${server['.name']}`, 0, 64);
		const range = checked(`server ${name} port`, server.port, port_range);
		const networks = checked(`server ${name} network`, server.network ?? '', (text) => ({
			'': ['tcp', 'udp'], both: ['tcp', 'udp'], tcp: ['tcp'], udp: ['udp'],
			'tcp,udp': ['tcp', 'udp'], 'tcp udp': ['tcp', 'udp']
		}[text]));
		if (range && networks)
			push(cfg.servers, { name, range, networks });
	}
	return cfg;
}

/* ---- The decision ----
 *
 * Rows { test, list, then }: the first one that matches decides. pass leaves the packet alone, take
 * intercepts it, ports intercepts it on the configured ports, dest and node go on to that stage. */

const row = (test, list, then) => ({ test, list, then });

/* By rules (section 3a): only FakeIP, the user's proxy list and the rules' lists are taken */
function destination_by_rules(cfg, who) {
	let rows = [
		row('local', null, 'pass'),
		row('dst', 'fakeip', 'take'),
		row('dst', 'wan_proxy', 'take'),
		row('dst', 'reserved', 'pass')
	];
	if (who === 'node')
		return [...rows, row('any', null, 'take')];
	if (who === 'lan')
		push(rows, row('src', 'lan_global_proxy', 'take'));
	push(rows, row('dst', 'wan_direct', 'pass'));
	if (who === 'lan')
		push(rows, row('src', 'lan_gaming_mode', 'take'));
	for (let group in cfg.groups)
		push(rows, row('rules', group.name, 'take'));
	return [...rows, row('any', null, 'pass')];
}

/* By where the packet goes. who: lan (a device), node (a device with its own node), router */
function destination(cfg, who) {
	if (cfg.rules)
		return destination_by_rules(cfg, who);
	let rows = [
		row('local', null, 'pass'),
		row('dst', 'wan_proxy', who === 'node' ? 'take' : 'ports'),
		row('dst', 'reserved', 'pass')
	];
	if (who === 'node')
		return [...rows, row('any', null, 'take')];
	if (who === 'lan' && !cfg.custom)
		push(rows, row('src', 'lan_global_proxy', 'ports'));
	push(rows, row('dst', 'wan_direct', 'pass'));
	if (who === 'lan')
		push(rows, row('src', 'lan_gaming_mode', 'take'));
	return [...rows, row('any', null, 'ports')];
}

/* kind: redirect, tproxy or tun; hook: prerouting (stages start, dest, node) or output (start) */
function decision(cfg, kind, hook) {
	const replies = kind === 'redirect' ? [] : [row('reply', null, 'pass')];

	if (hook === 'output')
		return { start: [
			...(cfg.tun_mode ? [row('to_tun', null, 'pass')] : []),
			row('self', null, 'pass'), ...replies, ...destination(cfg, 'router')
		] };

	let start = [];
	/* The router's own packets come back through lo with the mark. Output decided about them, and policy
	 * routing delivers them here in any case, so anything but taking them would lose them. */
	if (kind === 'tproxy')
		push(start, row('lo_marked', null, 'take'), row('lo', null, 'pass'));
	if (cfg.listen)
		push(start, row('not_listen', null, 'pass'));
	if (cfg.tun_mode)
		push(start, row('from_tun', null, 'pass'));
	if (kind !== 'redirect')
		push(start, row('dns', null, 'pass'));
	push(start, row('self', null, 'pass'), ...replies,
		row('src', 'device_direct', 'pass'), row('src', 'device_node', 'node'));

	if (cfg.lan_mode === 'listed_only')
		push(start, row('src', 'lan_proxy', 'dest'), row('any', null, 'pass'));
	else if (cfg.lan_mode === 'except_listed')
		push(start, row('src', 'lan_direct', 'pass'), row('any', null, 'dest'));
	else
		push(start, row('any', null, 'dest'));

	return { start, dest: destination(cfg, 'lan'), node: destination(cfg, 'node') };
}

/* ---- nft ---- */

const quoted = (names) => `{ ${join(', ', map(names, (name) => `"${name}"`))} }`;

const is_marked = (m) => m.mask === 0xffffffff ? sprintf('meta mark 0x%x', m.value)
	: sprintf('meta mark & 0x%x == 0x%x', m.mask, m.value);

const set_mark = (m) => m.mask === 0xffffffff ? sprintf('meta mark set 0x%x', m.value)
	: sprintf('meta mark set meta mark & 0x%x | 0x%x', m.mask ^ 0xffffffff, m.value);

/* The matches for a list: any of them is a hit */
function in_list(cfg, name, side) {
	const list = cfg.lists[name];
	let out = [];
	if (length(list.mac))
		push(out, `ether saddr @limcore_${name}_mac`);
	if (length(list.ip4))
		push(out, `ip ${side} @limcore_${name}_ip4`);
	if (cfg.ipv6) {
		if (length(list.ip6))
			push(out, `ip6 ${side} @limcore_${name}_ip6`);
		push(out, ...map(list.masked, (a) => `ip6 ${side} & ${a.mask} == ${a.value}`));
	}
	return out;
}

function conditions(cfg, test, list) {
	switch (test) {
	case 'any': return [''];
	case 'local': return ['fib daddr type local'];
	case 'src': return in_list(cfg, list, 'saddr');
	case 'dst': return in_list(cfg, list, 'daddr');
	case 'rules': {
		const group = filter(cfg.groups, (g) => g.name === list)[0];
		const proto = group.proto === 'both' ? 'meta l4proto { tcp, udp } th' : group.proto;
		const ports = !group.ports ? '' : (index(group.ports, ',') >= 0 ? ` ${proto} dport { ${replace(group.ports, /,/g, ', ')} }`
			: ` ${proto} dport ${group.ports}`);
		return map(in_list(cfg, list, 'daddr'), (m) => m + ports);
	}
	case 'dns': return ['udp dport 53'];
	case 'self': return [is_marked(cfg.self_mark)];
	case 'reply': return ['ct direction reply'];
	case 'lo': return ['iifname "lo"'];
	case 'lo_marked': return [`iifname "lo" ${is_marked(cfg.tproxy_mark)}`];
	case 'from_tun': return [`iifname "${cfg.tun_name}"`];
	case 'to_tun': return [`oifname "${cfg.tun_name}"`];
	case 'not_listen': return [length(cfg.listen) ? `iifname != ${quoted(cfg.listen)}` : ''];
	}
}

const chain = (name, rules) => `chain ${name} {\n${join('', map(rules, (rule) => `\t${rule}\n`))}}\n`;

function set(name, kind, elements) {
	if (!length(elements))
		return '';
	return `set ${name} {\n\ttype ${kind}\n` + (kind === 'ether_addr' ? '' : '\tflags interval\n\tauto-merge\n') +
		`\telements = { ${join(', ', elements)} }\n}\n`;
}

function sets(cfg) {
	let out = '';
	for (let name, list in cfg.lists) {
		if (name === 'telegram' || (name === 'fakeip' && !cfg.rules) || (name === 'doh' && !cfg.doh))
			continue;
		out += set(`limcore_${name}_mac`, 'ether_addr', list.mac);
		out += set(`limcore_${name}_ip4`, 'ipv4_addr', list.ip4);
		out += set(`limcore_${name}_ip6`, 'ipv6_addr', cfg.ipv6 ? list.ip6 : []);
	}
	return out + set('limcore_ports', 'inet_service', cfg.ports?.both);
}

/* The rules that intercept */
function take(cfg, kind, hook) {
	if (kind === 'redirect')
		return [`meta l4proto tcp counter redirect to :${cfg.redirect_port}`];
	if (kind === 'tun')
		return [`counter ${set_mark(cfg.tun_mark)} accept`];
	if (hook === 'output')
		return [`counter ${set_mark(cfg.tproxy_mark)} accept`];
	const to = (nfproto, target) => `meta nfproto ${nfproto} meta l4proto udp counter ` +
		`tproxy ${target}:${cfg.tproxy_port} ${set_mark(cfg.tproxy_mark)} accept`;
	return [to('ipv4', 'ip to 127.0.0.1'), ...(cfg.ipv6 ? [to('ipv6', 'ip6 to [::1]')] : [])];
}

/* The chains of one mechanism on one hook; the first one is called name */
function chains(cfg, protocols, kind, hook, name) {
	// sing-box recognises peer handshakes, uTP and UDP trackers, but not
	// BEP 5 DHT. Drop only intercepted KRPC packets before TProxy/TUN.
	// @th starts at the UDP header. Match "d1:ad" / "d1:rd" plus a
	// dictionary key, or the compact IP prefix of a reply ("d2:ip6:").
	// A return here could expose a blocked device or forward a FakeIP.
	let guard = (cfg.torrents && ('udp' in protocols)) ? [
		'meta l4proto udp udp length >= 40 @th,64,40 { 0x64313a6164, 0x64313a7264 } @th,104,8 0x31-0x39 counter drop comment "!limcore: DHT"',
		'meta l4proto udp udp length >= 40 @th,64,56 0x64323a6970363a @th,168,32 0x313a7264 counter drop comment "!limcore: DHT IPv4"',
		'meta l4proto udp udp length >= 48 @th,64,64 0x64323a697031383a @th,272,32 0x313a7264 counter drop comment "!limcore: DHT IPv6"'
	] : [];
	let out = chain(`${name}_take`, [ ...guard, ...take(cfg, kind, hook) ]);

	if (cfg.ports) {
		let matches = length(cfg.ports.both) ? map(protocols, (protocol) => `${protocol} dport @limcore_ports`) : [];
		out += chain(`${name}_ports`, [...map(matches, (m) => `${m} counter goto ${name}_take`), 'counter return']);
	}

	const verdict = {
		pass: 'return', take: `goto ${name}_take`, ports: `goto ${name}_${cfg.ports ? 'ports' : 'take'}`,
		dest: `goto ${name}_dest`, node: `goto ${name}_node`
	};
	const stages = decision(cfg, kind, hook);
	for (let stage in ['node', 'dest', 'start']) {
		if (!stages[stage] || (stage === 'node' && !length(cfg.lists.device_node.mac)))
			continue;
		let rules = [];
		for (let r in stages[stage])
			push(rules, ...map(conditions(cfg, r.test, r.list), (match) => ltrim(`${match} counter ${verdict[r.then]}`)));
		out += chain(stage === 'start' ? name : `${name}_${stage}`, rules);
	}
	return out;
}

function build(cfg) {
	const family = cfg.ipv6 ? '' : 'meta nfproto ipv4 ';
	let base = { dstnat: [], mangle_prerouting: [], mangle_output: [] };
	let post = sets(cfg);

	if (cfg.dns_port && (!cfg.listen || length(cfg.listen))) {
		const from = cfg.listen ? `iifname ${quoted(cfg.listen)} ` : '';
		post += chain('limcore_dns', map(['udp', 'tcp'], (protocol) =>
			`${from}${protocol} dport 53 counter redirect to :${cfg.dns_port} comment "!limcore: DNS hijack"`));
		push(base.dstnat, 'jump limcore_dns');
	}

	for (let traffic, kind in cfg.mechanisms) {
		const protocols = traffic === 'all' ? ['tcp', 'udp'] : [traffic];
		const name = traffic === 'tcp' ? 'limcore_tcp' : 'limcore_udp';
		const enter = `${family}meta l4proto { ${join(', ', protocols)} } jump ${name}`;
		post += chains(cfg, protocols, kind, 'prerouting', name) + chains(cfg, protocols, kind, 'output', `${name}_out`);
		if (kind === 'redirect') {
			push(base.dstnat, enter);
			post += chain(`${name}_output`, ['type nat hook output priority filter - 105; policy accept;', `${enter}_out`]);
		} else {
			push(base.mangle_prerouting, enter);
			push(base.mangle_output, `${enter}_out`);
		}
	}
	for (let name, rules in base)
		if (length(rules))
			post += chain(name, rules);

	let forward = '', input = '';
	if (cfg.doh && (!cfg.listen || length(cfg.listen))) {
		/* What the rules take into the tun goes through forward as well */
		const from = (cfg.listen ? `iifname ${quoted(cfg.listen)} ` : '') +
			(cfg.tun_mode ? `iifname != "${cfg.tun_name}" oifname != "${cfg.tun_name}" ` : '');
		for (let family in ['ip', ...(cfg.ipv6 ? ['ip6'] : [])])
			forward += `${from}meta l4proto { tcp, udp } th dport { 443, 853 } ${family} daddr @limcore_doh_${family === 'ip' ? 'ip4' : 'ip6'} ` +
				'counter reject comment "!limcore: DoH"\n';
	}
	if (cfg.tun_accept) {
		forward += `oifname "${cfg.tun_name}" counter accept comment "!limcore: to the tun"\n`;
		input += `iifname "${cfg.tun_name}" counter accept comment "!limcore: from the tun"\n`;
	}
	for (let server in cfg.servers)
		for (let network in server.networks)
			input += `${network} dport ${server.range} counter accept comment "!limcore: server ${server.name}"\n`;

	return { forward, input, post };
}

export { settings, decision, build, address, address_list, mark, port_range, device_name };
