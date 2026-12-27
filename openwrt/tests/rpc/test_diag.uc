/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
'use strict';
import { diagMethods } from '/etc/limcore/scripts/rpc_diag.uc';
import { HOSTILE, check, fakeIo, finish, ran, touched } from '/etc/limcore/scripts/testing.uc';

const VERSION = 'sing-box version 1.13.2-extended-2.7.3\n\nTags: with_gvisor\n';
const CORE = { exec: true, size: 100, mtime: 5 };
const CONFIG = '/var/run/limcore/core.json';

function call(io, method, args, helpers) {
	return diagMethods(io, helpers)[method].call({ args: args });
}

/* Answers by the beginning of the command line. */
function answers(table) {
	return function(argv) {
		let line = join(' ', argv);
		for (let head, answer in table)
			if (substr(line, 0, length(head)) == head)
				return type(answer) == 'string' ? { code: 0, out: answer } : answer;
		return 127;
	};
}

/* ---- diag_core_check ---- */

let io = fakeIo({
	files: { '/usr/bin/sing-box': CORE },
	run: answers({
		'/usr/bin/sing-box version': VERSION, 'pidof sing-box': '123 124\n',
		'netstat -tlnup': 'tcp 0 0 :::9090 :::* LISTEN 123/sing-box\ntcp 0 0 :::80 :::* LISTEN 9/uhttpd\nudp 0 0 :::53 :::* 123/sing-box\n'
	})
});
check('core', call(io, 'diag_core_check'), {
	singbox_installed: true, binary: '/usr/bin/sing-box', version: trim(VERSION), running: true, pid: '123 124',
	listen_ports: [ 'tcp 0 0 :::9090 :::* LISTEN 123/sing-box', 'udp 0 0 :::53 :::* 123/sing-box' ]
});
check('no core', call(fakeIo({ run: answers({}) }), 'diag_core_check'),
	{ singbox_installed: false, binary: null, version: '', running: false, pid: '', listen_ports: [] });

/* ---- diag_config_check ---- */

function configCheck(files, code, out, config) {
	let io = fakeIo({ files: files, config: config, run: answers({ '/usr/bin/sing-box check': { code: code, out: out } }) });
	return [ call(io, 'diag_config_check'), io.log[0] ];
}
const JSON_CONFIG = '{"outbounds":[1,2],"route":{"rules":[1,2,3]},"inbounds":[1],"dns":{"servers":[1,2,3,4]}}';
let got = configCheck({ '/usr/bin/sing-box': CORE, [CONFIG]: JSON_CONFIG, '/proc/meminfo': 'MemTotal:  1024000 kB\n' }, 0, '');
check('config', got[0], {
	valid: true, check_output: '', size_bytes: length(JSON_CONFIG), stats: { outbounds: 2, rules: 3, inbounds: 1, dns_servers: 4 }
});
check('check once, under the limit', [ got[1].argv, got[1].env, got[1].timeout ],
	[ [ '/usr/bin/sing-box', 'check', '-c', CONFIG ], { GOMEMLIMIT: '400MiB' }, 20000 ]);
check('invalid config', configCheck({ '/usr/bin/sing-box': CORE, [CONFIG]: '{}' }, 1, 'FATAL x\n')[0], {
	valid: false, check_output: 'FATAL x', size_bytes: 2, stats: { outbounds: 0, rules: 0, inbounds: 0, dns_servers: 0 }
});
check('unreadable config', configCheck({ '/usr/bin/sing-box': CORE, [CONFIG]: '{' }, 1, 'FATAL')[0].stats, {});
check('no config', configCheck({ '/usr/bin/sing-box': CORE }, 0, '')[0],
	{ valid: false, check_output: 'config file not found', size_bytes: 0, stats: {} });
check('no binary', configCheck({ [CONFIG]: '{}' }, 0, '')[0],
	{ valid: false, check_output: 'sing-box binary not found', size_bytes: 2, stats: {} });
for (let row in [ [ '0', {} ], [ '100', { GOMEMLIMIT: '100MiB' } ], [ '1;id', { GOMEMLIMIT: '64MiB' } ], [ null, { GOMEMLIMIT: '64MiB' } ] ])
	check('limit ' + row[0], configCheck({ '/usr/bin/sing-box': CORE, [CONFIG]: '{}', '/proc/meminfo': 'MemTotal: 1000 kB\n' }, 0, '',
		{ infra: { core_memlimit: row[0] } })[1].env, row[1]);

/* ---- diag_dns_ru ---- */

const ANSWER = 'Server:\t1.1.1.1\nAddress:\t1.1.1.1:53\n\nName:\tx\nAddress: 5.6.7.8\n';
const NOTHING = 'Server:\t1.1.1.1\nAddress:\t1.1.1.1:53\n\n** server can\'t find x: NXDOMAIN\n';
function dns(mode, config, table) {
	let io = fakeIo({
		files: config == null ? {} : { [CONFIG]: type(config) == 'string' ? config : sprintf('%J', config) },
		config: { config: { routing_mode: mode } },
		run: answers(table ?? { 'nslookup ': ANSWER })
	});
	return [ call(io, 'diag_dns_ru'), map(io.log, (e) => e.line), io.log ];
}
function servers(list) {
	return { dns: { servers: list } };
}
const SERVERS = servers([
	{ tag: 'russia-dns', type: 'udp', server: '77.88.8.8' }, { tag: 'region-dns', type: 'udp', server: '223.5.5.5' },
	{ tag: 'fake', type: 'fakeip' }, { tag: 'secure-dns', type: 'https', server: '1.1.1.1' }
]);
got = dns('proxy_banned_ru', SERVERS);
check('russia', got[0], {
	region_label: 'Russia', region_domain: 'mail.ru', region_server: '77.88.8.8', region_ok: true, region_output: trim(ANSWER),
	secure_server: '1.1.1.1', bootstrap: '77.88.8.8', secure_ok: true, secure_output: trim(ANSWER)
});
check('lookups', got[1], [ 'nslookup mail.ru', 'nslookup andrevi.ch' ]);
for (let e in got[2])
	check('lookup limit', e.timeout <= 5000, true);
/* China and Iran went in 2.5.3: a config still naming them has no regional DNS to check. */
for (let gone in [ 'bypass_cn', 'bypass_ir' ])
	check(gone, dns(gone, SERVERS)[0], { skip: true });
got = dns('proxy_banned_ru', SERVERS, { 'nslookup mail.ru': NOTHING, 'nslookup andrevi.ch': { code: 1, out: ANSWER } })[0];
check('failed lookups', [ got.region_ok, got.secure_ok ], [ false, false ]);
got = dns('proxy_banned_ru', SERVERS, { 'nslookup ': { code: 0, out: ANSWER, takes: 99999 } })[0];
check('slow lookups', [ got.region_ok, got.secure_ok ], [ false, false ]);
for (let row in [
	[ 'https://dns.example/dns-query', 'dns.example' ], [ 'tls://[2001:db8::1]:853', '2001:db8::1' ], [ '9.9.9.9:53', '9.9.9.9' ],
	[ '2001:db8::2', '2001:db8::2' ], [ 'dhcp://$(id)', null ], [ '-x', null ], [ "'; id; '", null ], [ 'a\nb', null ]
])
	check('address ' + row[0], dns('proxy_banned_ru', servers([ { tag: 'russia-dns', server: '1.2.3.4' }, { tag: 'secure-dns', address: row[0] } ]))[0].secure_server, row[1]);
got = dns('proxy_banned_ru', { dns: { final: 'main-dns', servers: [ { tag: 'russia-dns', server: '1.2.3.4' }, { tag: 'main-dns', server: '1.1.1.1' } ] } });
check('no secure-dns', [ got[0].secure_server, got[0].secure_ok, got[0].region_ok, got[1] ], [ null, true, true, [ 'nslookup mail.ru', 'nslookup andrevi.ch' ] ]);
check('other mode', dns('global', SERVERS)[0], { skip: true });
check('no mode', dns(null, SERVERS)[0], { skip: true });
check('no config', dns('proxy_banned_ru', null)[0], { error: 'config file not found' });
check('broken config', dns('proxy_banned_ru', '{')[0], { error: 'the config is unreadable' });
check('no region', dns('proxy_banned_ru', servers([]))[0], { error: 'DNS server russia-dns is not in the config' });

/* ---- diag_service_restart ---- */

for (let row in [ [ 0, true ], [ 1, false ] ])
	check('restart', call(fakeIo({ run: answers({ '/etc/init.d/limcore restart': { code: row[0] } }) }), 'diag_service_restart'),
		{ result: row[1], exit_code: row[0] });
check('restart hangs', call(fakeIo({ run: () => ({ code: 0, takes: 999999 }) }), 'diag_service_restart'), { result: false, exit_code: -9 });

/* ---- diag_report ---- */

let log = '';
for (let i = 1; i <= 60; i++)
	log += sprintf('line %d of vless://secret@server.example.org:443?x=1 at 8.9.10.11\n', i);
let files = {
	'/etc/openwrt_release': "DISTRIB_DESCRIPTION='OpenWrt 24.10.1'\nDISTRIB_ARCH='aarch64_cortex-a53'\n",
	'/proc/sys/kernel/osrelease': '6.6.86\n', '/usr/bin/sing-box': CORE, '/usr/bin/apk': CORE, [CONFIG]: sprintf('%J', SERVERS),
	'/var/run/limcore/core.log': log, '/sys/module/tun': { type: 'directory' }
};
let table = {
	'/usr/bin/sing-box version': VERSION, 'pidof sing-box': '123\n', 'netstat': 'tcp 0.0.0.0:9090 LISTEN 123/sing-box\n',
	'nslookup ': ANSWER, 'wget ': { code: 0 }, 'apk list --installed luci-app-limcore': 'luci-app-limcore-2.4.0-r1 noarch {x} (y) [installed]\n'
};
io = fakeIo({ files: files, config: { config: { routing_mode: 'proxy_banned_ru' } }, run: answers(table) });
let report = call(io, 'diag_report').report;
for (let text in [
	'OpenWrt 24.10.1', '6.6.86', 'Version: 2.4.0-r1', '1.13.2-extended-2.7.3', 'running, pid 123', '123/sing-box', 'tun: yes',
	'Russia', 'google: ok', 'youtube: ok', '[REDACTED_URL]', 'line 60', 'line 11 ', 'Log: daemon ==\nno log'
])
	check('report has ' + text, index(report, text) >= 0, true);
for (let text in [ 'vless://', 'server.example.org', 'secret', '8.9.10.11', 'line 10 ', '5.6.7.8' ])
	check('report has no ' + text, index(report, text), -1);

for (let name in keys(table))
	table[name] = { code: 0, out: '', takes: 999999 };
io = fakeIo({ files: files, config: { config: { routing_mode: 'proxy_banned_ru' } }, run: answers(table) });
report = call(io, 'diag_report').report;
check('slow report', [ io.clock() - 1000 <= 40000, index(report, 'line 60') >= 0 ], [ true, true ]);
check('broken report', type(call(fakeIo({ run: () => die('broken') }), 'diag_report').report), 'string');

/* ---- diag_nftables ---- */

const NFT = join('\n', [
	'table inet fw4 {',
	'\tchain input {',
	'\t\ttype filter hook input priority filter; policy accept;',
	'\t\tjump limcore_input comment "limcore"',
	'\t}',
	'\tchain limcore_udp_pre {',
	'\t\tmeta l4proto udp th dport { 53, 443 } tproxy ip to 127.0.0.1:7893 meta mark set 0x1',
	'',
	'\t\tcounter return',
	'\t}',
	'\tchain limcore_tcp {',
	'\t\tredirect to :7892',
	'\t}',
	'\tchain limcore_udp_out {',
	'\t\tmeta mark 0x1 return',
	'\t}',
	'}',
	''
]);
const UCI = "limcore.config=limcore\nlimcore.config.proxy_mode='redirect_tproxy'\nlimcore.config.main_node='a'\n" +
	"limcore.infra.redirect_port='7892'\nlimcore.infra.tproxy_port='7893'\nlimcore.infra.dns_port='5333'\n" +
	"limcore.config.bypass_cn='0'\nlimcore.control.lan_proxy_mode='all'\r\nlimcore.infra.intercept_dns='1'\n  limcore.x.firewall_mode='fw4'  \n";
function nft(table) {
	let io = fakeIo({ run: answers(table) });
	return [ call(io, 'diag_nftables'), io.log ];
}
const NO_NFT = { nft_present: false, nft_rules: '', uci_firewall: '', udp_tproxy: '' };
got = nft({ 'nft list table inet fw4': NFT, 'uci show limcore': UCI });
check('nftables', got[0], {
	nft_present: true,
	nft_rules: 'jump limcore_input comment "limcore"\nchain limcore_udp_pre {\nchain limcore_tcp {\nchain limcore_udp_out {',
	uci_firewall: "limcore.config.proxy_mode='redirect_tproxy'\nlimcore.infra.redirect_port='7892'\nlimcore.infra.tproxy_port='7893'\n" +
		"limcore.infra.dns_port='5333'\nlimcore.config.bypass_cn='0'\nlimcore.control.lan_proxy_mode='all'\n" +
		"limcore.infra.intercept_dns='1'\nlimcore.x.firewall_mode='fw4'",
	udp_tproxy: 'chain limcore_udp_pre {\nmeta l4proto udp th dport { 53, 443 } tproxy ip to 127.0.0.1:7893 meta mark set 0x1\n' +
		'counter return\n}\nchain limcore_udp_out {\nmeta mark 0x1 return\n}'
});
check('nftables commands', map(got[1], (e) => [ e.argv, e.timeout <= 5000 ]),
	[ [ [ 'nft', 'list', 'table', 'inet', 'fw4' ], true ], [ [ 'uci', 'show', 'limcore' ], true ] ]);
got = nft({ 'uci show limcore': UCI })[0];
check('no nft', [ got.nft_present, got.nft_rules, got.udp_tproxy, length(got.uci_firewall) > 0 ], [ false, '', '', true ]);
check('nft fails', nft({ 'nft ': { code: 1, out: NFT }, 'uci ': { code: 1, out: UCI } })[0], NO_NFT);
check('nft hangs', nft({ 'nft ': { code: 0, out: NFT, takes: 99999 }, 'uci show limcore': UCI })[0].nft_present, false);
check('nothing of ours', nft({ 'nft ': 'table inet fw4 {\n\tchain input {\n\t}\n}\n', 'uci ': 'limcore.config.main_node=a\n' })[0], NO_NFT);
check('unclosed chain', nft({ 'nft ': 'chain limcore_udp {\n  x\n' })[0].udp_tproxy, 'chain limcore_udp {\nx');
check('one-line chain', nft({ 'nft ': 'chain limcore_udp_x { return }\nchain other {\n y\n}\n' })[0].udp_tproxy,
	'chain limcore_udp_x { return }');
check('big listing', nft({ 'nft ': { code: 0, out: 'limcore ' + sprintf('%2000000s', '') } })[0].nft_present, true);
check('broken io', call(fakeIo({ run: () => die('broken') }), 'diag_nftables'), NO_NFT);

/* ---- clash_active_node ---- */

const PROXIES = {
	GLOBAL: { type: 'Fallback', now: 'direct-out', all: [ 'direct-out' ] },
	'direct-out': { type: 'Direct', history: [] },
	'block-out': { type: 'Reject' },
	'cfg-a-out': { type: 'VLESS', history: [ { delay: 10 }, { delay: 20 } ] },
	'cfg-b-out': { type: 'Trojan', history: [] },
	'empty': { type: 'URLTest', now: '' },
	'auto': { type: 'URLTest', now: 'cfg-a-out', all: [ 'cfg-a-out', 'cfg-b-out' ] },
	'pick': { type: 'Selector', now: 'auto', all: [ 'auto', 'cfg-b-out' ] },
	'inner': { type: 'Selector', now: 'cfg-b-out', all: [ 'cfg-b-out' ] },
	'outer': { type: 'Fallback', now: 'inner', all: [ 'inner' ] },
	'round1': { type: 'Selector', now: 'round2' }, 'round2': { type: 'Selector', now: 'round1' },
	'lost': { type: 'Selector', now: 'nobody' }
};
function node(tag, proxies, helpers, io) {
	io ??= fakeIo({ run: answers({ 'wget ': sprintf('%J', { proxies: proxies ?? PROXIES }) }) });
	return call(io, 'clash_active_node', tag === null ? {} : { tag: tag }, helpers);
}
const NONE = { error: 'no active proxy node' };
const AUTO = {
	node: 'cfg-a-out', type: 'VLESS', delay: 20, group: 'auto', group_type: 'URLTest', selector: null, selected: null, options: null
};
for (let row in [
	[ 'without a tag', null, null, AUTO ],
	[ 'empty tag', '', null, AUTO ],
	[ 'group', 'auto', null, AUTO ],
	[ 'nested', 'pick', null, {
		node: 'cfg-a-out', type: 'VLESS', delay: 20, group: 'pick', group_type: 'Selector', selector: 'pick', selected: 'auto',
		options: [ 'auto', 'cfg-b-out' ]
	} ],
	[ 'selector inside', 'outer', null, {
		node: 'cfg-b-out', type: 'Trojan', delay: null, group: 'outer', group_type: 'Fallback', selector: 'inner',
		selected: 'cfg-b-out', options: [ 'cfg-b-out' ]
	} ],
	[ 'leaf', 'cfg-a-out', null, {
		node: 'cfg-a-out', type: 'VLESS', delay: 20, group: null, group_type: null, selector: null, selected: null, options: null
	} ],
	[ 'unknown', 'nope', null, NONE ], [ 'circle', 'round1', null, NONE ], [ 'lost', 'lost', null, NONE ], [ 'no choice', 'empty', null, NONE ],
	[ 'global', null, { ...PROXIES, GLOBAL: { type: 'Selector', now: 'cfg-b-out' } }, {
		node: 'cfg-b-out', type: 'Trojan', delay: null, group: null, group_type: null, selector: null, selected: null, options: null
	} ],
	[ 'blocked global', null, { ...PROXIES, GLOBAL: { type: 'Selector', now: 'block-out' } }, AUTO ],
	[ 'main-out', null, { 'main-out': { type: 'VLESS', history: [ { delay: 5 } ] } }, {
		node: 'main-out', type: 'VLESS', delay: 5, group: null, group_type: null, selector: null, selected: null, options: null
	} ],
	[ 'nothing', null, {}, NONE ]
])
	check('node: ' + row[0], node(row[1], row[2]), row[3]);

io = fakeIo({ run: answers({ 'wget ': '{"proxies":{}}' }) });
node('auto', null, null, io);
check('the API call', [ io.log[0].argv, io.log[0].timeout ],
	[ [ 'wget', '-q', '-O', '-', '--timeout=3', 'http://127.0.0.1:9090/proxies' ], 3000 ]);
for (let row in [
	[ { code: 1, out: '' }, 'Clash API not reachable' ], [ '', 'Clash API not reachable' ], [ '{', 'invalid JSON from Clash API' ],
	[ '[]', 'invalid JSON from Clash API' ], [ '{"proxies":[]}', 'invalid JSON from Clash API' ],
	[ { code: 0, out: '{"proxies":{}}', takes: 5000 }, 'Clash API not reachable' ]
])
	check('API: ' + row[1], node('auto', null, null, fakeIo({ run: answers({ 'wget ': row[0] }) })), { error: row[1] });

let asked = [];
let helpers = {
	cache_file: '/tmp/warm.json',
	warm_delay: function(leaf) {
		push(asked, leaf);
		return 77;
	}
};
const MAIN = { 'main-out': { type: 'URLTest', now: 'cfg-a-out', all: [] }, 'cfg-a-out': PROXIES['cfg-a-out'] };
io = fakeIo({ run: answers({ 'wget ': sprintf('%J', { proxies: MAIN }) }) });
const passive = () => call(io, 'clash_active_node', { tag: 'main-out', passive: true }, helpers);
check('passive: no probe or cache write', [ passive().delay, asked, touched(io) ], [ 20, [], [] ]);
check('warm delay', node(null, null, helpers, io).delay, 77);
check('passive: cached answer', [ passive().delay, asked ], [ 77, [ 'cfg-a-out' ] ]);
check('warm delay again', [ node('main-out', null, helpers, io).delay, asked ], [ 77, [ 'cfg-a-out' ] ]);
io.sleep(31000);
check('passive: stale entry does not trigger a new probe', [ passive().delay, asked ], [ 20, [ 'cfg-a-out' ] ]);
check('warm delay later', [ node('main-out', null, helpers, io).delay, asked ], [ 77, [ 'cfg-a-out', 'cfg-a-out' ] ]);
check('not main-out', node('cfg-a-out', null, helpers, io).delay, 20);
check('no warm delay', node('main-out', MAIN, { warm_delay: () => null }).delay, 20);
check('failing helper', node('main-out', MAIN, { warm_delay: () => die('x') }).delay, 20);
for (let value in HOSTILE) {
	io = fakeIo({ run: answers({ 'wget ': sprintf('%J', { proxies: PROXIES }) }) });
	let reply = node(value, null, null, io);
	check('hostile tag', reply, value === '' || value === null ? AUTO : NONE);
	check('hostile tag runs', filter(ran(io, ''), (line) => index(line, 'wget -q -O - --timeout=3 http://127.0.0.1:9090/proxies') != 0), []);
	check('hostile tag touches', touched(io), []);
}

/* ---- a broken router ---- */

let broken = {};
for (let name in keys(fakeIo({})))
	broken[name] = () => die('broken');
for (let method, entry in diagMethods(broken))
	check(method + ' does not throw', type(entry.call({ args: { tag: 'x' } })), 'object');

check('exported', sort(keys(diagMethods(fakeIo({})))), sort([
	'diag_core_check', 'diag_config_check', 'diag_dns_ru', 'diag_service_restart', 'diag_report', 'diag_nftables', 'clash_active_node'
]));

finish('rpc_diag');
