#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - tests of the servers' inbounds. Copyright (C) 2026 l_limon_l */
'use strict';

import { serverInbound } from 'server_inbound';
import { ok, eq, done, inboundProblems, HOSTILE } from 'gen_lib';

const KEY = 'QGg8AFRn6qKfTB7cT3FWH1WGx3np-OKzlNuQUrqIBmI';
const UUID = '2dd61d93-75d8-4da4-ac0e-6aece7eac365';
const SECRET = 'ee000102030405060708090a0b0c0d0e0f6578616d706c652e636f6d';

/* Options of every type and block at once: none may reach a type that has not got it. */
const EVERYTHING = {
	'.name': 's', '.type': 'server', enabled: '1', label: 'x', firewall: '1', port: '443', address: '0.0.0.0',
	bind_interface: 'eth0', reuse_addr: '1', tcp_fast_open: '1', tcp_multi_path: '1', udp_fragment: '1', udp_timeout: '300', network: 'tcp',
	username: 'u', password: 'p', uuid: UUID,
	anytls_padding_scheme: [ 'stop=2', '0=30-30', '1=100-400,c,5-6' ],
	hysteria_up_mbps: '10', hysteria_down_mbps: '20', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'o',
	hysteria_auth_type: 'string', hysteria_auth_payload: 'auth', hysteria_recv_window_conn: '1', hysteria_recv_window_client: '2', hysteria_max_conn_client: '3',
	hysteria_disable_mtu_discovery: '1', hysteria_ignore_client_bandwidth: '1', hysteria_masquerade: 'https://example.com',
	mtproxy_concurrency: '8192', mtproxy_idle_timeout: '60', mtproxy_handshake_timeout: '10', domain_fronting_port: '443', domain_fronting_host: 'example.com', mtproxy_secrets: [ SECRET ],
	shadowsocks_encrypt_method: 'aes-128-gcm', shadowtls_version: '3', shadowtls_password: 'q',
	tuic_congestion_control: 'bbr', tuic_auth_timeout: '3', tuic_enable_zero_rtt: '1', tuic_heartbeat: '10',
	vless_flow: 'xtls-rprx-vision', vmess_alterid: '0',
	tls: '1', tls_sni: 'sni.example.com', tls_alpn: [ 'h2' ], tls_min_version: '1.2', tls_max_version: '1.3', tls_cipher_suites: 'TLS_AES_128_GCM_SHA256',
	tls_cert_path: '/etc/c.pem', tls_key_path: '/etc/k.pem',
	transport: 'ws', ws_path: '/p', ws_host: 'h.example.com', websocket_early_data: '2048', websocket_early_data_header: 'Sec-WebSocket-Protocol',
	http_path: '/hp', http_host: [ 'a', 'b' ], http_method: 'PUT', http_idle_timeout: '15', http_ping_timeout: '15', httpupgrade_host: 'u', grpc_servicename: 'gs',
	xhttp_mode: 'packet-up', xhttp_padding_bytes: '5-50',
	multiplex: '1', multiplex_padding: '1', multiplex_brutal: '1', multiplex_brutal_up: '100', multiplex_brutal_down: '200'
};

let log = [];

const ENV = { accepts: () => true, exists: (path) => index(path, 'missing') < 0, log: (s) => push(log, s) };

function inbound(kind, options, env) {
	log = [];
	let got = serverInbound({ ...EVERYTHING, type: kind, ...(options ?? {}) }, env ?? ENV);
	if (got)
		eq(inboundProblems(got), [], `${kind} holds together`);
	else
		ok(length(log) == 1 && index(log[0], 'server s: ') == 0, `a reason: ${sprintf('%J', log)}`);
	return got;
}

function bare(kind, options) {
	return serverInbound({ '.name': 's', type: kind, port: '443', ...options }, ENV);
}

const LISTEN = {
	listen: '0.0.0.0', listen_port: 443, bind_interface: 'eth0', reuse_addr: true, tcp_fast_open: true, tcp_multi_path: true, udp_fragment: true, udp_timeout: '300s'
};
const TLS = {
	enabled: true, server_name: 'sni.example.com', alpn: [ 'h2' ], min_version: '1.2', max_version: '1.3', cipher_suites: [ 'TLS_AES_128_GCM_SHA256' ],
	certificate_path: '/etc/c.pem', key_path: '/etc/k.pem'
};
const WS = {
	type: 'ws', path: '/p', max_early_data: 2048, early_data_header_name: 'Sec-WebSocket-Protocol', headers: { Host: 'h.example.com' }
};
const MUX = { enabled: true, padding: true, brutal: { enabled: true, up_mbps: 100, down_mbps: 200 } };
const NAME = 'cfg-s-server';

/* ---- each type with everything present ---- */

for (let kind, want in {
	anytls: { padding_scheme: [ 'stop=2', '0=30-30', '1=100-400,c,5-6' ], users: [ { name: NAME, password: 'p' } ], tls: TLS },
	http: { users: [ { username: 'u', password: 'p' } ], tls: TLS },
	mixed: { users: [ { username: 'u', password: 'p' } ], tls: TLS },
	socks: { users: [ { username: 'u', password: 'p' } ] },
	naive: { network: 'tcp', users: [ { username: 'u', password: 'p' } ], tls: TLS },
	hysteria: {
		up_mbps: 10, down_mbps: 20, obfs: 'o', recv_window_conn: 1, recv_window_client: 2, max_conn_client: 3, disable_mtu_discovery: true,
		users: [ { name: NAME, auth_str: 'auth' } ], tls: TLS
	},
	hysteria2: {
		up_mbps: 10, down_mbps: 20, ignore_client_bandwidth: true, masquerade: 'https://example.com', users: [ { name: NAME, password: 'p' } ], tls: TLS,
		obfs: { type: 'salamander', password: 'o' }
	},
	mtproxy: {
		concurrency: 8192, domain_fronting_port: 443, domain_fronting_host: 'example.com', idle_timeout: '60s', handshake_timeout: '10s',
		users: [ { name: 'user1', secret: SECRET } ]
	},
	shadowsocks: { network: 'tcp', multiplex: MUX, method: 'aes-128-gcm', password: 'p' },
	shadowtls: { version: 3, users: [ { name: NAME, password: 'q' } ], handshake: { server: 'sni.example.com', server_port: 443 } },
	trojan: { users: [ { name: NAME, password: 'p' } ], transport: WS, tls: TLS, multiplex: MUX },
	tuic: {
		congestion_control: 'bbr', auth_timeout: '3s', zero_rtt_handshake: true, heartbeat: '10s', users: [ { name: NAME, uuid: UUID, password: 'p' } ], tls: TLS
	},
	vless: { users: [ { name: NAME, uuid: UUID, flow: 'xtls-rprx-vision' } ], transport: WS, tls: TLS, multiplex: MUX },
	vmess: { users: [ { name: NAME, uuid: UUID, alterId: 0 } ], transport: WS, tls: TLS, multiplex: MUX }
})
	eq(inbound(kind), { type: kind, tag: 'cfg-s-in', ...LISTEN, ...want }, kind);

for (let kind in [ 'wireguard', 'direct', 'tun', '', null, [], 'urltest', 'proto' ])
	eq(inbound(kind), null, `no type ${kind}`);
eq(serverInbound(null, null), null, 'nothing');
eq(serverInbound('x', { log: 1 }), null, 'no section');

/* ---- listening ---- */

eq(bare('socks', {}), { type: 'socks', tag: 'cfg-s-in', listen: '::', listen_port: 443 }, 'defaults');
eq(inbound('socks', { address: '[::1]' }).listen, '::1', 'an address in brackets');
for (let options in [ { port: null }, { port: '0' }, { port: '65536' }, { port: 'x' }, { address: 'example.com' }, { address: '1.2.3' } ])
	eq(inbound('socks', options), null, `cannot listen: ${sprintf('%J', options)}`);
eq(inbound('socks', { network: 'tcp' }).network, null, 'network only where the type has it');
eq(inbound('shadowsocks', { network: 'x' }).network, null, 'a network that is none');

/* ---- users ---- */

for (let kind in [ 'http', 'mixed', 'socks' ])
	eq(inbound(kind, { username: '' }).users, null, `${kind} without a username is open`);
eq(inbound('http', { password: null }).users, [ { username: 'u' } ], 'a user without a password');
eq(inbound('naive', { username: null }), null, 'naive needs a user');
eq(inbound('naive', { tls: '0', network: null }), null, 'naive over QUIC needs TLS');
ok(inbound('naive', { tls: '0' }), 'naive over TCP does not');
for (let kind in [ 'anytls', 'trojan', 'hysteria2', 'shadowsocks' ])
	eq(inbound(kind, { password: 'nil' }), null, `${kind} needs a password`);
for (let kind in [ 'vless', 'vmess', 'tuic' ])
	eq(inbound(kind, { uuid: null }), null, `${kind} needs a uuid`);
eq(inbound('tuic', { uuid: 'x' }), null, 'a uuid that is none');
eq(inbound('hysteria', { hysteria_auth_type: 'base64', hysteria_auth_payload: 'YQ==' }).users, [ { name: NAME, auth: 'YQ==' } ], 'hysteria base64');
eq(inbound('hysteria', { hysteria_auth_type: 'base64' }).users, [ { name: NAME, auth: 'auth' } ], 'text that happens to be base64');
eq(inbound('hysteria', { hysteria_auth_type: 'base64', hysteria_auth_payload: '!' }), null, 'hysteria: not base64');
eq(inbound('vless', { vless_flow: 'x' }).users[0].flow, null, 'a flow that is none');
eq(inbound('anytls', { anytls_padding_scheme: [ '0=1-2' ] }).padding_scheme, null, 'a padding scheme without stop');
eq(inbound('anytls', { anytls_padding_scheme: 'stop=1\n0=x' }).padding_scheme, null, 'a broken padding scheme');
eq(inbound('anytls', { anytls_padding_scheme: 'stop=1\n 0=1-2 \n' }).padding_scheme, [ 'stop=1', '0=1-2' ], 'a padding scheme as a text');
eq(inbound('hysteria2', { hysteria_obfs_type: 'x' }), null, 'an unknown obfs');
eq(inbound('hysteria2', { hysteria_obfs_password: null }), null, 'obfs without a password');
eq(inbound('hysteria2', { hysteria_obfs_type: null }).obfs, null, 'no obfs');
for (let v, want in { 'file:///srv/www': true, 'http://a.b': true, 'file:///a/../b': false, 'file://a': false, 'ftp://x': false, '/srv': false, 'https://a b': false })
	eq(inbound('hysteria2', { hysteria_masquerade: v }).masquerade, want ? v : null, `masquerade ${v}`);

/* ---- shadowsocks, shadowtls, mtproxy ---- */

eq(inbound('shadowsocks', { shadowsocks_encrypt_method: 'none', password: null }).password, null, 'none needs no password');
eq(inbound('shadowsocks', { shadowsocks_encrypt_method: 'rc4-md5' }), null, 'a method servers do not have');
eq(inbound('shadowsocks', { shadowsocks_encrypt_method: '2022-blake3-aes-128-gcm' }), null, '2022: a password that is no key');
eq(inbound('shadowsocks', { shadowsocks_encrypt_method: '2022-blake3-aes-128-gcm', password: 'AAAAAAAAAAAAAAAAAAAAAA==' }).method, '2022-blake3-aes-128-gcm', '2022');
eq(inbound('shadowsocks', { shadowsocks_encrypt_method: '2022-blake3-aes-256-gcm', password: 'AAAAAAAAAAAAAAAAAAAAAA==' }), null, '2022: a short key');
eq(inbound('shadowtls', { shadowtls_version: '2' }).password, 'q', 'shadowtls 2');
eq(inbound('shadowtls', { shadowtls_version: '1' }).users, null, 'shadowtls 1');
eq(inbound('shadowtls', { shadowtls_password: null, password: null }), null, 'shadowtls without a password');
eq(inbound('shadowtls', { tls_sni: null }), null, 'shadowtls without a handshake');
eq(inbound('mtproxy', { mtproxy_secrets: [ 'bad', SECRET, '7gABAgMEBQYHCAkKCwwNDg9leGFtcGxlLmNvbQ' ] }).users,
	[ { name: 'user2', secret: SECRET }, { name: 'user3', secret: '7gABAgMEBQYHCAkKCwwNDg9leGFtcGxlLmNvbQ' } ], 'secrets keep their numbers');
eq(inbound('mtproxy', { mtproxy_secrets: SECRET }).users, [ { name: 'user1', secret: SECRET } ], 'one secret as a string');
for (let v in [ null, [], 'dd000102030405060708090a0b0c0d0e0f', 'ee000102030405060708090a0b0c0d0e0f', '00' + SECRET ]) {
	log = [];
	eq(serverInbound({ ...EVERYTHING, type: 'mtproxy', mtproxy_secrets: v }, ENV), null, `no secret ${v}`);
}
eq(inbound('mtproxy', {}, { ...ENV, accepts: () => false }), null, 'a core without MTProxy');
eq(inbound('mtproxy', {}, { log: ENV.log }), null, 'nobody to ask');

/* ---- TLS ---- */

for (let kind in [ 'hysteria', 'hysteria2', 'tuic' ])
	eq(inbound(kind, { tls: '0' }), null, `${kind} needs TLS`);
eq(inbound('trojan', { tls: '0' }).tls, null, 'trojan without TLS');
for (let options in [ { tls_cert_path: null }, { tls_key_path: null }, { tls_cert_path: '/missing' }, { tls_key_path: '../k' }, { tls_cert_path: '/etc/../x' }, { tls_cert_path: 'c.pem' } ])
	eq(inbound('trojan', options), null, `no certificate: ${sprintf('%J', options)}`);
eq(inbound('trojan', {}, { accepts: () => true, log: ENV.log }).tls.key_path, '/etc/k.pem', 'without exists() a path is believed');

let acme = { tls_acme: '1', tls_acme_domain: 'example.com', tls_cert_path: null, tls_key_path: null };
eq(inbound('trojan', {
	...acme, tls_acme_dsn: 'd', tls_acme_email: 'e@x', tls_acme_provider: 'zerossl', tls_acme_dhc: '1', tls_acme_dtac: '1', tls_acme_ahp: '80', tls_acme_atp: '444',
	tls_acme_external_account: '1', tls_acme_ea_keyid: 'k', tls_acme_ea_mackey: 'm', tls_dns01_challenge: '1', tls_dns01_provider: 'alidns', tls_dns01_ali_akid: 'i', tls_dns01_ali_aksec: 's', tls_dns01_ali_rid: 'r', tls_dns01_cf_api_token: 't'
}).tls.acme, {
	data_directory: '/etc/limcore/certs', domain: [ 'example.com' ], default_server_name: 'd', email: 'e@x', provider: 'zerossl', disable_http_challenge: true,
	disable_tls_alpn_challenge: true, alternative_http_port: 80, alternative_tls_port: 444, external_account: { key_id: 'k', mac_key: 'm' },
	dns01_challenge: { provider: 'alidns', access_key_id: 'i', access_key_secret: 's', region_id: 'r' }
}, 'ACME');
eq(inbound('trojan', { ...acme, tls_dns01_challenge: '1', tls_dns01_provider: 'cloudflare', tls_dns01_cf_api_token: 't' }).tls.acme.dns01_challenge, { provider: 'cloudflare', api_token: 't' }, 'Cloudflare');
eq(inbound('trojan', { ...acme, tls_dns01_provider: 'cloudflare', tls_dns01_cf_api_token: 't', tls_acme_ea_keyid: 'k', tls_acme_ea_mackey: 'm' }).tls.acme, { data_directory: '/etc/limcore/certs', domain: [ 'example.com' ] }, 'both switches off');
eq(inbound('trojan', { ...acme, tls_dns01_challenge: '1', tls_dns01_provider: 'x', tls_acme_provider: 'x' }).tls.acme, { data_directory: '/etc/limcore/certs', domain: [ 'example.com' ] }, 'providers that are none');
eq(inbound('trojan', { ...acme, tls_acme_domain: null }), null, 'ACME without a domain');
eq(inbound('trojan', acme, { ...ENV, accepts: (name) => name != 'acme' }), null, 'a core without ACME');

let ech = [ '-----BEGIN ECH KEYS-----', 'AAIBAgADAQID', '-----END ECH KEYS-----' ];
eq(inbound('trojan', { tls_ech_key: ech }).tls.ech, { enabled: true, key: ech }, 'ECH');
eq(inbound('trojan', { tls_ech_key: join('\n', ech) }).tls.ech.key, ech, 'ECH as a text');
eq(inbound('trojan', { tls_ech: '0', tls_ech_key: ech }).tls.ech, null, 'ECH off');
for (let v in [ [ ech[0], 'AAIBAgADAQI=', ech[2] ], [ ech[0], 'x', ech[2] ], 'x', ech[0], [ ech[0], ech[2] ] ])
	eq(inbound('trojan', { tls_ech_key: v }).tls.ech, null, 'a broken ECH key');

let reality = { tls_reality: '1', tls_reality_private_key: KEY, tls_reality_short_id: [ '0123', 'ab' ], tls_reality_max_time_difference: '60', tls_reality_server_addr: 'www.example.com', tls_reality_server_port: '443', tls_ech_key: ech };
eq(inbound('vless', reality).tls.reality, {
	enabled: true, private_key: KEY, short_id: [ '0123', 'ab' ], max_time_difference: '60s', handshake: { server: 'www.example.com', server_port: 443 }
}, 'REALITY');
eq([ inbound('vless', reality).tls.certificate_path, inbound('vless', reality).tls.ech ], [ null, null ], 'REALITY has no certificate and no ECH');
eq(inbound('vless', { ...reality, tls_reality_private_key: 'QGg8AFRn6qKfTB7cT3FWH1WGx3np+OKzlNuQUrqIBmI=' }).tls.reality.private_key, KEY, 'REALITY: a key in plain base64');
for (let options in [ { tls_reality_private_key: 'x' }, { tls_reality_private_key: null }, { tls_reality_short_id: '012' }, { tls_reality_server_addr: null }, { tls_reality_server_port: null } ])
	eq(inbound('vless', { ...reality, ...options }), null, `REALITY: ${sprintf('%J', options)}`);

/* ---- transports and multiplex ---- */

for (let kind, want in {
	http: { type: 'http', host: [ 'a', 'b' ], path: '/hp', method: 'PUT', idle_timeout: '15s', ping_timeout: '15s' },
	ws: WS, grpc: { type: 'grpc', service_name: 'gs', idle_timeout: '15s', ping_timeout: '15s' },
	httpupgrade: { type: 'httpupgrade', host: 'u', path: '/hp' }, quic: { type: 'quic' },
	xhttp: { type: 'xhttp', mode: 'packet-up', host: 'a', path: '/hp', x_padding_bytes: '5-50' }
})
	eq(inbound('vless', { transport: kind }).transport, want, `transport ${kind}`);
eq(inbound('vless', { transport: 'httpupgrade', httpupgrade_host: null }).transport.host, 'a', 'httpupgrade: the first host');
for (let v in [ '0', '0-0', '9-1', 'x', null ])
	eq(inbound('vless', { transport: 'xhttp', xhttp_padding_bytes: v, xhttp_mode: 'x' }).transport, { type: 'xhttp', mode: 'auto', host: 'a', path: '/hp', x_padding_bytes: '100-1000' }, `xhttp padding ${v}`);
eq(inbound('vless', { transport: 'kcp' }), null, 'an unknown transport');
eq(inbound('vless', { transport: 'quic', tls: '0' }), null, 'quic needs TLS');
eq(inbound('vless', { transport: 'nil' }).transport, null, 'no transport');
eq(inbound('vless', { multiplex_brutal_up: null }).multiplex, { enabled: true, padding: true }, 'brutal needs both speeds');
eq(inbound('vless', { multiplex: '0' }).multiplex, null, 'no multiplex');
eq(inbound('trojan', { ws_path: '/%zz\n' }).transport.path, '/%25zz%0A', 'a path the core takes');

/* ---- hostile values ---- */

let broken = 0, made = 0;
const MORE = { ...acme, ...reality };
for (let kind in [ 'anytls', 'http', 'hysteria', 'hysteria2', 'mixed', 'mtproxy', 'naive', 'shadowsocks', 'shadowtls', 'socks', 'trojan', 'tuic', 'vless', 'vmess' ])
	for (let extra in kind == 'vless' ? [ {}, acme, reality, { transport: 'xhttp' }, { transport: 'grpc' }, { transport: 'http' }, { transport: 'httpupgrade' } ] : [ {} ])
		for (let option in [ ...keys({ ...EVERYTHING, ...MORE }), 'type' ])
			for (let value in HOSTILE) {
				try {
					let got = serverInbound({ ...EVERYTHING, type: kind, ...extra, [option]: value }, { accepts: () => true });
					let problems = got ? inboundProblems(got) : [];
					made += got ? 1 : 0;
					if (!length(problems))
						continue;
					if (++broken < 20)
						printf('  %s.%s = %.80J: %J\n', kind, option, value, slice(problems, 0, 3));
				}
				catch (e) {
					if (++broken < 20)
						printf('  %s.%s = %.80J: %s\n', kind, option, value, e.message);
				}
			}
ok(made > 10000, `${made} hostile inbounds`);
eq(broken, 0, 'hostile values');

done();
