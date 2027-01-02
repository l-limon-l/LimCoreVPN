#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - tests of the core's config. Copyright (C) 2026 l_limon_l
 *
 * ucode -S -L <folder> test_core_config.uc <folder>
 */
'use strict';

import { readfile } from 'fs';
import { coreConfig, nodeEnv, speedtestTarget } from 'core_config';
import { probeConfig, speedtestConfig } from 'node_outbound';
import { AI_SERVICES, GOOGLE_AI, service } from 'routing_lists';
import { goRegex, portRange, cidr, host, filePath, duration, httpUrl, urlPath } from 'option_values';
import { ok, eq, has, byTag, done, problemsOf, HOSTILE } from 'gen_lib';

const KEY = 'QGg8AFRn6qKfTB7cT3FWH1WGx3np+OKzlNuQUrqIBmI=';

/* ---- building blocks ---- */

function section(kind, name, options) {
	return { '.name': name, '.type': kind, ...(options ?? {}) };
}

function trojan(name, more) {
	return section('node', name, { type: 'trojan', label: name, address: `${name}.example.com`, port: '443', password: 'p', tls: '1', ...(more ?? {}) });
}

const NODES = [
	trojan('a'), trojan('b'), trojan('c', { grouphash: 'h' }),
	section('node', 'wg', {
		type: 'wireguard', label: 'wg', address: '1.2.3.4', port: '51820', wireguard_private_key: KEY,
		wireguard_peer_public_key: KEY, wireguard_local_address: '10.0.0.2'
	}),
	section('node', 'stls', {
		type: 'shadowsocks', label: 'stls', address: 's.example.com', port: '443', shadowsocks_encrypt_method: 'aes-128-gcm',
		password: 'p', shadowtls_enabled: '1', shadowtls_password: 'q', tls_sni: 'example.com'
	}),
	section('node', 'grp', { type: 'urltest', label: 'grp', grouphash: 'h', group_members: [ 'c' ] }),
	section('node', 'mix', { type: 'urltest', label: 'mix', group_members: [ 'wg', 'a', 'stls', 'badwg' ] }),
	section('node', 'wgs', { type: 'urltest', label: 'wgs', group_members: 'wg' }),
	section('node', 'badwg', { type: 'wireguard', label: 'badwg', address: '1.2.3.4', port: '1' }),
	section('node', 'lone', { type: 'urltest', label: 'lone', group_members: 'badwg' }),
	section('node', 'void', { type: 'urltest', label: 'void', group_members: [ 'nobody' ] }),
	section('node', 'odd', { type: 'nonsense', label: 'odd', address: 'x', port: '1' })
];

const INFRA = { redirect_port: '5331', tproxy_port: '5332', tun_name: 'lctun', tun_addr4: '172.19.0.1/30', tun_addr6: 'fd00::1/126', tun_mtu: '9000' };

/* overrides: section name -> options; more: further sections. Returns [ config, log ]. */
function make(overrides, more, extra) {
	let log = [], named = { config: {}, routing: {}, dns: {}, infra: INFRA, control: {} };
	for (let name, options in overrides)
		named[name] = { ...named[name], ...options };
	let sections = map(keys(named), (name) => section('limcore', name, named[name]));
	let config = coreConfig({ sections: [ ...sections, ...NODES, ...(more ?? []) ], wanDns: '9.9.9.9', ...(extra ?? {}) }, {
		accepts: () => true, exists: (path) => index(path, 'missing') < 0, log: (s) => push(log, s)
	});
	return [ config, log ];
}

function config(overrides, more, extra) {
	let made = make(overrides, more, extra)[0];
	eq(problemsOf(made), [], 'the config holds together');
	return made;
}

function logged(made, part, name) {
	ok(length(filter(made[1], (s) => index(s, part) >= 0)), `${name}: ${sprintf('%J', made[1])}`);
}

function tags(list) {
	return map(list ?? [], (entry) => entry.tag);
}

function rules(made) {
	return made.route.rules;
}

function rule(name, options) {
	return section('routing_rule', name, { enabled: '1', action: 'route', outbound: 'direct-out', ...options });
}

function ru(name, source, options) {
	return section('proxy_ru_rule', name, { enabled: '1', source: source, ...(options ?? {}) });
}

const LISTS = { directList: 'Direct\r\n\n# note\n direct \n', proxyList: 'proxied\n' };

/* ---- proxy_banned_ru ---- */

let tun;
let made = config({ config: { main_node: 'a' } }, [ ru('1', 'refilter'), ru('2', 'russia-inside'), ru('3', 'ai') ], LISTS);
const DOH_RULE = {
	domain_suffix: [
		'use-application-dns.net', 'cloudflare-dns.com', 'one.one.one.one', 'dns.google', 'dns.quad9.net', 'dns9.quad9.net',
		'dns10.quad9.net', 'dns11.quad9.net', 'adguard-dns.com', 'dns.adguard.com', 'doh.opendns.com', 'dns.nextdns.io',
		'dns.yandex.net', 'dns.controld.com', 'freedns.controld.com'
	],
	action: 'predefined', rcode: 'NXDOMAIN'
};
eq(made.log, { level: 'debug', output: '/var/run/limcore/core.log', timestamp: true }, 'log');
eq(made.ntp, { enabled: true, server: 'time.apple.com', detour: 'direct-out', domain_resolver: 'default-dns' }, 'ntp');
eq(tags(made.outbounds), [ 'direct-out', 'block-out', 'main-out' ], 'outbounds');
eq(made.outbounds[2].server, 'a.example.com', 'the main node');
eq(made.route.final, 'direct-out', 'final');
eq(made.route.default_mark, 100, 'mark');
eq(made.route.auto_detect_interface, true, 'interface');
eq(made.route.default_domain_resolver, { server: 'russia-dns', strategy: 'prefer_ipv4' }, 'resolver');
eq(rules(made), [
	{ inbound: [ 'dns-in' ], action: 'hijack-dns' },
	{ inbound: [ 'delay-in' ], action: 'route', outbound: 'main-out' },
	{ action: 'sniff' },
	{ rule_set: [ 'direct-domain' ], action: 'route', outbound: 'direct-out' },
	{ action: 'resolve', strategy: 'ipv4_only' },
	{ domain_suffix: [ 'epicgames.dev' ], action: 'route', outbound: 'direct-out' },
	{ domain_suffix: [ 'andrevi.ch' ], action: 'route', outbound: 'main-out' },
	{ rule_set: [ 'proxy-domain' ], action: 'route', outbound: 'main-out' },
	{ rule_set: [ 'lc-ru-ai', 'lc-ru-ai-ip' ], action: 'route', outbound: 'main-out' },
	{ rule_set: [ 'lc-ru-russia-inside' ], action: 'route', outbound: 'main-out' },
	{ rule_set: [ 'lc-ru-refilter-domain', 'lc-ru-refilter-ip' ], action: 'route', outbound: 'main-out' }
], 'rules in order');
eq(made.route.rule_set[0], { type: 'inline', tag: 'direct-domain', rules: [ { domain_keyword: [ 'direct' ] } ] }, 'direct list');
eq(byTag(made.route.rule_set, 'lc-ru-ai-ip'), {
	type: 'remote', tag: 'lc-ru-ai-ip', format: 'binary', url: 'https://limcore.cc/updates/routing/ai_ip.srs',
	download_detour: 'direct-out', update_interval: '24h'
}, 'a rule-set');
eq(made.dns, {
	servers: [
		{ type: 'udp', tag: 'default-dns', server: '9.9.9.9', detour: 'direct-out' },
		{ type: 'local', tag: 'system-dns', detour: 'direct-out' },
		{ type: 'udp', tag: 'russia-dns', server: '77.88.8.8', detour: 'direct-out' },
		{
			type: 'https', tag: 'secure-dns', server: 'cloudflare-dns.com', path: '/dns-query',
			domain_resolver: { server: 'russia-dns', strategy: 'ipv4_only' }, detour: 'main-out'
		},
		{ type: 'fakeip', tag: 'fakeip-dns', inet4_range: '198.18.0.0/15' }
	],
	rules: [
		DOH_RULE,
		{ rule_set: [ 'direct-domain' ], action: 'route', server: 'russia-dns' },
		{ domain_suffix: [ 'epicgames.dev' ], action: 'route', server: 'russia-dns' },
		{ domain_suffix: [ 'andrevi.ch' ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' },
		{ domain_suffix: [ 'andrevi.ch' ], query_type: [ 64, 65 ], action: 'reject' },
		{ rule_set: [ 'proxy-domain', 'lc-ru-ai', 'lc-ru-russia-inside', 'lc-ru-refilter-domain' ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' },
		{ rule_set: [ 'proxy-domain', 'lc-ru-ai', 'lc-ru-russia-inside', 'lc-ru-refilter-domain' ], query_type: [ 64, 65 ], action: 'reject' },
		{ domain_suffix: [ 'andrevi.ch' ], action: 'route', server: 'secure-dns' },
		{ rule_set: [ 'proxy-domain' ], action: 'route', server: 'secure-dns' },
		{ rule_set: [ 'lc-ru-ai', 'lc-ru-russia-inside', 'lc-ru-refilter-domain' ], action: 'route', server: 'secure-dns' }
	],
	final: 'russia-dns', strategy: 'ipv4_only'
}, 'DNS');
eq(made.inbounds, [
	{ type: 'direct', tag: 'dns-in', listen: '::', listen_port: 5333 },
	{ type: 'mixed', tag: 'mixed-in', listen: '::', listen_port: 5330 },
	{ type: 'mixed', tag: 'delay-in', listen: '127.0.0.1', listen_port: 9094 },
	{ type: 'redirect', tag: 'redirect-in', listen: '::', listen_port: 5331 },
	{ type: 'tproxy', tag: 'tproxy-in', listen: '::', listen_port: 5332, network: 'udp' }
], 'inbounds');
eq(made.experimental, {
	clash_api: { external_controller: '127.0.0.1:9090' }, cache_file: { enabled: true, path: '/var/run/limcore/cache.db', store_fakeip: true }
}, 'experimental');
eq(sprintf('%.J', config({ config: { main_node: 'a' } }, [ ru('1', 'refilter'), ru('2', 'russia-inside'), ru('3', 'ai') ], LISTS)),
	sprintf('%.J', made), 'the same input gives the same file');

/* Interception by rules: the names of the rules come back as FakeIP (routing.md, section 7a) */
{
	let byRules = config({ config: { main_node: 'a' } },
		[ ru('1', 'refilter'), ru('2', 'telegram', { node: 'b' }), ru('3', 'ai') ], LISTS);
	eq(byRules.dns.servers[4], { type: 'fakeip', tag: 'fakeip-dns', inet4_range: '198.18.0.0/15' }, 'rules: the FakeIP server');
	eq(byRules.dns.rules[0], DOH_RULE, 'rules: the resolvers of browsers\' DNS over HTTPS get NXDOMAIN first');
	ok(length(filter(config({ config: { main_node: 'a', block_doh: '0' } }, [ ru('1', 'ai') ]).dns.rules,
		(r) => r.action == 'predefined')) == 0, 'rules: block_doh off answers their names');
	eq(slice(byRules.dns.rules, 1, 7), [
		{ rule_set: [ 'direct-domain' ], action: 'route', server: 'russia-dns' },
		{ domain_suffix: [ 'epicgames.dev' ], action: 'route', server: 'russia-dns' },
		{ domain_suffix: [ 'andrevi.ch' ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' },
		{ domain_suffix: [ 'andrevi.ch' ], query_type: [ 64, 65 ], action: 'reject' },
		{ rule_set: [ 'proxy-domain', 'lc-ru-telegram', 'lc-ru-ai', 'lc-ru-refilter-domain' ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' },
		{ rule_set: [ 'proxy-domain', 'lc-ru-telegram', 'lc-ru-ai', 'lc-ru-refilter-domain' ], query_type: [ 64, 65 ], action: 'reject' }
	], 'rules: direct names first, then FakeIP for what goes through the proxy');
	eq(byRules.dns.rules[7], { domain_suffix: [ 'andrevi.ch' ], action: 'route', server: 'secure-dns' }, 'rules: the usual rules follow');
	ok(length(filter(byRules.dns.rules, (r) => r.server == 'lc-ru-telegram-dns')) == 1, 'rules: a service of its own keeps its resolver');
	eq(byRules.experimental.cache_file, { enabled: true, path: '/var/run/limcore/cache.db', store_fakeip: true }, 'rules: FakeIP kept');
	eq(config({ config: { main_node: 'a', ipv6_support: '1' } }, [ ru('1', 'ai') ]).dns.servers[4],
		{ type: 'fakeip', tag: 'fakeip-dns', inet4_range: '198.18.0.0/15', inet6_range: 'fc00::/18' }, 'rules: FakeIP for IPv6');
	let bare = config({ config: { main_node: 'a' } });
	eq(filter(bare.dns.rules, (r) => r.server == 'fakeip-dns'), [
		{ domain_suffix: [ 'andrevi.ch' ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' }
	], 'rules: without rules only the diagnostic name');
	for (let mode in [ 'global', 'custom' ])
		ok(index(sprintf('%J', config({ config: { main_node: 'a', routing_mode: mode },
			routing: { default_outbound: 'direct-out' } })), 'fakeip') < 0, `rules: nothing in ${mode} mode`);
	ok(index(sprintf('%J', config({ config: { main_node: 'a', routing_mode: 'global' } })), 'epicgames') < 0, 'global: no game rule');
}

/* with IPv6 nothing is limited to IPv4 */
made = config({ config: { main_node: 'a', ipv6_support: '1', proxy_mode: 'tun' } });
eq(made.dns.strategy, null, 'IPv6: strategy');
eq(made.route.default_domain_resolver, { server: 'russia-dns' }, 'IPv6: resolver');
has(rules(made), { action: 'resolve' }, 'IPv6: resolve');
eq(byTag(made.dns.servers, 'secure-dns').domain_resolver, { server: 'russia-dns' }, 'IPv6: the secure server');
eq(byTag(made.inbounds, 'tun-in'), {
	type: 'tun', tag: 'tun-in', interface_name: 'lctun', address: [ '172.19.0.1/30', 'fd00::1/126' ], mtu: 9000, auto_route: false,
	stack: 'system'
}, 'tun');
eq(made.route.default_mark, null, 'tun: no mark');
eq(made.dns.servers[0], { type: 'udp', tag: 'default-dns', server: '9.9.9.9' }, 'tun: direct servers say nothing');
eq(byTag(config({ config: { main_node: 'a', proxy_mode: 'redirect_tun' } }).inbounds, 'tun-in').address, [ '172.19.0.1/30' ], 'tun without IPv6');

/* the rest of the settings */
made = config({
	config: { main_node: 'a', log_level: 'debug', proxy_mode: 'redirect_tproxy', no_proxy_torrents: '1', proxy_calls: '1' },
	infra: { self_mark: '0x65', udp_timeout: '300', dns_port: '53530', mixed_port: '1', ntp_server: '1.1.1.1' },
	control: { bind_interface: 'eth0' }
}, [ ru('1', 'spotify', { node: 'b' }) ]);
eq(made.route.default_mark, 101, 'hex mark');
eq(made.route.default_interface, 'eth0', 'bound interface');
eq(made.route.auto_detect_interface, null, 'bound interface: no detection');
eq(byTag(made.inbounds, 'mixed-in'), { type: 'mixed', tag: 'mixed-in', listen: '::', listen_port: 1, udp_timeout: '300s' }, 'mixed');
eq(byTag(made.inbounds, 'tproxy-in').udp_timeout, '300s', 'tproxy timeout');
eq(byTag(made.inbounds, 'redirect-in').udp_timeout, null, 'redirect is TCP');
eq(made.log.level, 'debug', 'log level');
eq(made.ntp.server, '1.1.1.1', 'ntp server');
eq(slice(rules(made), 2, 6), [
	{ network: [ 'udp' ], action: 'sniff', sniffer: [ 'bittorrent' ] },
	{ action: 'sniff' },
	{ protocol: [ 'bittorrent' ], action: 'route', outbound: 'direct-out' },
	{ port_range: [ '6881:6889', '51413:51413' ], action: 'route', outbound: 'direct-out' }
], 'torrents immediately after sniff');
eq(rules(made)[8], { network: [ 'udp' ], rule_set: [ 'lc-ru-spotify-ip' ], action: 'reject' }, 'Spotify after resolve');
eq(config({ config: { main_node: 'a' }, infra: { ntp_server: 'nil' } }).ntp, null, 'ntp off');
eq(config({ config: { main_node: 'a' }, infra: { ntp_server: '' } }).ntp.server, 'time.apple.com', 'an empty ntp server is absent');

// A proxy keyword for the website also captures its UDP announce hostname.
// FakeIP keeps the original name visible until the earlier direct rule runs.
for (let bypass in [ '0', '1' ]) {
	let c = config({ config: { main_node: 'a', routing_mode: 'proxy_banned_ru', no_proxy_torrents: bypass } },
		[], { proxyList: 'rutor.info' });
	let rr = rules(c);
	let proxy = index(rr, filter(rr, (r) => r.rule_set?.[0] == 'proxy-domain')[0]);
	let tracker = index(rr, filter(rr, (r) => 'bt.rutor.info' in (r.domain_suffix ?? []))[0]);
	ok(proxy > 0 && (bypass == '1' ? tracker >= 0 && tracker < proxy : tracker < 0), 'bt.rutor.info vs proxy keyword');
	if (bypass == '1') {
		let hostRule = rr[tracker];
		for (let host in [ 'bt.rutor.info', 'bt2.t-ru.org', 'bt4.rutracker.cc', 'tracker2.kinozal.tv' ])
			ok(length(filter(hostRule.domain_regex, (p) => match(host, regexp(p)))), host + ' announces direct');
		for (let host in [ 'rutor.info', 'www.rutor.info', 'rutracker.org', 'forum.rutracker.org',
				'kinozal.tv', 'bt.rutor.info.example.org', 'notbt.rutor.info', 'tracker.example.org' ]) {
			ok(!(host in hostRule.domain_suffix) && !length(filter(hostRule.domain_regex, (p) => match(host, regexp(p)))),
				host + ' keeps its normal route');
		}
	}
	ok(length(filter(c.dns.rules, (r) => r.server == 'fakeip-dns' && 'proxy-domain' in (r.rule_set ?? []))), 'FakeIP for UDP announces');
}

/* defaults of infra: for what is absent in silence, for what is invalid with a warning */
let bad = {
	redirect_port: 'x', tproxy_port: '0', dns_port: '65536', mixed_port: '-1', tun_name: 'a name', tun_addr4: '172.19.0.1/32', tun_addr6: '1.2.3.4/24', tun_mtu: '1'
};
for (let values_ in [ map(keys(bad), () => null), map(keys(bad), () => ''), map(keys(bad), () => 'nil'), values(bad) ]) {
	let infra = {};
	for (let i = 0; i < length(values_); i++)
		infra[keys(bad)[i]] = values_[i];
	made = make({ config: { main_node: 'a', proxy_mode: 'redirect_tproxy_tun', ipv6_support: '1' }, infra: infra });
	eq(map(slice(made[0].inbounds, 0, 5), (entry) => [ entry.tag, entry.listen_port ]), [
		[ 'dns-in', 5333 ], [ 'mixed-in', 5330 ], [ 'delay-in', 9094 ], [ 'redirect-in', 5331 ], [ 'tproxy-in', 5332 ]
	], 'default ports');
	tun = byTag(made[0].inbounds, 'tun-in');
	eq([ tun.interface_name, tun.address, tun.mtu ], [ 'singtun0', [ '172.19.0.1/30', 'fdfe:dcba:9876::1/126' ], 9000 ], 'default tun');
	eq(length(made[1]), values_[0] == 'x' ? length(bad) : 0, 'warnings about invalid values');
}
logged(made, 'tun_addr4 is not valid, 172.19.0.1/30 is taken', 'a tun without room');

/* ---- services ---- */

for (let source, files in {
	refilter: [ 'lc-ru-refilter-domain', 'refilter/ruleset-domain-refilter_domains', 'lc-ru-refilter-ip', 'refilter/ruleset-ip-refilter_ipsum' ],
	spotify: [ 'lc-ru-spotify', 'spotify', 'lc-ru-spotify-ip', 'spotify_ip' ],
	ai: [ 'lc-ru-ai', 'ai', 'lc-ru-ai-ip', 'ai_ip' ], github: [ 'lc-ru-github', 'github', 'lc-ru-github-ip', 'github_ip' ],
	aws: [ 'lc-ru-aws', 'aws', 'lc-ru-aws-ip', 'aws_ip' ], steam: [ 'lc-ru-steam', 'steam', 'lc-ru-steam-ip', 'steam_ip' ],
	epicgames: [ 'lc-ru-epicgames', 'epicgames' ], anydesk: [ 'lc-ru-anydesk', 'anydesk' ], google_ai: [ 'lc-ru-google_ai', 'google_ai' ],
	'russia-inside': [ 'lc-ru-russia-inside', 'itdoginfo/russia_inside' ], 'a-b_c9': [ 'lc-ru-a-b_c9', 'itdoginfo/a_b_c9' ]
}) {
	let got = [];
	for (let entry in service(source).sets)
		push(got, entry.tag, replace(replace(entry.url, 'https://limcore.cc/updates/routing/', ''), '.srs', ''));
	eq(got, files, `source ${source}`);
}
for (let source in [ 'Upper', 'a/b', '../x', 'a b', 'a\nb', 'é', '', null, 'a.b', [] ])
	eq(service(source), null, `no source ${source}`);

/* Built-in sets follow the app channel, including every DNS and routing reference. */
{
	const dev = { config: { main_node: 'a', update_channel: 'dev' } };
	const base = 'https://limcore.cc/updates/routing-dev/';
	const ai = ru('ai1', 'ai', { node: 'b' });
	const entries = [
		ru('1', 'refilter'), ru('2', 'aws'), ru('3', 'russia-inside'), ai,
		ru('4', 'news'), ru('5', 'cloudflare'), ru('6', 'spotify'), ru('7', 'google_meet')
	];
	const all = config(dev, entries);
	eq(map(all.route.rule_set, (s) => s.url), map([
		'ai/chatgpt', 'ai/claude', 'ai/claude_ip', 'spotify', 'spotify_ip', 'itdoginfo/google_meet', 'aws', 'aws_ip', 'itdoginfo/news',
		'itdoginfo/cloudflare', 'itdoginfo/russia_inside', 'refilter/ruleset-domain-refilter_domains', 'refilter/ruleset-ip-refilter_ipsum'
	], (file) => base + file + '.srs'), 'dev: services before clouds and categories, then Russia Inside and Re-filter');
	const aiTags = [ 'lc-dev-ru-ai_chatgpt', 'lc-dev-ru-ai_claude' ], claudeIp = 'lc-dev-ru-ai_claude-ip';
	const others = [
		'lc-dev-ru-spotify', 'lc-dev-ru-google_meet', 'lc-dev-ru-aws', 'lc-dev-ru-news',
		'lc-dev-ru-cloudflare', 'lc-dev-ru-russia-inside', 'lc-dev-ru-refilter-domain'
	];
	const routeOrder = (made) => map(filter(rules(made), (r) => r.rule_set && r.action == 'route'), (r) => r.rule_set[0]);
	eq(routeOrder(all), [ aiTags[0], ...others ], 'dev: route order');
	has(all.dns.rules, { rule_set: [ ...aiTags, ...others ], query_type: [ 1, 28 ], action: 'route', server: 'fakeip-dns' }, 'dev: FakeIP order');
	has(all.dns.rules, { rule_set: aiTags, action: 'route', server: 'lc-ru-ai-dns' }, 'dev: legacy AI resolver');
	has(rules(all), { rule_set: [ ...aiTags, claudeIp ], action: 'route', outbound: 'lc-ru-ai-out' }, 'dev: legacy AI node');
	has(rules(all), { network: [ 'udp' ], rule_set: [ 'lc-dev-ru-spotify-ip' ], action: 'reject' }, 'dev: Spotify rejects UDP');

	eq(length(AI_SERVICES), 37, 'dev: individual AI services');
	const services = map(AI_SERVICES, (slug) => ru('r_' + slug, 'ai.' + slug));
	const individual = config(dev, [ ru('gh', 'github'), ru('x', 'twitter'), ...services ]);
	const bySlug = (slug) => 'lc-dev-ru-ai_' + slug;
	eq(routeOrder(individual), [ ...map(AI_SERVICES, bySlug), 'lc-dev-ru-github', 'lc-dev-ru-twitter' ],
		'dev: every individual AI rule precedes GitHub and Twitter, preserving order within groups');
	for (let slug in AI_SERVICES) {
		eq(byTag(individual.route.rule_set, bySlug(slug)).url, base + 'ai/' + slug + '.srs', 'dev: AI URL for ' + slug);
		eq(service('ai.' + slug, 'release').sets[0].url, 'https://limcore.cc/updates/routing/ai/' + slug + '.srs',
			'release: distinct AI URL for ' + slug);
	}
	eq(length(individual.route.rule_set), length(AI_SERVICES) + 4, 'dev: IP sets only for Claude and GitHub');
	for (let source in [ 'ai.unknown', 'ai.', 'ai.Claude', 'ai.claude_ip', 'ai.claude/x', 'ai_claude', 'ai.claude\n' ])
		eq(service(source, 'dev'), null, 'dev: invalid service ' + source);

	const google = ru('g', [ 'google_ai' ], { node: 'urltest', urltest_nodes: [ 'a', 'b' ] });
	const group = config(dev, [ google, ru('gem', 'ai.gemini', { node: 'c' }), ru('labs', 'ai.labs', { enabled: '0' }) ]);
	const googleTags = map(filter(GOOGLE_AI, (slug) => !(slug in [ 'gemini', 'labs' ])), bySlug);
	eq(length(googleTags), 8, 'dev: legacy Google services minus two explicit choices');
	eq(tags(group.route.rule_set), [ ...googleTags, bySlug('gemini') ], 'dev: one list per Google service, none for disabled Labs');
	eq(tags(filter(group.outbounds, (s) => s.type == 'urltest')), [ 'lc-ru-google_ai-out' ], 'dev: one pool for the legacy Google rule');
	has(rules(group), { rule_set: googleTags, action: 'route', outbound: 'lc-ru-google_ai-out' }, 'dev: existing Google pool');
	has(group.dns.rules, { rule_set: googleTags, action: 'route', server: 'lc-ru-google_ai-dns' }, 'dev: existing Google resolver');
	has(rules(group), { rule_set: [ bySlug('gemini') ], action: 'route', outbound: 'lc-ru-ai.gemini-out' }, 'dev: own Gemini node');
	eq(config(dev, [ ai, ...services, google ]), config(dev, services), 'dev: fully overridden legacy rules leave no sets, pools or resolvers');
	for (let enabled in [ '0', '1' ]) {
		const separate = config(dev, [ ai, ru('cl', 'ai.claude', { enabled, node: 'c' }) ]);
		eq(tags(separate.route.rule_set), enabled == '1' ? [ ...aiTags, claudeIp ] : [ aiTags[0] ], 'dev: no duplicated or disabled Claude IP');
		has(rules(separate), { rule_set: [ aiTags[0] ], action: 'route', outbound: 'lc-ru-ai-out' }, 'dev: only ChatGPT on old node');
		if (enabled == '1')
			has(rules(separate), { rule_set: [ aiTags[1], claudeIp ], action: 'route', outbound: 'lc-ru-ai.claude-out' }, 'dev: own Claude node');
	}
	const stable = config({ config: { main_node: 'a' } }, entries);
	eq(tags(stable.route.rule_set), [
		'lc-ru-aws', 'lc-ru-aws-ip', 'lc-ru-ai', 'lc-ru-ai-ip', 'lc-ru-news', 'lc-ru-cloudflare', 'lc-ru-spotify',
		'lc-ru-spotify-ip', 'lc-ru-google_meet', 'lc-ru-russia-inside', 'lc-ru-refilter-domain', 'lc-ru-refilter-ip'
	], 'stable: original cache tags and order');
	for (let channel in [ 'release', 'beta', 'dev/', [ 'dev' ] ])
		eq(config({ config: { main_node: 'a', update_channel: channel } }, [ ...entries, ...services ]),
			config({ config: { main_node: 'a' } }, [ ...entries, ...services ]), 'non-dev channels use the stable catalog');

	for (let channel in [ 'release', 'dev' ]) {
		const opts = { config: { main_node: 'a', update_channel: channel } };
		const prefix = channel == 'dev' ? 'lc-dev-ru-ai_' : 'lc-ru-ai_';
		const full = ru('all', 'ai.all', { node: 'b' });
		const copilot = ru('ms', 'ai.microsoft_copilot', { node: 'c' });
		const disabled = ru('skip', 'ai.claude', { enabled: '0' });
		const complete = config(opts, [ full ]);
		eq(length(complete.route.rule_set), 38, channel + ': all AI includes 37 services and Claude IP');
		eq(routeOrder(complete), [ prefix + 'chatgpt' ], channel + ': one route for all AI');
		const mixed = config(opts, [ ru('cloud', 'aws'), full, ai, disabled, copilot ]);
		eq(length(mixed.route.rule_set), 38, channel + ': 36 AI domains plus AWS domains and IPs');
		eq(slice(routeOrder(mixed), 0, 3), [ prefix + 'gemini', prefix + 'chatgpt', prefix + 'microsoft_copilot' ],
			channel + ': all AI routes before hosting');
		has(rules(mixed), { rule_set: [ prefix + 'chatgpt' ], action: 'route', outbound: 'lc-ru-ai-out' }, channel + ': old group owns ChatGPT');
		has(rules(mixed), { rule_set: [ prefix + 'microsoft_copilot' ], action: 'route', outbound: 'lc-ru-ai.microsoft_copilot-out' },
			channel + ': Copilot on separate node');
		has(mixed.dns.rules, { rule_set: [ prefix + 'microsoft_copilot' ], action: 'route', server: 'lc-ru-ai.microsoft_copilot-dns' },
			channel + ': Copilot DNS uses separate node');
		eq(byTag(mixed.outbounds, 'lc-ru-ai.microsoft_copilot-out').server, 'c.example.com', channel + ': selected node survives');
		eq(tags(config(opts, [ ai, disabled ]).route.rule_set), [ prefix + 'chatgpt' ], channel + ': disabled Claude leaves old group');
		eq(config(opts, [ full, ...services ]), config(opts, services), channel + ': no empty all-AI route');
	}
}

/* own ways */
made = config({ config: { main_node: 'a' } }, [
	ru('1', 'ai', { node: 'b' }), ru('2', 'github', { node: 'wg' }),
	ru('3', 'aws', { node: 'urltest', urltest_nodes: [ 'a', 'b', 'gone', 'wg' ] }), ru('4', 'steam', { node: 'grp' }),
	ru('5', 'anydesk', { node: 'stls' }), ru('6', 'epicgames', { node: 'gone' }), ru('7', 'google_ai', { node: 'urltest', urltest_nodes: 'gone' }),
	ru('8', 'discord', { node: 'main-out' }), ru('9', 'off', { enabled: '0', node: 'b' }), ru('10', 'meta', { node: 'byedpi-out' }),
	ru('11', 'tiktok', { node: 'urltest', urltest_nodes: 'b', urltest_interval: '3600' })
]);
let ways = {};
for (let entry in rules(made))
	if (entry.rule_set)
		ways[entry.rule_set[0]] = entry.outbound;
eq(ways, {
	'lc-ru-ai': 'lc-ru-ai-out', 'lc-ru-github': 'lc-ru-github-out', 'lc-ru-aws': 'lc-ru-aws-out', 'lc-ru-steam': 'lc-ru-steam-out',
	'lc-ru-anydesk': 'lc-ru-anydesk-out', 'lc-ru-epicgames': 'main-out', 'lc-ru-google_ai': 'main-out', 'lc-ru-discord': 'main-out',
	'lc-ru-meta': 'main-out', 'lc-ru-tiktok': 'lc-ru-tiktok-out'
}, 'ways of services');
eq(byTag(made.outbounds, 'lc-ru-aws-out'), {
	type: 'urltest', tag: 'lc-ru-aws-out', outbounds: [ 'cfg-a-out', 'cfg-b-out', 'cfg-wg-out' ], interval: '180s', idle_timeout: '1800s', tolerance: 1
}, 'a pool of a service');
eq(byTag(made.endpoints, 'cfg-wg-out').type, 'wireguard', 'with a WireGuard member');
eq(byTag(made.outbounds, 'lc-ru-tiktok-out').idle_timeout, '7200s', 'a long interval needs a longer idle timeout');
eq(byTag(made.outbounds, 'lc-ru-steam-out').outbounds, [ 'cfg-c-out' ], 'a group as a way');
eq(byTag(made.endpoints, 'lc-ru-github-out').type, 'wireguard', 'a WireGuard way is an endpoint');
eq(byTag(made.outbounds, 'lc-ru-anydesk-out').detour, 'lc-ru-anydesk-shadowtls-out', 'a helper follows its way');
eq(made.outbounds[length(made.outbounds) - 1].tag, 'lc-ru-tiktok-out', 'and the last way is last');
eq(byTag(made.dns.servers, 'lc-ru-ai-dns'), {
	type: 'https', tag: 'lc-ru-ai-dns', server: 'cloudflare-dns.com', path: '/dns-query',
	domain_resolver: { server: 'russia-dns', strategy: 'ipv4_only' }, detour: 'lc-ru-ai-out'
}, 'a service asks through its way');
has(made.dns.rules, { rule_set: [ 'lc-ru-ai' ], action: 'route', server: 'lc-ru-ai-dns' }, 'its names');
has(made.dns.rules, {
	rule_set: [ 'lc-ru-epicgames', 'lc-ru-google_ai', 'lc-ru-discord', 'lc-ru-meta' ], action: 'route', server: 'secure-dns'
}, 'the other names');
let lost = make({ config: { main_node: 'a' } }, [ ru('6', 'epicgames', { node: 'gone' }), ru('7', 'Bad/Source') ]);
logged(lost, 'service rule 6', 'a warning about a lost way');
logged(lost, 'service rule 7: no such source', 'a warning about a source');

/* two rules of one source; a source whose list has another's name */
made = config({ config: { main_node: 'a' } }, [ ru('1', 'ai', { node: 'b' }), ru('2', 'ai', { node: 'c' }), ru('3', 'ai'), ru('4', 'ai-ip') ]);
eq(length(filter(rules(made), (entry) => entry.rule_set)), 1, 'one rule for one source');
eq(byTag(made.outbounds, 'lc-ru-ai-out').server, 'b.example.com', 'the first rule gives the way');
eq(tags(made.route.rule_set), [ 'lc-ru-ai', 'lc-ru-ai-ip' ], 'its lists are written once');

/* a disabled first rule does not count */
made = config({ config: { main_node: 'a' } }, [ ru('1', 'ai', { enabled: '0', node: 'b' }), ru('2', 'ai', { node: 'c' }) ]);
eq(byTag(made.outbounds, 'lc-ru-ai-out').server, 'c.example.com', 'a disabled rule is not the first');

/* ---- the main way out ---- */

eq(make({})[0], null, 'no main node, no config');
logged(make({}), 'no main node', 'and it is said');
eq(make({ config: { main_node: 'nil' } })[0], null, 'nil main node');
made = make({ config: { main_node: 'gone' } });
eq(byTag(made[0].outbounds, 'main-out').server, 'a.example.com', 'a lost main node: the first');
logged(made, 'the main node is gone, a is taken', 'a lost main node is said');
made = make({ config: { main_node: 'urltest', main_urltest_nodes: [ 'gone', 'void' ] } });
eq(byTag(made[0].outbounds, 'main-out').server, 'a.example.com', 'a pool of nobody: the first node');
eq(byTag(config({ config: { main_node: 'void' } }).outbounds, 'main-out').server, 'a.example.com', 'an empty group: the first node');
eq(coreConfig({ sections: [ section('limcore', 'config', { main_node: 'x' }) ] }, {}), null, 'no nodes, no config');
eq(coreConfig(null, null), null, 'no snapshot, no config');
eq(byTag(config({ config: { main_node: 'odd' } }).outbounds, 'main-out'), { type: 'block', tag: 'main-out' }, 'a node that cannot be written blocks');

made = config({ config: { main_node: 'wg' } });
eq(tags(made.endpoints), [ 'main-out' ], 'a WireGuard main node');
made = config({ config: { main_node: 'grp' } });
eq(byTag(made.outbounds, 'main-out').outbounds, [ 'cfg-c-out' ], 'a group as the main node');

/* groups with WireGuard members, wherever a group may be */
const MIX = [ 'cfg-wg-out', 'cfg-a-out', 'cfg-stls-out' ];
made = config({ config: { main_node: 'mix', routing_mode: 'global', main_udp_node: 'wgs' } });
eq([ byTag(made.outbounds, 'main-out').outbounds, byTag(made.outbounds, 'main-udp-out').outbounds, tags(made.endpoints) ],
	[ MIX, [ 'cfg-wg-out' ], [ 'cfg-wg-out' ] ], 'a mixed group as the main node, one of WireGuard for UDP');
made = config({ config: { main_node: 'urltest', main_urltest_nodes: [ 'mix', 'wgs', 'wg', 'b' ] } }, [ ru('1', 'ai', { node: 'mix' }), ru('2', 'aws', { node: 'urltest', urltest_nodes: [ 'wgs', 'mix' ] }) ]);
eq(byTag(made.outbounds, 'main-urltest-out').outbounds, [ 'cfg-mix-out', 'cfg-wgs-out', 'cfg-wg-out', 'cfg-b-out' ], 'groups in a pool');
eq([ byTag(made.outbounds, 'cfg-mix-out').outbounds, byTag(made.outbounds, 'lc-ru-ai-out').outbounds, byTag(made.outbounds, 'lc-ru-aws-out').outbounds ],
	[ MIX, MIX, [ 'cfg-wgs-out', 'cfg-mix-out' ] ], 'groups of services');
eq(tags(made.endpoints), [ 'cfg-wg-out' ], 'an endpoint is written once');
made = config({ config: { main_node: 'b' } }, [ section('device', 'd', { mac: 'aa:bb:cc:dd:ee:ff', vpn_node: 'mix' }) ]);
eq([ rules(made)[1].outbound, byTag(made.outbounds, 'cfg-mix-out').outbounds, tags(made.endpoints) ], [ 'cfg-mix-out', MIX, [ 'cfg-wg-out' ] ], 'a group of a device');
made = config({ config: { routing_mode: 'custom' }, routing: { default_outbound: 'n' } }, [
	section('routing_node', 'n', { enabled: '1', node: 'mix' }), section('routing_node', 'p', { enabled: '1', node: 'urltest', urltest_nodes: [ 'wgs', 'b' ] })
]);
eq([ byTag(made.outbounds, 'cfg-mix-out').outbounds, byTag(made.outbounds, 'cfg-p-out').outbounds, tags(made.endpoints) ],
	[ MIX, [ 'cfg-wgs-out', 'cfg-b-out' ], [ 'cfg-wg-out' ] ], 'groups of routing nodes');
eq(byTag(config({ config: { main_node: 'lone' } }).outbounds, 'main-out').server, 'a.example.com', 'a group of a WireGuard node that cannot be written is empty');
eq(byTag(config({ config: { main_node: 'urltest', main_urltest_nodes: [ 'badwg', 'a' ] } }).outbounds, 'cfg-badwg-out'), { type: 'block', tag: 'cfg-badwg-out' }, 'such a member of a pool is a block');

made = config({ config: { main_node: 'stls' } });
eq(tags(made.outbounds), [ 'direct-out', 'block-out', 'main-shadowtls-out', 'main-out' ], 'the helper of the main node');

made = config({ config: {
	main_node: 'urltest', main_urltest_nodes: [ 'a', 'b', 'a', 'grp', 'wg', 'gone' ], main_urltest_interval: '600', main_urltest_tolerance: '20',
	ping_url: 'https://example.com/204'
} });
eq(byTag(made.outbounds, 'main-urltest-out'), {
	type: 'urltest', tag: 'main-urltest-out', outbounds: [ 'cfg-a-out', 'cfg-b-out', 'cfg-grp-out', 'cfg-wg-out' ], url: 'https://example.com/204',
	interval: '600s', tolerance: 20
}, 'the main pool');
eq(byTag(made.outbounds, 'main-out'), {
	type: 'selector', tag: 'main-out', outbounds: [ 'main-urltest-out', 'cfg-a-out', 'cfg-b-out', 'cfg-grp-out', 'cfg-wg-out' ],
	'default': 'main-urltest-out', interrupt_exist_connections: true
}, 'the selector');
eq(tags(made.endpoints), [ 'cfg-wg-out' ], 'a WireGuard member is an endpoint under its own tag');
made = config({ config: { main_node: 'urltest', main_urltest_nodes: 'wg' } });
eq(byTag(made.outbounds, 'main-urltest-out').outbounds, [ 'cfg-wg-out' ], 'a pool of WireGuard alone');
for (let interval, want in { '900': null, '901': '1802s', '1h': '7200s', '15m1s': '1802s', 'x': null, '0': null, '99999999999': null }) {
	made = config({ config: { main_node: 'urltest', main_urltest_nodes: 'a', main_urltest_interval: interval } });
	eq(byTag(made.outbounds, 'main-urltest-out').idle_timeout, want, `interval ${interval}`);
}
eq(byTag(made.outbounds, 'main-urltest-out').tolerance, 1, 'tolerance');

/* own UDP */
let udp = (node, more) => config({ config: { main_node: 'a', routing_mode: 'global', main_udp_node: node, ...(more ?? {}) } });
for (let node in [ null, 'nil', 'same', 'a', 'gone', '' ])
	eq([ byTag(udp(node).outbounds, 'main-udp-out'), length(rules(udp(node))) ], [ null, 3 ], `no own UDP: ${node}`);
eq(byTag(udp('b').outbounds, 'main-udp-out').server, 'b.example.com', 'own UDP');
has(rules(udp('b')), { network: [ 'udp' ], action: 'route', outbound: 'main-udp-out' }, 'own UDP: the rule');
eq(tags(udp('wg').endpoints), [ 'main-udp-out' ], 'own UDP: WireGuard');
made = udp('urltest', { main_udp_urltest_nodes: [ 'b', 'wg' ], main_udp_urltest_interval: '10m', main_udp_urltest_tolerance: '0' });
eq(byTag(made.outbounds, 'main-udp-out'), {
	type: 'urltest', tag: 'main-udp-out', outbounds: [ 'cfg-b-out', 'cfg-wg-out' ], interval: '10m', tolerance: 1
}, 'own UDP: a pool');
made = udp('urltest', { main_node: 'urltest', main_urltest_nodes: [ 'a', 'b' ], main_udp_urltest_nodes: [ 'a', 'b' ] });
eq(byTag(made.outbounds, 'main-udp-out'), null, 'the same pool is not own UDP');
made = udp('urltest', { main_node: 'urltest', main_urltest_nodes: [ 'a', 'b' ], main_udp_urltest_nodes: [ 'b', 'c' ] });
eq(byTag(made.outbounds, 'main-udp-out').outbounds, [ 'cfg-b-out', 'cfg-c-out' ], 'another pool is');

/* ---- removed modes ---- */

/* China and Iran went in 2.5.3 (the migration moves them to global); a config still naming one builds as Russia. */
for (let gone in [ 'bypass_cn', 'bypass_ir' ]) {
	made = config({ config: { main_node: 'a', routing_mode: gone } });
	eq(made.route.final, 'direct-out', `${gone}: builds as Russia`);
	eq(filter(tags(made.dns.servers), (t) => t == 'region-dns'), [], `${gone}: no regional DNS`);
	eq(filter(tags(made.route.rule_set ?? []), (t) => index(t, 'geo') == 0), [], `${gone}: no country lists`);
}

/* ---- global ---- */

made = config({ config: { main_node: 'a', routing_mode: 'global', dns_server: 'dns.example.com' } }, [ ru('1', 'ai') ], LISTS);
eq(rules(made), [
	{ inbound: [ 'dns-in' ], action: 'hijack-dns' }, { inbound: [ 'delay-in' ], action: 'route', outbound: 'main-out' },
	{ action: 'sniff' }, { rule_set: [ 'direct-domain' ], action: 'route', outbound: 'direct-out' }
], 'global: rules');
eq(made.dns.rules, [
	{ rule_set: [ 'direct-domain' ], action: 'route', server: 'default-dns' },
	{ rule_set: [ 'proxy-domain' ], query_type: [ 64, 65 ], action: 'reject' }
], 'global: DNS rules');
eq(byTag(made.dns.servers, 'main-dns'), {
	type: 'tcp', tag: 'main-dns', server: 'dns.example.com', domain_resolver: { server: 'default-dns', strategy: 'ipv4_only' }, detour: 'main-out'
}, 'global: the server');
eq([ made.route.final, made.dns.final, made.route.default_domain_resolver.server ], [ 'main-out', 'main-dns', 'default-dns' ], 'global: finals');
eq(tags(made.route.rule_set), [ 'direct-domain', 'proxy-domain' ], 'global: no services');
eq(made.experimental.cache_file, null, 'global: no cache');
eq(byTag(config({ config: { main_node: 'a', routing_mode: 'global', dns_server: 'wan' } }).dns.servers, 'main-dns').server, '9.9.9.9', 'global: wan');
ok(config({ config: { main_node: 'urltest', main_urltest_nodes: 'a', routing_mode: 'global' } }).experimental.cache_file, 'global: a pool is kept');
eq(config({ config: { main_node: 'a', routing_mode: 'global' } }).dns.rules, null, 'global: no empty list');

/* ---- DNS options ---- */

for (let option, want in {
	'1.1.1.1': [ 'udp', '1.1.1.1', null, null ], '1.1.1.1:5353': [ 'udp', '1.1.1.1', 5353, null ], '2606:4700::1': [ 'udp', '2606:4700::1', null, null ],
	'[2606:4700::1]:54': [ 'udp', '2606:4700::1', 54, null ], 'dns.example.com': [ 'udp', 'dns.example.com', null, null ],
	'tcp://1.1.1.1': [ 'tcp', '1.1.1.1', null, null ], 'tls://dns.google:853': [ 'tls', 'dns.google', 853, null ],
	'https://dns.google/dns-query': [ 'https', 'dns.google', null, '/dns-query' ], 'https://dns.google/': [ 'https', 'dns.google', null, null ],
	'h3://[2606::1]:444/q%zz': [ 'h3', '2606::1', 444, '/q%25zz' ], 'quic://x.y:1/path': [ 'quic', 'x.y', 1, null ],
	'wan': [ 'udp', '9.9.9.9', null, null ], '': [ 'udp', '77.88.8.8', null, null ], 'ftp://x': [ 'udp', '77.88.8.8', null, null ],
	'udp://1.1.1.1:99999': [ 'udp', '77.88.8.8', null, null ], 'https:///x': [ 'udp', '77.88.8.8', null, null ], 'a b': [ 'udp', '77.88.8.8', null, null ]
}) {
	let server = byTag(config({ config: { main_node: 'a', russia_dns_server: option } }).dns.servers, 'russia-dns');
	eq([ server.type, server.server, server.server_port, server.path ], want, `DNS option ${option}`);
	eq(server.domain_resolver, match(want[1], /[a-z]/) && !iptoarr(want[1]) ? { server: 'default-dns', strategy: 'ipv4_only' } : null, `DNS option ${option}: its resolver`);
}
eq(make({ config: { main_node: 'a' } }, [], { wanDns: 'fe80::1%eth0' })[0].dns.servers[0].server, '8.8.8.8', 'a WAN resolver that is no address');
eq(make({ config: { main_node: 'a' } }, [], { wanDns: null })[0].dns.servers[0].server, '8.8.8.8', 'no WAN resolver');

/* ---- advanced rules ---- */

let advanced = [
	section('routing_node', 'rn', { enabled: '1', node: 'b', bind_interface: 'eth1', domain_resolver: 'default-dns' }),
	section('routing_node', 'rp', { enabled: '1', node: 'urltest', urltest_nodes: [ 'a', 'b' ] }),
	section('ruleset', 'rs', { enabled: '1', type: 'remote', format: 'source', url: 'https://example.com/x', outbound: 'rn' }),
	section('ruleset', 'unused', { enabled: '1', type: 'remote', url: 'https://example.com/y.srs' }),
	rule('r1', { rule_set: 'rs', outbound: 'rn', udp_connect: '1' }), rule('r2', { port: '22', outbound: 'rp' })
];
for (let mode in [ 'proxy_banned_ru' ]) {
	made = config({ config: { main_node: 'a', routing_mode: mode, show_advanced_rules: '1' } }, advanced);
	eq(slice(rules(made), 4, 6), [
		{ rule_set: [ 'cfg-rs-rule' ], action: 'route', outbound: 'cfg-b-out' }, { port: [ 22 ], action: 'route', outbound: 'cfg-rp-out' }
	], `${mode}: advanced rules follow resolve`);
	eq(byTag(made.outbounds, 'cfg-b-out').bind_interface, 'eth1', `${mode}: a routing node`);
	eq(byTag(made.outbounds, 'cfg-b-out').domain_resolver, null, `${mode}: without its resolver`);
	eq(byTag(made.route.rule_set, 'cfg-unused-rule'), null, `${mode}: only the sets in use`);
	eq(byTag(made.route.rule_set, 'cfg-rs-rule').download_detour, 'cfg-b-out', `${mode}: a set through a node`);
}
made = config({ config: { main_node: 'a' } }, advanced);
eq(length(filter(rules(made), (entry) => entry.port)), 0, 'advanced rules are off');
made = config({ config: { main_node: 'a', routing_mode: 'global', show_advanced_rules: '1' } }, advanced);
eq(length(filter(rules(made), (entry) => entry.port)), 0, 'global has no advanced rules');
made = config({ config: { main_node: 'a', show_advanced_rules: '1' } }, [ rule('m', { port: '1', outbound: 'main-out' }) ]);
has(rules(made), { port: [ 1 ], action: 'route', outbound: 'main-out' }, 'advanced: main-out');

/* ---- custom ---- */

function custom(more, routing, dns, extra) {
	return make({ config: { routing_mode: 'custom' }, routing: { default_outbound: 'direct-out', ...(routing ?? {}) }, dns: dns ?? {} }, more, extra);
}

function customConfig(more, routing, dns) {
	let got = custom(more, routing, dns)[0];
	eq(problemsOf(got), [], 'a custom config holds together');
	return got;
}

made = customConfig([]);
eq(made.route, {
	rules: [ { inbound: [ 'dns-in' ], action: 'hijack-dns' }, { action: 'sniff' } ], final: 'direct-out',
	default_domain_resolver: { action: 'resolve', server: 'default-dns' }, default_mark: 100, auto_detect_interface: true
}, 'custom: a bare route');
eq(made.dns, { servers: [
	{ type: 'udp', tag: 'default-dns', server: '9.9.9.9', detour: 'direct-out' }, { type: 'local', tag: 'system-dns', detour: 'direct-out' }
] }, 'custom: bare DNS');
eq(byTag(made.inbounds, 'delay-in'), null, 'custom: no delay-in');

let nodes = [
	section('routing_node', 'n1', { enabled: '1', node: 'a', outbound: 'n2', bind_interface: 'eth1', domain_resolver: 'd1', domain_strategy: 'ipv4_only' }),
	section('routing_node', 'n2', { enabled: '1', node: 'b', outbound: 'direct-out' }),
	section('routing_node', 'n3', {
		enabled: '1', node: 'urltest', urltest_nodes: [ 'a', 'c', 'wg', 'gone' ], urltest_url: 'https://example.com', urltest_interval: '60',
		urltest_idle_timeout: '600', urltest_interrupt_exist_connections: '1'
	}),
	section('routing_node', 'n4', { enabled: '1', node: 'wg', outbound: 'n2' }),
	section('routing_node', 'n5', { enabled: '1', node: 'stls', bind_interface: 'eth2', outbound: 'n2' }),
	section('routing_node', 'n6', { enabled: '0', node: 'c' }), section('routing_node', 'n7', { enabled: '1', node: 'gone' }),
	section('routing_node', 'n8', { enabled: '1', node: 'urltest', urltest_nodes: [ 'gone' ] }),
	section('routing_node', 'n9', { enabled: '1', node: 'odd', bind_interface: 'eth1' })
];
let servers = [
	section('dns_server', 'd1', { enabled: '1', type: 'https', server: 'dns.example.com', server_port: '444', path: '/q', headers: [ 'X-A: 1' ], tls_sni: 'sni.example.com', outbound: 'n3' }),
	section('dns_server', 'd2', { enabled: '1', type: 'udp', server: '1.1.1.1', outbound: 'direct-out', address_resolver: 'd1', tls_sni: 'x' }),
	section('dns_server', 'd3', { enabled: '1', type: 'tls', server: 'x.example.com', address_resolver: 'd2', address_strategy: 'ipv4_only' }),
	section('dns_server', 'd4', { enabled: '0', type: 'udp', server: '1.1.1.1' }), section('dns_server', 'd5', { enabled: '1', type: 'rcode', server: '1.1.1.1' }),
	section('dns_server', 'd6', { enabled: '1', type: 'udp' }), section('dns_server', 'd7', { enabled: '1', type: 'local', server: 'junk', path: '/x' })
];
made = customConfig([ ...nodes, ...servers ], { default_outbound: 'n3', default_outbound_dns: 'd2', domain_strategy: 'prefer_ipv4' }, {
	default_server: 'd2', default_strategy: 'prefer_ipv6', disable_cache: '1', disable_cache_expire: '1', independent_cache: '1',
	client_subnet: '1.2.3.0/24', cache_file_store_rdrc: '1', cache_file_rdrc_timeout: '7d'
});
eq(made.route.final, 'cfg-n3-out', 'custom: final is a pool');
eq(made.route.default_domain_resolver, { action: 'resolve', server: 'cfg-d2-dns' }, 'custom: resolver');
eq(rules(made)[2], { action: 'resolve', strategy: 'prefer_ipv4' }, 'custom: resolve after sniff');
let a = byTag(made.outbounds, 'cfg-a-out');
eq([ a.detour, a.bind_interface, a.domain_resolver ], [ 'cfg-b-out', 'eth1', { server: 'cfg-d1-dns', strategy: 'ipv4_only' } ], 'custom: dial options');
eq(byTag(made.outbounds, 'cfg-n3-out'), {
	type: 'urltest', tag: 'cfg-n3-out', outbounds: [ 'cfg-a-out', 'cfg-c-out', 'cfg-wg-out' ], url: 'https://example.com', interval: '60s',
	idle_timeout: '600s', tolerance: 1, interrupt_exist_connections: true
}, 'custom: a pool');
eq(byTag(made.endpoints, 'cfg-wg-out').detour, 'cfg-b-out', 'custom: an endpoint dials through');
let helper = byTag(made.outbounds, 'cfg-stls-shadowtls-out');
eq([ helper.bind_interface, helper.detour, byTag(made.outbounds, 'cfg-stls-out').detour ], [ 'eth2', 'cfg-b-out', 'cfg-stls-shadowtls-out' ], 'custom: the helper dials');
eq(byTag(made.outbounds, 'cfg-odd-out'), { type: 'block', tag: 'cfg-odd-out' }, 'custom: a block has no dial options');
eq(byTag(made.outbounds, 'cfg-n8-out'), null, 'custom: an empty pool is not there');
eq(made.dns, {
	servers: [
		...slice(made.dns.servers, 0, 2),
		{
			type: 'https', tag: 'cfg-d1-dns', detour: 'cfg-n3-out', server: 'dns.example.com', server_port: 444, path: '/q', headers: { 'X-A': '1' },
			tls: { enabled: true, server_name: 'sni.example.com' }, domain_resolver: { server: 'cfg-d2-dns' }
		},
		{ type: 'udp', tag: 'cfg-d2-dns', detour: 'direct-out', server: '1.1.1.1' },
		{ type: 'tls', tag: 'cfg-d3-dns', server: 'x.example.com', domain_resolver: { server: 'cfg-d2-dns', strategy: 'ipv4_only' } },
		{ type: 'local', tag: 'cfg-d7-dns' }
	],
	final: 'cfg-d2-dns', strategy: 'prefer_ipv6', disable_cache: true, disable_expire: true, independent_cache: true, client_subnet: '1.2.3.0/24'
}, 'custom: DNS');
eq(made.experimental.cache_file, { enabled: true, path: '/var/run/limcore/cache.db', store_rdrc: true, rdrc_timeout: '7d' }, 'custom: cache');
eq(customConfig([], {}, { cache_file_rdrc_timeout: '168h' }).experimental.cache_file.rdrc_timeout, '168h', 'custom: rdrc timeout');

/* direct-out as a detour without a mark */
made = make({ config: { routing_mode: 'custom', proxy_mode: 'tun' }, routing: {
	default_outbound: 'direct-out', tcpip_stack: 'gvisor', endpoint_independent_nat: '1', udp_timeout: '5m'
}, infra: { udp_timeout: '1' } }, [ section('dns_server', 'd', { enabled: '1', type: 'udp', server: '1.1.1.1', outbound: 'direct-out' }) ])[0];
eq(byTag(made.dns.servers, 'cfg-d-dns').detour, null, 'custom: no detour without a mark');
tun = byTag(made.inbounds, 'tun-in');
eq([ tun.stack, tun.endpoint_independent_nat, tun.udp_timeout ], [ 'gvisor', true, '5m' ], 'custom: tun');

/* missing references */
made = custom([ ...nodes, rule('r', { port: '1', outbound: 'n7' }) ], { default_outbound: 'n7', default_outbound_dns: 'gone' }, { default_server: 'gone' });
eq(problemsOf(made[0]), [], 'missing references');
eq([ made[0].route.final, made[0].dns.final, made[0].route.default_domain_resolver.server ], [ 'block-out', null, 'default-dns' ], 'missing references: finals');
eq(length(rules(made[0])), 2, 'missing references: the rule is left out');
logged(made, 'rule r: no outbound n7', 'missing references are said');
eq(customConfig([], { default_outbound: '' }).route.final, 'block-out', 'no default outbound');
for (let old in [ 'byedpi-out', 'zapret-out' ])
	eq(customConfig([ rule('r', { port: '1', outbound: old }) ], { default_outbound: old }).route.rules[2].outbound, 'direct-out', `old outbound ${old}`);
eq(length(rules(customConfig([ rule('r', { port: '1', outbound: 'main-out' }), rule('s', { port: '1', outbound: 'any-out' }) ]))), 2, 'custom has no main-out, and any is no way');
eq(rules(customConfig([ rule('r', { port: '1', outbound: 'block-out' }) ]))[2], { port: [ 1 ], action: 'route', outbound: 'block-out' }, 'block-out');
made = customConfig([ section('routing_node', 'n', { enabled: '1', node: 'a', domain_resolver: 'gone' }) ]);
eq([ byTag(made.outbounds, 'cfg-a-out').type, byTag(made.outbounds, 'cfg-a-out').domain_resolver ], [ 'trojan', null ], 'a routing node loses a resolver');
for (let name in [ 'a', 'wg', 'stls', 'grp' ]) {
	made = custom([ section('routing_node', 'n', { enabled: '1', node: name, outbound: 'gone' }), rule('r', { port: '1', outbound: 'n' }) ], { default_outbound: 'n' });
	eq(problemsOf(made[0]), [], 'a lost detour');
	eq(byTag(made[0].outbounds, `cfg-${name}-out`), { type: 'block', tag: `cfg-${name}-out` }, `a routing node whose detour is gone blocks: ${name}`);
	eq([ length(made[0].outbounds), made[0].endpoints, made[0].route.final ], [ 3, null, `cfg-${name}-out` ], 'and nothing else of it is there');
	logged(made, 'routing node n: no outbound gone', 'it is said');
}
eq(byTag(customConfig([ section('routing_node', 'n', { enabled: '1', node: 'a', outbound: 'byedpi-out' }) ]).outbounds, 'cfg-a-out').detour, 'direct-out', 'an old outbound is not gone');
eq(byTag(config({ config: { main_node: 'b', show_advanced_rules: '1' } }, [ section('routing_node', 'n', { enabled: '1', node: 'a', outbound: 'gone' }) ]).outbounds, 'cfg-a-out').type, 'block', 'the same in other modes');

/* ... and where the node is written for something else too, its rules go to block-out */
made = config({ config: { main_node: 'urltest', main_urltest_nodes: [ 'a', 'wg', 'b' ], show_advanced_rules: '1' } }, [
	section('routing_node', 'n', { enabled: '1', node: 'a', outbound: 'gone' }), section('routing_node', 'w', { enabled: '1', node: 'wg', outbound: 'gone' }),
	section('routing_node', 'through', { enabled: '1', node: 'c', outbound: 'n' }), section('ruleset', 'rs', { enabled: '1', type: 'remote', url: 'https://example.com/x.srs', outbound: 'n' }),
	rule('r', { port: '1', outbound: 'n' }), rule('s', { port: '2', outbound: 'w' }), rule('t', { port: '3', outbound: 'through' }), rule('u', { rule_set: 'rs', outbound: 'direct-out' })
]);
eq(map(slice(rules(made), 4, 7), (entry) => entry.outbound), [ 'block-out', 'block-out', 'cfg-c-out' ], 'a lost detour of a member of the main pool');
eq([ byTag(made.outbounds, 'cfg-a-out').type, byTag(made.endpoints, 'cfg-wg-out').type, byTag(made.outbounds, 'cfg-c-out') ],
	[ 'trojan', 'wireguard', { type: 'block', tag: 'cfg-c-out' } ], 'the members stay, what goes through the lost one is a block');
eq(byTag(made.route.rule_set, 'cfg-rs-rule').download_detour, 'block-out', 'a set through it');
for (let order in [ [ 'gone', null ], [ null, 'gone' ] ]) {
	made = customConfig([ section('routing_node', 'x', { enabled: '1', node: 'a', outbound: order[0] }), section('routing_node', 'y', { enabled: '1', node: 'a', outbound: order[1] }),
		rule('r', { port: '1', outbound: 'x' }), rule('s', { port: '2', outbound: 'y' }) ], { default_outbound: order[0] ? 'x' : 'y' });
	eq([ byTag(made.outbounds, 'cfg-a-out').type, rules(made)[2].outbound, rules(made)[3].outbound, made.route.final ],
		order[0] ? [ 'trojan', 'block-out', 'cfg-a-out', 'block-out' ] : [ 'trojan', 'cfg-a-out', 'block-out', 'block-out' ], `one node, one of two detours lost: ${order[0] ?? order[1]} of ${order[0] ? 'the first' : 'the second'}`);
}
made = customConfig([ section('dns_server', 'd', { enabled: '1', type: 'tls', server: 'x.y', outbound: 'gone', address_resolver: 'gone' }) ]);
eq(byTag(made.dns.servers, 'cfg-d-dns'), { type: 'tls', tag: 'cfg-d-dns', detour: 'block-out', server: 'x.y', domain_resolver: { server: 'default-dns' } }, 'a server whose outbound is gone is blocked, and loses a resolver');

/* circles */
let around = (x, y) => [ section('routing_node', 'x', { enabled: '1', node: 'a', outbound: x }), section('routing_node', 'y', { enabled: '1', node: 'b', outbound: y }),
	section('routing_node', 'z', { enabled: '1', node: 'urltest', urltest_nodes: [ 'a', 'b' ] }) ];
for (let pair in [ [ 'x', 'x' ], [ 'y', 'x' ], [ 'z', 'z' ], [ 'y', 'z' ], [ 'x', null ] ])
	customConfig(around(pair[0], pair[1]));
made = custom(around('y', 'x'));
eq([ byTag(made[0].outbounds, 'cfg-a-out').detour, byTag(made[0].outbounds, 'cfg-b-out') ], [ 'cfg-b-out', { type: 'block', tag: 'cfg-b-out' } ], 'the node that closes a circle is a block');
logged(made, 'cfg-b-out: its detour cfg-a-out comes back to it', 'a circle is said');
for (let name in [ 'a', 'wg', 'stls' ]) {
	made = customConfig([ section('routing_node', 'n', { enabled: '1', node: name, outbound: 'n' }), rule('r', { port: '1', outbound: 'n' }) ]);
	eq([ made.outbounds[2], length(made.outbounds), made.endpoints, rules(made)[2].outbound ],
		[ { type: 'block', tag: `cfg-${name}-out` }, 3, null, `cfg-${name}-out` ], `a detour through itself: ${name}`);
}
for (let order in [ [ 'b', 'stls' ], [ 'stls', 'b' ] ]) {
	made = customConfig([ section('routing_node', 'x', { enabled: '1', node: order[0], outbound: 'y' }), section('routing_node', 'y', { enabled: '1', node: order[1], outbound: 'x' }) ]);
	eq(map([ 'cfg-b-out', 'cfg-stls-out' ], (tag) => byTag(made.outbounds, tag).type), order[0] == 'b' ? [ 'trojan', 'block' ] : [ 'block', 'shadowsocks' ], `a circle through a helper: ${order[0]} first`);
}
made = customConfig([ section('routing_node', 'x', { enabled: '1', node: 'wg', outbound: 'y' }), section('routing_node', 'y', { enabled: '1', node: 'mix' }) ]);
eq([ byTag(made.outbounds, 'cfg-wg-out').type, byTag(made.outbounds, 'cfg-mix-out').outbounds ], [ 'block', MIX ], 'a circle through a group');
let resolver = (x, y) => [ section('dns_server', 'x', { enabled: '1', type: 'tls', server: 'x.y', address_resolver: x }),
	section('dns_server', 'y', { enabled: '1', type: 'tls', server: 'y.x', address_resolver: y }) ];
for (let pair in [ [ 'x', 'y' ], [ 'y', 'x' ], [ null, null ], [ 'y', 'y' ] ])
	customConfig(resolver(pair[0], pair[1]), {}, { default_server: 'x' });

/* one node in several routing nodes */
let many = (routing, more) => customConfig([ ...map(keys(routing), (name) => section('routing_node', name, { enabled: '1', node: 'a', ...routing[name] })),
	...map(keys(routing), (name) => rule('r_' + name, { port: '1', outbound: name })), ...(more ?? []) ]);
let goes = (got) => map(slice(rules(got), 2), (entry) => entry.outbound);
made = many({ x: { bind_interface: 'e1' }, y: { bind_interface: 'e2' }, z: {}, u: { bind_interface: 'e1' }, v: { domain_resolver: 'default-dns' }, w: { outbound: 'direct-out' } });
eq(goes(made), [ 'cfg-a-out', 'cfg-y-out', 'cfg-a-out', 'cfg-a-out', 'cfg-v-out', 'cfg-w-out' ], 'other options: a copy; equal or none: shared');
eq(map([ 'cfg-a-out', 'cfg-y-out', 'cfg-v-out', 'cfg-w-out' ], function(tag) {
	let entry = byTag(made.outbounds, tag);
	return [ entry.server, entry.bind_interface, entry.domain_resolver?.server, entry.detour ];
}), [ [ 'a.example.com', 'e1', null, null ], [ 'a.example.com', 'e2', null, null ], [ 'a.example.com', null, 'default-dns', null ], [ 'a.example.com', null, null, 'direct-out' ] ], 'copies and their options');
eq(goes(many({ x: {}, y: { bind_interface: 'e1' } })), [ 'cfg-a-out', 'cfg-y-out' ], 'the first has none');
made = many({ x: { node: 'stls' }, y: { node: 'stls', bind_interface: 'e1' }, z: { node: 'wg' }, w: { node: 'wg', outbound: 'x' }, g: { node: 'mix', bind_interface: 'e1' } });
eq(goes(made), [ 'cfg-stls-out', 'cfg-y-out', 'cfg-wg-out', 'cfg-w-out', 'cfg-mix-out' ], 'copies of other kinds');
eq([ byTag(made.outbounds, 'cfg-y-out').detour, byTag(made.outbounds, 'cfg-y-shadowtls-out').bind_interface, byTag(made.outbounds, 'cfg-stls-shadowtls-out').bind_interface ],
	[ 'cfg-y-shadowtls-out', 'e1', null ], 'a copy has its own helper');
eq([ tags(made.endpoints), byTag(made.endpoints, 'cfg-w-out').detour ], [ [ 'cfg-wg-out', 'cfg-w-out' ], 'cfg-stls-out' ], 'a copy of an endpoint');
/* whatever names the routing node follows it */
made = customConfig([ section('routing_node', 'x', { enabled: '1', node: 'a' }), section('routing_node', 't', { enabled: '1', node: 'b', outbound: 'y' }),
	section('routing_node', 'y', { enabled: '1', node: 'a', bind_interface: 'e1' }), section('routing_node', 't2', { enabled: '1', node: 'b', outbound: 'y' }),
	section('dns_server', 'd', { enabled: '1', type: 'udp', server: '1.1.1.1', outbound: 'y' }), section('ruleset', 's', { enabled: '1', type: 'remote', url: 'https://example.com/x.srs', outbound: 'y' }),
	rule('r', { port: '1', outbound: 't2' }) ], { default_outbound: 'y' });
eq([ made.route.final, byTag(made.outbounds, 'cfg-b-out').detour, byTag(made.dns.servers, 'cfg-d-dns').detour, made.route.rule_set[0].download_detour, rules(made)[2].outbound ],
	[ 'cfg-y-out', 'cfg-y-out', 'cfg-y-out', 'cfg-y-out', 'cfg-b-out' ], 'everything that names it goes there');
/* next to the main pool */
made = config({ config: { main_node: 'urltest', main_urltest_nodes: [ 'a', 'wg' ], show_advanced_rules: '1' } }, [
	section('routing_node', 'n', { enabled: '1', node: 'a', outbound: 'main-out' }), section('routing_node', 'm', { enabled: '1', node: 'a' }), section('routing_node', 'w', { enabled: '1', node: 'wg', bind_interface: 'e1' }),
	rule('r', { port: '1', outbound: 'n' }), rule('s', { port: '2', outbound: 'm' }), rule('t', { port: '3', outbound: 'w' })
]);
eq(map(slice(rules(made), 4, 7), (entry) => entry.outbound), [ 'cfg-n-out', 'cfg-a-out', 'cfg-w-out' ], 'a member of the main pool with other options');
eq([ byTag(made.outbounds, 'cfg-n-out').detour, byTag(made.outbounds, 'cfg-a-out').detour, byTag(made.endpoints, 'cfg-w-out').bind_interface, byTag(made.endpoints, 'cfg-wg-out').bind_interface ],
	[ 'main-out', null, 'e1', null ], 'the member stays as it is');
made = config({ config: { main_node: 'urltest', main_urltest_nodes: 'a', show_advanced_rules: '1' } }, [ section('routing_node', 'n', { enabled: '1', node: 'a', outbound: 'n' }), rule('r', { port: '1', outbound: 'n' }) ]);
eq([ byTag(made.outbounds, 'cfg-n-out'), byTag(made.outbounds, 'cfg-a-out').type ], [ { type: 'block', tag: 'cfg-n-out' }, 'trojan' ], 'a copy through itself is a block, the member stays');
/* a name uci does not allow twice */
made = custom([ section('routing_node', 'c', { enabled: '1', node: 'a', bind_interface: 'e1' }), section('node', 'c', { type: 'trojan', address: 'c.example.com', port: '443', password: 'p' }),
	section('routing_node', 'x', { enabled: '1', node: 'a' }), rule('r', { port: '1', outbound: 'c' }) ]);
eq(problemsOf(made[0]), [], 'a name twice');
made = custom([ section('routing_node', 'x', { enabled: '1', node: 'a' }), section('routing_node', 'c', { enabled: '1', node: 'a', bind_interface: 'e1' }),
	section('node', 'c', { type: 'trojan', address: 'c.example.com', port: '443', password: 'p' }), rule('r', { port: '1', outbound: 'c' }) ]);
eq([ problemsOf(made[0]), goes(made[0]) ], [ [], [ 'cfg-a-out' ] ], 'a name that is a node: the shared one');
logged(made, "cfg-c-out is another's", 'and it is said');

/* rule-sets */
made = custom([
	section('ruleset', 's1', { enabled: '1', type: 'remote', format: 'binary', url: 'https://example.com/a.srs', outbound: 'direct-out', update_interval: '1d' }),
	section('ruleset', 's2', { enabled: '1', type: 'local', path: '/etc/limcore/x.json' }), section('ruleset', 's3', { enabled: '1', type: 'local', path: '/missing' }),
	section('ruleset', 's4', { enabled: '1', type: 'local', path: '../x' }), section('ruleset', 's5', { enabled: '1', type: 'remote', url: 'ftp://x' }),
	section('ruleset', 's6', { enabled: '0', type: 'remote', url: 'https://example.com' }), section('ruleset', 's7', { enabled: '1', type: 'inline' }),
	section('ruleset', 's8', { enabled: '1', type: 'remote', url: 'https://example.com/b', outbound: 'gone' }),
	rule('r1', { rule_set: [ 's1', 'gone', 's3' ], rule_set_ip_cidr_match_source: '1' }), rule('r2', { rule_set: [ 'gone' ], port: '1' }),
	rule('r3', { rule_set: [ 's1', 'gone' ], invert: '1' })
]);
eq(problemsOf(made[0]), [], 'rule-sets');
eq(made[0].route.rule_set, [
	{ type: 'remote', tag: 'cfg-s1-rule', format: 'binary', url: 'https://example.com/a.srs', download_detour: 'direct-out', update_interval: '1d' },
	{ type: 'local', tag: 'cfg-s2-rule', format: 'source', path: '/etc/limcore/x.json' },
	{ type: 'remote', tag: 'cfg-s8-rule', format: 'binary', url: 'https://example.com/b', download_detour: 'direct-out' }
], 'rule-sets that can be read');
eq(slice(rules(made[0]), 2), [
	{ rule_set: [ 'cfg-s1-rule' ], rule_set_ip_cidr_match_source: true, action: 'route', outbound: 'direct-out' }
], 'a rule loses a set, and goes away with its last, or inverted, with any');

/* routing rules */
let every = {
	inbound: 'mixed-in', ip_version: '4', protocol: [ 'tls', 'quic' ], network: 'tcp', domain: [ 'a.b' ], domain_suffix: 'b', domain_keyword: 'k',
	domain_regex: '^a+$', source_ip_cidr: '10.0.0.0/8', source_ip_is_private: '1', ip_cidr: [ '1.2.3.4', '::/0' ], ip_is_private: '1',
	source_port: '1', source_port_range: '1:2', port: [ '53', '0' ], port_range: [ ':5', '5:' ], process_name: 'p', process_path: '/p',
	process_path_regex: '/p.*', user: 'root'
};
made = customConfig([ rule('r', { ...every, invert: '1', override_address: '1.1.1.1', override_port: '54', udp_connect: '1', udp_disable_domain_unmapping: '1', udp_timeout: '60' }) ]);
eq(rules(made)[2], {
	inbound: [ 'mixed-in' ], ip_version: 4, protocol: [ 'tls', 'quic' ], network: [ 'tcp' ], domain: [ 'a.b' ], domain_suffix: [ 'b' ], domain_keyword: [ 'k' ],
	domain_regex: [ '^a+$' ], source_ip_cidr: [ '10.0.0.0/8' ], source_ip_is_private: true, ip_cidr: [ '1.2.3.4', '::/0' ], ip_is_private: true,
	source_port: [ 1 ], source_port_range: [ '1:2' ], port: [ 53, 0 ], port_range: [ ':5', '5:' ], process_name: [ 'p' ], process_path: [ '/p' ],
	process_path_regex: [ '/p.*' ], user: [ 'root' ], invert: true, action: 'route', outbound: 'direct-out',
	override_address: '1.1.1.1', override_port: 54, udp_disable_domain_unmapping: true, udp_connect: true, udp_timeout: '60s'
}, 'every field of a routing rule');
made = config({ config: { main_node: 'a', show_advanced_rules: '1' } }, [ rule('r', { port: '1', udp_connect: '1', udp_timeout: '60', override_port: '5' }) ]);
eq(rules(made)[4], { port: [ 1 ], action: 'route', outbound: 'direct-out', override_port: 5 }, 'UDP options only in custom');
for (let name, want in {
	'reject': { port: [ 1 ], action: 'reject' }, 'hijack-dns': { port: [ 1 ], action: 'hijack-dns' }, 'sniff': { port: [ 1 ], action: 'sniff' },
	'resolve': { port: [ 1 ], action: 'resolve' }, 'route-options': { port: [ 1 ], action: 'route-options', override_port: 7 }, 'nonsense': null, 'nil': { port: [ 1 ], action: 'route', outbound: 'direct-out', override_port: 7 }
})
	eq(rules(customConfig([ rule('r', { port: '1', action: name, override_port: '7' }) ]))[2], want, `action ${name}`);
for (let name, options in {
	'no conditions': {}, 'only inverted': { invert: '1' }, 'bad port': { port: 'x' }, 'bad port of two, inverted': { port: [ '1', 'x' ], invert: '1' },
	'bad regex': { domain_regex: '(' }, 'bad network': { network: 'x', port: '1' }, 'no outbound': { port: '1', outbound: '' },
	'bad cidr': { ip_cidr: '1.2.3.4/33' }, 'options of nothing': { port: '1', action: 'route-options' }, disabled: { enabled: '0', port: '1' },
	'only a flag of sets': { rule_set_ip_cidr_match_source: '1' }, 'off flag': { ip_is_private: '0' }
})
	eq(length(rules(customConfig([ rule('r', options) ]))), 2, `a rule is left out: ${name}`);
eq(rules(customConfig([ rule('r', { port: [ '1', 'x' ] }) ]))[2].port, [ 1 ], 'a rule loses a bad value');

/* DNS rules */
let dns = (options) => customConfig([ ...servers, section('dns_rule', 'q', { enabled: '1', ...options }) ]).dns.rules;
eq(dns({ domain: 'a', server: 'd2', domain_strategy: 'ipv4_only', dns_disable_cache: '1', rewrite_ttl: '0', client_subnet: '1.2.3.4', rule_set_ip_cidr_accept_empty: '1' }), [
	{ domain: [ 'a' ], action: 'route', server: 'cfg-d2-dns', strategy: 'ipv4_only', disable_cache: true, rewrite_ttl: 0, client_subnet: '1.2.3.4' }
], 'a DNS rule');
eq(dns({ query_type: [ 'A', '65', 'HTTPS' ], server: 'default-dns' })[0].query_type, [ 'A', 65, 'HTTPS' ], 'query types');
eq(dns({ query_type: [ 'A', 'a' ], server: 'default-dns' })[0].query_type, [ 'A' ], 'a query type that is none');
eq(dns({ query_type: 'bad', server: 'default-dns' }), null, 'no query type left');
eq(dns({ domain: 'a', server: 'system-dns' })[0].server, 'system-dns', 'a built-in server');
for (let name in [ 'd4', 'd5', 'd6', 'gone', 'russia-dns', 'secure-dns', 'region-dns', 'main-dns', '', 'block-dns' ])
	eq(dns({ domain: 'a', server: name }), null, `a server that is not there: ${name}`);
eq(dns({ domain: 'a', action: 'reject', reject_method: 'default', reject_no_drop: '1', server: 'd2' }), [ { domain: [ 'a' ], action: 'reject', method: 'default', no_drop: true } ], 'reject');
eq(dns({ domain: 'a', action: 'reject', reject_method: 'drop', reject_no_drop: '1' }), [ { domain: [ 'a' ], action: 'reject', method: 'drop' } ], 'drop has no no_drop');
eq(dns({ domain: 'a', action: 'route-options', rewrite_ttl: '5' }), [ { domain: [ 'a' ], action: 'route-options', rewrite_ttl: 5 } ], 'options');
eq(dns({ domain: 'a', action: 'route-options' }), null, 'options of nothing');
eq(dns({
	domain: 'a', action: 'predefined', predefined_rcode: 'NXDOMAIN', predefined_answer: [ 'a.b. IN A 1.2.3.4', 'a.b 60 AAAA ::1', 'a.b IN A ::1', 'junk' ],
	predefined_ns: 'a.b. IN NS c.d', predefined_extra: 'a.b TXT "x y"'
}), [ {
	domain: [ 'a' ], action: 'predefined', rcode: 'NXDOMAIN', answer: [ 'a.b. IN A 1.2.3.4', 'a.b. 60 IN AAAA ::1' ], ns: [ 'a.b. IN NS c.d.' ], extra: [ 'a.b. IN TXT "x y"' ]
} ], 'predefined');
let txt255 = sprintf('%0255d', 1);
eq(length(txt255), 255, 'TXT fixture length');
eq(dns({ domain: 'a', action: 'predefined', predefined_answer: [
	'a.b TXT ""', 'a.b TXT ' + txt255, 'a.b TXT "' + txt255 + '"',
	'a.b TXT ' + txt255 + 'x', 'a.b TXT "' + txt255 + 'x"', 'a.b TXT "x\\y"', 'a.b TXT "x"y"'
] })[0].answer, [ 'a.b. IN TXT ""', 'a.b. IN TXT ' + txt255, 'a.b. IN TXT "' + txt255 + '"' ],
'TXT accepts up to 255 bytes excluding quotes');
eq(dns({ domain: 'a', outbound: 'any-out', server: 'd2' }), null, 'a rule by outbound');
eq(dns({ ...every, ip_cidr: null, ip_is_private: '0', server: 'd2' })[0].port, [ 53, 0 ], 'every field of a DNS rule');

/* a rule by query type next to strategies and addresses */
made = custom([
	section('dns_rule', 'q1', { enabled: '1', query_type: 'AAAA', action: 'reject' }),
	section('dns_rule', 'q2', { enabled: '1', domain: 'a', server: 'default-dns', domain_strategy: 'ipv4_only' }),
	section('dns_rule', 'q3', { enabled: '1', ip_cidr: '10.0.0.0/8', server: 'default-dns' }),
	section('dns_rule', 'q4', { enabled: '1', domain: 'b', action: 'route-options', domain_strategy: 'ipv4_only' })
]);
eq(problemsOf(made[0]), [], 'query types and strategies');
eq(made[0].dns.rules, [ { query_type: [ 'AAAA' ], action: 'reject' }, { domain: [ 'a' ], action: 'route', server: 'default-dns' } ], 'query types win');

/* ---- devices and protected DNS ---- */

let devices = [ section('device', 'd1', { mac: 'AA:BB:CC:DD:EE:FF', vpn_node: 'b' }), section('device', 'd2', { mac: '00:00:00:00:00:01', vpn_node: 'gone' }),
	section('device', 'd3', { mac: '00:00:00:00:00:02', vpn_node: 'wg' }), section('device', 'd4', { mac: '00:00:00:00:00:03', vpn_mode: 'direct' }),
	section('device', 'd5', { mac: '00:00:00:00:00:04', vpn_node: 'void' }) ];
made = config({ config: { main_node: 'a' } }, devices);
eq(slice(rules(made), 1, 5), [
	{ source_mac_address: [ '00:00:00:00:00:01' ], action: 'reject' },
	{ source_mac_address: [ '00:00:00:00:00:02' ], action: 'route', outbound: 'cfg-wg-out' },
	{ source_mac_address: [ '00:00:00:00:00:04' ], action: 'reject' },
	{ source_mac_address: [ 'aa:bb:cc:dd:ee:ff' ], action: 'route', outbound: 'cfg-b-out' }
], 'devices');
eq(tags(made.endpoints), [ 'cfg-wg-out' ], 'a device brings its endpoint');
for (let mode in [ 'proxy_banned_ru', 'global' ]) {
	for (let mechanism in [ 'redirect', 'redirect_tproxy', 'redirect_tun', 'tun' ]) {
		let base = { main_node: 'a', main_udp_node: 'b', routing_mode: mode, proxy_mode: mechanism,
			dns_through_vpn: '1', show_advanced_rules: '1', no_proxy_torrents: '1' };
		let extras = [ ...devices, rule('proxy', { network: [ 'tcp', 'udp' ], outbound: 'main-out' }),
			rule('deny', { action: 'reject', port: '6881' }) ];
		let client = config({ config: base }, extras, LISTS);
		let rr = rules(client);
		let pos = (test) => index(rr, filter(rr, test)[0]);
		let sniff = pos((r) => r.action == 'sniff'), bt = pos((r) => r.protocol?.[0] == 'bittorrent');
		let device = pos((r) => r.source_mac_address && r.action == 'route');
		eq([rr[0].action, rr[1].action, rr[2].action, rr[3].action],
			[ 'hijack-dns', 'hijack-dns', 'reject', 'reject' ], 'DNS and lost devices stay protected');
		ok(sniff > 3 && bt > sniff && device > bt + 2, `${mode} ${mechanism}: device cannot capture torrents`);
		let names = rr[bt + 2].domain_suffix;
		ok('router.bittorrent.com' in names && 'tracker.opentrackr.org' in names, 'DHT and announce names');
		ok('bt.t-ru.org' in names && !('rutracker.org' in names) && !('rutor.info' in names), 'websites stay on their normal route');
		eq(rr[bt + 2].outbound, 'direct-out', 'tracker host before device and proxy lists');
		let resolver = mode == 'global' ? 'default-dns' : 'russia-dns';
		let dns = filter(client.dns.rules, (r) => 'bt.t-ru.org' in (r.domain_suffix ?? []))[0];
		eq(dns, { domain_suffix: names, domain_regex: rr[bt + 2].domain_regex, action: 'route', server: resolver }, 'same tracker list in DNS');
		eq(byTag(client.dns.servers, resolver).type, 'fallback', 'DNS protection stays on');
		if (mode == 'global')
			ok(pos((r) => r.outbound == 'main-udp-out') > device, 'separate UDP comes last');
		else {
			eq(rr[bt - 1].action, 'reject', 'deny overrides torrent exception');
			eq(rr[bt - 1].mode, 'and', 'deny only lifted for torrents');
			eq(rr[bt - 1].rules[1].rules, [ { port: [6881] } ], 'only conditions in child rule');
			let proxy = pos((r) => r.network?.[0] == 'tcp' && r.outbound == 'main-out');
			ok(proxy > device && pos((r) => r.port?.[0] == 6881) > proxy, 'original advanced rule order retained');
		}
		let disabled = config({ config: { ...base, no_proxy_torrents: '0' } }, extras);
		let off = rules(disabled);
		eq(length(filter([ ...off, ...(disabled.dns.rules ?? []) ], (r) => 'bt.t-ru.org' in (r.domain_suffix ?? []))), 0, 'no tracker overrides when off');
		eq(length(filter(off, (r) => r.sniffer || r.protocol?.[0] == 'bittorrent' || r.port_range)), 0, 'disabled');
	}
}
eq(length(filter(rules(make({ config: { routing_mode: 'custom', no_proxy_torrents: '1' },
	routing: { default_outbound: 'direct-out' } })[0]), (r) => r.protocol?.[0] == 'bittorrent')), 0, 'custom untouched');
made = config({ config: { main_node: 'a', dns_through_vpn: '1' } }, [ ...devices, ru('1', 'ai', { node: 'b' }) ]);
eq(rules(made)[0], { port: 53, action: 'hijack-dns' }, 'protected DNS');
eq(rules(made)[2].source_mac_address, [ '00:00:00:00:00:01' ], 'devices follow the DNS rules');
eq(byTag(made.outbounds, 'main-out').domain_resolver, 'lc-dns-bootstrap', 'protected DNS: the bootstrap');
made = make({ config: { routing_mode: 'custom', dns_through_vpn: '1' }, routing: { default_outbound: 'm' } },
	[ section('routing_node', 'n', { enabled: '1', node: 'b' }), section('routing_node', 'm', { enabled: '1', node: 'a' }) ])[0];
eq(byTag(made.dns.servers, 'lc-dns-vpn-primary').detour, 'cfg-a-out', 'protected DNS goes the final way');

/* ---- servers ---- */

made = make({ config: { main_node: 'a' } }, [
	section('server', 's1', { enabled: '1', type: 'socks', port: '1080' }), section('server', 's2', { enabled: '0', type: 'socks', port: '1081' }),
	section('server', 's3', { enabled: '1', type: 'socks' })
]);
eq(slice(made[0].inbounds, -1), [ { type: 'socks', tag: 'cfg-s1-in', listen: '::', listen_port: 1080 } ], 'servers');
logged(made, 'server s3: port', 'a server that cannot be written');

/* ---- modes that are not made here, and leftovers ---- */

eq(make({ config: { main_node: 'a', routing_mode: 'custom_json' } })[0], null, 'custom JSON');
made = make({ config: { main_node: 'a', routing_mode: 'gfwlist' } });
eq(made[0].route.final, 'direct-out', 'an old mode');
logged(made, 'the routing mode is not known', 'an old mode is said');
eq(make({ config: { main_node: [ 'a' ] } })[0], null, 'a list is no main node');

/* ---- probe and speed test ---- */

let env = nodeEnv({ sections: [ section('limcore', 'config', { ping_mode: 'double', ping_url: 'https://example.com' }), ...NODES ] }, { accepts: () => false });
let probe = probeConfig(env, { socksPort: '5000' });
ok(length(probe.outbounds) > 5, 'the probe needs no main node');
eq(probe.route.default_mark, 100, 'the probe marks its packets');
eq(probe.dns, null, 'ping mode');
eq(speedtestConfig(env, { target: 'a' }).route.final, 'cfg-a-out', 'speed test');
ok(length(filter(probe.outbounds, (entry) => entry.type == 'urltest' && entry.url == 'https://example.com')), 'the URL of the probe');
let wanted = { sections: [ section('limcore', 'config', { main_node: 'urltest', main_urltest_nodes: 'a' }) ] };
eq(speedtestTarget(wanted, null), { target: 'urltest', pool: [ 'a' ] }, 'speed test of the main node');
eq(speedtestTarget(wanted, 'b'), { target: 'b', pool: [ 'a' ] }, 'speed test of a node');
eq(speedtestTarget(wanted, 'nil').target, 'nil', 'speed test of nil is direct');
eq(speedtestTarget({ sections: [] }, ''), { target: null, pool: [] }, 'speed test of nothing');

/* ---- readers ---- */

for (let re in [ 'a', '^(a|b)+$', '[a-z0-9_-]+\\.x', '(?:a){2,3}?', '(?i)abc', 'a{2}', '[^a-c]', '\\d+', 'a{,3}', '.*', '[\\w.-]+', '([a-z]{1,63}\\.){1,10}', '^(.+\\.)?a\\.b$', '[a-z]{1,63}\\.[a-z]{1,63}' ])
	eq(goRegex(re), re, `Go takes ${re}`);
for (let re in [ '(', ')', '[', '[a', '[z-a]', '*a', 'a**', 'a{3,2}', 'a{1001}', '(a{100}){100}', '(?=a)', '(?!a)', '(?<a>b)', '\\1', '\\', 'a|*', '[[:nope:]]', '\\pX', '+', '(?P<a>b', '\\Q', 'a{2}{3}', '(a{2}){501}', 'a???' ])
	eq(goRegex(re), null, `not surely ${re}`);
eq([ portRange('1:2'), portRange('2:1'), portRange('1-2'), portRange(':'), portRange('1:65536') ], [ '1:2', null, null, null, null ], 'port ranges');
eq([ cidr('1.2.3.4'), cidr('1.2.3.4/08'), cidr('::1/129'), cidr('x'), cidr('1.2.3.4/') ], [ '1.2.3.4', '1.2.3.4/8', null, null, null ], 'prefixes');
eq([ host('[::1]'), host('a.b'), host('a b'), host('a;b'), host('-a'), host('') ], [ '::1', 'a.b', null, null, null, null ], 'hosts');
eq([ filePath('/a/b'), filePath('a'), filePath('/a/../b'), filePath('/a\nb'), filePath('/..a') ], [ '/a/b', null, null, null, '/..a' ], 'paths');
eq([ duration('5'), duration('1m30s'), duration('7d'), duration('1d12h'), duration('99999999999'), duration('200000d'), duration('d') ], [ '5s', '1m30s', '7d', '1d12h', null, null, null ], 'durations');
eq([ httpUrl('https://a.b/c?d=e'), httpUrl('http://[::1]:80/'), httpUrl('https://'), httpUrl('https://a:b/'), httpUrl('https://a b'), httpUrl('https://a/%zz'), httpUrl('file:///x') ],
	[ 'https://a.b/c?d=e', 'http://[::1]:80/', null, null, null, null, null ], 'URLs');
eq([ urlPath('/a'), urlPath('/%zz'), urlPath('/%41\n') ], [ '/a', '/%25zz', '/%41%0A' ], 'URL paths');

/* ---- hostile values ---- */

/* Every option read anywhere, in a config where it matters. */
const WHERE = {
	config: [ 'routing_mode', 'main_node', 'main_urltest_nodes', 'main_urltest_interval', 'main_urltest_tolerance', 'main_udp_node', 'main_udp_urltest_nodes',
		'main_udp_urltest_interval', 'main_udp_urltest_tolerance', 'proxy_mode', 'ipv6_support', 'show_advanced_rules', 'log_level', 'ping_url', 'ping_mode',
		'russia_dns_server', 'secure_dns_server', 'dns_server', 'no_proxy_torrents', 'proxy_calls', 'dns_through_vpn' ],
	routing: [ 'default_outbound', 'default_outbound_dns', 'domain_strategy', 'tcpip_stack', 'endpoint_independent_nat', 'udp_timeout' ],
	dns: [ 'default_server', 'default_strategy', 'disable_cache', 'disable_cache_expire', 'independent_cache', 'client_subnet', 'cache_file_store_rdrc', 'cache_file_rdrc_timeout' ],
	infra: [ 'dns_port', 'mixed_port', 'redirect_port', 'tproxy_port', 'tun_name', 'tun_addr4', 'tun_addr6', 'tun_mtu', 'udp_timeout', 'self_mark', 'ntp_server' ],
	control: [ 'bind_interface' ],
	proxy_ru_rule: [ '.name', 'enabled', 'source', 'node', 'urltest_nodes', 'urltest_interval' ],
	routing_node: [ '.name', 'enabled', 'node', 'urltest_nodes', 'urltest_url', 'urltest_interval', 'urltest_tolerance', 'urltest_idle_timeout', 'urltest_interrupt_exist_connections', 'bind_interface', 'outbound', 'domain_resolver', 'domain_strategy' ],
	routing_rule: [ '.name', 'enabled', 'invert', 'action', 'outbound', 'rule_set', 'rule_set_ip_cidr_match_source', 'override_address', 'override_port', 'udp_timeout', 'udp_connect', ...keys(every) ],
	dns_server: [ '.name', 'enabled', 'type', 'server', 'server_port', 'path', 'headers', 'tls_sni', 'address_resolver', 'address_strategy', 'outbound' ],
	dns_rule: [ '.name', 'enabled', 'query_type', 'outbound', 'action', 'server', 'domain_strategy', 'rewrite_ttl', 'client_subnet', 'reject_method', 'predefined_rcode', 'predefined_answer', 'rule_set', ...keys(every) ],
	ruleset: [ '.name', 'enabled', 'type', 'format', 'path', 'url', 'outbound', 'update_interval' ],
	device: [ 'mac', 'vpn_node', 'vpn_mode' ],
	node: [ '.name', '.type', 'type', 'label', 'grouphash', 'address', 'port', 'group_members' ]
};

const PLAIN = [
	section('proxy_ru_rule', 'p', { enabled: '1', source: 'ai', node: 'b' }),
	section('routing_node', 'rp', { enabled: '1', node: 'urltest', urltest_nodes: [ 'a', 'b' ] }),
	section('routing_node', 'rn', { enabled: '1', node: 'b', outbound: 'r2' }), section('routing_node', 'r2', { enabled: '1', node: 'c' }),
	section('dns_server', 'ds', { enabled: '1', type: 'https', server: 'x.y' }),
	section('ruleset', 'rs', { enabled: '1', type: 'remote', url: 'https://example.com/a.srs' }),
	section('ruleset', 'rl', { enabled: '1', type: 'local', path: '/x.srs' }),
	rule('rr', { outbound: 'rn', rule_set: [ 'rs', 'rl' ], port: '1' }),
	section('dns_rule', 'dr', { enabled: '1', server: 'ds', domain: 'a' }),
	section('device', 'dv', { mac: 'aa:bb:cc:dd:ee:ff', vpn_node: 'b' }),
	trojan('zz'), section('node', 'gg', { type: 'urltest', label: 'gg', grouphash: 'h', group_members: 'c' })
];

const BASES = {
	proxy_banned_ru: { main_node: 'urltest', main_urltest_nodes: [ 'a', 'gg' ], main_udp_node: 'urltest', main_udp_urltest_nodes: [ 'b' ], show_advanced_rules: '1' },
	global: { main_node: 'urltest', main_urltest_nodes: 'a', proxy_mode: 'tun', ipv6_support: '1' }, custom: { proxy_mode: 'redirect_tun' }
};

let builds = 0, broken = 0;

function attack(mode, kind, option, value) {
	let named = { config: { routing_mode: mode, ...BASES[mode] }, routing: { default_outbound: 'rn' }, dns: { default_server: 'ds' }, infra: INFRA, control: {} };
	let more = PLAIN, node = kind == 'node';
	if (named[kind])
		named[kind] = { ...named[kind], [option]: value };
	else
		more = map(PLAIN, (entry) => (entry['.type'] == kind ? { ...entry, [option]: value } : entry));
	let problems;
	try {
		let sections = [ ...map(keys(named), (name) => section('limcore', name, named[name])), ...NODES, ...more ];
		let got = coreConfig({ sections: sections, wanDns: value, directList: value, proxyList: value }, { accepts: () => true, exists: () => true });
		problems = got ? problemsOf(got) : [];
		builds++;
	}
	catch (e) {
		problems = [ `${e.message} ${e.stacktrace?.[0]?.context ?? ''}` ];
	}
	/* a hostile node is the node module's business; what is around it must stand */
	if (node)
		problems = filter(problems, (s) => index(s, '.outbounds[') != 0);
	if (length(problems) && ++broken < 20)
		printf('  %s %s.%s = %.80J: %J\n', mode, kind, option, value, slice(problems, 0, 3));
}

for (let kind, options in WHERE)
	for (let option in options)
		for (let value in HOSTILE)
			for (let mode in (kind in [ 'routing', 'dns', 'dns_server', 'dns_rule' ]) ? [ 'custom' ] : keys(BASES))
				if (mode in [ 'proxy_banned_ru', 'custom' ] || !(kind in [ 'routing_node', 'routing_rule', 'ruleset', 'node' ]))
					attack(mode, kind, option, value);
ok(builds > 10000, `${builds} hostile configs`);
eq(broken, 0, 'hostile values');

/* ---- what the router's ucode has not ---- */

/* The code with its comments and strings left out; the flags of its regex literals go to `flags`. */
function bare(code, flags) {
	let out = '', last = '', n = length(code);
	for (let i = 0; i < n; i++) {
		let c = substr(code, i, 1), two = substr(code, i, 2);
		if (two == '//' && last != ':') {
			while (i < n && substr(code, i, 1) != '\n')
				i++;
		}
		else if (two == '/*') {
			i += 2 + index(substr(code, i + 2), '*/') + 1;
		}
		else if (c == '\'' || c == '"' || c == '`') {
			i++;
			for (; i < n && substr(code, i, 1) != c; i++)
				if (substr(code, i, 1) == '\\')
					i++;
			out += "''";
			last = "'";
		}
		else if (c == '/' && index('(,=:[!&|?{};', last) >= 0) {
			let inClass = false;
			i++;
			for (; i < n; i++) {
				let d = substr(code, i, 1);
				if (d == '\\')
					i++;
				else if (d == '[')
					inClass = true;
				else if (d == ']')
					inClass = false;
				else if (d == '/' && !inClass)
					break;
			}
			let m = match(substr(code, i + 1, 8), /^[a-z]*/);
			push(flags, m[0]);
			i += length(m[0]);
			out += '0';
			last = '0';
		}
		else {
			out += c;
			if (length(trim(c)))
				last = c;
		}
	}
	return out;
}

let sample = [];
eq(bare("x = /a[/]b/gs; // /c/s\ny = '/d/s'; /* /e/s */ z = a / b / s;", sample), "x = 0; y = '';  z = a / b / s;", 'the scanner reads code');
eq(sample, [ 'gs' ], 'the scanner sees flags');
for (let name in [ 'option_values', 'routing_lists', 'core_config', 'server_inbound', 'generate_client' ]) {
	let code = readfile(`${ARGV[0] ?? '.'}/${name}.uc`), flags = [];
	ok(code, `${name} can be read`);
	let plain = bare(code ?? '', flags);
	eq(filter(flags, (s) => index(s, 's') >= 0), [], `${name}: no s flag in ${length(flags)} literals`);
	for (let re in [ /(let|const|var)[ \t]*[\[{]/, /function[ \t]*[A-Za-z0-9_]*\([^)]*[\[{]/, /\([ \t]*[\[{][A-Za-z0-9_, \t]*[\]}][^()]*\)[ \t]*=>/, /[;}][ \t\n]*\[[A-Za-z0-9_, \t]*\][ \t]*=[^=]/ ])
		eq(match(plain, re)?.[0], null, `${name}: no destructuring`);
}

done();
