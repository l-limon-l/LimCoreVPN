/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - link parser. Copyright (C) 2026 l_limon_l */
'use strict';

import { amneziaOptions, parseVpnAwg, wgKey, wgName } from './wgconf.uc';

/* ---- values ---- */

/* A scalar as a non-empty string, or null. */
function text(v) {
	let t = type(v);
	if (t == 'string')
		return length(v) ? v : null;
	return (t == 'int' || t == 'double' || t == 'bool') ? '' + v : null;
}

/* The first of the named keys that has a value. */
function pick(src, names) {
	for (let name in names) {
		let v = text(src[name]);
		if (v != null)
			return v;
	}
	return null;
}

function truthy(src, names) {
	for (let name in names)
		if (src[name] == '1' || src[name] == 'true')
			return true;
	return false;
}

function flag(on) {
	return on ? '1' : '0';
}

function only(on) {
	return on ? '1' : null;
}

/* A comma list or an array, without empty items. */
function list(v) {
	let items = (type(v) == 'array') ? map(v, (item) => text(item)) : split(text(v) ?? '', ',');
	return filter(map(items, (item) => trim(item ?? '')), (item) => length(item) > 0);
}

function compact(node) {
	let out = {};
	for (let key, v in node)
		if (v != null && v !== '' && !(type(v) == 'array' && !length(v)))
			out[key] = v;
	return out;
}

/* An object, or JSON text of one, or null. */
function readObject(v) {
	if (type(v) == 'string') {
		try {
			v = json(v);
		}
		catch (e) {
			return null;
		}
	}
	return type(v) == 'object' ? v : null;
}

function malformed() {
	return { error: 'malformed' };
}

function unsupported(reason) {
	return { error: 'unsupported', reason: reason };
}

/* The error for a core feature that is off, or null. */
function missing(env, feature) {
	return (env.features ?? {})[feature] ? null : { error: 'unsupported', feature: feature };
}

/* The whole text matches. Whether ^ and $ stop at newlines, and what the flag `s` does, differs
   between releases of ucode, so text with a newline never gets that far. */
function whole(s, pattern) {
	return index(s, '
') < 0 && !!match(s, pattern);
}

/* ---- text decoding ---- */

function swap(s, from, to) {
	return join(to, split(s, from));
}

export function decodeBase64(s) {
	/* a NUL would end rtrim() and b64dec() early */
	if (type(s) != 'string' || index(s, '\x00') >= 0)
		return null;
	for (let space in [ ' ', '\t', '\r', '\n' ])
		s = swap(s, space, '');
	s = rtrim(swap(swap(s, '-', '+'), '_', '/'), '=');
	if (index(s, '=') >= 0 || length(s) % 4 == 1)
		return null;
	if (!length(s))
		return '';
	return b64dec(s + substr('==', 0, (4 - length(s) % 4) % 4));
};

/* Two hex digits to the byte; labels are mostly escapes, and a regex for each is several times slower. */
const HEX_BYTES = {};
for (let a in split('0123456789abcdefABCDEF', ''))
	for (let b in split('0123456789abcdefABCDEF', ''))
		HEX_BYTES[a + b] = chr(hex(a + b));

export function percentDecode(s) {
	if (type(s) != 'string')
		return null;
	let parts = split(s, '%');
	for (let i = 1; i < length(parts); i++) {
		let byte = HEX_BYTES[substr(parts[i], 0, 2)];
		parts[i] = byte == null ? '%' + parts[i] : byte + substr(parts[i], 2);
	}
	return join('', parts);
};

/* ---- URL ---- */

/* Keys and secrets, where '+' is not a space. */
const PLUS_KEYS = [
	'pbk', 'pk', 'private_key', 'privateKey', 'privatekey', 'hk', 'host_key', 'hostKey',
	'publicKey', 'publickey', 'presharedKey', 'presharedkey', 'password', 'passphrase',
	'obfs-password', 'obfsParam', 'auth'
];
const WG_SCHEMES = [ 'wg', 'wireguard', 'awg', 'amneziawg' ];
const WG_KEYS = [ 'privatekey', 'secretkey', 'publickey', 'peerpublickey', 'pbk', 'presharedkey', 'psk', 'headerprotectionkey', 'reserved' ];

/* The text before and after position i; the whole text and null when i is negative. */
function cut(s, i) {
	return i < 0 ? [ s, null ] : [ substr(s, 0, i), substr(s, i + 1) ];
}

function cutAt(s, separator) {
	return cut(s, index(s, separator));
}

function readQuery(s, wg) {
	let query = {};
	for (let pair in split(s ?? '', '&')) {
		let kv = cutAt(pair, '='), key = kv[0], value = kv[1] ?? '';
		if (wg)
			key = wgName(percentDecode(key));
		if (key === '' || key in query)
			continue;
		if (!(key in (wg ? WG_KEYS : PLUS_KEYS)))
			value = swap(value, '+', ' ');
		query[key] = percentDecode(value);
	}
	return query;
}

/* "host", "host:port" or "[ipv6]:port" as [ host, port ], or null. */
function hostPort(s) {
	if (substr(s, 0, 1) != '[')
		return cutAt(s, ':');
	let end = index(s, ']');
	if (end < 0)
		return null;
	let rest = substr(s, end + 1);
	if (rest !== '' && substr(rest, 0, 1) != ':')
		return null;
	return [ substr(s, 1, end - 1), rest === '' ? null : substr(rest, 1) ];
}

function readScheme(s) {
	if (type(s) != 'string')
		return null;
	s = trim(s);
	let i = index(s, '://');
	if (i < 1 || i > 32 || !whole(substr(s, 0, i), /^[A-Za-z][A-Za-z0-9+.-]*$/))
		return null;
	let parts = cutAt(substr(s, i + 3), '#');
	return { scheme: lc(substr(s, 0, i)), body: parts[0], fragment: percentDecode(parts[1]) };
}

/*
 * slashUser: userinfo may be raw base64, so when no '@' comes before the first '/',
 * the path starts only after the '@'.
 */
function readParts(link, slashUser) {
	let parts = cutAt(link.body, '?'), authority = parts[0];
	let slash = index(authority, '/');
	let at = rindex(slash < 0 ? authority : substr(authority, 0, slash), '@');
	if (at < 0 && slashUser) {
		at = rindex(authority, '@');
		if (at >= 0) {
			let next = index(substr(authority, at), '/');
			slash = next < 0 ? -1 : at + next;
		}
	}
	let path = slash < 0 ? null : substr(authority, slash);
	if (slash >= 0)
		authority = substr(authority, 0, slash);

	let userinfo = at < 0 ? null : substr(authority, 0, at);
	let account = userinfo == null ? [ null, null ] : cutAt(userinfo, ':');
	let target = hostPort(substr(authority, at + 1));
	return target ? {
		scheme: link.scheme,
		userinfo: percentDecode(userinfo),
		user: percentDecode(account[0]),
		password: percentDecode(account[1]),
		host: target[0],
		port: target[1],
		path: path,
		query: readQuery(parts[1], link.scheme in WG_SCHEMES),
		fragment: link.fragment
	} : null;
}

export function readUrl(s) {
	let link = readScheme(s);
	return link ? readParts(link, false) : null;
};

/* ---- VLESS encryption and xhttp ---- */

/* Between the first three parts and the key Xray puts padding and timing, which the core does not know. */
export function vlessEncryption(s) {
	if (type(s) != 'string' || index(s, 'mlkem') != 0)
		return null;
	let parts = split(s, '.'), n = length(parts);
	if (n < 4)
		return null;
	parts = [ parts[0], parts[1], parts[2], parts[n - 1] ];
	return ('' in parts) ? null : join('.', parts);
};

/* Xray name to core name: uplinkHTTPMethod to uplink_http_method. */
function snakeNames(names) {
	let out = {};
	for (let name in names) {
		let s = replace(name, /([a-z])([A-Z])/g, '$1_$2');
		out[name] = lc(replace(s, /([A-Z])([A-Z][a-z])/g, '$1_$2'));
	}
	return out;
}

const XHTTP_NAMES = snakeNames([
	'xPaddingObfsMode', 'xPaddingKey', 'xPaddingHeader', 'xPaddingPlacement', 'xPaddingMethod',
	'uplinkHTTPMethod', 'uplinkDataPlacement', 'uplinkDataKey', 'sessionPlacement', 'sessionKey',
	'seqPlacement', 'seqKey', 'noGRPCHeader', 'noSSEHeader'
]);

const XMUX_NAMES = snakeNames([
	'maxConcurrency', 'maxConnections', 'cMaxReuseTimes', 'hMaxRequestTimes', 'hMaxReusableSecs',
	'hKeepAlivePeriod'
]);

function copyNamed(src, names, fromCore) {
	let out = {};
	if (type(src) == 'object')
		for (let xray, core in names) {
			let v = src[fromCore ? core : xray];
			if (text(v) != null)
				out[core] = v;
		}
	return out;
}

function xhttpText(src, fromCore) {
	if (type(src) != 'object')
		return null;
	let out = copyNamed(src, XHTTP_NAMES, fromCore), xmux = copyNamed(src.xmux, XMUX_NAMES, fromCore);
	if (length(xmux))
		out.xmux = xmux;
	return length(out) ? sprintf('%J', out) : null;
}

export function xhttpOptions(extra) {
	return xhttpText(extra, false);
};

export function xhttpOptionsFromCore(transport) {
	return xhttpText(transport, true);
};

const XHTTP_TUNING = {
	xhttp_padding_bytes: [ 'xPaddingBytes', 'x_padding_bytes' ],
	xhttp_sc_max_each_post_bytes: [ 'scMaxEachPostBytes', 'sc_max_each_post_bytes' ],
	xhttp_sc_min_posts_interval_ms: [ 'scMinPostsIntervalMs', 'sc_min_posts_interval_ms' ]
};

function downloadFields(settings) {
	let xhttp = readObject(settings.xhttpSettings) ?? {};
	let reality = readObject(settings.realitySettings), tls = readObject(settings.tlsSettings);
	let security = text(settings.security);
	let out = {
		server: text(settings.address), port: text(settings.port),
		path: text(xhttp.path), host: text(xhttp.host), mode: text(xhttp.mode),
		security: security
	};
	if (reality && security != 'tls') {
		out.sni = text(reality.serverName);
		out.fp = text(reality.fingerprint);
		out.pbk = text(reality.publicKey);
		out.sid = text(reality.shortId);
	}
	else if (tls && security != 'reality') {
		out.sni = text(tls.serverName);
		out.alpn = list(tls.alpn);
	}
	return out;
}

/* Adds what an xhttp `extra` object says to the node; tuning values the node already has stay. */
export function applyXhttpExtra(node, extra) {
	if (type(extra) != 'object')
		return node;
	let add = { xhttp_opts: xhttpOptions(extra) };
	if (type(extra.headers) == 'object' && length(extra.headers))
		add.xhttp_headers = sprintf('%J', extra.headers);
	for (let option, names in XHTTP_TUNING)
		if (text(node[option]) == null)
			add[option] = pick(extra, names);
	if (type(extra.downloadSettings) == 'object')
		for (let name, v in downloadFields(extra.downloadSettings))
			add['xhttp_download_' + name] = v;
	for (let option, v in compact(add))
		node[option] = v;
	return node;
};

/* ---- transports and TLS ---- */

const TRANSPORTS = {
	tcp: () => ({}),
	grpc: (q) => ({ grpc_servicename: q.serviceName }),
	http: (q) => ({ http_host: list(q.host), http_path: q.path }),
	httpupgrade: (q) => ({ httpupgrade_host: q.host, http_path: q.path }),
	kcp: () => unsupported('kcp'),

	quic: function(q, env) {
		let error = missing(env, 'with_quic');
		if (error)
			return error;
		return (text(q.quicSecurity) ?? 'none') == 'none' ? {} : unsupported('quic-security');
	},

	ws: function(q) {
		let path = q.path ?? '', i = rindex(path, '?ed=');
		let early = i < 0 ? '' : substr(path, i + 4);
		if (!whole(early, /^[0-9]+$/))
			return { ws_host: q.host, ws_path: path };
		return {
			ws_host: q.host,
			ws_path: substr(path, 0, i),
			websocket_early_data: early,
			websocket_early_data_header: 'Sec-WebSocket-Protocol'
		};
	},

	xhttp: function(q) {
		let node = { http_host: q.host, http_path: q.path, xhttp_mode: q.mode };
		for (let option, names in XHTTP_TUNING)
			node[option] = pick(q, names);
		return applyXhttpExtra(node, readObject(q.extra));
	}
};

const TRANSPORT_ALIASES = { raw: 'tcp', splithttp: 'xhttp', h2: 'http' };

function transportFields(q, env) {
	let name = lc(text(q.type) ?? 'tcp');
	name = TRANSPORT_ALIASES[name] ?? name;
	if (name == 'tcp' && q.headerType == 'http')
		name = 'http';
	if (!TRANSPORTS[name])
		return unsupported('transport');
	let fields = TRANSPORTS[name](q, env);
	if (!fields.error && name != 'tcp')
		fields.transport = name;
	return fields;
}

function tlsFields(q, env) {
	return { tls_sni: q.sni, tls_alpn: list(q.alpn), tls_utls: missing(env, 'with_utls') ? null : q.fp };
}

/* TLS and transport of vless and trojan. */
function streamFields(q, env) {
	let transport = transportFields(q, env);
	return transport.error ? transport : {
		...transport,
		...tlsFields(q, env),
		tls: flag(q.security in [ 'tls', 'xtls', 'reality' ]),
		tls_reality: flag(q.security == 'reality'),
		tls_reality_public_key: q.pbk,
		tls_reality_short_id: q.sid,
		tls_fragment: only(text(q.fragment) != null),
		tls_insecure: only(truthy(q, [ 'allowInsecure', 'insecure' ]))
	};
}

/* ---- links that are not plain URLs ---- */

/* What comes out of base64 is raw: nothing in it is percent-encoded. */
function readSs(link) {
	let parts = cutAt(link.body, '?'), url;
	if (index(parts[0], '@') < 0) {
		let plain = decodeBase64(percentDecode(parts[0])) ?? '', at = rindex(plain, '@');
		let target = at < 0 ? null : hostPort(substr(plain, at + 1));
		if (!target)
			return null;
		url = {
			scheme: link.scheme, userinfo: substr(plain, 0, at), host: target[0], port: target[1],
			query: readQuery(parts[1]), fragment: link.fragment
		};
	}
	else {
		url = readParts(link, true);
		if (!url || url.password != null)
			return url;
		if (index(url.userinfo, ':') < 0)
			url.userinfo = decodeBase64(url.userinfo) ?? '';
	}
	let account = cutAt(url.userinfo, ':');
	url.user = account[0];
	url.password = account[1];
	return url.password == null ? null : url;
}

/* The JSON as a URL whose query has the vless names. */
function readVmess(link) {
	let data = readObject(decodeBase64(link.body) ?? '');
	if (!data || text(data.v) != '2')
		return null;

	let query = {};
	for (let key, v in data)
		query[key] = text(v);
	query.alpn = data.alpn;
	query.extra = data.extra;
	query.headerType = query.type;
	query.type = query.net;
	query.serviceName = query.path;
	query.sni = query.sni ?? query.host;
	/* with QUIC, the path is the key */
	query.quicSecurity = (query.headerType ?? 'none') == 'none' ? query.path : query.headerType;

	let host = query.add ?? '';
	if (substr(host, 0, 1) == '[' && substr(host, -1) == ']')
		host = substr(host, 1, length(host) - 2);
	return {
		scheme: link.scheme, user: query.id, host: host, port: query.port,
		query: query, fragment: query.ps ?? link.fragment
	};
}

/* ---- schemes ---- */

const SS_METHODS = [
	'none', 'aes-128-gcm', 'aes-192-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
	'2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305'
];

function account(url) {
	return { username: url.user, password: url.password };
}

/*
 * type    node type, when it is not the key
 * port    default port, one for all schemes or per scheme; absent: the link must have one
 * noPort  a link without a port is stored with 0
 * schemes absent: the key
 * needs   core features
 * require the part of the userinfo a link must have: user (before the first ':') or userinfo (all of it)
 * slash   the userinfo may hold a raw '/'
 * read    own reader instead of the URL one
 * build   (url, query, env) to node options, or an error
 */
const KINDS = {
	anytls: {
		port: '443', require: 'userinfo',
		build: (url, q) => ({
			password: url.userinfo,
			tls: '1',
			tls_sni: q.sni,
			tls_insecure: flag(truthy(q, [ 'insecure' ]))
		})
	},

	http: {
		schemes: [ 'http', 'https' ], port: { http: '80', https: '443' },
		build: (url) => ({ ...account(url), tls: flag(url.scheme == 'https') })
	},

	hysteria: {
		needs: [ 'with_quic' ],
		build: function(url, q) {
			let protocol = text(q.protocol) ?? 'udp', auth = text(q.auth);
			return protocol != 'udp' ? unsupported('protocol') : {
				hysteria_protocol: protocol,
				hysteria_auth_type: auth == null ? null : 'string',
				hysteria_auth_payload: auth,
				hysteria_obfs_password: q.obfsParam,
				hysteria_down_mbps: q.downmbps,
				hysteria_up_mbps: q.upmbps,
				tls: '1',
				tls_sni: q.peer,
				tls_alpn: list(q.alpn),
				tls_insecure: flag(truthy(q, [ 'insecure' ]))
			};
		}
	},

	hysteria2: {
		schemes: [ 'hysteria2', 'hy2' ], port: '443', needs: [ 'with_quic' ],
		build: (url, q) => ({
			password: url.userinfo,
			hysteria_obfs_type: q.obfs,
			hysteria_obfs_password: q['obfs-password'],
			tls: '1',
			tls_sni: q.sni,
			tls_insecure: flag(truthy(q, [ 'insecure', 'allow_insecure' ]))
		})
	},

	mieru: {
		noPort: true,
		build: (url, q) => ({
			...account(url),
			mieru_protocol: q.protocol,
			mieru_port_range: q.port,
			mieru_multiplexing: q.multiplexing
		})
	},

	naive: {
		schemes: [ 'naive', 'naive+http', 'naive+https' ], port: '443', needs: [ 'with_naive_outbound' ],
		build: function(url, q) {
			let header = cutAt(q.header ?? '', ':'), name = trim(header[0]), headers = {};
			if (header[1] != null && length(name))
				headers[name] = trim(header[1]);
			return {
				...account(url),
				tls: flag(url.scheme == 'naive+https' || q.security == 'tls'),
				tls_sni: text(q.sni) ?? url.host,
				naive_udp_over_tcp: only(q.uot == '1'),
				naive_quic: only(q.quic == '1'),
				naive_extra_headers: length(headers) ? sprintf('%J', headers) : null
			};
		}
	},

	shadowsocks: {
		schemes: [ 'ss' ], read: readSs,
		build: function(url, q) {
			if (!(url.user in SS_METHODS))
				return unsupported('method');
			if (url.user != 'none' && text(url.password) == null)
				return malformed();
			let plugin = cutAt(q.plugin ?? '', ';');
			return {
				shadowsocks_encrypt_method: url.user,
				password: url.password,
				shadowsocks_plugin: plugin[0] == 'simple-obfs' ? 'obfs-local' : plugin[0],
				shadowsocks_plugin_opts: plugin[1]
			};
		}
	},

	shadowtls: {
		type: 'shadowsocks',
		build: function(url, q) {
			let method = text(q.method) ?? '2022-blake3-aes-256-gcm';
			return !(method in SS_METHODS) ? unsupported('method') : {
				shadowsocks_encrypt_method: method,
				password: q.password,
				shadowtls_enabled: '1',
				shadowtls_password: url.user,
				shadowtls_version: text(q.version) ?? '3',
				tls_sni: q.sni,
				tls_utls: q.fp
			};
		}
	},

	socks: {
		schemes: [ 'socks', 'socks4', 'socks4a', 'socks5', 'socks5h' ], port: '1080',
		build: (url) => ({ ...account(url), socks_version: (url.scheme in [ 'socks4', 'socks4a' ]) ? '4' : '5' })
	},

	ssh: {
		port: '22',
		build: (url, q) => ({
			...account(url),
			ssh_priv_key: pick(q, [ 'pk', 'private_key', 'privateKey' ]),
			ssh_priv_key_pp: q.passphrase,
			ssh_host_key: list(pick(q, [ 'hk', 'host_key', 'hostKey' ])),
			ssh_udp_over_tcp: only(q.uot != '0' && !(q.udp_over_tcp in [ '0', 'false' ]))
		})
	},

	trojan: {
		port: '443', require: 'userinfo',
		build: function(url, q, env) {
			let stream = streamFields(q, env);
			return stream.error ? stream : { ...stream, password: url.userinfo, tls: '1' };
		}
	},

	tuic: {
		port: '443', needs: [ 'with_quic' ], require: 'user',
		build: (url, q) => ({
			uuid: url.user,
			password: url.password,
			tuic_congestion_control: q.congestion_control,
			tuic_udp_relay_mode: q.udp_relay_mode,
			tuic_enable_zero_rtt: text(q.zero_rtt_handshake) && flag(truthy(q, [ 'zero_rtt_handshake' ])),
			tuic_heartbeat: q.heartbeat,
			tls: '1',
			tls_sni: q.sni,
			tls_alpn: list(q.alpn),
			tls_insecure: flag(truthy(q, [ 'insecure', 'allow_insecure' ]))
		})
	},

	vless: {
		port: '443', require: 'user',
		build: function(url, q, env) {
			let stream = streamFields(q, env);
			return stream.error ? stream : {
				...stream,
				uuid: url.user,
				vless_flow: (q.security in [ 'tls', 'reality' ]) ? q.flow : null,
				vless_encryption: vlessEncryption(q.encryption)
			};
		}
	},

	vmess: {
		read: readVmess, require: 'user',
		build: function(url, q, env) {
			let transport = transportFields(q, env);
			return transport.error ? transport : {
				...transport,
				...tlsFields(q, env),
				uuid: url.user,
				vmess_alterid: q.aid,
				vmess_encrypt: q.scy ?? 'auto',
				vmess_global_padding: '1',
				tls: flag(q.tls == 'tls')
			};
		}
	},

	wireguard: {
		schemes: WG_SCHEMES, needs: [ 'with_wireguard', 'with_gvisor' ], slash: true,
		build: function(url, q) {
			let key = text(url.userinfo) ?? pick(q, [ 'privatekey', 'secretkey' ]);
			let peer = pick(q, [ 'publickey', 'peerpublickey', 'pbk' ]);
			let psk = pick(q, [ 'presharedkey', 'psk' ]);
			let awg = amneziaOptions(q), explicit = url.scheme in [ 'awg', 'amneziawg' ];
			if (key == null || awg.error || (explicit && !awg.marked))
				return malformed();
			if (awg.marked) {
				if (!wgKey(key) || !wgKey(peer) || (psk && !wgKey(psk)))
					return malformed();
				key = wgKey(key);
				peer = wgKey(peer);
				psk = wgKey(psk);
			}
			let keepalive = pick(q, [ 'persistentkeepalive', 'persistentkeepaliveinterval', 'keepalive' ]);
			let reserved = list(q.reserved);
			if (length(reserved) == 1) {
				let bytes = decodeBase64(reserved[0]);
				if (length(bytes) == 3)
					reserved = map([ 0, 1, 2 ], (i) => '' + ord(bytes, i));
			}
			return {
				type: awg.marked ? 'amneziawg' : 'wireguard',
				wireguard_private_key: key,
				wireguard_peer_public_key: peer,
				wireguard_pre_shared_key: psk,
				wireguard_local_address: list(pick(q, [ 'address', 'ip', 'localaddress' ]) ?? (awg.marked ? '10.0.0.2/32' : null)),
				wireguard_allowed_ips: list(q.allowedips),
				wireguard_persistent_keepalive_interval: match(keepalive ?? '', /^[0-9]+/)?.[0],
				wireguard_mtu: q.mtu,
				wireguard_reserved: reserved,
				...awg.options
			};
		}
	}
};

const SCHEMES = {};
for (let kind, desc in KINDS)
	for (let scheme in desc.schemes ?? [ kind ])
		SCHEMES[scheme] = {
			...desc,
			type: desc.type ?? kind,
			port: type(desc.port) == 'object' ? desc.port[scheme] : desc.port
		};

/* ---- parseLink ---- */

function validDefault(kind, value) {
	if (kind == 'port')
		return whole(value, /^[1-9][0-9]{0,4}$/) && int(value) <= 65535;
	return length(value) > 0 && !match(value, /[[:space:]\/]/);
}

function cleanLabel(s) {
	s = s ?? '';
	let out = [], n = length(s);
	for (let i = 0; i < n; i++) {
		let c = ord(s, i);
		/* C2 80 to C2 9F are the C1 controls in UTF-8 */
		if (c == 0xc2 && i + 1 < n && ord(s, i + 1) >= 0x80 && ord(s, i + 1) <= 0x9f)
			i++;
		else if (c >= 0x20 && c != 0x7f)
			push(out, chr(c));
	}
	return join('', out);
}

function parse(s, env) {
	let link = readScheme(s);
	if (!link)
		return malformed();
	if (link.scheme == 'vpn')
		return length(link.body) <= 524288 ? parseVpnAwg(decodeBase64(percentDecode(link.body)), cleanLabel(link.fragment)) : malformed();
	let desc = SCHEMES[link.scheme];
	if (!desc)
		return { error: 'unknown-scheme' };
	for (let feature in desc.needs) {
		let error = missing(env, feature);
		if (error)
			return error;
	}

	let url = desc.read ? desc.read(link) : readParts(link, desc.slash);
	if (!url || (desc.require && text(url[desc.require]) == null))
		return malformed();
	let fields = desc.build(url, url.query, env);
	if (fields.error)
		return fields;

	let validate = env.validate ?? validDefault, port = text(url.port) ?? desc.port;
	if (!length(url.host) || !validate('host', url.host))
		return { error: 'bad-host' };
	if (port == null && desc.noPort)
		port = '0';
	else if (port == null || !validate('port', port))
		return { error: 'bad-port' };

	let label = cleanLabel(url.fragment);
	if (!length(label))
		label = (index(url.host, ':') < 0 ? url.host : '[' + url.host + ']') + ':' + port;
	return { node: compact({ ...fields, type: fields.type ?? desc.type, label: label, address: url.host, port: port }) };
}

export function parseLink(s, env) {
	try {
		return parse(s, env ?? {});
	}
	catch (e) {
		return malformed();
	}
};
