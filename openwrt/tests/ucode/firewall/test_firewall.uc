#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 *
 * ucode -L stub test_firewall.uc   (from this folder)
 */
'use strict';

import { readfile, writefile, popen, lsdir, stat, unlink } from 'fs';
import { settings, decision, build, address, mark, port_range, device_name } from 'firewall_rules';

let checks = 0, failures = 0;

function equal(what, got, want) {
	checks++;
	if (sprintf('%J', got) === sprintf('%J', want))
		return;
	failures++;
	printf('FAIL %s\n  got  %J\n  want %J\n', what, got, want);
}

const each = (rows, check) => { for (let row in rows) check(...row); };

const has = (what, text, part) => equal(`${what}: has ${part}`, index(text, part) >= 0, true);
const hasnt = (what, text, part) => equal(`${what}: has no ${part}`, index(text, part) >= 0, false);

function make(raw) {
	let problems = [];
	const cfg = settings(raw, problems);
	return { cfg, problems, ...build(cfg) };
}

/* ---- Values ---- */

const a = (text, size) => { const r = address(text, size); return r?.element ?? (r ? `${r.value}&${r.mask}` : null); };
each([
	['1.2.3.4', 4, '1.2.3.4'], ['1.2.3.4/32', 4, '1.2.3.4'], ['1.2.3.4/20', 4, '1.2.0.0/20'], ['1.2.3.4/0', 4, '0.0.0.0/0'],
	[' 1.2.3.4 ', 4, '1.2.3.4'], ['1.2.3.4/33', 4, null], ['1.2.3.4/', 4, null], ['1.2.3', 4, null], ['1.2.3.256', 4, null],
	['1.2.3.4/255.0.0.0', 4, null], ['1.2.3.4/-1', 4, null], ['1.2.3.4/08', 4, null], ['::1', 4, null], ['', 4, null],
	['1.2.3.4', 16, null], ['2a00::1', 16, '2a00::1'], ['2A00::FF', 16, '2a00::ff'], ['2a00:1:2:3::1/64', 16, '2a00:1:2:3::/64'],
	['::/0', 16, '::/0'], ['::1/129', 16, null], ['::1234/::ffff', 16, '::1234&::ffff'], ['2a00::1234/::ffff', 16, '::1234&::ffff'],
	['2a00::1/ffff::', 16, '2a00::/16'], ['2a00::1/::', 16, '::/0'], ['::1/1.2.3.4', 16, null], ['fe80::1%eth0', 16, null],
	['::1/ffff', 16, null], ['1.2.3.4;', 4, null], ['1.2.3.4, 5.6.7.8', 4, null]
], (text, size, want) => equal(`address ${text}`, a(text, size), want));

each([
	['100', [100, 0xffffffff]], ['0x64', [100, 0xffffffff]], ['0X64/0xFF', [100, 255]], ['0x164/0xff', [0x64, 255]],
	['100/255', [100, 255]], ['0xffffffff', [0xffffffff, 0xffffffff]], ['4294967296', null], ['0x100000000', null], ['0', null],
	['0x100/0xff', null], ['1/0', null], ['', null], ['-1', null], ['^1', null], ['1/', null], ['/1', null], ['0x', null],
	['1/2/3', null], ['1 accept', null], ['1;', null]
], (text, want) => {
	const m = mark(text);
	equal(`mark ${text}`, m ? [m.value, m.mask] : null, want);
});

each([
	['1', '1'], ['080', '80'], ['65535', '65535'], ['65536', null], ['0', null], ['10-20', '10-20'], ['10-10', '10'], ['20-10', null],
	['10-', null], ['-10', null], ['1-2-3', null], ['0-5', null], ['80}', null], ['http', null], ['', null], ['99999999999999999999', null]
], (text, want) => equal(`port ${text}`, port_range(text), want));

each([
	['br-lan', 'br-lan'], ['eth0.10', 'eth0.10'], ['pppoe-wan', 'pppoe-wan'], ['', null], ['a b', null], ['eth*', null],
	['a"', null], ['a;b', null], ['0123456789abcdef', null], ['a/b', null], ['$x', null], ['@x', null]
], (text, want) => equal(`interface ${text}`, device_name(text), want));

/* ---- Settings ---- */

each([
	['redirect', { tcp: 'redirect' }], ['redirect_tproxy', { tcp: 'redirect', udp: 'tproxy' }],
	['redirect_tun', { tcp: 'redirect', udp: 'tun' }], ['tun', { all: 'tun' }],
	[null, { tcp: 'redirect', udp: 'tproxy' }], ['nonsense', { tcp: 'redirect', udp: 'tproxy' }]
], (mode, want) => equal(`mechanisms ${mode}`, make({ config: { proxy_mode: mode } }).cfg.mechanisms, want));

each([
	[null, null, 'tproxy'], ['proxy_banned_ru', 'nil', 'tproxy'], ['custom', null, 'tproxy'], ['global', null, null],
	['global', 'nil', null], ['global', 'n1', 'tproxy'], ['bypass', '', null], ['bypass', 'same', 'tproxy']
], (mode, node, want) => {
	equal(`udp node ${mode} ${node}`, make({ config: { routing_mode: mode, main_udp_node: node } }).cfg.mechanisms.udp, want);
	equal(`udp tun ${mode} ${node}`, make({ config: { routing_mode: mode, main_udp_node: node, proxy_mode: 'redirect_tun' } })
		.cfg.mechanisms.udp, 'tun');
});

const COMMON = ['22', '53', '80', '143', '443', '465', '587', '853', '873', '993', '995', '8080', '8443', '9418'];
const MEDIA = ['2053', '2083', '2087', '2096'];
const CALLS = ['19294-19344', '50000-51412', '51414-65530', '3478-3497', '16384-16387', '16393-16402'];
each([
	[null, null, null], ['', null, null], ['all', null, null], [[], null, null], ['common', null, COMMON],
	['common_media', null, [...COMMON, ...MEDIA]], ['common', '1,2-3', ['1', '2-3']], ['common', 'x', COMMON],
	['80,443, 1000-2000', null, ['80', '443', '1000-2000']], [['80', '443'], null, ['80', '443']], ['80,80', null, ['80']],
	['x', null, []], ['80,x,', null, ['80']]
], (port, infra, want) => {
	const raw = { config: { routing_port: port }, infra: { common_port: infra } };
	equal(`routing_port ${port}`, make(raw).cfg.ports?.both, want);
	raw.config.proxy_calls = '1';
	const cfg = make(raw).cfg;
	equal(`calls ${port}`, cfg.ports?.both, want ? [...want, ...CALLS] : null);
	equal(`telegram ${port}`, cfg.ports?.telegram, want ? true : null);
});

const steam = [{ enabled: '1', source: 'steam' }];
each([
	[null, steam, '443', ['27015-27050']], ['global', steam, '443', []], ['custom', steam, '443', []],
	[null, [{ enabled: '0', source: 'steam' }], '443', []], [null, [{ enabled: '1', source: 'other' }], '443', []],
	[null, [{ enabled: '1', source: ['a', 'steam'] }], '443', ['27015-27050']], [null, [{ source: 'steam' }], '443', []],
	[null, steam, 'all', null]
], (mode, rules, port, want) => equal(`steam ${mode} ${rules} ${port}`, make({ config: { routing_mode: mode, routing_port: port }, rules }).cfg.ports?.tcp, want));

each([
	[{}, {}, {}, 53], [{}, { dns_redirect: '0' }, {}, null], [{ dns_through_vpn: '1' }, { dns_redirect: '0' }, {}, 53],
	[{}, {}, { dns_redirect: '1' }, null], [{ dns_through_vpn: '1' }, {}, { dns_redirect: '1' }, null],
	[{}, {}, { port: '5353' }, 5353], [{}, {}, { port: 'x' }, 53], [{}, {}, { port: '0' }, null]
], (config, infra, dhcp, want) => equal(`dns ${config} ${infra} ${dhcp}`, make({ config, infra, dhcp }).cfg.dns_port, want));

each([
	[{ proxy_mode: 'tun', main_node: 'n' }, null, true], [{ proxy_mode: 'redirect_tun', main_node: 'n' }, null, true],
	[{ proxy_mode: 'tun', main_node: 'nil' }, null, false], [{ proxy_mode: 'tun' }, 'n', false], [{ main_node: 'n' }, null, false],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'n' }, 'nil', false],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'nil' }, 'direct-out', true],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'n' }, null, false]
], (config, outbound, want) => {
	const r = make({ config, routing: { default_outbound: outbound } });
	equal(`tun accept ${config} ${outbound}`, [r.forward, r.input], want ?
		['oifname "singtun0" counter accept comment "!limcore: to the tun"\n',
		 'iifname "singtun0" counter accept comment "!limcore: from the tun"\n'] : ['', '']);
});

each([
	[{ enabled: '1', firewall: '1', port: '443', network: 'tcp' }, ['tcp dport 443']],
	[{ enabled: '1', firewall: '1', port: '443', network: 'udp' }, ['udp dport 443']],
	[{ enabled: '1', firewall: '1', port: '1-5' }, ['tcp dport 1-5', 'udp dport 1-5']],
	[{ enabled: '1', firewall: '1', port: '1', network: 'both' }, ['tcp dport 1', 'udp dport 1']],
	[{ enabled: '1', firewall: '1', port: '1', network: 'sctp' }, []], [{ enabled: '1', firewall: '1' }, []],
	[{ enabled: '1', port: '443' }, []], [{ firewall: '1', port: '443' }, []], [{ enabled: '0', firewall: '1', port: '443' }, []]
], (server, want) => {
	const servers = [{ '.name': 'srv', ...server }];
	equal(`server ${server}`, make({ server: { enabled: '1' }, servers }).input,
		join('', map(want, (rule) => `${rule} counter accept comment "!limcore: server srv"\n`)));
	equal(`servers off ${server}`, make({ servers }).input, '');
});

const MACS = ['00:00:00:00:00:01', '00:00:00:00:00:02', '00:00:00:00:00:03', '00:00:00:00:00:04', '00:00:00:00:00:05'];
const devices = [
	{ mac: MACS[0], vpn_mode: 'direct' }, { mac: uc(MACS[1]), vpn_mode: 'node', vpn_node: 'n' }, { mac: MACS[2], vpn_node: 'n' },
	{ mac: MACS[3], vpn_mode: 'block' }, { mac: MACS[4], vpn_mode: 'node' }, { mac: 'zz', vpn_mode: 'direct' }
];
{
	const made = make({ devices }), cfg = made.cfg, problems = made.problems;
	equal('direct devices', cfg.lists.device_direct.mac, [MACS[0]]);
	equal('node devices', cfg.lists.device_node.mac, [MACS[1], MACS[2]]);
	equal('a bad mac is reported', problems, ['device_mac_addrs: ignoring invalid value "zz"']);
}

/* One string instead of a list */
{
	const cfg = make({ control: { listen_interfaces: 'br-lan', lan_proxy_ipv4_ips: '1.1.1.1', wan_direct_ipv6_ips: '2a00::/16' } }).cfg;
	equal('string lists', [cfg.listen, cfg.lists.lan_proxy.ip4, cfg.lists.wan_direct.ip6], [['br-lan'], ['1.1.1.1'], ['2a00::/16']]);
}

/* ---- The decision: a packet is the set of things true about it ---- */

function verdict(cfg, kind, hook, packet) {
	const stages = decision(cfg, kind, hook);
	let stage = 'start';
	while (true) {
		let then = null;
		for (let r in stages[stage])
			if (r.test === 'any' || ((r.list ? `${r.test} ${r.list}` : r.test) in packet)) {
				then = r.then;
				break;
			}
		if (!(then in ['dest', 'node']))
			return then;
		stage = then;
	}
}

/* [packet, verdict by proxy kind ('all' or an object), config] for a device's packet */
const by = (want, kind) => type(want) === 'object' ? want[kind] : want;
const P = 'pass', T = 'take', L = 'ports';
const ROWS = [
	[[], L], [['not_listen'], P], [['not_listen', 'src device_node'], P], [['from_tun'], { redirect: L, tproxy: L, tun: P }],
	[['dns'], { redirect: L, tproxy: P, tun: P }], [['self'], P], [['reply'], { redirect: L, tproxy: P, tun: P }],
	[['lo'], { redirect: L, tproxy: P, tun: L }], [['lo', 'lo_marked', 'dns'], { redirect: L, tproxy: T, tun: P }],
	[['lo', 'lo_marked', 'not_listen'], { redirect: P, tproxy: T, tun: P }],
	[['src device_direct'], P], [['src device_direct', 'dst wan_proxy'], P], [['src device_node'], T],
	[['src device_node', 'local'], P], [['src device_node', 'dst reserved'], P],
	[['src device_node', 'dst reserved', 'dst wan_proxy'], T], [['src device_node', 'dst wan_direct'], T],
	[['local'], P], [['local', 'dst wan_proxy'], P], [['dst wan_proxy'], L], [['dst wan_proxy', 'dst reserved'], L],
	[['dst wan_proxy', 'dst wan_direct'], L], [['dst wan_proxy', 'src lan_gaming_mode'], L],
	[['dst reserved'], P], [['dst reserved', 'src lan_global_proxy', 'src lan_gaming_mode'], P],
	[['src lan_global_proxy'], L], [['src lan_global_proxy', 'dst wan_direct'], L], [['src lan_global_proxy', 'src lan_gaming_mode'], L],
	[['dst wan_direct'], P], [['dst wan_direct', 'src lan_gaming_mode'], P], [['src lan_gaming_mode'], T],
	[['game'], P], [['game', 'src lan_gaming_mode'], T], [['game', 'src lan_global_proxy'], L], [['game', 'dst wan_proxy'], L],
	[['game', 'dst wan_direct'], P], [['game', 'src device_node'], T], [['game', 'src device_direct'], P]
];
for (let mode, parts in { redirect: ['redirect'], redirect_tproxy: ['redirect', 'tproxy'], redirect_tun: ['redirect', 'tun'], tun: ['tun'] })
	for (let kind in parts) {
		const raw = (extra) => ({ config: { proxy_mode: mode }, control: { listen_interfaces: ['br-lan'], ...(extra ?? {}) } });
		const cfg = make(raw()).cfg, listed = make(raw({ lan_proxy_mode: 'listed_only' })).cfg,
			except = make(raw({ lan_proxy_mode: 'except_listed' })).cfg,
			custom = make({ ...raw(), config: { proxy_mode: mode, routing_mode: 'custom' } }).cfg;

		each(ROWS, (packet, want) => {
			let expect = by(want, kind);
			if (mode === 'redirect_tun' && ('from_tun' in packet))
				expect = P;
			equal(`${mode} ${kind} ${packet}`, verdict(cfg, kind, 'prerouting', packet), expect);
			/* listed or not, the rest is the same */
			equal(`${mode} ${kind} listed ${packet}`, verdict(listed, kind, 'prerouting', [...packet, 'src lan_proxy']), expect);
			equal(`${mode} ${kind} except ${packet}`, verdict(except, kind, 'prerouting', packet), expect);
			/* node devices and marked lo packets never depend on the lists */
			if (('src device_node' in packet) || (kind === 'tproxy' && ('lo_marked' in packet))) {
				equal(`${mode} ${kind} unlisted ${packet}`, verdict(listed, kind, 'prerouting', packet), expect);
				equal(`${mode} ${kind} in except ${packet}`, verdict(except, kind, 'prerouting', [...packet, 'src lan_direct']), expect);
			}
		});
		equal(`${mode} ${kind} unlisted`, verdict(listed, kind, 'prerouting', []), P);
		equal(`${mode} ${kind} unlisted wan_proxy`, verdict(listed, kind, 'prerouting', ['dst wan_proxy']), P);
		equal(`${mode} ${kind} except listed`, verdict(except, kind, 'prerouting', ['src lan_direct']), P);
		equal(`${mode} ${kind} lists not used`, verdict(cfg, kind, 'prerouting', ['src lan_direct']), L);
		equal(`${mode} ${kind} custom global`, verdict(custom, kind, 'prerouting', ['src lan_global_proxy', 'dst wan_direct']), P);
		equal(`${mode} ${kind} custom gaming`, verdict(custom, kind, 'prerouting', ['src lan_gaming_mode']), T);
		for (let other in ['custom', 'global', 'bypass_cn'])
			equal(`${mode} ${kind} ${other}: the game is not let past`,
				verdict(make({ ...raw(), config: { proxy_mode: mode, routing_mode: other } }).cfg, kind, 'prerouting', ['game']), L);
		equal(`${mode} ${kind} no listen`, verdict(make({ config: { proxy_mode: mode } }).cfg, kind, 'prerouting', ['not_listen']), L);

		each([
			[[], L], [['self'], P], [['reply'], { redirect: L, tproxy: P, tun: P }], [['local'], P], [['dns'], L],
			[['dst reserved'], P], [['dst wan_proxy', 'dst reserved'], L], [['dst wan_direct'], P],
			[['src lan_gaming_mode', 'dst wan_direct'], P], [['src lan_gaming_mode'], L], [['src lan_global_proxy', 'dst wan_direct'], P],
			[['src device_direct'], L], [['to_tun'], index(mode, 'tun') >= 0 ? P : L]
			, [['game'], L]
		], (packet, want) => equal(`${mode} ${kind} output ${packet}`, verdict(listed, kind, 'output', packet), by(want, kind)));
	}

/* ---- The text, over every combination ---- */

function sound(what, r, cfg) {
	const text = r.post;
	let defined = {}, name;
	for (let line in split(text, '\n')) {
		const d = match(line, /^(set|chain) ([a-z0-9_]+) \{$/);
		if (d) {
			name = d[2];
			equal(`${what}: name ${name}`, !!match(name, /^limcore_/) || (name in ['dstnat', 'mangle_prerouting', 'mangle_output']), true);
			equal(`${what}: ${name} once`, defined[name], null);
			defined[name] = true;
		} else if (match(line, /^\t/) && match(line, /( |^\t)(return|accept|redirect|goto|tproxy)( |$)/)) {
			equal(`${what}: counter in ${line}`, !!match(line, /counter/), true);
			equal(`${what}: own chain for ${line}`, !!match(name, /^limcore_/), true);
		}
	}
	for (let line in split(text, '\n')) {
		for (let m in match(line, /(goto|jump) ([a-z0-9_]+)/g) ?? [])
			equal(`${what}: target ${m[2]}`, defined[m[2]], true);
		for (let m in match(line, /@([a-z0-9_]+)/g) ?? [])
			equal(`${what}: set ${m[1]}`, defined[m[1]], true);
	}
	for (let part in [r.forward, r.input, text])
		for (let line in filter(split(part, '\n'), length))
			equal(`${what}: characters of ${line}`, !!match(line, /^[][A-Za-z0-9 \t{}@:;.,_+&=!|"\/-]+$/), true);
	equal(`${what}: closed`, length(split(text, '{')), length(split(text, '}')));

	if (!cfg.ipv6)
		equal(`${what}: no ip6`, !!match(text, /ip6|ipv6/), false);
	equal(`${what}: tproxy`, index(text, 'tproxy ip to 127.0.0.1:5332') >= 0, cfg.mechanisms.udp === 'tproxy');
	equal(`${what}: tproxy6`, index(text, 'tproxy ip6 to [::1]:5332') >= 0, cfg.mechanisms.udp === 'tproxy' && cfg.ipv6);
	equal(`${what}: redirect`, index(text, 'redirect to :5331') >= 0, cfg.mechanisms.tcp === 'redirect');
	equal(`${what}: tun mark`, index(text, 'meta mark set 0x66') >= 0, !!cfg.tun_mode);
	equal(`${what}: chains that take UDP`, index(text, 'chain limcore_udp ') >= 0, !!(cfg.mechanisms.udp || cfg.mechanisms.all));
}

let combinations = 0;
for (let proxy_mode in ['redirect', 'redirect_tproxy', 'redirect_tun', 'tun'])
	for (let ipv6_support in ['0', '1'])
		for (let routing_port in [null, 'common', 'common_media', '80,443,1000-2000'])
			for (let proxy_calls in ['0', '1'])
				for (let lan_proxy_mode in ['disabled', 'listed_only', 'except_listed'])
					for (let full in [false, true]) {
						const raw = {
							config: { proxy_mode, ipv6_support, routing_port, proxy_calls, main_node: 'n' },
							control: { lan_proxy_mode }, rules: steam, devices: full ? devices : []
						};
						if (full) {
							raw.control.listen_interfaces = ['br-lan', 'br-guest'];
							for (let list in ['lan_direct', 'lan_proxy', 'lan_gaming_mode', 'lan_global_proxy', 'wan_proxy', 'wan_direct']) {
								raw.control[`${list}_mac_addrs`] = ['00:00:00:00:00:0a'];
								raw.control[`${list}_ipv4_ips`] = ['5.5.5.5', '5.5.5.0/24'];
								raw.control[`${list}_ipv6_ips`] = ['2a00::1', '::1234/::ffff'];
							}
						}
						const r = make(raw);
						sound(`${proxy_mode} ${ipv6_support} ${routing_port} ${proxy_calls} ${lan_proxy_mode} ${full}`, r, r.cfg);
						equal('same output twice', make(raw).post, r.post);
						combinations++;
					}

/* Details of the text */
{
	const post = make({ config: { routing_port: '443', proxy_calls: '1' }, rules: steam,
		infra: { tproxy_mark: '0x10/0xff', self_mark: '0x20/0xf0' }, control: { listen_interfaces: ['br-lan', 'br-lan', 'br-guest'] } }).post;
	has('masked mark', post, 'meta mark set meta mark & 0xffffff00 | 0x10 accept');
	has('masked match', post, 'meta mark & 0xf0 == 0x20 counter return');
	has('listen', post, 'iifname != { "br-lan", "br-guest" } counter return');
	has('steam is tcp', post, 'tcp dport 27015-27050 counter goto limcore_tcp_take');
	hasnt('steam is tcp', post, 'udp dport 27015');
	has('telegram is udp', post, 'meta l4proto udp ip daddr @limcore_telegram_ip4 counter goto limcore_udp_take');
	has('dns', post, 'iifname { "br-lan", "br-guest" } udp dport 53 counter redirect to :53 comment "!limcore: DNS hijack"');
	has('dns', post, 'iifname { "br-lan", "br-guest" } tcp dport 53 counter redirect to :53 comment "!limcore: DNS hijack"');
	has('dns first', post, 'chain dstnat {\n\tjump limcore_dns\n\tmeta nfproto ipv4 meta l4proto { tcp } jump limcore_tcp\n}');
	has('output nat', post, 'type nat hook output priority filter - 105; policy accept;');
	hasnt('every port', make({}).post, 'limcore_ports');
	has('game p2p', post, 'udp sport 6672 counter return');
	has('rockstar services', post, 'udp dport 61455-61500 counter return');
	has('rockstar networks', post, 'ip daddr @limcore_games_ip4 counter return');
	has('rockstar set', post, 'set limcore_games_ip4 {');
	const custom_post = make({ config: { routing_port: '443', proxy_calls: '1', routing_mode: 'custom' } }).post;
	hasnt('no game row in custom', custom_post, 'udp sport 6672');
	hasnt('no game set in custom', custom_post, 'limcore_games');
	const none = make({ control: { listen_interfaces: ['bad name'] } });
	has('no valid interface: nothing from devices', none.post, 'chain limcore_tcp {\n\tcounter return\n');
	hasnt('no valid interface: no dns', none.post, 'DNS hijack');
	const closed = make({ config: { routing_port: 'x' } }).post;
	has('no valid port: none', closed, 'chain limcore_tcp_ports {\n\tcounter return\n}');
	const bare = make({ control: { lan_proxy_mode: 'listed_only' } }).post;
	has('an empty list lists nobody', bare, 'chain limcore_tcp {\n\tmeta mark 0x64 counter return\n\tcounter return\n}');
}

/* ---- Hostile values ---- */

const HOSTILE = ['EVIL', '"; EVIL', '" } EVIL {', '1 EVIL', '443; EVIL', '443\nEVIL', '443 }\nEVIL', '1.2.3.4 EVIL', '1.2.3.4\nEVIL',
	'::1/EVIL', '::1\nEVIL', 'br-lan"EVIL', 'br-lan\nEVIL', '00:00:00:00:00:01\nEVIL', '0x64\nEVIL', '0x64/0xff;EVIL', '\\"EVIL',
	'$(EVIL)', '`EVIL`', '#EVIL', '@EVIL', 'EVIL*', ['EVIL "'], [['EVIL }']], { 'EVIL "': 'EVIL' }, 0, -1, 1e300, true];
const OPTIONS = {
	config: ['routing_mode', 'proxy_mode', 'ipv6_support', 'routing_port', 'proxy_calls', 'main_node', 'main_udp_node', 'dns_through_vpn'],
	infra: ['common_port', 'redirect_port', 'tproxy_port', 'tproxy_mark', 'self_mark', 'tun_name', 'tun_mark', 'dns_redirect'],
	control: ['listen_interfaces', 'lan_proxy_mode'],
	routing: ['default_outbound'], server: ['enabled'], dhcp: ['dns_redirect', 'port'],
	devices: ['mac', 'vpn_mode', 'vpn_node'], servers: ['.name', 'port', 'network', 'firewall', 'enabled'], rules: ['source', 'enabled']
};
for (let list in ['lan_direct', 'lan_proxy', 'lan_gaming_mode', 'lan_global_proxy', 'wan_proxy', 'wan_direct'])
	for (let kind in ['mac_addrs', 'ipv4_ips', 'ipv6_ips'])
		push(OPTIONS.control, `${list}_${kind}`);

for (let proxy_mode in ['redirect_tproxy', 'redirect_tun', 'tun'])
	for (let section, names in OPTIONS)
		for (let name in names)
			for (let value in HOSTILE) {
				let raw = {
					config: { proxy_mode, ipv6_support: '1', routing_port: 'common', main_node: 'n', main_udp_node: 'n' },
					infra: {}, control: {}, routing: {}, server: { enabled: '1' }, dhcp: {},
					devices: [{ mac: MACS[0], vpn_mode: 'node', vpn_node: 'n' }], rules: [{ enabled: '1', source: 'steam' }],
					servers: [{ '.name': 's', enabled: '1', firewall: '1', port: '443', network: 'tcp' }]
				};
				if (section in ['devices', 'servers', 'rules'])
					raw[section][0][name] = value;
				else
					raw[section][name] = (type(value) === 'string' && (section === 'control')) ? [value, '9.9.9.9'] : value;
				const r = make(raw);
				/* The name of an interface may be any word: EVIL alone is a valid one, and so is a section's name */
				const word = value === 'EVIL' && ((name in ['listen_interfaces', '.name']) ||
					(name === 'tun_name' && r.cfg.tun_mode));
				equal(`hostile ${section}.${name} ${value}`, index(r.post + r.input + r.forward, 'EVIL') >= 0, word);
				sound(`hostile ${section}.${name} ${value}`, r, {
					ipv6: r.cfg.ipv6, tun_mode: r.cfg.tun_mode, mechanisms: r.cfg.mechanisms
				});
			}

/* A line break anywhere in a value refuses it: what ^, $ and [^...] do with one depends on the ucode version */
for (let bad in ['\n443', '443\n', '443\n444', 'x\n443', '443\r', '443\t'])
	each([['config', 'routing_port'], ['infra', 'redirect_port'], ['infra', 'self_mark'], ['infra', 'tun_name'],
		['control', 'listen_interfaces'], ['control', 'lan_proxy_mac_addrs'], ['control', 'wan_proxy_ipv4_ips'],
		['control', 'wan_proxy_ipv6_ips']], (section, name) => {
		const value = { lan_proxy_mac_addrs: replace(bad, /44[34]/g, MACS[0]), wan_proxy_ipv4_ips: replace(bad, /44[34]/g, '9.9.9.9'),
			wan_proxy_ipv6_ips: replace(bad, /44[34]/g, '2a00::9') }[name] ?? bad;
		equal(`line break in ${section}.${name} ${value}`, length(make({ [section]: { [name]: value } }).problems), 1);
	});

/* For the same reason no regular expression may carry the flag s, whose meaning differs too */
const s_flag = (source) => match(source, /\/[gi]*s[gi]*[ \t]*[,);]/);
equal('the flag s is noticed', map(['match(a, /b/s)', 'replace(a, /b/gs, c)', 'const b = /b/si;', 'match(a, /b/g)'], (source) => !!s_flag(source)),
	[true, true, true, false]);
for (let file in ['firewall.uc', 'firewall_rules.uc'])
	equal(`${file}: no flag s`, s_flag(readfile(file))?.[0], null);

/* ---- The script itself, with uci mocked ---- */

function shell(command) {
	const p = popen(`${command} 2>&1`);
	const out = p.read('all');
	p.close();
	return out;
}

const dir = rtrim(shell('mktemp -d'));
function run(data, out) {
	writefile(`${dir}/uci.json`, sprintf('%J', data));
	return shell(`LIMCORE_TEST_UCI=${dir}/uci.json LIMCORE_FW_DIR=${out} ucode -L stub firewall.uc`);
}
const files = (out) => map(['fw4_forward.nft', 'fw4_input.nft', 'fw4_post.nft'], (name) => readfile(`${out}/${name}`));

{
	const data = {
		limcore: {
			config: { '.type': 'limcore', proxy_mode: 'tun', main_node: 'n', routing_port: 'common' },
			server: { '.type': 'limcore', enabled: '1' },
			control: { '.type': 'limcore', listen_interfaces: ['br-lan', 'bad"\n}'], wan_direct_ipv4_ips: '5.5.5.0/24' },
			s1: { '.type': 'server', enabled: '1', firewall: '1', port: '8443', network: 'udp' },
			d1: { '.type': 'device', mac: MACS[0], vpn_mode: 'direct' }, r1: { '.type': 'proxy_ru_rule', enabled: '1', source: 'steam' }
		},
		dhcp: { main: { '.type': 'dnsmasq', port: '5353' } }
	};
	const out = run(data, `${dir}/new`), first = files(`${dir}/new`);
	equal('stderr', out, 'firewall: control.listen_interfaces: ignoring invalid value "bad\\"\\n}"\n');
	equal('files', sort(lsdir(`${dir}/new`)), ['fw4_forward.nft', 'fw4_input.nft', 'fw4_post.nft']);
	has('forward', first[0], 'singtun0');
	has('input', first[1], 'udp dport 8443 counter accept comment "!limcore: server s1"');
	for (let part in ['iifname { "br-lan" } udp dport 53 counter redirect to :5353', 'limcore_device_direct_mac', '5.5.5.0/24', '27015-27050'])
		has('post', first[2], part);
	run(data, `${dir}/new`);
	equal('byte for byte', files(`${dir}/new`), first);

	equal('empty configuration', run({}, `${dir}/empty`), '');
	equal('empty files', slice(files(`${dir}/empty`), 0, 2), ['', '']);

	/* A folder that cannot be written keeps nothing half done */
	shell(`rm -rf ${dir}/blocked; mkdir -p ${dir}/blocked/.fw4_post.nft.new`);
	has('failure is reported', run(data, `${dir}/blocked`), 'cannot write');
	equal('nothing half done', files(`${dir}/blocked`), [null, null, null]);

	for (let i = 0; i < 200; i++)
		data.limcore[`many${i}`] = { '.type': 'device', mac: sprintf('02:00:00:00:%02x:%02x', int(i / 256), i % 256),
			vpn_mode: i % 2 ? 'node' : 'direct', vpn_node: 'n' };
	const start = clock(true);
	run(data, `${dir}/many`);
	const end = clock(true), ms = (end[0] - start[0]) * 1000 + (end[1] - start[1]) / 1000000;
	printf('200 devices: %d ms\n', ms);
	equal('200 devices under a second', ms < 1000, true);
	has('200 devices', files(`${dir}/many`)[2], '02:00:00:00:00:c7');
}
shell(`rm -rf ${dir}`);

printf('%d combinations, %d checks, %d failed\n', combinations, checks, failures);
exit(failures ? 1 : 0);
