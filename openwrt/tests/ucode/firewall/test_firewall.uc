#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 *
 * ucode -L stub test_firewall.uc   (from this folder)
 */
'use strict';

import { readfile, writefile, popen, lsdir, stat, unlink } from 'fs';
import { settings, decision, build, address, address_list, mark, port_range, device_name } from 'firewall_rules';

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
each([
	[null, null, null], ['', null, null], ['all', null, null], [[], null, null], ['common', null, COMMON],
	['common_media', null, [...COMMON, ...MEDIA]], ['common', '1,2-3', ['1', '2-3']], ['common', 'x', COMMON],
	['80,443, 1000-2000', null, ['80', '443', '1000-2000']], [['80', '443'], null, ['80', '443']], ['80,80', null, ['80']],
	['x', null, []], ['80,x,', null, ['80']]
], (port, infra, want) => {
	const raw = { config: { routing_mode: 'global', routing_port: port }, infra: { common_port: infra } };
	equal(`routing_port ${port}`, make(raw).cfg.ports?.both, want);
	raw.config.routing_mode = 'proxy_banned_ru';
	equal(`Russia: no ports ${port}`, make(raw).cfg.ports, null);
});

const steam = [{ enabled: '1', source: 'steam' }];

for (let mode in [ 'proxy_banned_ru', 'global', 'custom', 'custom_json' ]) {
	let cfg = { routing_mode: mode, main_udp_node: 'same', no_proxy_torrents: '1' };
	let post = make({ config: cfg }).post;
	equal(`${mode}: DHT guard`, index(post, '!limcore: DHT') >= 0, mode in [ 'proxy_banned_ru', 'global' ]);
	hasnt('disabled', make({ config: { ...cfg, no_proxy_torrents: '0' } }).post, '!limcore: DHT');
}

/* ---- Interception by rules (section 3a) ---- */

each([
	['1.2.3.4', [{ key: '', proto: null, ports: null, ip4: ['1.2.3.4'], ip6: [] }], 0],
	['# c\n\n1.2.3.0/24 # c\n2a00::/16\r\n', [{ key: '', proto: null, ports: null, ip4: ['1.2.3.0/24'], ip6: ['2a00::/16'] }], 0],
	['1.2.3.4 udp 50000-65535\n5.6.7.8\n9.9.9.9 udp 50000-65535', [
		{ key: 'udp 50000-65535', proto: 'udp', ports: '50000-65535', ip4: ['1.2.3.4', '9.9.9.9'], ip6: [] },
		{ key: '', proto: null, ports: null, ip4: ['5.6.7.8'], ip6: [] }], 0],
	['1.2.3.4 tcp 80,443,1000-2000', [{ key: 'tcp 80,443,1000-2000', proto: 'tcp', ports: '80,443,1000-2000', ip4: ['1.2.3.4'], ip6: [] }], 0],
	['1.2.3.4 tcp\n1.2.3.4 icmp 1\n1.2.3.4 udp 0\n1.2.3.4 udp 9-1\nx\n1.2.3.4/33\n1.2.3.4; drop\n1.2.3.4 udp 1 2', [], 8],
	['::1/::ffff', [], 1], [null, [], 0], [['1.2.3.4'], [], 0]
], (text, groups, bad) => {
	const r = address_list(text);
	equal(`list ${text}`, [r.groups, r.bad], [groups, bad]);
});

const RULES = { config: {} };
each([
	[null, true], ['proxy_banned_ru', true], ['global', false], ['custom', false], ['bypass_cn', false]
], (mode, want) => {
	const cfg = make({ config: { routing_mode: mode, routing_port: 'common', proxy_calls: '1' }, rules: steam }).cfg;
	equal(`rules in ${mode}`, cfg.rules, want);
	equal(`rules in ${mode}: no ports`, cfg.ports == null, want);
});
equal('rules: DNS whatever dns_redirect says', make({ ...RULES, infra: { dns_redirect: '0' } }).cfg.dns_port, 53);
equal('rules: not over dnsmasq\'s own', make({ ...RULES, dhcp: { dns_redirect: '1' } }).cfg.dns_port, null);
equal('rules: not without dnsmasq DNS', make({ ...RULES, dhcp: { port: '0' } }).cfg.dns_port, null);
equal('rules: DoH on by default', make(RULES).cfg.doh, true);
equal('rules: DoH off', make({ config: { block_doh: '0' } }).cfg.doh, false);
equal('global: no DoH', make({ config: { routing_mode: 'global', block_doh: '1' } }).cfg.doh, false);
{
	const lists = [
		{ name: 'itdoginfo/discord', text: '5.200.14.128/25 udp 50000-65535\n2a00:1::/32 udp 50000-65535' },
		{ name: 'aws_ip', wide: true, text: '3.0.0.0/9' },
		{ name: 'ai_ip', text: '160.79.104.0/21\n160.79.104.0/21\n2607:6bc0::/32\n' },
		{ name: 'bad', text: 'x\ny\n8.8.8.8' }
	];
	const rules = [{ enabled: '1', source: 'telegram' }, { enabled: '0', source: 'x' }];
	let made = make({ ...RULES, rules, rule_lists: lists });
	equal('groups', made.cfg.groups, [{ name: 'rules1', proto: null, ports: null }, { name: 'rules2', proto: 'udp', ports: '50000-65535' }]);
	equal('group without ports: telegram first, then the lists', made.cfg.lists.rules1.ip4,
		['91.108.4.0/22', '91.108.8.0/22', '91.108.12.0/22', '91.108.16.0/22', '91.108.20.0/22', '91.108.56.0/22', '95.161.64.0/20',
		 '149.154.160.0/20', '185.76.151.0/24', '160.79.104.0/21', '8.8.8.8']);
	equal('group v6', made.cfg.lists.rules1.ip6, ['2607:6bc0::/32']);
	equal('group with ports', [made.cfg.lists.rules2.ip4, made.cfg.lists.rules2.ip6], [['5.200.14.128/25'], ['2a00:1::/32']]);
	equal('bad lines reported once', made.problems, ['IP list bad: ignoring 2 invalid lines']);
	has('wide left out', sprintf('%J', made.cfg.lists), '160.79.104.0/21');
	hasnt('wide left out', sprintf('%J', made.cfg.lists), '3.0.0.0/9');
	made = make({ config: { rules_wide_ips: '1' }, rule_lists: [...lists, { name: 'cf', wide: true, text: '104.16.0.0/13\n1.2.3.0/24 udp 3478' }] });
	const group = (ports) => filter(made.cfg.groups, (g) => g.ports === ports)[0];
	equal('wide on: web ports only', group('80,443'), { name: group('80,443')?.name, proto: 'both', ports: '80,443' });
	equal('wide on: the web group', made.cfg.lists[group('80,443').name].ip4, ['3.0.0.0/9', '104.16.0.0/13']);
	equal('wide on: a line with its own ports keeps them', made.cfg.lists[group('3478').name].ip4, ['1.2.3.0/24']);
	hasnt('wide on: not on every port', sprintf('%J', made.cfg.lists[group(null).name]), '3.0.0.0/9');
	has('wide on: nft', made.post, 'meta l4proto { tcp, udp } th dport { 80, 443 }');
	equal('no telegram without its rule', index(sprintf('%J', made.cfg.lists.rules1), '91.108.4.0/22'), -1);
	equal('no lists in global mode', make({ config: { routing_mode: 'global' }, rules, rule_lists: lists }).cfg.groups, []);
}

each([
	[{}, {}, {}, 53], [{}, { dns_redirect: '0' }, {}, null], [{ dns_through_vpn: '1' }, { dns_redirect: '0' }, {}, 53],
	[{}, {}, { dns_redirect: '1' }, null], [{ dns_through_vpn: '1' }, {}, { dns_redirect: '1' }, null],
	[{}, {}, { port: '5353' }, 5353], [{}, {}, { port: 'x' }, 53], [{}, {}, { port: '0' }, null]
], (config, infra, dhcp, want) => equal(`dns ${config} ${infra} ${dhcp}`, make({ config: { routing_mode: 'global', ...config }, infra, dhcp }).cfg.dns_port, want));

each([
	[{ proxy_mode: 'tun', main_node: 'n' }, null, true], [{ proxy_mode: 'redirect_tun', main_node: 'n' }, null, true],
	[{ proxy_mode: 'tun', main_node: 'nil' }, null, false], [{ proxy_mode: 'tun' }, 'n', false], [{ main_node: 'n' }, null, false],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'n' }, 'nil', false],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'nil' }, 'direct-out', true],
	[{ proxy_mode: 'tun', routing_mode: 'custom', main_node: 'n' }, null, false]
], (config, outbound, want) => {
	const r = make({ config: { routing_mode: 'global', ...config }, routing: { default_outbound: outbound } });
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
	[['dst wan_direct'], P], [['dst wan_direct', 'src lan_gaming_mode'], P], [['src lan_gaming_mode'], T]
];
for (let mode, parts in { redirect: ['redirect'], redirect_tproxy: ['redirect', 'tproxy'], redirect_tun: ['redirect', 'tun'], tun: ['tun'] })
	for (let kind in parts) {
		const raw = (extra) => ({ config: { proxy_mode: mode, routing_mode: 'global' }, control: { listen_interfaces: ['br-lan'], ...(extra ?? {}) } });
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
		equal(`${mode} ${kind} no listen`, verdict(make({ config: { proxy_mode: mode, routing_mode: 'global' } }).cfg, kind, 'prerouting', ['not_listen']), L);

		each([
			[[], L], [['self'], P], [['reply'], { redirect: L, tproxy: P, tun: P }], [['local'], P], [['dns'], L],
			[['dst reserved'], P], [['dst wan_proxy', 'dst reserved'], L], [['dst wan_direct'], P],
			[['src lan_gaming_mode', 'dst wan_direct'], P], [['src lan_gaming_mode'], L], [['src lan_global_proxy', 'dst wan_direct'], P],
			[['src device_direct'], L], [['to_tun'], index(mode, 'tun') >= 0 ? P : L]
		], (packet, want) => equal(`${mode} ${kind} output ${packet}`, verdict(listed, kind, 'output', packet), by(want, kind)));
	}

/* Interception by rules: [packet, verdict by proxy kind] for a device's packet */
const RULE_ROWS = [
	[[], P], [['dst fakeip'], T], [['dst fakeip', 'dst reserved'], T], [['local', 'dst fakeip'], P], [['dst wan_proxy'], T],
	[['dst wan_proxy', 'dst reserved'], T], [['dst reserved'], P], [['dst reserved', 'rules rules1'], P], [['rules rules1'], T],
	[['rules rules2'], T], [['rules rules1', 'dst wan_direct'], P], [['game'], P], [['src lan_gaming_mode'], T],
	[['src lan_gaming_mode', 'dst wan_direct'], P], [['src lan_global_proxy'], T], [['src lan_global_proxy', 'dst wan_direct'], T],
	[['src lan_global_proxy', 'dst reserved'], P], [['dst wan_direct'], P], [['src device_node'], T], [['src device_node', 'dst reserved'], P],
	[['src device_node', 'dst fakeip'], T], [['src device_direct', 'dst fakeip'], P], [['self', 'dst fakeip'], P],
	[['dns'], { redirect: P, tproxy: P, tun: P }], [['reply', 'dst fakeip'], { redirect: T, tproxy: P, tun: P }],
	[['not_listen', 'dst fakeip'], P]
];
for (let mode, parts in { redirect: ['redirect'], redirect_tproxy: ['redirect', 'tproxy'], redirect_tun: ['redirect', 'tun'], tun: ['tun'] })
	for (let kind in parts) {
		const raw = { config: { proxy_mode: mode }, control: { listen_interfaces: ['br-lan'] },
			rule_lists: [{ name: 'a', text: '1.1.1.0/24\n2.2.2.2 udp 50000-65535' }] };
		const cfg = make(raw).cfg;
		equal(`rules ${mode} ${kind}: two groups`, length(cfg.groups), 2);
		each(RULE_ROWS, (packet, want) => equal(`rules ${mode} ${kind} ${packet}`, verdict(cfg, kind, 'prerouting', packet), by(want, kind)));
		each([
			[[], P], [['dst fakeip'], T], [['dst wan_proxy'], T], [['rules rules1'], T], [['rules rules1', 'dst wan_direct'], P],
			[['dst reserved'], P], [['local', 'dst fakeip'], P], [['self', 'dst fakeip'], P], [['src lan_gaming_mode'], P], [['game'], P]
		], (packet, want) => equal(`rules ${mode} ${kind} output ${packet}`, verdict(cfg, kind, 'output', packet), want));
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
					for (let full in [false, true])
					for (let routing_mode in ['global', 'proxy_banned_ru']) {
						const raw = {
							config: { proxy_mode, ipv6_support, routing_port, proxy_calls, main_node: 'n', main_udp_node: 'n', routing_mode,
								block_doh: proxy_calls === '1' ? '1' : '0' },
							control: { lan_proxy_mode }, rules: [...steam, { enabled: '1', source: 'telegram' }], devices: full ? devices : [],
							rule_lists: [{ name: 'l', text: '1.1.1.0/24\n2a00::/16\n2.2.2.2 udp 50000-65535,19000-20000\n3.3.3.3 tcp 27015-27050' }]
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
						sound(`${proxy_mode} ${ipv6_support} ${routing_port} ${proxy_calls} ${lan_proxy_mode} ${full} ${routing_mode}`, r, r.cfg);
						if (routing_mode === 'proxy_banned_ru') {
							hasnt('rules: no ports', r.post, 'limcore_ports');
							has('rules: FakeIP', r.post, 'ip daddr @limcore_fakeip_ip4 counter goto');
							equal('rules: FakeIP v6', index(r.post, 'ip6 daddr @limcore_fakeip_ip6') >= 0, ipv6_support === '1');
							equal('rules: DoH', index(r.forward, '!limcore: DoH') >= 0, proxy_calls === '1');
						}
						equal('same output twice', make(raw).post, r.post);
						combinations++;
					}

/* Details of the text */
{
	const post = make({ config: { routing_mode: 'global', routing_port: '443', main_udp_node: 'n' }, rules: steam,
		infra: { tproxy_mark: '0x10/0xff', self_mark: '0x20/0xf0' }, control: { listen_interfaces: ['br-lan', 'br-lan', 'br-guest'] } }).post;
	has('masked mark', post, 'meta mark set meta mark & 0xffffff00 | 0x10 accept');
	has('masked match', post, 'meta mark & 0xf0 == 0x20 counter return');
	has('listen', post, 'iifname != { "br-lan", "br-guest" } counter return');
	hasnt('no steam ports any more', post, '27015');
	hasnt('no telegram ports any more', post, 'limcore_telegram');
	has('dns', post, 'iifname { "br-lan", "br-guest" } udp dport 53 counter redirect to :53 comment "!limcore: DNS hijack"');
	has('dns', post, 'iifname { "br-lan", "br-guest" } tcp dport 53 counter redirect to :53 comment "!limcore: DNS hijack"');
	has('dns first', post, 'chain dstnat {\n\tjump limcore_dns\n\tmeta nfproto ipv4 meta l4proto { tcp } jump limcore_tcp\n}');
	has('output nat', post, 'type nat hook output priority filter - 105; policy accept;');
	hasnt('every port', make({ config: { routing_mode: 'global' } }).post, 'limcore_ports');
	hasnt('no game rows any more', post, '6672');
	hasnt('no game set any more', post, 'limcore_games');
	const none = make({ config: { routing_mode: 'global' }, control: { listen_interfaces: ['bad name'] } });
	has('no valid interface: nothing from devices', none.post, 'chain limcore_tcp {\n\tcounter return\n');
	hasnt('no valid interface: no dns', none.post, 'DNS hijack');
	const closed = make({ config: { routing_mode: 'global', routing_port: 'x' } }).post;
	has('no valid port: none', closed, 'chain limcore_tcp_ports {\n\tcounter return\n}');
	const bare = make({ config: { routing_mode: 'global' }, control: { lan_proxy_mode: 'listed_only' } }).post;
	has('an empty list lists nobody', bare, 'chain limcore_tcp {\n\tmeta mark 0x64 counter return\n\tcounter return\n}');

	const by_rules = make({ config: { ipv6_support: '1' }, control: { listen_interfaces: ['br-lan'] },
		rule_lists: [{ name: 'a', text: '1.1.1.0/24\n2.2.2.2 udp 50000-65535,19000-20000\n3.3.3.3 tcp 27015-27050' }] });
	has('rules: fakeip set', by_rules.post, 'set limcore_fakeip_ip4 {\n\ttype ipv4_addr\n\tflags interval\n\tauto-merge\n\telements = { 198.18.0.0/15 }\n}\n');
	has('rules: fakeip6 set', by_rules.post, 'elements = { fc00::/18 }');
	has('rules: list', by_rules.post, 'ip daddr @limcore_rules1_ip4 counter goto limcore_tcp_take');
	has('rules: ports', by_rules.post, 'ip daddr @limcore_rules2_ip4 udp dport { 50000-65535, 19000-20000 } counter goto limcore_udp_take');
	has('rules: one port range', by_rules.post, 'ip daddr @limcore_rules3_ip4 tcp dport 27015-27050 counter goto limcore_tcp_take');
	has('rules: the rest passes', by_rules.post, 'ip daddr @limcore_rules3_ip4 tcp dport 27015-27050 counter goto limcore_tcp_out_take\n\tcounter return\n}');
	has('rules: DNS', by_rules.post, 'udp dport 53 counter redirect to :53');
	equal('rules: DoH', by_rules.forward,
		'iifname { "br-lan" } meta l4proto { tcp, udp } th dport { 443, 853 } ip daddr @limcore_doh_ip4 counter reject comment "!limcore: DoH"\n' +
		'iifname { "br-lan" } meta l4proto { tcp, udp } th dport { 443, 853 } ip6 daddr @limcore_doh_ip6 counter reject comment "!limcore: DoH"\n');
	has('rules: DoH set', by_rules.post, 'set limcore_doh_ip4 {');
	for (let a in ['104.16.248.249', '104.16.249.249', '162.159.61.3', '172.64.41.4'])
		has(`rules: Cloudflare's DoH by name (${a})`, by_rules.post, a);
	hasnt('global: no fakeip', post, 'fakeip');
	hasnt('global: no DoH', post, 'doh');
}

/* ---- Hostile values ---- */

const HOSTILE = ['EVIL', '"; EVIL', '" } EVIL {', '1 EVIL', '443; EVIL', '443\nEVIL', '443 }\nEVIL', '1.2.3.4 EVIL', '1.2.3.4\nEVIL',
	'::1/EVIL', '::1\nEVIL', 'br-lan"EVIL', 'br-lan\nEVIL', '00:00:00:00:00:01\nEVIL', '0x64\nEVIL', '0x64/0xff;EVIL', '\\"EVIL',
	'$(EVIL)', '`EVIL`', '#EVIL', '@EVIL', 'EVIL*', ['EVIL "'], [['EVIL }']], { 'EVIL "': 'EVIL' }, 0, -1, 1e300, true];
const OPTIONS = {
	config: ['routing_mode', 'proxy_mode', 'ipv6_support', 'routing_port', 'main_node', 'main_udp_node', 'dns_through_vpn',
		'rules_wide_ips', 'block_doh', 'no_proxy_torrents'],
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

/* Hostile address lists never reach the output */
for (let value in HOSTILE)
	for (let text in [value, `1.1.1.1\n${value}`, `${value} udp 1`, `1.1.1.1 udp ${value}`, `1.1.1.1 ${value} 1`]) {
		const r = make({ config: {}, rule_lists: [{ name: value, text }, { name: 'x', wide: value, text }] });
		equal(`hostile list ${text}`, index(r.post + r.input + r.forward, 'EVIL') >= 0, false);
		sound(`hostile list ${text}`, r, r.cfg);
	}

/* A line break anywhere in a value refuses it: what ^, $ and [^...] do with one depends on the ucode version */
for (let bad in ['\n443', '443\n', '443\n444', 'x\n443', '443\r', '443\t'])
	each([['config', 'routing_port'], ['infra', 'redirect_port'], ['infra', 'self_mark'], ['infra', 'tun_name'],
		['control', 'listen_interfaces'], ['control', 'lan_proxy_mac_addrs'], ['control', 'wan_proxy_ipv4_ips'],
		['control', 'wan_proxy_ipv6_ips']], (section, name) => {
		const value = { lan_proxy_mac_addrs: replace(bad, /44[34]/g, MACS[0]), wan_proxy_ipv4_ips: replace(bad, /44[34]/g, '9.9.9.9'),
			wan_proxy_ipv6_ips: replace(bad, /44[34]/g, '2a00::9') }[name] ?? bad;
		equal(`line break in ${section}.${name} ${value}`, length(make({ ...(section === 'config' ? {} : { config: { routing_mode: 'global' } }),
			[section]: { [name]: value, ...(section === 'config' ? { routing_mode: 'global' } : {}) } }).problems), 1);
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
			config: { '.type': 'limcore', proxy_mode: 'tun', main_node: 'n', routing_port: 'common', routing_mode: 'global' },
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
	for (let part in ['iifname { "br-lan" } udp dport 53 counter redirect to :5353', 'limcore_device_direct_mac', '5.5.5.0/24', 'limcore_ports'])
		has('post', first[2], part);
	run(data, `${dir}/new`);
	equal('byte for byte', files(`${dir}/new`), first);

	/* Interception by rules: the cached lists of the enabled rules */
	shell(`mkdir -p ${dir}/lists`);
	writefile(`${dir}/lists/itdoginfo__telegram.txt`, '# t\n5.28.192.0/18\n');
	writefile(`${dir}/lists/itdoginfo__discord.txt`, '5.200.14.128/25 udp 50000-65535\n');
	writefile(`${dir}/lists/aws_ip.txt`, '3.0.0.0/9\n');
	writefile(`${dir}/lists/github_ip.txt`, '140.82.112.0/20\n');
	const rules_data = { limcore: {
		config: { '.type': 'limcore', main_node: 'n' },
		r1: { '.type': 'proxy_ru_rule', enabled: '1', source: 'telegram' }, r2: { '.type': 'proxy_ru_rule', enabled: '1', source: 'discord' },
		r3: { '.type': 'proxy_ru_rule', enabled: '1', source: 'aws' }, r4: { '.type': 'proxy_ru_rule', enabled: '0', source: 'github' }
	} };
	writefile(`${dir}/uci.json`, sprintf('%J', rules_data));
	equal('rules: script', shell(`LIMCORE_TEST_UCI=${dir}/uci.json LIMCORE_FW_DIR=${dir}/rules LIMCORE_IPLIST_DIR=${dir}/lists ucode -L stub firewall.uc`), '');
	const rules_post = files(`${dir}/rules`)[2];
	for (let part in ['5.28.192.0/18', '91.108.4.0/22', '5.200.14.128/25', 'udp dport 50000-65535'])
		has('rules: script', rules_post, part);
	hasnt('rules: wide list left out', rules_post, '3.0.0.0/9');
	hasnt('rules: a disabled rule', rules_post, '140.82.112.0/20');

	/* ip_lists.uc: --missing (after a reload) asks only for the lists not cached yet */
	writefile(`${dir}/fetch`, '#!/bin/sh\nwhile [ $# -gt 1 ]; do [ "$1" = -O ] && out="$2"; shift; done\n' +
		`echo "$1" >> ${dir}/fetched\nprintf '10.9.8.0/24\\n' > "$out"\n`);
	shell(`chmod +x ${dir}/fetch; rm -rf ${dir}/cached; mkdir -p ${dir}/cached`);
	writefile(`${dir}/cached/aws_ip.txt`, '3.0.0.0/9\n');
	writefile(`${dir}/uci.json`, sprintf('%J', { limcore: {
		config: { '.type': 'limcore', main_node: 'n', rules_wide_ips: '1' },
		r1: { '.type': 'proxy_ru_rule', enabled: '1', source: 'telegram' }, r2: { '.type': 'proxy_ru_rule', enabled: '1', source: 'aws' }
	} }));
	const lists = (flag) => {
		unlink(`${dir}/fetched`);
		const out = shell(`LIMCORE_TEST_UCI=${dir}/uci.json LIMCORE_IPLIST_DIR=${dir}/cached LIMCORE_FETCH=${dir}/fetch ucode -L stub ip_lists.uc ${flag}`);
		return { out, fetched: readfile(`${dir}/fetched`) ?? '' };
	};
	let got = lists('--missing');
	equal('ip_lists --missing: a new list', got.out, 'changed\n');
	has('ip_lists --missing: the missing one asked', got.fetched, 'itdoginfo/telegram.txt');
	hasnt('ip_lists --missing: a cached one not asked', got.fetched, 'aws_ip.txt');
	equal('ip_lists --missing: the cached one kept', readfile(`${dir}/cached/aws_ip.txt`), '3.0.0.0/9\n');
	got = lists('--missing');
	equal('ip_lists --missing: all cached, nothing asked', got, { out: '', fetched: '' });
	got = lists('');
	has('ip_lists: a full run asks every list', got.fetched, 'aws_ip.txt');
	equal('ip_lists: a full run replaces a changed list', got.out, 'changed\n');

	/* In dev only sets with addresses have .txt files, and --missing must not use a stable cache entry. */
	const dev = { limcore: {
		config: { '.type': 'limcore', main_node: 'n', update_channel: 'dev', rules_wide_ips: '1' },
		r1: { '.type': 'proxy_ru_rule', enabled: '1', source: [
			'ai', 'google_ai', 'github', 'spotify', 'steam', 'aws', 'refilter', 'russia-inside', 'youtube', 'epicgames', 'anydesk',
			'cloudflare', 'cloudfront', 'digitalocean', 'discord', 'google-meet', 'hetzner', 'meta', 'ovh', 'roblox', 'telegram', 'twitter'
		] }
	} };
	const paths = [
		'ai/claude_ip', 'github_ip', 'spotify_ip', 'steam_ip', 'aws_ip', 'refilter/ruleset-ip-refilter_ipsum', 'itdoginfo/cloudflare',
		'itdoginfo/cloudfront', 'itdoginfo/digitalocean', 'itdoginfo/discord', 'itdoginfo/google_meet', 'itdoginfo/hetzner',
		'itdoginfo/meta', 'itdoginfo/ovh', 'itdoginfo/roblox', 'itdoginfo/telegram', 'itdoginfo/twitter'
	];
	writefile(`${dir}/cached/itdoginfo__telegram.txt`, '5.28.192.0/18\n');
	writefile(`${dir}/cached/stable-only.txt`, '5.0.0.0/8\n');
	writefile(`${dir}/uci.json`, sprintf('%J', dev));
	got = lists('--missing');
	equal('dev: only available lists, including ones cached on stable', sort(split(trim(got.fetched), '\n')),
		sort(map(paths, (path) => 'https://limcore.cc/updates/routing-dev/' + path + '.txt')));
	equal('dev: no second download', lists('--missing'), { out: '', fetched: '' });
	equal('dev: separate cache', readfile(`${dir}/cached-dev/itdoginfo__telegram.txt`), '10.9.8.0/24\n');
	equal('dev: stable cache unchanged', readfile(`${dir}/cached/itdoginfo__telegram.txt`), '5.28.192.0/18\n');
	equal('dev: stable cleanup skipped', readfile(`${dir}/cached/stable-only.txt`), '5.0.0.0/8\n');
	dev.limcore.r1.source = 'telegram';
	for (let channel in [ 'dev', 'release' ]) {
		dev.limcore.config.update_channel = channel;
		writefile(`${dir}/uci.json`, sprintf('%J', dev));
		equal(channel + ': firewall script', shell(`LIMCORE_TEST_UCI=${dir}/uci.json LIMCORE_FW_DIR=${dir}/rules LIMCORE_IPLIST_DIR=${dir}/cached ucode -L stub firewall.uc`), '');
		const post = files(`${dir}/rules`)[2];
		has(channel + ': own cache', post, channel == 'dev' ? '10.9.8.0/24' : '5.28.192.0/18');
		hasnt(channel + ': other cache ignored', post, channel == 'dev' ? '5.28.192.0/18' : '10.9.8.0/24');
	}

	/* An explicit Claude switch also owns its IP set, including data left in the cache from an earlier run. */
	dev.limcore.config.update_channel = 'dev';
	dev.limcore.r1.source = 'ai';
	dev.limcore.r2 = { '.type': 'proxy_ru_rule', enabled: '0', source: 'ai.claude' };
	const claude = `${dir}/cached-dev/ai__claude_ip.txt`;
	writefile(claude, '160.79.104.0/23\n');
	for (let enabled in [ '0', '1' ]) {
		dev.limcore.r2.enabled = enabled;
		writefile(`${dir}/uci.json`, sprintf('%J', dev));
		equal('Claude: firewall', shell(`LIMCORE_TEST_UCI=${dir}/uci.json LIMCORE_FW_DIR=${dir}/rules LIMCORE_IPLIST_DIR=${dir}/cached ucode -L stub firewall.uc`), '');
		equal('Claude: cache only used if enabled', index(files(`${dir}/rules`)[2], '160.79.104.0/23') >= 0, enabled == '1');
		equal('Claude: exactly one download if enabled', lists('').fetched,
			enabled == '1' ? 'https://limcore.cc/updates/routing-dev/ai/claude_ip.txt\n' : '');
		if (enabled == '0') {
			equal('Claude: stale list removed', readfile(claude), null);
			writefile(claude, '160.79.104.0/23\n');
		}
	}
	dev.limcore.config.update_channel = 'release';
	writefile(`${dir}/uci.json`, sprintf('%J', dev));
	equal('release: individual Claude survives a channel switch', lists('').fetched,
		'https://limcore.cc/updates/routing/ai/claude_ip.txt\n');
	dev.limcore.r1.source = 'ai.all';
	dev.limcore.r2.enabled = '0';
	writefile(`${dir}/uci.json`, sprintf('%J', dev));
	equal('release: no address downloads for AI domains or disabled Claude', lists('').fetched, '');

	equal('empty configuration', run({}, `${dir}/empty`), '');
	equal('empty configuration: Russia, the DoH rows only', slice(files(`${dir}/empty`), 0, 2),
		['meta l4proto { tcp, udp } th dport { 443, 853 } ip daddr @limcore_doh_ip4 counter reject comment "!limcore: DoH"\n', '']);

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
