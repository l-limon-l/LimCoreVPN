#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/* Tests of outbound.uc: ucode test_outbound.uc */
'use strict';

import { cleanText, fromCore, fromSip008, fromXray, isPlaceholder, readBody, serverOutbounds } from 'outbound';
import { check, finish } from 'stub.check';

const ID = '11111111-2222-4333-8444-555555555555';
const ALL = { with_quic: true, with_utls: true, with_wireguard: true, with_gvisor: true, with_naive_outbound: true };

let logged = [];
const ENV = { features: ALL, log: (line) => push(logged, line) };
const BARE = { features: {}, log: (line) => push(logged, line) };

/* ---- A1: Xray ---- */

const BASE = { type: 'vless', label: 'N', address: 's.example.com', port: '443', uuid: ID, tls: '0' };

function vless(stream, user) {
	return {
		protocol: 'vless', tag: 'proxy', streamSettings: stream,
		settings: { vnext: [ { address: 's.example.com', port: 443, users: [ { id: ID, encryption: 'none', ...(user ?? {}) } ] } ] }
	};
}

const KEY = 'mlkem768x25519plus.native.0rtt.AAAA';
for (let t in [
	[ 'vless tcp', vless(null), {} ],
	[ 'raw is tcp', vless({ network: 'raw' }), {} ],
	[ 'flow and encryption', vless({ security: 'tls' }, { flow: 'xtls-rprx-vision', encryption: KEY }),
		{ tls: '1', vless_flow: 'xtls-rprx-vision', vless_encryption: KEY } ],
	[ 'tls', vless({ security: 'tls', tlsSettings: {
		serverName: 'a.example.com', alpn: [ 'h2', 'http/1.1' ], allowInsecure: true, fingerprint: 'chrome' } }),
		{ tls: '1', tls_sni: 'a.example.com', tls_alpn: [ 'h2', 'http/1.1' ], tls_insecure: '1', tls_utls: 'chrome' } ],
	[ 'tls sni from realitySettings', vless({ security: 'xtls', realitySettings: { serverName: 'r.example.com' } }),
		{ tls: '1', tls_sni: 'r.example.com' } ],
	[ 'reality', vless({ security: 'reality', realitySettings: {
		serverName: 'r.example.com', publicKey: 'PBK', shortId: 'ab', fingerprint: 'firefox' } }),
		{ tls: '1', tls_sni: 'r.example.com', tls_reality: '1', tls_reality_public_key: 'PBK',
		  tls_reality_short_id: 'ab', tls_utls: 'firefox' } ],
	[ 'reality key by its new name', vless({ security: 'reality', realitySettings: { password: 'PBK' } }),
		{ tls: '1', tls_reality: '1', tls_reality_public_key: 'PBK' } ],
	[ 'ws', vless({ network: 'ws', wsSettings: { path: '/p?ed=2048', headers: { Host: 'h.example.com' }, host: 'x' } }),
		{ transport: 'ws', ws_host: 'h.example.com', ws_path: '/p', websocket_early_data: '2048',
		  websocket_early_data_header: 'Sec-WebSocket-Protocol' } ],
	[ 'ws early data with a newline', vless({ network: 'ws', wsSettings: { path: '/p?ed=1\nx' } }), { transport: 'ws', ws_path: '/p?ed=1\nx' } ],
	[ 'ws host', vless({ network: 'ws', wsSettings: { path: '/p?ed=x', host: 'x.example.com' } }),
		{ transport: 'ws', ws_host: 'x.example.com', ws_path: '/p?ed=x' } ],
	[ 'grpc', vless({ network: 'grpc', grpcSettings: { serviceName: 'svc' } }),
		{ transport: 'grpc', grpc_servicename: 'svc' } ],
	[ 'httpupgrade', vless({ network: 'httpupgrade', httpupgradeSettings: { host: 'h.example.com', path: '/u' } }),
		{ transport: 'httpupgrade', httpupgrade_host: 'h.example.com', http_path: '/u' } ],
	[ 'h2', vless({ network: 'h2', httpSettings: { host: [ 'a.example.com', 'b.example.com' ], path: '/h' } }),
		{ transport: 'http', http_host: [ 'a.example.com', 'b.example.com' ], http_path: '/h' } ],
	[ 'tcp with http header', vless({ network: 'tcp', tcpSettings: { header: { type: 'http',
		request: { path: [ '/a', '/b' ], headers: { Host: [ 'a.example.com' ] } } } } }),
		{ transport: 'http', http_host: [ 'a.example.com' ], http_path: '/a' } ],
	[ 'raw with http header', vless({ network: 'raw', rawSettings: { header: { type: 'http',
		request: { headers: { Host: 'a.example.com' } } } } }), { transport: 'http', http_host: [ 'a.example.com' ] } ],
	[ 'xhttp', vless({ network: 'xhttp', xhttpSettings: { host: 'h.example.com', path: '/x', mode: 'auto',
		extra: { xPaddingBytes: '100-200', headers: { A: 'b' }, xmux: { maxConcurrency: 4 } } } }),
		{ transport: 'xhttp', http_host: 'h.example.com', http_path: '/x', xhttp_mode: 'auto',
		  xhttp_padding_bytes: '100-200', xhttp_headers: '{ "A": "b" }',
		  xhttp_opts: '{ "xmux": { "max_concurrency": 4 } }' } ],
	[ 'splithttp', vless({ network: 'splithttp', splithttpSettings: { path: '/x' } }), { transport: 'xhttp', http_path: '/x' } ]
])
	check('xray ' + t[0], fromXray(t[1], 'N', ENV), { ...BASE, ...t[2] });

check('xray without uTLS', fromXray(vless({ security: 'tls', tlsSettings: { fingerprint: 'chrome' } }), 'N', BARE),
	{ ...BASE, tls: '1' });

const AT = { address: 's.example.com', port: 8080 };
const WHERE = { label: 'N', address: 's.example.com', port: '8080' };
for (let t in [
	[ 'flat vless', { protocol: 'vless', settings: { ...AT, id: ID, flow: 'f', encryption: KEY } },
		{ type: 'vless', uuid: ID, vless_flow: 'f', vless_encryption: KEY, tls: '0' } ],
	[ 'encryption of the settings', { protocol: 'vless',
		settings: { encryption: KEY, vnext: [ { ...AT, users: [ { id: ID } ] } ] } },
		{ type: 'vless', uuid: ID, vless_encryption: KEY, tls: '0' } ],
	[ 'vmess', { protocol: 'vmess', settings: { vnext: [ { ...AT, users: [ { id: ID, alterId: 0, security: 'none' } ] } ] } },
		{ type: 'vmess', uuid: ID, vmess_alterid: '0', vmess_encrypt: 'none', vmess_global_padding: '1', tls: '0' } ],
	[ 'vmess auto', { protocol: 'vmess', settings: { vnext: [ { ...AT, users: [ { id: ID } ] } ] } },
		{ type: 'vmess', uuid: ID, vmess_encrypt: 'auto', vmess_global_padding: '1', tls: '0' } ],
	[ 'trojan', { protocol: 'trojan', settings: { servers: [ { ...AT, password: 'p w' } ] }, streamSettings: { security: 'tls' } },
		{ type: 'trojan', password: 'p w', tls: '1' } ],
	[ 'shadowsocks', { protocol: 'shadowsocks', settings: { servers: [ { ...AT, method: 'aes-256-gcm', password: 'p' } ] } },
		{ type: 'shadowsocks', shadowsocks_encrypt_method: 'aes-256-gcm', password: 'p', tls: '0' } ],
	[ 'socks', { protocol: 'socks', settings: { servers: [ { ...AT, users: [ { user: 'u', pass: 'p' } ] } ] } },
		{ type: 'socks', username: 'u', password: 'p', socks_version: '5', tls: '0' } ],
	[ 'http', { protocol: 'http', settings: { servers: [ { ...AT, users: [ { user: 'u', pass: 'p' } ] } ] },
		streamSettings: { security: 'tls' } }, { type: 'http', username: 'u', password: 'p', tls: '1' } ],
	[ 'hysteria2', { protocol: 'hysteria', settings: { ...AT, version: 2 }, streamSettings: { network: 'hysteria',
		hysteriaSettings: { auth: 'a', obfs: { type: 'salamander', password: 'o' } }, tlsSettings: { serverName: 'x.example.com' } } },
		{ type: 'hysteria2', password: 'a', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'o',
		  tls: '1', tls_sni: 'x.example.com' } ],
	[ 'hysteria2 finalmask', { protocol: 'hysteria', settings: AT, streamSettings: { hysteriaSettings: { auth: 'a' },
		finalmask: { udp: [ { type: 'noise' }, { type: 'salamander', settings: { password: 'o' } } ] } } },
		{ type: 'hysteria2', password: 'a', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'o', tls: '1' } ],
	[ 'hysteria', { protocol: 'hysteria', settings: AT, streamSettings: { hysteriaSettings: { version: 1, auth: 'a' } } },
		{ type: 'hysteria', hysteria_protocol: 'udp', hysteria_auth_type: 'string', hysteria_auth_payload: 'a', tls: '1' } ]
])
	check('xray ' + t[0], fromXray(t[1], 'N', ENV), { ...WHERE, ...t[2] });

for (let t in [
	[ 'kcp', vless({ network: 'kcp' }) ],
	[ 'unknown protocol', { protocol: 'madeup', settings: AT } ],
	[ 'wireguard without peer', { protocol: 'wireguard', settings: AT } ],
	[ 'no port', { protocol: 'trojan', settings: { servers: [ { address: 's.example.com', password: 'p' } ] } } ],
	[ 'port too big', { protocol: 'trojan', settings: { servers: [ { address: 's.example.com', port: 70000, password: 'p' } ] } } ],
	[ 'bad host', { protocol: 'trojan', settings: { servers: [ { address: 'a b', port: 443, password: 'p' } ] } } ],
	[ 'port with a newline', { protocol: 'trojan', settings: { servers: [ { address: 's.example.com', port: '443\nx', password: 'p' } ] } } ],
	[ 'no uuid', { protocol: 'vless', settings: { vnext: [ AT ] } } ],
	[ 'shadowsocks over ws', { protocol: 'shadowsocks', settings: { servers: [ { ...AT, method: 'aes-256-gcm' } ] },
		streamSettings: { network: 'ws' } } ],
	[ 'shadowsocks over TLS', { protocol: 'shadowsocks', settings: { servers: [ { ...AT, method: 'aes-256-gcm' } ] },
		streamSettings: { security: 'tls' } } ]
]) {
	logged = [];
	check('xray null: ' + t[0], [ fromXray(t[1], 'N', ENV), length(logged) ], [ null, 1 ]);
}
check('xray hysteria without QUIC', fromXray({ protocol: 'hysteria', settings: AT }, 'N', BARE), null);
check('xray ipv6 in brackets', fromXray({ protocol: 'trojan', settings: { servers: [
	{ address: '[2001:db8::1]', port: 443, password: 'p' } ] } }, '', ENV),
	{ type: 'trojan', label: '[2001:db8::1]:443', address: '2001:db8::1', port: '443', password: 'p', tls: '0' });

/* ---- A2: core ---- */

const CORE = { tag: 'N', server: 's.example.com', server_port: 443 };
const SEEN = { label: 'N', address: 's.example.com', port: '443' };
const TLS = { enabled: true, server_name: 'a.example.com', insecure: true, alpn: [ 'h2' ],
	reality: { enabled: true, public_key: 'PBK', short_id: 'ab' }, utls: { enabled: true, fingerprint: 'chrome' } };
const TLS_NODE = { tls: '1', tls_sni: 'a.example.com', tls_insecure: '1', tls_alpn: [ 'h2' ], tls_reality: '1',
	tls_reality_public_key: 'PBK', tls_reality_short_id: 'ab', tls_utls: 'chrome' };
const ST = '§hide§ st';
const HELPER = { [ST]: { type: 'shadowtls', tag: ST, server: 't.example.com', server_port: 8443,
	password: 'sp', version: 2, tls: { enabled: true, server_name: 'w.example.com', utls: { enabled: true, fingerprint: 'chrome' } } } };

for (let t in [
	[ { type: 'vless', uuid: ID, flow: 'f', packet_encoding: 'xudp', encryption: KEY, tls: TLS },
		{ uuid: ID, vless_flow: 'f', packet_encoding: 'xudp', vless_encryption: KEY, ...TLS_NODE } ],
	[ { type: 'vmess', uuid: ID, alter_id: 0, security: 'auto' }, { uuid: ID, vmess_alterid: '0', vmess_encrypt: 'auto' } ],
	[ { type: 'trojan', password: 'p', tls: { enabled: true } }, { password: 'p', tls: '1' } ],
	[ { type: 'shadowsocks', method: 'aes-256-gcm', password: 'p', plugin: 'obfs-local', plugin_opts: 'obfs=http' },
		{ shadowsocks_encrypt_method: 'aes-256-gcm', password: 'p', shadowsocks_plugin: 'obfs-local',
		  shadowsocks_plugin_opts: 'obfs=http' } ],
	[ { type: 'shadowsocks', method: 'aes-256-gcm', password: 'p', server: null, server_port: null, detour: ST },
		{ shadowsocks_encrypt_method: 'aes-256-gcm', password: 'p', address: 't.example.com', port: '8443',
		  shadowtls_enabled: '1', shadowtls_password: 'sp', shadowtls_version: '2', tls_sni: 'w.example.com', tls_utls: 'chrome' } ],
	[ { type: 'naive', username: 'u', password: 'p', quic: true, extra_headers: { A: 'b' }, tls: { enabled: true } },
		{ username: 'u', password: 'p', naive_quic: '1', naive_extra_headers: '{ "A": "b" }', tls: '1' } ],
	[ { type: 'tuic', uuid: ID, password: 'p', congestion_control: 'bbr', udp_relay_mode: 'native', heartbeat: '10s',
		zero_rtt_handshake: false, tls: { enabled: true, utls: { enabled: false, fingerprint: 'x' } } },
		{ uuid: ID, password: 'p', tuic_congestion_control: 'bbr', tuic_udp_relay_mode: 'native', tuic_heartbeat: '10s',
		  tuic_enable_zero_rtt: '0', tls: '1' } ],
	[ { type: 'hysteria2', password: 'p', up_mbps: 10, down_mbps: 20, obfs: { type: 'salamander', password: 'o' } },
		{ password: 'p', hysteria_up_mbps: '10', hysteria_down_mbps: '20', hysteria_obfs_type: 'salamander',
		  hysteria_obfs_password: 'o' } ],
	[ { type: 'wireguard', private_key: sprintf('%043d=', 1), peer_public_key: sprintf('%043d=', 2), pre_shared_key: sprintf('%043d=', 3),
		local_address: [ '192.0.2.2/32', '2001:db8::2/128' ], mtu: 1280, reserved: [ 1, 2, 3 ] },
		{ wireguard_private_key: sprintf('%043d=', 1), wireguard_peer_public_key: sprintf('%043d=', 2), wireguard_pre_shared_key: sprintf('%043d=', 3),
		  wireguard_local_address: [ '192.0.2.2/32', '2001:db8::2/128' ], wireguard_mtu: '1280',
		  wireguard_reserved: [ '1', '2', '3' ] } ],
	[ { type: 'ssh', user: 'root', private_key: 'K', private_key_passphrase: 'pp', host_key: [ 'h1', 'h2' ] },
		{ username: 'root', ssh_priv_key: 'K', ssh_priv_key_pp: 'pp', ssh_host_key: [ 'h1', 'h2' ] } ],
	[ { type: 'mieru', server_port: null, server_ports: [ '2000-3000', '1' ], transport: 'TCP', username: 'u', password: 'p',
		multiplexing: 'M' }, { port: '0', mieru_port_range: '2000-3000', mieru_protocol: 'TCP', username: 'u', password: 'p',
		mieru_multiplexing: 'M' } ],
	[ { type: 'mieru', tag: 'x udp', server_ports: [ '2000-3000' ] },
		{ label: 'x udp', port: '0', mieru_port_range: '2000-3000', mieru_protocol: 'UDP' } ],
	[ { type: 'anytls', password: 'p', tls: { enabled: true } }, { password: 'p', tls: '1' } ],
	[ { type: 'socks', version: '4a', username: 'u' }, { username: 'u', socks_version: '4' } ],
	[ { type: 'http', username: 'u', password: 'p', tls: { enabled: false } }, { username: 'u', password: 'p', tls: '0' } ]
])
	check('core ' + t[0].type, fromCore({ ...CORE, ...t[0] }, HELPER, ENV), { ...SEEN, type: t[0].type, ...t[1] });

for (let t in [
	[ { type: 'grpc', service_name: 's' }, { grpc_servicename: 's' } ],
	[ { type: 'ws', path: '/w', headers: { Host: 'h.example.com' }, max_early_data: 2048, early_data_header_name: 'E' },
		{ ws_path: '/w', ws_host: 'h.example.com', websocket_early_data: '2048', websocket_early_data_header: 'E' } ],
	[ { type: 'httpupgrade', host: 'h.example.com', path: '/u' }, { httpupgrade_host: 'h.example.com', http_path: '/u' } ],
	[ { type: 'http', host: [ 'a.example.com' ], path: '/h' }, { http_host: [ 'a.example.com' ], http_path: '/h' } ],
	[ { type: 'xhttp', mode: 'auto', path: '/x', x_padding_bytes: '1-2', sc_max_each_post_bytes: 5,
		sc_min_posts_interval_ms: 6, headers: { A: 'b' }, session_key: 'k', download: { path: '/d', host: 'd.example.com',
		server: '192.0.2.9', server_port: 444, tls: { enabled: true, server_name: 'e.example.com', alpn: [ 'h2', 'h3' ],
		utls: { enabled: true, fingerprint: 'chrome' } } } },
		{ http_path: '/x', xhttp_mode: 'auto', xhttp_padding_bytes: '1-2', xhttp_sc_max_each_post_bytes: '5',
		  xhttp_sc_min_posts_interval_ms: '6', xhttp_headers: '{ "A": "b" }', xhttp_opts: '{ "session_key": "k" }',
		  xhttp_download_path: '/d', xhttp_download_host: 'd.example.com', xhttp_download_server: '192.0.2.9',
		  xhttp_download_port: '444', xhttp_download_security: 'tls', xhttp_download_sni: 'e.example.com',
		  xhttp_download_alpn: 'h2,h3', xhttp_download_fp: 'chrome' } ]
])
	check('core transport ' + t[0].type, fromCore({ ...CORE, type: 'trojan', password: 'p', transport: t[0] }, null, ENV),
		{ ...SEEN, type: 'trojan', password: 'p', transport: t[0].type, ...t[1] });

logged = [];
check('core helper is no node, silently', [ fromCore(HELPER[ST], HELPER, ENV), length(logged) ], [ null, 0 ]);
check('core unknown type', [ fromCore({ ...CORE, type: 'tor' }, null, ENV), length(logged) ], [ null, 1 ]);
check('core detour to no companion', fromCore({ ...CORE, type: 'shadowsocks', method: 'none', detour: 'x' }, HELPER, ENV),
	{ ...SEEN, type: 'shadowsocks', shadowsocks_encrypt_method: 'none' });

/* ---- A3 ---- */

function tags(config) {
	return map(serverOutbounds(config), (o) => o.tag);
}

const OUT = map([ 'direct', 'de-1', 'de-2', 'fi-1', 'de-upstream', '', 'nl\na', 'nl-b' ], (tag) =>
	({ tag: tag, protocol: tag == 'direct' ? 'freedom' : 'vless' }));

function balanced(selector, costs, rules) {
	return { outbounds: OUT, routing: {
		rules: rules ?? [ { outboundTag: 'direct' }, { balancerTag: 'B' } ],
		balancers: [ { tag: 'A', selector: [ 'fi' ] }, { tag: 'B', selector: selector, strategy: { settings: { costs: costs } } } ]
	} };
}

/* A loopback re-enters routing with its own inbound tag when the main pool fails. */
function withReturn(inbound, main) {
	let config = balanced([ 'de' ], null, [ { balancerTag: 'A', inboundTag: inbound }, ...main ]);
	push(config.outbounds, { protocol: 'loopback', tag: 'on-failure', settings: { inboundTag: 'retry' } });
	config.routing.balancers[1].fallbackTag = 'on-failure';
	return config;
}

const ordinary = [ { network: 'tcp,udp', balancerTag: 'B' } ];
for (let t in [
	[ 'loopback rule before default', withReturn([ 'retry' ], ordinary), [ 'de-1', 'de-2' ] ],
	[ 'loopback before real inbound', withReturn('retry', [ { inboundTag: [ 'socks' ], balancerTag: 'B' } ]), [ 'de-1', 'de-2' ] ],
	[ 'loopback as the only pool', withReturn([ 'retry' ], []), [ 'fi-1' ] ],
	[ 'mixed loopback and normal inbound', withReturn([ 'retry', 'socks' ], ordinary), [ 'fi-1' ] ],
	[ 'normal inbound is not a loopback', withReturn([ 'socks' ], ordinary), [ 'fi-1' ] ],
	[ 'balancer', balanced([ 'de' ]), [ 'de-1', 'de-2' ] ],
	[ 'two selectors', balanced([ 'de-2', 'fi' ]), [ 'de-2', 'fi-1' ] ],
	[ 'first balancer named', balanced([ 'de' ], null, [ { balancerTag: 'no' }, { balancerTag: 'A' }, { balancerTag: 'B' } ]), [ 'fi-1' ] ],
	[ 'cost by prefix', balanced([ 'de' ], [ { match: 'de-1', value: 10 } ]), [ 'de-2' ] ],
	[ 'cost by regexp', balanced([ 'de' ], [ { regexp: true, match: '-[2-9]$', value: 1.5 } ]), [ 'de-1' ] ],
	[ 'cost by regexp, newline in a tag', balanced([ 'nl' ], [ { regexp: true, match: '^nl.a$', value: 2 } ]), [ 'nl\na', 'nl-b' ] ],
	[ 'cost of one stays', balanced([ 'de' ], [ { match: 'de-1', value: 1 } ]), [ 'de-1', 'de-2' ] ],
	[ 'all costly: all stay', balanced([ 'de' ], [ { match: 'de', value: 2 } ]), [ 'de-1', 'de-2' ] ],
	[ 'bad regexp', balanced([ 'de' ], [ { regexp: true, match: '([', value: 2 } ]), [ 'de-1', 'de-2' ] ],
	[ 'exploding regexp', balanced([ 'de' ], [ { regexp: true, match: '((a{1,255}){1,255}){1,255}', value: 2 } ]), [ 'de-1', 'de-2' ] ],
	[ 'empty balancer', balanced([ 'xx' ]), [ 'de-1' ] ],
	[ 'proxy', { outbounds: [ ...OUT, { tag: 'proxy', protocol: 'trojan' } ] }, [ 'proxy' ] ],
	[ 'first real', { outbounds: OUT }, [ 'de-1' ] ],
	[ 'nothing', { outbounds: [ OUT[0] ] }, [] ],
	[ 'garbage', { outbounds: 'x', routing: [ 1 ] }, [] ],
	[ 'garbage routing', { outbounds: OUT, routing: { balancers: [ null, 1, { tag: {} } ], rules: [ null, { balancerTag: [] } ] } }, [ 'de-1' ] ],
	[ 'garbage costs', balanced([ 'de', 5, null ], [ null, 1, { match: 7, value: 'x' }, { match: {}, value: 5 } ]), [ 'de-1', 'de-2' ] ]
])
	check('A3 ' + t[0], tags(t[1]), t[2]);

/* ---- A4, A5 ---- */

check('sip008', fromSip008({ remarks: 'N', server: 's.example.com', server_port: 443, method: 'aes-128-gcm',
	password: 'p', plugin: 'simple-obfs', plugin_opts: 'o' }, ENV), { ...SEEN, type: 'shadowsocks',
	shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p', shadowsocks_plugin: 'obfs-local', shadowsocks_plugin_opts: 'o' });

for (let t in [
		[ {}, false ], [ { uuid: '0\nx' }, false ], [ { address: '' }, true ], [ { address: null }, true ], [ { address: '0.0.0.0' }, true ], [ { address: '::' }, true ],
	[ { address: '127.0.0.1' }, true ], [ { address: '127.0.0.2' }, false ], [ { port: '0' }, true ], [ { port: '1' }, true ],
	[ { port: '2' }, false ], [ { type: 'mieru', port: '0' }, false ], [ { uuid: '00000000-0000-0000-0000-000000000000' }, true ],
	[ { uuid: '0' }, true ], [ { uuid: '00000000-0000-0000-0000-000000000001' }, false ], [ { uuid: '' }, false ],
	[ { type: 'urltest', address: null, port: null }, false ]
])
	check(sprintf('placeholder %J', t[0]), isPlaceholder({ type: 'vless', address: 's.example.com', port: '443', uuid: ID, ...t[0] }), t[1]);

/* ---- A6 ---- */

function body(text, env) {
	let r = readBody(text, env ?? ENV);
	return [ r.kind, map(r.nodes, (n) => n.label), r.messages ];
}

const LINKS = 'trojan://p@s.example.com:443#T1\r\n# comment\n\nvless://' + ID + '@s.example.com:443#V1\n' +
	'vless://00000000-0000-0000-0000-000000000000@s.example.com:443#Limit%20reached\n';
for (let t in [
	[ 'core', sprintf('%J', { outbounds: [ { type: 'selector', tag: 's' }, { ...CORE, type: 'trojan', password: 'p' },
		HELPER[ST], { type: 'shadowsocks', tag: 'S', method: 'none', detour: ST },
		{ type: 'trojan', tag: 'Expired', server: '0.0.0.0', server_port: 1, password: 'p' } ] }),
		[ 'core', [ 'N', 'S' ], [ 'Expired' ] ] ],
	[ 'xray', sprintf('%J', [ { remarks: 'X1', ...balanced([ 'de' ]), outbounds: [ vless() ] }, { remarks: 'X2', outbounds: [ vless() ] }, 5 ]),
		[ 'xray', [ 'X1', 'X2' ], [] ] ],
	[ 'sip008 object', '{"version":1,"servers":[{"remarks":"S1","server":"s.example.com","server_port":1080,"method":"none"},null]}',
		[ 'sip008', [ 'S1' ], [] ] ],
	[ 'sip008 array', '[{"remarks":"S1","server":"s.example.com","server_port":"1080","method":"none"}]', [ 'sip008', [ 'S1' ], [] ] ],
	[ 'links', LINKS, [ 'links', [ 'T1', 'V1' ], [ 'Limit reached' ] ] ],
	[ 'base64', b64enc(LINKS) + '\n', [ 'links', [ 'T1', 'V1' ], [ 'Limit reached' ] ] ],
	[ 'BOM', chr(0xef, 0xbb, 0xbf) + LINKS, [ 'links', [ 'T1', 'V1' ], [ 'Limit reached' ] ] ],
	[ 'JSON on a later line', 'x\n{"servers":[]}', [ 'links', [], [] ] ],
	[ 'html', ' <!doctype html><a href="trojan://p@s.example.com">', [ 'html', [], [] ] ],
	[ 'empty', ' \n ', [ 'empty', [], [] ] ],
	[ 'null', null, [ 'empty', [], [] ] ],
	[ 'number', 5, [ 'empty', [], [] ] ],
	[ 'broken JSON', '{"outbounds":[', [ 'links', [], [] ] ],
	[ 'not base64', 'hello!', [ 'links', [], [] ] ]
])
	check('body ' + t[0], body(t[1]), t[2]);

/* ---- secrets and garbage ---- */

const SECRET = 'S3cr3t-Value';
logged = [];
readBody(join('\n', [
	'nosuch://' + SECRET + '@s.example.com', 'vless://' + SECRET + '@s.example.com:99999', SECRET, SECRET + ' ' + SECRET,
	'trojan://@s.example.com?password=' + SECRET, 'vmess://' + b64enc('{"id":"' + SECRET + '"}'), 'ss://' + SECRET,
	'x' + SECRET + '/' + SECRET + '://a'
]), ENV);
readBody(sprintf('%J', { outbounds: [
	{ type: SECRET + '!', tag: 'a', password: SECRET }, { ...CORE, type: 'vless', password: SECRET },
	{ ...CORE, type: 'trojan', password: SECRET, server: 'bad ' + SECRET }, { ...CORE, type: 'trojan', password: SECRET, server_port: SECRET }
] }), ENV);
readBody(sprintf('%J', [ { remarks: 'a', outbounds: [ { tag: 'proxy', protocol: 'vless', settings: { id: SECRET, address: 'a b', port: 1 } } ] } ]), ENV);
check('secrets are not logged', [ index(join('\n', logged), SECRET), length(logged) > 10 ], [ -1, true ]);
check('a line is named by its scheme', logged[0], 'nosuch link: unknown-scheme');

/* without a name a node is called by its address, so a bad address must not become the name in the log */
logged = [];
readBody(sprintf('%J', [ { outbounds: [ { tag: 'proxy', protocol: 'vless', settings: { id: SECRET, address: 'a ' + SECRET, port: 1 } } ] } ]), ENV);
check('a bad address is not logged', [ index(join('\n', logged), SECRET), length(logged) ], [ -1, 1 ]);

logged = [];
fromCore({ ...CORE, type: 'tor\nx' }, null, ENV);
check('a name with a newline is not logged', logged[0], 'N: unsupported type ?');

logged = [];
fromCore({ ...CORE, type: 'tor', tag: "a\nb\x1b[0m\x00c\u0085d" }, null, ENV);
check('control characters of a label', logged[0], 'ab[0mcd: unsupported type tor');
check('cleanText', [ cleanText(null), cleanText({}), cleanText(' a\tb '), cleanText(5), cleanText('имя 🇫🇮') ], [ '', '', 'ab', '5', 'имя 🇫🇮' ]);

/* Every place of a good config gets every kind of rubbish. */
const RUBBISH = [ null, true, false, 0, -1, 1.5, '', 'x', "a'b\"$(id)\n", '\x00', [], {}, [ null ], [ [] ], { a: {} }, [ 'x', {} ],
	9223372036854775807, replace(sprintf('%2000s', ''), / /g, 'y') ];

function mutate(v, each, rebuild) {
	for (let bad in RUBBISH)
		each(rebuild(bad));
	if (type(v) == 'array')
		for (let i, item in v)
			mutate(item, each, (x) => rebuild([ ...slice(v, 0, i), x, ...slice(v, i + 1) ]));
	else if (type(v) == 'object')
		for (let key, item in v)
			mutate(item, each, (x) => rebuild({ ...v, [key]: x }));
}

function wellFormed(value) {
	return type(value) == 'array' ? length(value) && !length(filter(value, (x) => type(x) != 'string'))
		: type(value) == 'string' && length(value);
}

let thrown = 0, runs = 0, wrong = 0;
function survives(nodesOf, sample) {
	mutate(sample, function(v) {
		runs++;
		try {
			for (let node in nodesOf(v))
				for (let option, value in node ?? {})
					if (!wellFormed(value))
						wrong++;
		}
		catch (e) {
			if (!thrown++)
				print(e.message, ' ', e.stacktrace?.[0]?.context, sprintf(' %J\n', v));
		}
	}, (v) => v);
}

const RICH = vless({ network: 'xhttp', security: 'reality', realitySettings: { publicKey: 'k', shortId: 's' },
	tlsSettings: { alpn: [ 'h2' ] }, xhttpSettings: { path: '/', host: 'h', extra: { headers: { a: 'b' }, xmux: { maxConcurrency: 1 },
	downloadSettings: { address: 'a', xhttpSettings: { path: '/' }, tlsSettings: { alpn: [ 'h2' ] } } } } });
const HYST = { protocol: 'hysteria', settings: { address: 'a.example.com', port: 443 }, streamSettings: {
	hysteriaSettings: { auth: 'a' }, finalmask: { udp: [ { type: 'salamander', settings: { password: 'p' } } ] } } };
const TCPH = vless({ tcpSettings: { header: { type: 'http', request: { path: [ '/' ], headers: { Host: [ 'h' ] } } } } });
const WSX = vless({ network: 'ws', wsSettings: { path: '/?ed=1', headers: { Host: 'h' } } });
for (let o in [ RICH, HYST, TCPH, WSX ]) {
	survives((v) => [ fromXray(v, 'N', ENV) ], o);
	survives((v) => [ fromXray(v, v, null) ], o);
}
const CORE_RICH = { outbounds: [
	{ ...CORE, type: 'vless', uuid: ID, tls: TLS, transport: { type: 'xhttp', path: '/', headers: { a: 'b' }, download: { path: '/', tls: TLS } } },
	{ ...CORE, type: 'shadowsocks', method: 'none', detour: ST }, HELPER[ST],
	{ ...CORE, type: 'mieru', server_ports: [ '1-2' ] }, { ...CORE, type: 'wireguard', local_address: [ 'a' ], reserved: [ 1 ] },
	{ ...CORE, type: 'tuic', uuid: ID }, { ...CORE, type: 'hysteria2', obfs: { type: 'a', password: 'b' } }
] };
survives((v) => readBody(sprintf('%J', v), ENV).nodes, CORE_RICH);
survives((v) => readBody(sprintf('%J', v), ENV).nodes,
	[ { remarks: 'r', ...balanced([ 'de' ], [ { match: 'x', value: 2, regexp: true } ]), outbounds: [ { ...RICH, tag: 'de' } ] } ]);
survives((v) => readBody(sprintf('%J', v), ENV).nodes, { servers: [ { remarks: 'r', server: 'a.example.com', server_port: 2, method: 'none' } ] });
survives((v) => readBody(v, ENV).nodes, 'x');
survives((v) => (serverOutbounds(v), []), balanced([ 'de' ], [ { match: 'x', value: 2, regexp: true } ]));
for (let n = 0; n < length(LINKS); n += 7)
	survives(() => readBody(substr(LINKS, n), ENV).nodes, 'x');
check('garbage never throws', [ thrown, wrong, runs > 3000 ], [ 0, 0, true ]);

finish('test_outbound');
