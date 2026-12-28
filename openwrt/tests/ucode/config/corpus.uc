#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - complete configs of every mode for `sing-box check`, as a JSON array. Copyright (C) 2026 l_limon_l
 *
 * ucode -S -L <folder> corpus.uc [lite]        lite: without ACME and MTProxy
 * No config names a file that has to exist. What the core checks only when it starts (the DNS rules among it)
 * `check` does not see.
 */
'use strict';

import { coreConfig, nodeEnv } from 'core_config';
import { probeConfig, speedtestConfig } from 'node_outbound';

const KEY = 'QGg8AFRn6qKfTB7cT3FWH1WGx3np+OKzlNuQUrqIBmI=';
const UUID = '2dd61d93-75d8-4da4-ac0e-6aece7eac365';
const LITE = ARGV[0] == 'lite';

const ENV = {
	accepts: (name) => (name in (LITE ? [ 'reality-hybrid', 'awg-flags' ] : [ 'reality-hybrid', 'awg-flags', 'acme', 'mtproxy' ])),
	exists: () => false
};

function section(kind, name, options) {
	return { '.name': name, '.type': kind, enabled: '1', label: name, ...(options ?? {}) };
}

function node(name, kind, options) {
	return section('node', name, { type: kind, address: `${name}.example.com`, port: '443', grouphash: 'h', ...options });
}

const NODES = [
	node('trojan', 'trojan', { password: 'p', tls: '1', tls_sni: 'example.com', tls_utls: 'firefox' }),
	node('vless', 'vless', {
		uuid: UUID, vless_flow: 'xtls-rprx-vision', tls: '1', tls_sni: 'example.com', tls_reality: '1', tls_reality_public_key: KEY, tls_reality_short_id: 'ab'
	}),
	node('xhttp', 'vless', { uuid: UUID, tls: '1', transport: 'xhttp', http_path: '/x' }),
	node('vmess', 'vmess', { uuid: UUID, vmess_encrypt: 'auto', transport: 'ws', ws_path: '/w', multiplex: '1' }),
	node('ss', 'shadowsocks', { shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p', udp_over_tcp: '1' }),
	node('stls', 'shadowsocks', {
		shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p', shadowtls_enabled: '1', shadowtls_password: 'q', tls_sni: 'example.com'
	}),
	node('hy2', 'hysteria2', { password: 'p', tls: '1', hysteria_up_mbps: '10', hysteria_down_mbps: '20' }),
	node('tuic', 'tuic', { uuid: UUID, password: 'p', tls: '1' }),
	node('wg', 'wireguard', { address: '1.2.3.4', wireguard_private_key: KEY, wireguard_peer_public_key: KEY, wireguard_local_address: [ '10.0.0.2/32', 'fd00::2' ] }),
	node('awg', 'amneziawg', {
		wireguard_private_key: KEY, wireguard_peer_public_key: KEY, wireguard_local_address: '10.0.0.3',
		amnezia_jc: '3', amnezia_jmin: '10', amnezia_jmax: '20', amnezia_random_trailers: '1',
		amnezia_h1: '1000-1100', amnezia_h2: '1200', amnezia_h3: '1300', amnezia_h4: '1400', amnezia_i1: '<b 0xc7><r 16>',
		wireguard_allowed_ips: [ '0.0.0.0/0', '::/0' ], wireguard_persistent_keepalive_interval: '25',
		wireguard_extra_peers: [ sprintf('%J', { address: '2001:db8::1', port: '51820', wireguard_peer_public_key: sprintf('%043d=', 1),
			wireguard_allowed_ips: [ 'fd12:3456::/64' ] }) ]
	}),
	node('odd', 'nonsense', {}),
	node('badwg', 'wireguard', {}),
	section('node', 'grp', { type: 'urltest', grouphash: 'h', group_members: [ 'trojan', 'vless', 'wg', 'badwg' ] }),
	section('node', 'wgs', { type: 'urltest', grouphash: 'h', group_members: [ 'wg', 'awg' ] })
];

const INFRA = {
	dns_port: '5333', mixed_port: '5330', redirect_port: '5331', tproxy_port: '5332', tun_name: 'lctun0', tun_addr4: '172.19.0.1/30',
	tun_addr6: 'fdfe:dcba:9876::1/126', tun_mtu: '9000', udp_timeout: '300', self_mark: '100', ntp_server: 'time.apple.com'
};

let out = [];

function add(config, more, named) {
	let sections = [ section('limcore', 'config', config), section('limcore', 'infra', INFRA) ];
	for (let name, options in named ?? {})
		push(sections, section('limcore', name, options));
	let made = coreConfig({
		sections: [ ...sections, ...NODES, ...(more ?? []) ], wanDns: '192.168.0.1', directList: 'direct\nvk', proxyList: 'proxied\n'
	}, ENV);
	if (made)
		push(out, made);
}

const MODES = [ 'proxy_banned_ru', 'global' ];
const POOL = { main_node: 'urltest', main_urltest_nodes: [ 'trojan', 'grp', 'hy2', 'wg', 'gone' ], main_urltest_interval: '3600' };

/* ---- services ---- */

let services = [];
const WAYS = [ 'main-out', 'trojan', 'urltest', 'wg', 'grp', 'stls', 'gone', 'odd' ];
let i = 0;
for (let source in [
	'refilter', 'russia-inside', 'spotify', 'ai', 'github', 'aws', 'steam', 'epicgames', 'anydesk', 'google_ai', 'discord', 'google-play'
]) {
	let way = WAYS[i++ % length(WAYS)];
	push(services, section('proxy_ru_rule', `s${i}`, {
		source: source, node: way, urltest_nodes: [ 'trojan', 'vless', 'wg' ], urltest_interval: i == 3 ? '7200' : null
	}));
}

/* ---- the modes ---- */

for (let mode in MODES) {
	for (let ways in [ { main_node: 'vless' }, { main_node: 'stls', main_udp_node: 'hy2' }, { main_node: 'awg', main_udp_node: 'wg' }, { main_node: 'grp' },
		{ ...POOL, main_udp_node: 'urltest', main_udp_urltest_nodes: [ 'ss', 'awg' ] }, { main_node: 'odd' } ])
		add({ routing_mode: mode, ...ways }, services);
	for (let proxy in [ 'redirect', 'redirect_tproxy', 'redirect_tun', 'tun' ])
		for (let v6 in [ '0', '1' ])
			add({ routing_mode: mode, main_node: 'trojan', proxy_mode: proxy, ipv6_support: v6, no_proxy_torrents: '1', proxy_calls: '1' }, services);
	for (let server in [ 'wan', '1.1.1.1', 'tls://dns.google', 'https://dns.google/dns-query', 'h3://[2606:4700:4700::1111]/dns-query', 'quic://dns.adguard.com:853', 'bad bad' ])
		add({
			routing_mode: mode, main_node: 'trojan', russia_dns_server: server, secure_dns_server: server, dns_server: server
		});
}
add({ main_node: 'vless', ping_url: 'https://www.gstatic.com/generate_204' }, [], { control: { bind_interface: 'eth0' } });
add({ main_node: 'urltest', main_urltest_nodes: [ 'wg', 'awg' ] }, services);
for (let mode in MODES) {
	add({ routing_mode: mode, main_node: 'wgs', main_udp_node: 'grp' }, services);
	add({ routing_mode: mode, main_node: 'urltest', main_urltest_nodes: [ 'grp', 'wgs', 'wg', 'badwg' ], main_udp_node: 'urltest', main_udp_urltest_nodes: [ 'wgs' ] },
		[ section('proxy_ru_rule', 'g1', { source: 'ai', node: 'wgs' }), section('proxy_ru_rule', 'g2', { source: 'aws', node: 'urltest', urltest_nodes: [ 'wgs', 'grp' ] }),
			section('device', 'g3', { mac: 'aa:bb:cc:dd:ee:05', vpn_node: 'wgs' }) ]);
}


/* ---- devices and DNS through the VPN ---- */

const DEVICES = [
	section('device', 'd1', { mac: 'aa:bb:cc:dd:ee:01', vpn_node: 'ss' }), section('device', 'd2', { mac: 'aa:bb:cc:dd:ee:02', vpn_node: 'awg' }),
	section('device', 'd3', { mac: 'aa:bb:cc:dd:ee:03', vpn_node: 'gone' }), section('device', 'd4', { mac: 'aa:bb:cc:dd:ee:04', vpn_node: 'grp' })
];
for (let mode in MODES)
	for (let protect in [ '0', '1' ])
		add({ routing_mode: mode, ...POOL, dns_through_vpn: protect, proxy_mode: protect == '1' ? 'tun' : null }, [ ...services, ...DEVICES ]);

/* ---- the user's rules ---- */

const ROUTES = [
	section('routing_node', 'n1', { node: 'trojan', outbound: 'n2', bind_interface: 'eth0', domain_resolver: 'd1', domain_strategy: 'ipv4_only' }),
	section('routing_node', 'n2', { node: 'vmess' }), section('routing_node', 'n3', { node: 'stls', outbound: 'n2' }), section('routing_node', 'n4', { node: 'wg', outbound: 'n2' }),
	section('routing_node', 'n5', {
		node: 'urltest', urltest_nodes: [ 'trojan', 'xhttp', 'awg' ], urltest_url: 'https://www.gstatic.com/generate_204', urltest_interval: '3600',
		urltest_tolerance: '50', urltest_interrupt_exist_connections: '1'
	}),
	section('routing_node', 'n6', { node: 'grp' }), section('routing_node', 'n7', { node: 'gone' }), section('routing_node', 'n8', { node: 'odd', outbound: 'n1', bind_interface: 'eth0' }),
	section('routing_node', 'n9', { node: 'ss', outbound: 'n9' }), section('routing_node', 'm1', { node: 'tuic', outbound: 'gone' }),
	section('routing_node', 'm2', { node: 'hy2', outbound: 'gone' }), section('routing_node', 'm3', { node: 'awg', outbound: 'm4' }), section('routing_node', 'm4', { node: 'wgs' }),
	section('routing_node', 'c1', { node: 'stls', bind_interface: 'eth0' }), section('routing_node', 'c2', { node: 'awg', outbound: 'n2' }),
	section('routing_node', 'c3', { node: 'trojan', outbound: 'c1' }), section('routing_node', 'c4', { node: 'trojan', outbound: 'c1' }), section('routing_node', 'c5', { node: 'trojan' })
];

const SETS = [
	section('ruleset', 'r1', { type: 'remote', format: 'binary', url: 'https://example.com/a.srs', outbound: 'n2', update_interval: '1d' }),
	section('ruleset', 'r2', { type: 'remote', url: 'https://example.com/b', outbound: 'direct-out' }), section('ruleset', 'r3', { type: 'local', path: '/missing.srs' })
];

const MATCH = {
	inbound: [ 'mixed-in' ], ip_version: '4', protocol: [ 'tls', 'quic', 'bittorrent' ], network: [ 'tcp', 'udp' ], domain: 'a.example.com', domain_suffix: [ 'example.com', '.org' ],
	domain_keyword: 'key', domain_regex: [ '^a[0-9]{1,3}\\.example\\.com$', '(foo|bar)+\\.(?:com|net)', '(?i)x[^a-z]*?\\d' ], source_ip_cidr: [ '10.0.0.0/8', '192.168.1.5' ],
	source_ip_is_private: '1', source_port: [ '1', '65535' ], source_port_range: [ '1000:2000', ':100' ], port: [ '53', '443' ], port_range: '3000:',
	process_name: 'curl', process_path: '/usr/bin/curl', process_path_regex: '^/usr/.+', user: 'root', rule_set: [ 'r1', 'r2', 'gone' ], rule_set_ip_cidr_match_source: '1', invert: '0'
};

const RULES = [
	section('routing_rule', 'a1', {
		...MATCH, ip_cidr: [ '1.2.3.0/24', '::1' ], ip_is_private: '1', action: 'route', outbound: 'n1', override_address: '1.1.1.1', override_port: '53', udp_connect: '1',
		udp_disable_domain_unmapping: '1', udp_timeout: '5m'
	}),
	section('routing_rule', 'a2', { port: '22', outbound: 'n5' }), section('routing_rule', 'a3', { port: '23', outbound: 'block-out' }), section('routing_rule', 'a4', { port: '24', outbound: 'n7' }),
	section('routing_rule', 'a5', { domain: 'x', action: 'reject' }), section('routing_rule', 'a6', { port: '53', action: 'hijack-dns' }),
	section('routing_rule', 'a7', { port: '80', action: 'sniff' }), section('routing_rule', 'a8', { port: '81', action: 'resolve' }),
	section('routing_rule', 'a9', { port: '82', action: 'route-options', udp_connect: '1', override_port: '83' }),
	section('routing_rule', 'b1', { domain_suffix: 'x', invert: '1', outbound: 'byedpi-out' }), section('routing_rule', 'b2', { port: '1', outbound: 'main-out' }),
	section('routing_rule', 'b3', { rule_set: 'r2', outbound: 'n4' }), section('routing_rule', 'b4', { port: '25', outbound: 'n8' }), section('routing_rule', 'b5', { port: '26', outbound: 'n6' }),
	section('routing_rule', 'b6', { port: '27', outbound: 'm2' }), section('routing_rule', 'b7', { port: '28', outbound: 'm4' }), section('routing_rule', 'b8', { port: '29', outbound: 'm1' }),
	section('routing_rule', 'b9', { port: '30', outbound: 'c2' }), section('routing_rule', 'd1', { port: '31', outbound: 'c3' }), section('routing_rule', 'd2', { port: '32', outbound: 'c5' })
];

const SERVERS = [
	section('dns_server', 'd1', { type: 'udp', server: '1.1.1.1' }), section('dns_server', 'd2', { type: 'tcp', server: 'dns.example.com', server_port: '53', outbound: 'n5' }),
	section('dns_server', 'd3', { type: 'tls', server: 'dns.google', tls_sni: 'dns.google', address_resolver: 'd1', address_strategy: 'ipv4_only', outbound: 'n4' }),
	section('dns_server', 'd4', { type: 'https', server: 'dns.google', path: '/dns-query', headers: '{"X-A":"1","X-B":["2","3"]}', outbound: 'direct-out' }),
	section('dns_server', 'd5', { type: 'h3', server: '1.1.1.1', tls_sni: 'one.one.one.one' }), section('dns_server', 'd6', { type: 'quic', server: 'x.example.com', address_resolver: 'd6' }),
	section('dns_server', 'd0', { type: 'udp', server: '9.9.9.9', outbound: 'gone' }), section('dns_server', 'd7', { type: 'local' }), section('dns_server', 'd8', { type: 'dhcp', outbound: 'n2' }), section('dns_server', 'd9', { type: 'rcode', server: 'x' })
];

const DNS_LEGACY = [
	section('dns_rule', 'q1', { ...MATCH, ip_version: null, server: 'd2', domain_strategy: 'prefer_ipv4', dns_disable_cache: '1', rewrite_ttl: '60', client_subnet: '1.2.3.0/24', rule_set_ip_cidr_accept_empty: '1' }),
	section('dns_rule', 'q2', { domain: 'a', ip_cidr: '10.0.0.0/8', ip_is_private: '1', server: 'd3' }), section('dns_rule', 'q3', { outbound: 'any-out', server: 'default-dns' }),
	section('dns_rule', 'q4', { domain: 'b', action: 'route-options', client_subnet: '1.2.3.4' })
];

const DNS_NEW = [
	section('dns_rule', 'q1', { ...MATCH, query_type: [ 'A', 'HTTPS', '65' ], server: 'd4' }), section('dns_rule', 'q2', { domain: 'a', action: 'reject', reject_method: 'drop', reject_no_drop: '1' }),
	section('dns_rule', 'q3', { domain: 'b', action: 'reject', reject_method: 'default', reject_no_drop: '1' }), section('dns_rule', 'q4', { domain: 'c', server: 'gone' }),
	section('dns_rule', 'q5', {
		domain: 'd', action: 'predefined', predefined_rcode: 'NXDOMAIN', predefined_answer: [ 'd. IN A 1.2.3.4', 'd 60 AAAA ::1', 'd IN CNAME e.f', 'd TXT "some text"', 'junk' ],
		predefined_ns: 'd. IN NS ns.d.', predefined_extra: 'ns.d A 1.1.1.1'
	}),
	section('dns_rule', 'q6', { domain: 'e', server: 'd5', domain_strategy: 'ipv4_only' }), section('dns_rule', 'q7', { ip_cidr: '10.0.0.0/8', server: 'd5' })
];

const ROUTING = { default_outbound: 'n5', default_outbound_dns: 'd1', domain_strategy: 'prefer_ipv4', udp_timeout: '300', endpoint_independent_nat: '1', tcpip_stack: 'gvisor' };
const DNS = {
	default_server: 'd3', default_strategy: 'prefer_ipv4', disable_cache: '0', disable_cache_expire: '1', independent_cache: '1', client_subnet: '1.2.3.0/24',
	cache_file_store_rdrc: '1', cache_file_rdrc_timeout: '7d'
};

for (let rules in [ [], DNS_LEGACY, DNS_NEW ])
	for (let proxy in [ 'redirect_tproxy', 'redirect_tun', 'tun' ])
		for (let protect in [ '0', '1' ])
			add({ routing_mode: 'custom', proxy_mode: proxy, dns_through_vpn: protect, ipv6_support: protect }, [ ...ROUTES, ...SETS, ...RULES, ...SERVERS, ...rules, ...DEVICES ], { routing: ROUTING, dns: DNS });
add({ routing_mode: 'custom' }, [], { routing: { default_outbound: 'direct-out' } });
add({ routing_mode: 'custom' }, [], {});
add({ routing_mode: 'custom' }, ROUTES, { routing: { default_outbound: 'n7' }, dns: { default_server: 'gone' } });
for (let mode in MODES)
	add({ routing_mode: mode, ...POOL, show_advanced_rules: '1' }, [ ...ROUTES, ...SETS, ...RULES, ...services ]);

/* ---- servers ---- */

const REALITY = {
	tls: '1', tls_sni: 'www.example.com', tls_reality: '1', tls_reality_private_key: KEY, tls_reality_short_id: [ 'ab', '0123456789abcdef' ],
	tls_reality_max_time_difference: '60', tls_reality_server_addr: 'www.example.com', tls_reality_server_port: '443'
};
const ACME = {
	tls: '1', tls_sni: 'example.com', tls_alpn: [ 'h3' ], tls_min_version: '1.2', tls_max_version: '1.3', tls_acme: '1', tls_acme_domain: [ 'example.com' ], tls_acme_email: 'a@example.com',
	tls_acme_provider: 'letsencrypt', tls_acme_dhc: '1', tls_acme_ahp: '80', tls_acme_external_account: '1', tls_acme_ea_keyid: 'k', tls_acme_ea_mackey: 'bWFj', tls_dns01_challenge: '1', tls_dns01_provider: 'cloudflare', tls_dns01_cf_api_token: 't'
};
let servers = [], number = 10000;

function server(kind, options) {
	push(servers, section('server', `${kind}${number}`, {
		type: kind, port: `${number}`, username: 'u', password: 'p', uuid: UUID, udp_timeout: '60', reuse_addr: '1', tcp_fast_open: '1', udp_fragment: '1', ...options
	}));
	number++;
}

for (let kind in [ 'http', 'mixed', 'socks' ])
	server(kind, { username: kind == 'mixed' ? null : 'u' });
server('naive', { network: 'tcp' });
server('anytls', { anytls_padding_scheme: [ 'stop=8', '0=30-30', '2=400-500,c,500-1000' ], ...REALITY });
for (let method in [ 'none', 'aes-128-gcm', 'chacha20-ietf-poly1305' ])
	server('shadowsocks', { shadowsocks_encrypt_method: method, multiplex: '1', multiplex_padding: '1' });
server('shadowsocks', { shadowsocks_encrypt_method: '2022-blake3-aes-128-gcm', password: 'AAAAAAAAAAAAAAAAAAAAAA==' });
server('shadowsocks', { shadowsocks_encrypt_method: '2022-blake3-aes-256-gcm', password: KEY, network: 'udp' });
for (let version in [ '1', '2', '3' ])
	server('shadowtls', { shadowtls_version: version, shadowtls_password: 'q', tls_sni: 'www.example.com' });
server('mtproxy', {
	mtproxy_secrets: [ 'ee000102030405060708090a0b0c0d0e0f6578616d706c652e636f6d' ], mtproxy_concurrency: '1024', mtproxy_idle_timeout: '60', mtproxy_handshake_timeout: '10',
	domain_fronting_port: '443', domain_fronting_host: 'example.com'
});
for (let kind in [ 'trojan', 'vless', 'vmess' ]) {
	server(kind, { ...REALITY, vless_flow: 'xtls-rprx-vision' });
	for (let transport in [ 'http', 'ws', 'grpc', 'httpupgrade', 'xhttp' ])
		server(kind, {
			transport: transport, http_host: [ 'a.example.com' ], http_path: '/h', http_method: 'GET', http_idle_timeout: '15', http_ping_timeout: '15', ws_path: '/w', ws_host: 'a.example.com',
			websocket_early_data: '2048', websocket_early_data_header: 'Sec-WebSocket-Protocol', grpc_servicename: 'g', xhttp_mode: 'packet-up', xhttp_padding_bytes: '10-100',
			multiplex: '1', multiplex_brutal: '1', multiplex_brutal_up: '100', multiplex_brutal_down: '100'
		});
	server(kind, { ...ACME, transport: 'quic' });
}
for (let kind in [ 'hysteria', 'hysteria2', 'tuic', 'naive' ])
	server(kind, {
		...ACME, hysteria_up_mbps: '10', hysteria_down_mbps: '10', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'o', hysteria_auth_payload: 'a', hysteria_masquerade: 'https://example.com',
		hysteria_recv_window_conn: '15728640', hysteria_recv_window_client: '67108864', hysteria_max_conn_client: '1024', hysteria_ignore_client_bandwidth: kind == 'hysteria2' ? null : '1',
		tuic_congestion_control: 'bbr', tuic_auth_timeout: '3', tuic_heartbeat: '10', tuic_enable_zero_rtt: '1'
	});
add({ main_node: 'vless' }, servers);
/* each alone: one that is refused says which */
for (let entry in servers)
	add({ main_node: 'vless' }, [ entry ]);

/* ---- probe and speed test ---- */

let env = nodeEnv({ sections: [ section('limcore', 'config', {}), ...NODES ] }, ENV);
push(out, probeConfig(env, {}), probeConfig(env, { socksPort: '5500' }), speedtestConfig(env, { target: 'urltest', pool: [ 'trojan', 'wgs', 'wg', 'hy2' ] }));

print(sprintf('%.J\n', out));
