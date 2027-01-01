/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/* LimCore - server JSON (Xray, sing-box, SIP008) and subscription bodies to node options. */
'use strict';

import { parseLink, decodeBase64, vlessEncryption, xhttpOptionsFromCore, applyXhttpExtra } from 'link';
import { amneziaOptions, isWgConf, parseConf, peerOptions, wgKey } from './wgconf.uc';

/* ---- values: every reader takes whatever the JSON holds ---- */

/*
 * Whether all of s matches. ^, $, . and [^x] treat newlines differently between ucode versions, with and
 * without the s flag, so a text with a newline is refused before it meets them.
 */
export function whole(s, re) {
	return index(s, '\n') < 0 && !!match(s, re);
};

/* A scalar as a non-empty string, or null. */
function text(v) {
	let t = type(v);
	/* a NUL would end the value in uci */
	if (t == 'string')
		return length(v) && index(v, '\x00') < 0 ? v : null;
	return (t == 'int' || t == 'double' || t == 'bool') ? '' + v : null;
}

function obj(v) {
	return type(v) == 'object' ? v : {};
}

function arr(v) {
	return type(v) == 'array' ? v : [];
}

/* A comma list or an array, without empty items. */
function list(v) {
	let items = type(v) == 'array' ? map(v, (item) => text(item)) : split(text(v) ?? '', ',');
	return filter(map(items, (item) => trim(item ?? '')), (item) => length(item) > 0);
}

/* A scalar, or the first item of a list. */
function single(v) {
	return type(v) == 'array' ? text(v[0]) : text(v);
}

function on(v) {
	return v === true || v === 1 || v === '1' || v === 'true';
}

function only(v) {
	return on(v) ? '1' : null;
}

function jsonText(v) {
	return length(obj(v)) ? sprintf('%J', v) : null;
}

function readJson(s) {
	try {
		return json(s);
	}
	catch (e) {
		return null;
	}
}

function compact(node) {
	let out = {};
	for (let key, v in node)
		if (v != null && v !== '' && !(type(v) == 'array' && !length(v)))
			out[key] = v;
	return out;
}

/* Text without control characters, C1 in UTF-8 included. */
export function cleanText(s) {
	s = type(s) == 'string' ? s : text(s) ?? '';
	let out = [], n = length(s);
	for (let i = 0; i < n; i++) {
		let c = ord(s, i);
		if (c == 0xc2 && i + 1 < n && ord(s, i + 1) >= 0x80 && ord(s, i + 1) <= 0x9f)
			i++;
		else if (c >= 0x20 && c != 0x7f)
			push(out, chr(c));
	}
	return trim(join('', out));
};

function has(env, feature) {
	return !!obj(env?.features)[feature];
}

function report(env, label, reason) {
	if (type(env?.log) == 'function')
		env.log(sprintf('%s: %s', substr(cleanText(label) || '?', 0, 120), reason));
	return null;
}

/* A protocol or type name as it may appear in the log. */
function nameForLog(v) {
	let s = text(v) ?? '';
	return whole(s, /^[A-Za-z0-9_.-]{1,24}$/) ? s : '?';
}

/* ---- nodes ---- */

const NOWHERE = [ '0.0.0.0', '::', '127.0.0.1' ];

export function isPlaceholder(node) {
	if (type(node) != 'object')
		return true;
	if (node.type == 'urltest')
		return false;
	let address = text(node.address), uuid = text(node.uuid);
	return address == null || (address in NOWHERE) ||
		(node.type != 'mieru' && int(text(node.port) ?? '0') <= 1) ||
		(uuid != null && whole(uuid, /^[0-]+$/));
};

const REQUIRED = {
	vless: 'uuid', vmess: 'uuid', tuic: 'uuid', trojan: 'password', shadowsocks: 'shadowsocks_encrypt_method'
};

function validHost(env, host) {
	return env?.validate ? env.validate('host', host) : !match(host, /[[:space:]\/]/);
}

function validPort(port) {
	return port != null && whole(port, /^[0-9]{1,5}$/) && int(port) <= 65535;
}

/* The checked node, or null. A placeholder passes: its name is a message for the user. */
function finish(node, label, env) {
	let host = text(node.address), port = text(node.port);
	if (host && substr(host, 0, 1) == '[' && substr(host, -1) == ']')
		host = substr(host, 1, length(host) - 2);
	label = cleanText(label);

	/* without a name, the log gets the type: what stands for the address may be anything */
	let named = label || node.type;
	if (host != null && !validHost(env, host))
		return report(env, named, 'bad host');
	if (!validPort(port))
		return report(env, named, 'bad port');
	if (!length(label))
		label = sprintf(index(host ?? '', ':') < 0 ? '%s:%s' : '[%s]:%s', host ?? '', port);

	node = compact({ ...node, label: label, address: host, port: port });
	let required = REQUIRED[node.type];
	if (required && node[required] == null && !isPlaceholder(node))
		return report(env, named, 'no ' + required);
	return node;
}

/* LimCore/Xray settings, sing-box endpoints and legacy WireGuard outbounds. */
const WG_TYPES = [ 'wireguard', 'amneziawg', 'awg' ];

function wireguardJson(settings, kind, label, env, xray) {
	let awg = amneziaOptions(obj(settings.amnezia ?? settings));
	if (awg.error || ((kind != 'wireguard' || settings.amnezia != null) && !length(awg.options)))
		return report(env, label, 'invalid AmneziaWG options');
	let key = wgKey(settings.secretKey ?? settings.private_key), peers = [];
	if (!key)
		return report(env, label, 'missing or invalid WireGuard key');
	for (let raw in settings.peers ?? [ {} ]) {
		let peer = obj(raw), address = text(peer.address ?? settings.server), port = text(peer.port ?? settings.server_port);
		let fields = peerOptions({
			endpoint: xray ? text(peer.endpoint) : (address && port ? address + ':' + port : null),
			publickey: text(peer.publicKey ?? peer.public_key ?? settings.peer_public_key),
			presharedkey: text(peer.preSharedKey ?? peer.pre_shared_key ?? settings.pre_shared_key),
			allowedips: list(peer.allowedIPs ?? peer.allowed_ips ?? settings.allowed_ips),
			persistentkeepalive: text(peer.keepAlive ?? peer.persistentKeepalive ?? peer.persistent_keepalive_interval ??
				settings.persistent_keepalive_interval)
		});
		if (fields.error)
			return report(env, label, fields.error);
		let reserved = list(peer.reserved ?? settings.reserved);
		if (length(reserved))
			fields.wireguard_reserved = reserved;
		push(peers, fields);
	}
	if (!length(peers))
		return report(env, label, 'missing WireGuard peer');
	return finish({
		type: awg.marked ? 'amneziawg' : 'wireguard',
		...peers[0],
		wireguard_extra_peers: map(slice(peers, 1), (p) => sprintf('%J', p)),
		wireguard_private_key: key,
		wireguard_local_address: list(settings.address ?? settings.local_address),
		wireguard_mtu: text(settings.mtu),
		...awg.options
	}, label, env);
}

/* ---- Xray outbounds ---- */

function xrayTls(stream, env) {
	let tls = obj(stream.tlsSettings), reality = obj(stream.realitySettings), security = text(stream.security);
	let node = {
		tls: (security in [ 'tls', 'xtls', 'reality' ]) ? '1' : '0',
		tls_sni: text(tls.serverName) ?? text(reality.serverName),
		tls_insecure: only(tls.allowInsecure) ?? only(reality.allowInsecure),
		tls_alpn: list(tls.alpn),
		tls_utls: has(env, 'with_utls') ? text(tls.fingerprint) ?? text(reality.fingerprint) : null
	};
	if (security == 'reality') {
		node.tls_reality = '1';
		node.tls_reality_public_key = text(reality.publicKey) ?? text(reality.password);
		node.tls_reality_short_id = text(reality.shortId);
	}
	return node;
}

function hostHeader(settings) {
	let headers = obj(settings.headers);
	return single(headers.Host) ?? single(headers.host);
}

function wsPath(path) {
	path = text(path) ?? '';
	let i = rindex(path, '?ed='), early = i < 0 ? '' : substr(path, i + 4);
	if (!whole(early, /^[0-9]+$/))
		return { ws_path: path };
	return {
		ws_path: substr(path, 0, i),
		websocket_early_data: early,
		websocket_early_data_header: 'Sec-WebSocket-Protocol'
	};
}

const XRAY_NETWORKS = { raw: 'tcp', h2: 'http', splithttp: 'xhttp' };

const XRAY_TRANSPORTS = {
	tcp: function(stream) {
		let header = obj(obj(stream.tcpSettings ?? stream.rawSettings).header);
		if (header.type != 'http')
			return {};
		let request = obj(header.request);
		return {
			transport: 'http',
			http_host: list(obj(request.headers).Host),
			http_path: single(request.path)
		};
	},

	ws: function(stream) {
		let s = obj(stream.wsSettings);
		return { transport: 'ws', ws_host: hostHeader(s) ?? text(s.host), ...wsPath(s.path) };
	},

	grpc: (stream) => ({ transport: 'grpc', grpc_servicename: text(obj(stream.grpcSettings).serviceName) }),

	httpupgrade: function(stream) {
		let s = obj(stream.httpupgradeSettings);
		return { transport: 'httpupgrade', httpupgrade_host: text(s.host) ?? hostHeader(s), http_path: text(s.path) };
	},

	http: function(stream) {
		let s = obj(stream.httpSettings);
		return { transport: 'http', http_host: list(s.host), http_path: text(s.path) };
	},

	xhttp: function(stream) {
		let s = obj(stream.xhttpSettings ?? stream.splithttpSettings), extra = s.extra;
		return applyXhttpExtra({
			transport: 'xhttp',
			http_host: text(s.host),
			http_path: text(s.path),
			xhttp_mode: text(s.mode)
		}, type(extra) == 'string' ? readJson(extra) : extra);
	}
};

function xrayHysteria(server, stream, env) {
	let h = obj(stream.hysteriaSettings), auth = text(h.auth);
	let version = text(server.version) ?? text(h.version) ?? '2';
	if (!has(env, 'with_quic'))
		return { error: 'the core has no QUIC' };
	if (!(version in [ '1', '2' ]))
		return { error: 'unsupported hysteria version' };

	let tls = { ...xrayTls(stream, env), tls: '1' };
	if (version == '1')
		return {
			...tls, type: 'hysteria', hysteria_protocol: 'udp',
			hysteria_auth_type: auth && 'string', hysteria_auth_payload: auth
		};
	let obfs = obj(h.obfs);
	if (text(obfs.type) == null)
		for (let mask in arr(obj(stream.finalmask).udp))
			if (obj(mask).type == 'salamander') {
				obfs = { type: 'salamander', password: obj(mask.settings).password };
				break;
			}
	return {
		...tls, type: 'hysteria2', password: auth,
		hysteria_obfs_type: text(obfs.type), hysteria_obfs_password: text(obfs.password)
	};
}

/* (server, user, settings) to the protocol's own options */
const XRAY_PROTOCOLS = {
	vless: (server, user, settings) => ({
		uuid: text(user.id),
		vless_flow: text(user.flow),
		vless_encryption: vlessEncryption(text(user.encryption) ?? text(settings.encryption))
	}),
	vmess: (server, user) => ({
		uuid: text(user.id),
		vmess_alterid: text(user.alterId),
		vmess_encrypt: text(user.security) ?? 'auto',
		vmess_global_padding: '1'
	}),
	trojan: (server) => ({ password: text(server.password) }),
	shadowsocks: (server) => ({ shadowsocks_encrypt_method: text(server.method), password: text(server.password) }),
	socks: (server, user) => ({ username: text(user.user), password: text(user.pass), socks_version: '5' }),
	http: (server, user) => ({ username: text(user.user), password: text(user.pass) })
};

const STREAMED = [ 'vless', 'vmess', 'trojan' ];

function readXray(outbound, label, env) {
	let protocol = text(outbound.protocol), settings = obj(outbound.settings), stream = obj(outbound.streamSettings);
	let server = obj(arr(settings.vnext)[0] ?? arr(settings.servers)[0] ?? settings);
	let target = { address: text(server.address), port: text(server.port) };

	if (protocol in WG_TYPES)
		return wireguardJson(settings, protocol, label, env, true);
	if (protocol == 'hysteria') {
		let node = xrayHysteria(server, stream, env);
		return node.error ? report(env, label, node.error) : finish({ ...node, ...target }, label, env);
	}
	if (!XRAY_PROTOCOLS[protocol])
		return report(env, label, 'unsupported protocol ' + nameForLog(protocol));

	let network = text(stream.network) ?? 'tcp', tls = xrayTls(stream, env);
	network = XRAY_NETWORKS[network] ?? network;
	if (!XRAY_TRANSPORTS[network] || (network != 'tcp' && !(protocol in STREAMED)))
		return report(env, label, 'unsupported transport ' + nameForLog(network));
	/* the core has no TLS there: it would dial the server in plain */
	if (tls.tls == '1' && (protocol in [ 'shadowsocks', 'socks' ]))
		return report(env, label, 'unsupported TLS over ' + protocol);

	return finish({
		type: protocol, ...target, ...tls,
		...((protocol in STREAMED) ? XRAY_TRANSPORTS[network](stream) : {}),
		...XRAY_PROTOCOLS[protocol](server, obj(arr(server.users)[0] ?? server), settings)
	}, label, env);
}

export function fromXray(outbound, label, env) {
	try {
		return readXray(obj(outbound), label, env);
	}
	catch (e) {
		return report(env, label, 'malformed');
	}
};

/* ---- one server of an Xray config ---- */

const HELPERS = [ 'freedom', 'blackhole', 'dns', 'loopback' ];

/* Nested {n,m} make regcomp of musl expand without bound. */
function compilePattern(s) {
	if (length(s) > 200 || length(split(s, '{')) > 2)
		return null;
	try {
		return regexp(s);
	}
	catch (e) {
		return null;
	}
}

function startsWith(s, prefix) {
	return substr(s, 0, length(prefix)) == prefix;
}

/* One function per cost over 1: whether it names the tag. */
function costTests(balancer) {
	let tests = [];
	for (let cost in arr(obj(obj(balancer.strategy).settings).costs)) {
		cost = obj(cost);
		let pattern = text(cost.match), value = +(text(cost.value) ?? 0);
		if (pattern == null || !(value > 1))
			continue;
		if (!on(cost.regexp)) {
			push(tests, (tag) => startsWith(tag, pattern));
			continue;
		}
		let re = compilePattern(pattern);
		if (re)
			push(tests, (tag) => whole(tag, re));
	}
	return tests;
}

function balancerMembers(config, outbounds) {
	let routing = obj(config.routing), balancers = {};
	for (let b in arr(routing.balancers)) {
		let tag = text(obj(b).tag);
		if (tag != null)
			balancers[tag] ??= b;
	}
	/* Xray may send a failed pool back through a loopback outbound. Its rule
	 * often comes first, but only handles traffic returning from that outbound.
	 * Keep it as a last resort when no ordinary rule has usable members. */
	let returns = {}, backup = [];
	for (let out in arr(config.outbounds)) {
		if (obj(out).protocol != 'loopback')
			continue;
		let tag = text(obj(out.settings).inboundTag);
		if (tag != null)
			returns[tag] = true;
	}
	for (let rule in arr(routing.rules)) {
		let balancer = balancers[text(obj(rule).balancerTag) ?? ''];
		if (!balancer)
			continue;
		let selectors = filter(arr(balancer.selector), (s) => type(s) == 'string');
		let members = filter(outbounds, (o) => length(filter(selectors, (s) => startsWith(o.tag, s))) > 0);
		if (!length(members))
			continue;
		let inbound = list(rule.inboundTag);
		let loop = length(inbound) && !length(filter(inbound, (tag) => !returns[tag]));
		if (loop && length(backup))
			continue;
		let tests = costTests(balancer);
		let cheap = filter(members, (o) => !length(filter(tests, (test) => test(o.tag))));
		let selected = length(cheap) ? cheap : members;
		if (!loop)
			return selected;
		backup = selected;
	}
	return backup;
}

export function serverOutbounds(config) {
	try {
		config = obj(config);
		let real = filter(arr(config.outbounds), (o) => type(o) == 'object' && text(o.protocol) != null && !(o.protocol in HELPERS) &&
			((type(o.tag) == 'string' && length(o.tag) > 0 && index(o.tag, 'upstream') < 0) || (o.tag == null && o.protocol in WG_TYPES)));
		let members = balancerMembers(config, real);
		if (length(members))
			return members;
		let proxy = filter(real, (o) => o.tag == 'proxy');
		return slice(length(proxy) ? proxy : real, 0, 1);
	}
	catch (e) {
		return [];
	}
};

/* ---- core (sing-box) outbounds ---- */

const HIDDEN = '§hide§';

function coreTls(tls, env) {
	if (type(tls) != 'object')
		return {};
	let reality = obj(tls.reality), utls = obj(tls.utls), withReality = on(reality.enabled);
	return {
		tls: on(tls.enabled) ? '1' : '0',
		tls_sni: text(tls.server_name),
		tls_insecure: only(tls.insecure),
		tls_alpn: list(tls.alpn),
		tls_reality: only(withReality),
		tls_reality_public_key: withReality ? text(reality.public_key) : null,
		tls_reality_short_id: withReality ? text(reality.short_id) : null,
		tls_utls: on(utls.enabled) && has(env, 'with_utls') ? text(utls.fingerprint) : null
	};
}

function coreDownload(d) {
	if (type(d) != 'object')
		return {};
	let tls = obj(d.tls), node = {
		xhttp_download_path: text(d.path),
		xhttp_download_host: text(d.host),
		xhttp_download_server: text(d.server) ?? text(d.address),
		xhttp_download_port: text(d.server_port) ?? text(d.port)
	};
	return !on(tls.enabled) ? node : {
		...node,
		xhttp_download_security: 'tls',
		xhttp_download_sni: text(tls.server_name),
		xhttp_download_alpn: join(',', list(tls.alpn)),
		xhttp_download_fp: text(obj(tls.utls).fingerprint)
	};
}

const CORE_TRANSPORTS = {
	grpc: (t) => ({ grpc_servicename: text(t.service_name) }),
	ws: function(t) {
		let early = text(t.max_early_data);
		return {
			ws_host: hostHeader(t),
			ws_path: text(t.path),
			websocket_early_data: early == '0' ? null : early,
			websocket_early_data_header: text(t.early_data_header_name)
		};
	},
	httpupgrade: (t) => ({ httpupgrade_host: text(t.host), http_path: text(t.path) }),
	http: (t) => ({ http_host: list(t.host), http_path: text(t.path) }),
	xhttp: (t) => ({
		http_host: text(t.host),
		http_path: text(t.path),
		xhttp_mode: text(t.mode),
		xhttp_padding_bytes: text(t.x_padding_bytes),
		xhttp_sc_max_each_post_bytes: text(t.sc_max_each_post_bytes),
		xhttp_sc_min_posts_interval_ms: text(t.sc_min_posts_interval_ms),
		xhttp_headers: jsonText(t.headers),
		xhttp_opts: xhttpOptionsFromCore(t),
		...coreDownload(t.download)
	})
};

/* The TLS here belongs to ShadowTLS; Shadowsocks itself has none. */
function shadowtlsFields(companion, env) {
	let tls = coreTls(companion.tls, env);
	delete tls.tls;
	return {
		...tls,
		address: text(companion.server),
		port: text(companion.server_port),
		shadowtls_enabled: '1',
		shadowtls_password: text(companion.password),
		shadowtls_version: text(companion.version) ?? '3'
	};
}

function ssPlugin(name) {
	name = text(name);
	return name == 'simple-obfs' ? 'obfs-local' : name;
}

/* (outbound, companions, env) to the type's own options */
const CORE_TYPES = {
	vless: (o) => ({
		uuid: text(o.uuid),
		vless_flow: text(o.flow),
		vless_encryption: vlessEncryption(text(o.encryption)),
		packet_encoding: text(o.packet_encoding)
	}),
	vmess: (o) => ({
		uuid: text(o.uuid), vmess_alterid: text(o.alter_id), vmess_encrypt: text(o.security)
	}),
	trojan: () => ({}),
	shadowsocks: function(o, companions, env) {
		let companion = obj(obj(companions)[text(o.detour) ?? '']);
		return {
			shadowsocks_encrypt_method: text(o.method),
			shadowsocks_plugin: ssPlugin(o.plugin),
			shadowsocks_plugin_opts: text(o.plugin_opts),
			...(companion.type == 'shadowtls' ? shadowtlsFields(companion, env) : {})
		};
	},
	naive: (o) => ({ naive_quic: only(o.quic), naive_extra_headers: jsonText(o.extra_headers) }),
	tuic: (o) => ({
		uuid: text(o.uuid),
		tuic_congestion_control: text(o.congestion_control),
		tuic_udp_relay_mode: text(o.udp_relay_mode),
		tuic_enable_zero_rtt: o.zero_rtt_handshake == null ? null : (on(o.zero_rtt_handshake) ? '1' : '0'),
		tuic_heartbeat: text(o.heartbeat)
	}),
	hysteria2: (o) => ({
		hysteria_up_mbps: text(o.up_mbps),
		hysteria_down_mbps: text(o.down_mbps),
		hysteria_obfs_type: text(obj(o.obfs).type),
		hysteria_obfs_password: text(obj(o.obfs).password)
	}),
	ssh: (o) => ({
		ssh_priv_key: text(o.private_key),
		ssh_priv_key_pp: text(o.private_key_passphrase),
		ssh_host_key: list(o.host_key)
	}),
	mieru: (o) => ({
		port: '0',
		mieru_port_range: single(o.server_ports),
		mieru_protocol: text(o.transport) ?? match(uc(text(o.tag) ?? ''), /TCP|UDP/)?.[0],
		mieru_multiplexing: text(o.multiplexing)
	}),
	anytls: () => ({}),
	socks: (o) => ({ socks_version: index(text(o.version) ?? '5', '4') == 0 ? '4' : '5' }),
	http: () => ({})
};

const CORE_WITH_TLS = [ 'vless', 'vmess', 'trojan', 'naive', 'tuic', 'hysteria2', 'anytls', 'http' ];

function readCore(o, companions, env) {
	let kind = text(o.type), tag = cleanText(o.tag);
	if (index(tag, HIDDEN) >= 0)
		return null;
	if (kind in WG_TYPES)
		return wireguardJson(o, kind, tag, env, false);
	if (!CORE_TYPES[kind])
		return report(env, tag, 'unsupported type ' + nameForLog(kind));

	let stream = {}, name = (kind in STREAMED) ? text(obj(o.transport).type) : null;
	if (name != null) {
		if (!CORE_TRANSPORTS[name])
			return report(env, tag, 'unsupported transport ' + nameForLog(name));
		stream = { transport: name, ...CORE_TRANSPORTS[name](o.transport) };
	}
	return finish({
		type: kind,
		address: text(o.server),
		port: text(o.server_port),
		username: text(o.username) ?? text(o.user),
		password: text(o.password),
		...((kind in CORE_WITH_TLS) ? coreTls(o.tls, env) : {}),
		...stream,
		...CORE_TYPES[kind](o, companions, env)
	}, tag, env);
}

export function fromCore(outbound, companions, env) {
	let o = obj(outbound);
	try {
		return readCore(o, companions, env);
	}
	catch (e) {
		return report(env, o.tag, 'malformed');
	}
};

/* ---- SIP008 ---- */

export function fromSip008(server, env) {
	let s = obj(server);
	try {
		return finish({
			type: 'shadowsocks',
			address: text(s.server),
			port: text(s.server_port),
			shadowsocks_encrypt_method: text(s.method),
			password: text(s.password),
			shadowsocks_plugin: ssPlugin(s.plugin),
			shadowsocks_plugin_opts: text(s.plugin_opts)
		}, s.remarks, env);
	}
	catch (e) {
		return report(env, s.remarks, 'malformed');
	}
};

/* ---- bodies ---- */

/* Outbounds of a core config that are no servers. */
const CORE_SERVICE = [ 'direct', 'block', 'dns', 'selector', 'urltest' ];

function coreNodes(data, env) {
	let companions = {}, outbounds = filter(arr(data.outbounds), (o) => type(o) == 'object');
	for (let endpoint in arr(data.endpoints))
		if (obj(endpoint).type in WG_TYPES)
			push(outbounds, endpoint);
	for (let o in outbounds)
		if (index(text(o.tag) ?? '', HIDDEN) >= 0)
			companions[o.tag] ??= o;
	return map(filter(outbounds, (o) => !(o.type in CORE_SERVICE)), (o) => fromCore(o, companions, env));
}

export function isXrayConfigs(data) {
	for (let config in arr(data))
		if (type(config) == 'object' && type(config.outbounds) == 'array')
			return true;
	return false;
};

function xrayNodes(data, env) {
	return map(data, function(config) {
		let chosen = serverOutbounds(config);
		return length(chosen) ? fromXray(chosen[0], obj(config).remarks, env) : null;
	});
}

function isSip008(servers) {
	for (let s in arr(servers))
		if (type(s) == 'object' && s.server != null && s.method != null)
			return true;
	return false;
}

function linkNodes(body, env) {
	if (index(body, '://') < 0 && index(body, '[') < 0)
		body = decodeBase64(body) ?? '';
	if (substr(body, 0, 3) == '\uFEFF')
		body = substr(body, 3);
	if (isWgConf(body)) {
		let parsed = parseConf(body);
		if (parsed.error)
			return [ report(env, 'WireGuard', parsed.error) ];
		for (let warning in parsed.warnings ?? [])
			report(env, 'WireGuard', warning);
		return [ parsed.node ];
	}
	let nodes = [];
	for (let line in split(body, '\n')) {
		line = trim(line);
		if (line === '' || substr(line, 0, 1) == '#')
			continue;
		let result = parseLink(line, env);
		if (result.node) {
			push(nodes, result.node);
			continue;
		}
		let scheme = match(substr(line, 0, 40), /^([A-Za-z][A-Za-z0-9+.-]{0,23}):\/\//)?.[1];
		report(env, scheme ? lc(scheme) + ' link' : 'a line that is no link',
			join(' ', filter([ result.error, result.feature ?? result.reason ], (v) => v != null)));
	}
	return nodes;
}

function bodyNodes(body, env) {
	if (!length(body))
		return [ 'empty', [] ];
	if (substr(body, 0, 1) == '<')
		return [ 'html', [] ];
	let data = (substr(body, 0, 1) in [ '{', '[' ]) ? readJson(body) : null;
	if (type(data) == 'object' && length(filter(arr(data.outbounds), (o) => obj(o).protocol in WG_TYPES)))
		return [ 'xray', xrayNodes([ data ], env) ];
	if (type(data) == 'object' && (type(data.outbounds) == 'array' || type(data.endpoints) == 'array'))
		return [ 'core', coreNodes(data, env) ];
	if (isXrayConfigs(data))
		return [ 'xray', xrayNodes(data, env) ];
	let servers = type(data) == 'object' ? data.servers : data;
	if (type(servers) == 'array' && (type(data) == 'object' || isSip008(servers)))
		return [ 'sip008', map(servers, (s) => fromSip008(s, env)) ];
	return [ 'links', linkNodes(body, env) ];
}

/* kind is core, xray, sip008, links, html or empty; messages are the names of placeholders. */
export function readBody(body, env) {
	let out = { kind: 'empty', nodes: [], messages: [] };
	body = type(body) == 'string' ? body : '';
	// OpenWrt 24.10 ucode encodes high \x escapes as Unicode code points.
	if (substr(body, 0, 3) == '\uFEFF')
		body = substr(body, 3);
	try {
		let found = bodyNodes(trim(body), env ?? {});
		out.kind = found[0];
		for (let node in found[1])
			if (node != null)
				isPlaceholder(node) ? push(out.messages, node.label) : push(out.nodes, node);
	}
	catch (e) {
		report(env, 'subscription', 'malformed');
	}
	return out;
};
