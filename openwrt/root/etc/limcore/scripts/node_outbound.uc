/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - nodes in the core's config. Copyright (C) 2026 l_limon_l */
'use strict';

import { vlessEncryption } from 'link';
import { wgKey } from './wgconf.uc';

/* ucode compiles a regex literal every time it is evaluated, which is most of a node's time. */
const BASE64 = /^[A-Za-z0-9+\/]+={0,2}$/;
const BASE64URL = /^[A-Za-z0-9_-]+$/;
const CONTROLS = /[\x01-\x1f\x7f]/g;
const DURATION = /^([0-9]+|([0-9]+(\.[0-9]+)?(ns|us|ms|s|m|h))+)$/;
const DURATION_PARTS = /([0-9.]+)([a-z]+)/g;
const HEADER_NAME = /^[A-Za-z0-9!#$%&'*+.^_`|~-]+$/;
const HEX_BYTE = /^[0-9A-Fa-f][0-9A-Fa-f]$/;
const HOST_KEY = /^(ssh|ecdsa|sk)-[A-Za-z0-9@.-]+ [A-Za-z0-9+\/]+=*( .*)?$/;
const INTEGER = /^-?[0-9]+$/;
const KEY32 = /^[A-Za-z0-9+\/_-]{43}=?$/;
const LETTERS = /^[A-Za-z]+$/;
const LINE_ENDS = /[\r\n]/;
const MARK = /^(0x[0-9A-Fa-f]{1,8}|[0-9]{1,10})$/;
const PACKET_TAG = /^<([a-z]+)( +([0-9A-Za-z]+))?$/;
const PREFIX = /^([^\/]+)(\/([0-9]+))?$/;
const RANGE = /^([0-9]{1,10})(-([0-9]{1,10}))?$/;
const SHORT_ID = /^([0-9A-Fa-f][0-9A-Fa-f]){0,8}$/;
const UPPER = /^[A-Z]+$/;
const UUID = /^([0-9A-Fa-f]{32}|[0-9A-Fa-f]{8}-([0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12})$/;

/* ---- readers: an option's raw value to a value the core takes, or null ---- */

/* A NUL would end a regex match and a C string early. */
function text(v) {
	if (type(v) == 'int')
		return '' + v;
	return (type(v) == 'string' && length(v) && v != 'nil' && index(v, '\x00') < 0) ? v : null;
}

function items(v) {
	if (v == null)
		return [];
	return filter(map(type(v) == 'array' ? v : [ v ], (item) => text(item)), (item) => item != null);
}

function strings(v) {
	let list = items(v);
	return length(list) ? list : null;
}

function first(v) {
	return items(v)[0];
}

function flag(v) {
	return text(v) == '1' ? true : null;
}

/* ^, $ and . treat newlines differently from one ucode to another, so a text with one never matches. */
function whole(v, re, limit) {
	let s = text(v);
	return (s != null && length(s) <= (limit ?? 256) && index(s, '\n') < 0 && match(s, re)) ? s : null;
}

/* Go's int has 32 bits on many routers. */
const INT_MAX = 2147483647;

function integer(min, max) {
	return function(v) {
		let s = whole(v, INTEGER, 11), n = (s == null) ? null : int(s);
		return (n != null && n >= min && n <= (max ?? INT_MAX)) ? n : null;
	};
}

const count = integer(0), port = integer(1, 65535);

function oneOf(values) {
	return function(v) {
		let s = text(v);
		return (s in values) ? s : null;
	};
}

/* "5" or "5-9" as [ from, to ]. */
function span(v, min, max) {
	let m = match(whole(v, RANGE) ?? '', RANGE);
	if (!m)
		return null;
	let from = int(m[1]), to = int(m[3] ?? m[1]);
	return (from >= (min ?? 0) && from <= to && to <= (max ?? INT_MAX)) ? [ from, to ] : null;
}

function spanText(min, max) {
	return function(v) {
		let s = span(v, min, max);
		return s ? (s[0] == s[1] ? '' + s[0] : `${s[0]}-${s[1]}`) : null;
	};
}

/* xhttp tuning: a number, or a range as a string. */
function amount(min) {
	return function(v) {
		let s = span(v, min);
		return s ? (s[0] == s[1] ? s[0] : `${s[0]}-${s[1]}`) : null;
	};
}

const UNIT_SECONDS = { ns: 1e-9, us: 1e-6, ms: 1e-3, s: 1, m: 60, h: 3600 };

function duration(v) {
	let s = whole(v, DURATION, 40);
	if (s == null)
		return null;
	if (match(s, INTEGER))
		s += 's';
	/* Go refuses one over 292 years */
	let total = 0.0;
	for (let part in match(s, DURATION_PARTS))
		total += +part[1] * UNIT_SECONDS[part[2]];
	return total < 9e9 ? s : null;
}

function base64Text(v) {
	let s = whole(v, BASE64, 65536);
	return (s != null && length(s) % 4 == 0) ? s : null;
}

/* 32 bytes in base64 of any flavour. */
function key32(v) {
	let s = whole(v, KEY32);
	return s ? replace(replace(substr(s, 0, 43), /-/g, '+'), /_/g, '/') + '=' : null;
}

function urlKey32(v) {
	let s = key32(v);
	return s ? replace(replace(substr(s, 0, 43), /\+/g, '-'), /\//g, '_') : null;
}

function uuid(v) {
	return whole(v, UUID);
}

function host(v) {
	let s = text(v);
	return (s != null && length(s) > 2 && substr(s, 0, 1) == '[' && substr(s, -1) == ']') ? substr(s, 1, length(s) - 2) : s;
}

/* The core refuses a URL path with a broken escape or a control character. */
function path(v) {
	let s = text(v);
	if (s == null)
		return null;
	if (index(s, '%') < 0 && !match(s, CONTROLS))
		return s;
	let parts = split(s, '%');
	for (let i = 1; i < length(parts); i++)
		if (!match(substr(parts[i], 0, 2), HEX_BYTE))
			parts[i] = '25' + parts[i];
	return replace(join('%', parts), CONTROLS, (c) => sprintf('%%%02X', ord(c)));
}

/* An object, or JSON text of one. */
function objectOf(v) {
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

function headers(v) {
	let out = {};
	for (let name, value in objectOf(v) ?? {}) {
		let list = filter(items(value), (s) => !match(s, LINE_ENDS));
		if (length(list) && whole(name, HEADER_NAME))
			out[name] = length(list) == 1 ? list[0] : list;
	}
	return length(out) ? out : null;
}

function absent(v) {
	return !length(items(v)) && !(type(v) in [ 'bool', 'double', 'object' ]);
}

/* A present value the reader refuses makes the node inexpressible: without the option it would be another node. */
function must(reader) {
	return function(v, option) {
		let out = absent(v) ? null : reader(v);
		if (out == null && !absent(v))
			die(`${option} is not valid`);
		return out;
	};
}

function need(reader) {
	let checked = must(reader);
	return function(v, option) {
		return checked(v, option) ?? die(`no ${option}`);
	};
}

/* A table is core field -> [ option, reader ]. */
function fields(node, table) {
	let out = {};
	for (let field, spec in table) {
		let v = spec[1](node[spec[0]], spec[0]);
		if (v != null)
			out[field] = v;
	}
	return out;
}

/* A table whose options are the core's fields with a prefix. */
function prefixed(prefix, readers) {
	let out = {};
	for (let name, reader in readers)
		out[name] = [ prefix + name, reader ];
	return out;
}

function sameNames(readers) {
	return prefixed('', readers);
}

/* ---- env ---- */

/* What must be known, or told, once per env. */
function memo(env) {
	if (type(env.memo) != 'object')
		env.memo = { accepted: {}, told: {}, usable: {} };
	return env.memo;
}

const SAMPLE_KEY = 'QGg8AFRn6qKfTB7cT3FWH1WGx3np+OKzlNuQUrqIBmI=';

const SAMPLES = {
	naive: () => ({ outbounds: [ {
		type: 'naive', tag: 'sample', server: '127.0.0.1', server_port: 443, username: 'u', password: 'p',
		tls: { enabled: true, server_name: 'example.com' }
	} ] }),
	'reality-hybrid': () => ({ outbounds: [ {
		type: 'vless', tag: 'sample', server: '127.0.0.1', server_port: 443,
		uuid: '00000000-0000-4000-8000-000000000000',
		tls: {
			enabled: true, server_name: 'example.com', utls: { enabled: true, fingerprint: 'chrome' },
			reality: {
				enabled: true, public_key: urlKey32(SAMPLE_KEY), short_id: '01', support_x25519mlkem768: true
			}
		}
	} ] }),
	'wg-reserved': () => ({ endpoints: [ {
		type: 'wireguard', tag: 'sample', system: false, address: [ '10.0.0.2/32' ], private_key: SAMPLE_KEY,
		peers: [ {
			address: '127.0.0.1', port: 51820, public_key: SAMPLE_KEY, allowed_ips: [ '0.0.0.0/0' ], reserved: [ 1, 2, 3 ]
		} ]
	} ] }),
	'awg-flags': () => ({ endpoints: [ {
		type: 'wireguard', tag: 'sample', system: false, address: [ '10.0.0.2/32' ], private_key: SAMPLE_KEY,
		peers: [ { address: '127.0.0.1', port: 51820, public_key: SAMPLE_KEY, allowed_ips: [ '0.0.0.0/0' ] } ],
		amnezia: { jc: 1, jmin: 10, jmax: 20, random_trailers: true, disable_cookies: true }
	} ] })
};

function accepts(env, name) {
	let known = memo(env).accepted;
	if (!(name in known)) {
		known[name] = false;
		try {
			known[name] = !!env.accepts(name, SAMPLES[name]());
		}
		catch (e) {
		}
	}
	return known[name];
}

function nameOf(node) {
	return text(node['.name']) ?? text(node.name) ?? '';
}

function report(env, name, reason) {
	let line = `node ${name}: ${reason}`, told = memo(env).told;
	if (told[line])
		return;
	told[line] = true;
	if (type(env.log) == 'function')
		env.log(line);
}

/* ---- TLS ---- */

const FINGERPRINTS = [
	'chrome', 'firefox', 'edge', 'safari', '360', 'qq', 'ios', 'android', 'random', 'randomized'
];

/* Former chrome variants are chrome to the core. */
function fingerprint(v) {
	let s = text(v);
	return (s in FINGERPRINTS) ? s : (index(s ?? '', 'chrome_') == 0 ? 'chrome' : null);
}

/* Without those of static RSA, which the core does not know. */
const CIPHER_SUITES = [
	'TLS_AES_128_GCM_SHA256', 'TLS_AES_256_GCM_SHA384', 'TLS_CHACHA20_POLY1305_SHA256',
	'TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA', 'TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA',
	'TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA', 'TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA',
	'TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256', 'TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384',
	'TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256', 'TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384',
	'TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256', 'TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256'
];

function cipherSuites(v) {
	return strings(filter(items(v), (s) => s in CIPHER_SUITES));
}

const tlsVersion = oneOf([ '1.0', '1.1', '1.2', '1.3' ]);

const TLS_FIELDS = {
	server_name: [ 'tls_sni', text ],
	insecure: [ 'tls_insecure', flag ],
	fragment: [ 'tls_fragment', flag ],
	alpn: [ 'tls_alpn', strings ],
	min_version: [ 'tls_min_version', tlsVersion ],
	max_version: [ 'tls_max_version', tlsVersion ],
	cipher_suites: [ 'tls_cipher_suites', cipherSuites ],
	certificate_path: [ 'tls_cert_path', text ]
};

const SHADOWTLS_TLS_FIELDS = {
	server_name: [ 'tls_sni', text ],
	insecure: [ 'tls_insecure', flag ]
};

/* The lines of an ECH PEM; another text would stop the core. */
function echLines(v) {
	let lines = filter(map(split(join('\n', items(v)), '\n'), (s) => trim(s)), (s) => length(s) > 0), n = length(lines);
	if (n < 3 || lines[0] != '-----BEGIN ECH CONFIGS-----' || lines[n - 1] != '-----END ECH CONFIGS-----')
		return null;
	return base64Text(join('', slice(lines, 1, n - 1))) == null ? null : lines;
}

const ECH_FIELDS = {
	config: [ 'tls_ech_config', echLines ],
	config_path: [ 'tls_ech_config_path', text ]
};

/* The core does not start over a file that is not there. */
function dropMissing(out, field, node, env) {
	if (out[field] == null || type(env.exists) != 'function' || env.exists(out[field]))
		return;
	report(env, nameOf(node), `no file ${out[field]}`);
	delete out[field];
}

/* uTLS and REALITY, neither of them over QUIC. */
const shortId = must((v) => whole(v, SHORT_ID)), publicKey = need(urlKey32);

function dress(tls, env, fp, reality) {
	fp = fingerprint(fp);
	if (reality) {
		let short = shortId(reality.id, 'REALITY short id');
		tls.reality = { enabled: true, public_key: publicKey(reality.key, 'REALITY public key') };
		if (short != null)
			tls.reality.short_id = short;
		if (accepts(env, 'reality-hybrid')) {
			tls.reality.support_x25519mlkem768 = true;
			fp = 'chrome';
		}
		fp ??= 'edge';
	}
	if (fp != null)
		tls.utls = { enabled: true, fingerprint: fp };
	return tls;
}

function tlsOf(node, env, quic) {
	let tls = { enabled: true, ...fields(node, TLS_FIELDS) }, reality = !quic && flag(node.tls_reality);
	/* the core refuses ECH together with REALITY */
	if (!reality && flag(node.tls_ech)) {
		tls.ech = { enabled: true, ...fields(node, ECH_FIELDS) };
		dropMissing(tls.ech, 'config_path', node, env);
	}
	dropMissing(tls, 'certificate_path', node, env);
	let unknown = filter(items(node.tls_cipher_suites), (suite) => !(suite in CIPHER_SUITES));
	if (length(unknown))
		report(env, nameOf(node), `unknown cipher suites ${substr(join(', ', unknown), 0, 256)}`);
	if (quic)
		return tls;
	return dress(tls, env, node.tls_utls, reality ? { key: node.tls_reality_public_key, id: node.tls_reality_short_id } : null);
}

/* Chromium's stack does the TLS of naive; the core refuses every other field. */
function naiveTls(tls) {
	let out = { enabled: true };
	for (let name in [ 'server_name', 'certificate_path', 'ech' ])
		if (tls[name] != null)
			out[name] = tls[name];
	return out;
}

function onlyH3(alpn) {
	return length(alpn) == 1 && alpn[0] == 'h3';
}

/* ---- transports ---- */

const HTTP_TIMEOUTS = {
	idle_timeout: [ 'http_idle_timeout', duration ],
	ping_timeout: [ 'http_ping_timeout', duration ]
};

const DEFAULT_PADDING = '100-1000';

/* The core refuses disabled padding, and a lower end of 0 counts as disabled. */
function padding(v) {
	let s = span(v, 1);
	return s ? `${s[0]}-${s[1]}` : null;
}

/* A JSON boolean, or text of one. */
function jsonFlag(v) {
	if (type(v) == 'bool')
		return v;
	let s = text(v);
	return (s in [ '1', 'true' ]) ? true : ((s in [ '0', 'false' ]) ? false : null);
}

const xhttpMode = oneOf([ 'auto', 'packet-up', 'stream-up', 'stream-one' ]);
const placement = oneOf([ 'path', 'query', 'header', 'cookie' ]);
/* Xray's client panics when a POST is not larger than its 8 KB buffer. */
const postBytes = amount(8193);

/* Values of xhttp headers are strings only, and Host has a field of its own. */
function xhttpHeaders(v) {
	let out = {};
	for (let name, value in headers(v) ?? {})
		if (lc(name) != 'host')
			out[name] = type(value) == 'array' ? join(', ', value) : value;
	return length(out) ? out : null;
}

const XMUX = sameNames({
	max_concurrency: amount(), max_connections: amount(), c_max_reuse_times: amount(),
	h_max_request_times: amount(), h_max_reusable_secs: amount(), h_keep_alive_period: integer(-1)
});

function xmux(v) {
	let out = (type(v) == 'object') ? fields(v, XMUX) : {};
	if (out.max_concurrency && out.max_connections)
		delete out.max_connections;
	return length(out) ? out : null;
}

const XHTTP_OPTS = sameNames({
	host: text, path: path, mode: xhttpMode, headers: xhttpHeaders, x_padding_bytes: padding,
	domain_strategy: oneOf([ 'prefer_ipv4', 'prefer_ipv6', 'ipv4_only', 'ipv6_only' ]),
	no_grpc_header: jsonFlag, no_sse_header: jsonFlag, sc_max_each_post_bytes: postBytes, sc_min_posts_interval_ms: amount(), xmux: xmux,
	x_padding_obfs_mode: jsonFlag, x_padding_key: text, x_padding_header: text,
	x_padding_placement: oneOf([ 'queryInHeader', 'query', 'header', 'cookie' ]),
	x_padding_method: oneOf([ 'repeat-x', 'tokenish' ]),
	uplink_http_method: (v) => whole(v, UPPER, 16),
	uplink_data_placement: oneOf([ 'auto', 'body', 'header', 'cookie' ]), uplink_data_key: text,
	uplink_chunk_size: integer(64),
	session_placement: placement, session_key: text, seq_placement: placement, seq_key: text
});

const DOWNLOAD_TLS = {
	server_name: [ 'xhttp_download_sni', text ],
	insecure: [ 'xhttp_download_insecure', flag ],
	alpn: [ 'xhttp_download_alpn', (v) => strings(filter(map(split(join(',', items(v)), ','), (s) => trim(s)), length)) ]
};

function downloadTls(node, env, server) {
	let security = text(node.xhttp_download_security), tls = { enabled: true, ...fields(node, DOWNLOAD_TLS) };
	/* the core wants a name to verify when there is no server to take it from */
	if (!tls.server_name && server == null)
		tls.server_name = text(node.tls_sni) ?? host(node.address);
	if (onlyH3(tls.alpn))
		return tls;
	let reality = security == 'reality' || (security != 'tls' && !absent(node.xhttp_download_pbk));
	return dress(tls, env, node.xhttp_download_fp,
		reality ? { key: node.xhttp_download_pbk, id: node.xhttp_download_sid } : null);
}

const DOWNLOAD = {
	host: [ 'xhttp_download_host', text ],
	path: [ 'xhttp_download_path', path ],
	server: [ 'xhttp_download_server', host ]
};

function download(node, env, main) {
	let own = fields(node, DOWNLOAD);
	let sni = text(node.xhttp_download_sni);
	if (own.host == null && own.path == null && sni == null)
		return null;
	let out = { ...own, host: own.host ?? main.host, path: own.path ?? main.path, x_padding_bytes: main.x_padding_bytes };
	for (let name in [ 'host', 'path' ])
		if (out[name] == null)
			delete out[name];
	if (own.server != null)
		out.server_port = port(node.xhttp_download_port) ?? port(node.port);
	if (text(node.xhttp_download_security) in [ 'tls', 'reality' ] || sni != null || !absent(node.xhttp_download_alpn))
		out.tls = downloadTls(node, env, own.server);
	return out;
}

const XHTTP_FIELDS = {
	mode: [ 'xhttp_mode', xhttpMode ],
	path: [ 'http_path', path ],
	headers: [ 'xhttp_headers', xhttpHeaders ],
	x_padding_bytes: [ 'xhttp_padding_bytes', padding ],
	sc_max_each_post_bytes: [ 'xhttp_sc_max_each_post_bytes', postBytes ],
	sc_min_posts_interval_ms: [ 'xhttp_sc_min_posts_interval_ms', amount() ]
};

const TRANSPORTS = {
	http: (node) => ({
		...fields(node, {
			host: [ 'http_host', strings ],
			path: [ 'http_path', path ],
			method: [ 'http_method', (v) => whole(v, LETTERS, 16) ],
			headers: [ headers(node.xhttp_headers) ? 'xhttp_headers' : 'headers', headers ]
		}),
		...fields(node, HTTP_TIMEOUTS)
	}),

	ws: function(node) {
		let name = text(node.ws_host);
		return {
			...fields(node, {
				path: [ 'ws_path', path ],
				max_early_data: [ 'websocket_early_data', count ],
				early_data_header_name: [ 'websocket_early_data_header', text ]
			}),
			...(name == null ? {} : { headers: { Host: name } })
		};
	},

	grpc: (node) => ({
		...fields(node, {
			service_name: [ 'grpc_servicename', text ],
			permit_without_stream: [ 'grpc_permit_without_stream', flag ]
		}),
		...fields(node, HTTP_TIMEOUTS)
	}),

	httpupgrade: (node) => fields(node, {
		host: [ absent(node.httpupgrade_host) ? 'http_host' : 'httpupgrade_host', first ],
		path: [ 'http_path', path ]
	}),

	quic: () => ({}),

	xhttp: function(node, env) {
		let name = first(node.http_host) ?? first(node.httpupgrade_host);
		let out = {
			mode: 'auto', x_padding_bytes: DEFAULT_PADDING,
			...(name == null ? {} : { host: name }),
			...fields(node, XHTTP_FIELDS),
			...fields(objectOf(node.xhttp_opts) ?? {}, XHTTP_OPTS)
		};
		/* these two need packet-up */
		if (out.mode != 'packet-up') {
			if (out.uplink_http_method == 'GET')
				delete out.uplink_http_method;
			if (out.uplink_data_placement != 'body')
				delete out.uplink_data_placement;
		}
		let down = download(node, env, out);
		if (down)
			out.download = down;
		return out;
	}
};

function transportOf(node, env) {
	let name = text(node.transport);
	if (name == null)
		return null;
	if (!TRANSPORTS[name])
		die(`transport ${substr(name, 0, 32)} is not supported`);
	return { type: name, ...TRANSPORTS[name](node, env) };
}

/* ---- multiplex and UDP over TCP ---- */

const MULTIPLEX = {
	protocol: [ 'multiplex_protocol', oneOf([ 'smux', 'yamux', 'h2mux' ]) ],
	max_connections: [ 'multiplex_max_connections', count ],
	min_streams: [ 'multiplex_min_streams', count ],
	max_streams: [ 'multiplex_max_streams', count ],
	padding: [ 'multiplex_padding', flag ]
};

const BRUTAL = {
	up_mbps: [ 'multiplex_brutal_up', integer(1) ],
	down_mbps: [ 'multiplex_brutal_down', integer(1) ]
};

function multiplexOf(node, out) {
	if (!flag(node.multiplex) || out.flow || out.transport?.type in [ 'xhttp', 'grpc', 'quic' ])
		return null;
	let mux = { enabled: true, ...fields(node, MULTIPLEX) };
	/* the core's documentation: max_streams conflicts with the other two */
	if (mux.max_connections || mux.min_streams)
		delete mux.max_streams;
	let speed = fields(node, BRUTAL);
	if (flag(node.multiplex_brutal) && length(speed) == 2)
		mux.brutal = { enabled: true, ...speed };
	return mux;
}

function udpOverTcp(node) {
	return !flag(node.udp_over_tcp) ? null : {
		enabled: true, ...fields(node, { version: [ 'udp_over_tcp_version', integer(1, 2) ] })
	};
}

/* ---- types ---- */

const DIAL = sameNames({ tcp_fast_open: flag, tcp_multi_path: flag, udp_fragment: flag, bind_interface: text });

const ACCOUNT = sameNames({ username: text, password: text });

function portSpan(v) {
	return span(v, 1, 65535);
}

/* The core's form is from:to, also for a single port. */
function hopPorts(v) {
	let out = [];
	for (let item in split(join(',', items(v)), ',')) {
		let s = portSpan(replace(trim(item), ':', '-'));
		if (s)
			push(out, `${s[0]}:${s[1]}`);
	}
	return length(out) ? out : null;
}

const HOPPING = {
	server_ports: [ 'hysteria_hopping_port', hopPorts ],
	hop_interval: [ 'hysteria_hop_interval', duration ]
};

const SPEED = {
	up_mbps: [ 'hysteria_up_mbps', count ],
	down_mbps: [ 'hysteria_down_mbps', count ]
};

const PACKET_ENCODING = { packet_encoding: [ 'packet_encoding', oneOf([ 'packetaddr', 'xudp' ]) ] };

const vmessSecurity = oneOf([ 'auto', 'none', 'zero', 'aes-128-gcm', 'chacha20-poly1305', 'aes-128-cfb' ]);

/* The -udp443 of Xray is about the client alone; on the wire the flow is the same. */
function vlessFlow(v) {
	return (text(v) in [ 'xtls-rprx-vision', 'xtls-rprx-vision-udp443' ]) ? 'xtls-rprx-vision' : null;
}

function encryption(v) {
	let s = vlessEncryption(text(v));
	if (s == null)
		return null;
	let parts = split(s, '.'), key = parts[3];
	if (parts[0] != 'mlkem768x25519plus' || !(parts[1] in [ 'native', 'xorpub', 'random' ]) ||
	    !(parts[2] in [ '0rtt', '1rtt' ]) || !(length(key) in [ 43, 1579 ]) ||
	    !whole(key, BASE64URL, 1579))
		die('vless_encryption is not valid');
	return s;
}

function privateKey(v) {
	let s = join('\n', items(v));
	return index(trim(s), '-----BEGIN ') == 0 ? s : null;
}

function hostKeys(v) {
	let list = items(v);
	for (let line in list)
		if (!whole(line, HOST_KEY, 8192))
			return null;
	return length(list) ? list : null;
}

const SS_METHODS = [
	'none', 'aes-128-gcm', 'aes-192-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
	'2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305',
	'aes-128-ctr', 'aes-192-ctr', 'aes-256-ctr', 'aes-128-cfb', 'aes-192-cfb', 'aes-256-cfb',
	'rc4-md5', 'chacha20-ietf', 'xchacha20'
];

/* The password a method takes; those of 2022 are keys joined by ':', several only with AES. */
export function ssKeyOk(method, password) {
	password = text(password);
	if (method == 'none')
		return true;
	if (password == null || index(text(method) ?? '', '2022-') != 0)
		return password != null;
	let size = method == '2022-blake3-aes-128-gcm' ? 16 : 32, parts = split(password, ':');
	if (length(parts) > 1 && method == '2022-blake3-chacha20-poly1305')
		return false;
	return !length(filter(parts, (key) => base64Text(key) == null || length(b64dec(key)) != size));
};

const SS_PLUGINS = {
	'obfs-local': { obfs: [ 'http', 'tls' ] },
	'v2ray-plugin': { mode: [ 'websocket', 'quic' ] }
};

function ssPluginOpts(plugin, v) {
	let s = rtrim(text(v) ?? '', ';');
	if (!length(s))
		return null;
	for (let part in split(s, ';')) {
		let kv = split(part, '=', 2), allowed = SS_PLUGINS[plugin][kv[0]];
		if (!length(kv[0]) || (allowed && !(kv[1] in allowed)) || (kv[0] == 'mux' && integer(0)(kv[1]) == null))
			die('shadowsocks_plugin_opts is not valid');
	}
	if (substr(s, -1) == '\\')
		die('shadowsocks_plugin_opts is not valid');
	return s;
}

function finishShadowsocks(out, node, env) {
	if (!ssKeyOk(out.method, out.password))
		die(out.password == null ? 'no password' : 'password is not valid for the method');
	if (out.plugin) {
		let opts = ssPluginOpts(out.plugin, node.shadowsocks_plugin_opts);
		if (opts != null)
			out.plugin_opts = opts;
	}
	/* they conflict, and UDP over TCP wins in the core */
	if (out.udp_over_tcp)
		delete out.multiplex;
	if (!flag(node.shadowtls_enabled))
		return null;

	let helper = {
		type: 'shadowtls',
		tag: substr(out.tag, 0, length(out.tag) - 4) + '-shadowtls-out',
		version: integer(1, 3)(node.shadowtls_version) ?? 3,
		...fields(node, { password: [ 'shadowtls_password', text ] }),
		tls: dress({ enabled: true, ...fields(node, SHADOWTLS_TLS_FIELDS) }, env, node.tls_utls)
	};
	if (helper.version == 1)
		delete helper.password;
	/* with a detour the core ignores the outbound's own dial fields */
	for (let name in [ 'server', 'server_port', ...keys(DIAL) ])
		if (name in out) {
			helper[name] = out[name];
			delete out[name];
		}
	out.detour = helper.tag;
	return [ helper ];
}

/*
 * fields     core field -> [ option, reader ]
 * noServer   it does not dial a server of its own
 * noFastOpen  the core refuses tcp_fast_open for it
 * tls        'optional', or 'required': without it the core refuses the outbound
 * quic       (out) => the outbound itself runs over QUIC
 * stream     has a transport; multiplex, uot: has these blocks
 * needs      a feature env.accepts() is asked about
 * finish     (out, node, env) => last changes; returns helper outbounds, or null
 */
const TYPES = {
	/* the core refuses the override and proxy_protocol fields it once had */
	direct: { noServer: true, fields: {} },

	anytls: {
		tls: 'required', noFastOpen: true,
		fields: {
			password: [ 'password', text ],
			idle_session_check_interval: [ 'anytls_idle_session_check_interval', duration ],
			idle_session_timeout: [ 'anytls_idle_session_timeout', duration ],
			min_idle_session: [ 'anytls_min_idle_session', count ]
		}
	},

	http: { tls: 'optional', fields: ACCOUNT },

	socks: {
		uot: true,
		fields: { ...ACCOUNT, version: [ 'socks_version', oneOf([ '4', '4a', '5' ]) ] }
	},

	hysteria: {
		tls: 'required', quic: () => true,
		fields: {
			...SPEED, ...HOPPING,
			obfs: [ 'hysteria_obfs_password', text ],
			auth_str: [ 'hysteria_auth_payload', text ],
			recv_window_conn: [ 'hysteria_recv_window_conn', count ],
			recv_window: [ 'hysteria_revc_window', count ],
			disable_mtu_discovery: [ 'hysteria_disable_mtu_discovery', flag ]
		},
		finish: function(out, node, env) {
			/* the core wants both */
			for (let field in keys(SPEED))
				if (!out[field]) {
					out[field] = 100;
					report(env, nameOf(node), `no ${field}, 100 is used`);
				}
			if (node.hysteria_auth_type != 'base64' || out.auth_str == null)
				return;
			out.auth = need(base64Text)(out.auth_str, 'hysteria_auth_payload');
			delete out.auth_str;
		}
	},

	hysteria2: {
		tls: 'required', quic: () => true,
		fields: { password: [ 'password', text ], ...SPEED, ...HOPPING },
		finish: function(out, node) {
			let kind = must(oneOf([ 'salamander', 'gecko' ]))(node.hysteria_obfs_type, 'hysteria_obfs_type');
			if (kind != null)
				out.obfs = { type: kind, password: need(text)(node.hysteria_obfs_password, 'hysteria_obfs_password') };
		}
	},

	mieru: {
		fields: {
			username: [ 'username', need(text) ],
			password: [ 'password', need(text) ],
			server_ports: [ 'mieru_port_range', function(v) {
				let s = portSpan(v);
				return s ? [ `${s[0]}-${s[1]}` ] : null;
			} ],
			transport: [ 'mieru_protocol', (v) => must(oneOf([ 'TCP', 'UDP' ]))(uc(text(v) ?? 'TCP'), 'mieru_protocol') ],
			multiplexing: [ 'mieru_multiplexing', oneOf([
				'MULTIPLEXING_OFF', 'MULTIPLEXING_LOW', 'MULTIPLEXING_MIDDLE', 'MULTIPLEXING_HIGH'
			]) ]
		}
	},

	naive: {
		tls: 'required', quic: (out) => out.quic, needs: 'naive',
		fields: {
			...ACCOUNT,
			quic: [ 'naive_quic', flag ],
			extra_headers: [ 'naive_extra_headers', headers ],
			udp_over_tcp: [ 'naive_udp_over_tcp', flag ]
		},
		finish: function(out) {
			out.tls = naiveTls(out.tls);
		}
	},

	shadowsocks: {
		multiplex: true, uot: true, finish: finishShadowsocks,
		fields: {
			method: [ 'shadowsocks_encrypt_method', need(oneOf(SS_METHODS)) ],
			password: [ 'password', text ],
			plugin: [ 'shadowsocks_plugin', must(oneOf(keys(SS_PLUGINS))) ]
		}
	},

	ssh: {
		fields: {
			user: [ 'username', text ],
			password: [ 'password', text ],
			private_key: [ 'ssh_priv_key', must(privateKey) ],
			private_key_passphrase: [ 'ssh_priv_key_pp', text ],
			host_key: [ 'ssh_host_key', must(hostKeys) ],
			host_key_algorithms: [ 'ssh_host_key_algo', strings ],
			client_version: [ 'ssh_client_version', text ]
		}
	},

	trojan: { tls: 'optional', stream: true, multiplex: true, fields: { password: [ 'password', text ] } },

	tuic: {
		tls: 'required', quic: () => true,
		fields: {
			uuid: [ 'uuid', need(uuid) ],
			password: [ 'password', text ],
			congestion_control: [ 'tuic_congestion_control', oneOf([ 'cubic', 'new_reno', 'bbr' ]) ],
			udp_relay_mode: [ 'tuic_udp_relay_mode', oneOf([ 'native', 'quic' ]) ],
			udp_over_stream: [ 'tuic_udp_over_stream', flag ],
			zero_rtt_handshake: [ 'tuic_enable_zero_rtt', flag ],
			heartbeat: [ 'tuic_heartbeat', duration ]
		},
		finish: function(out) {
			if (out.udp_over_stream)
				delete out.udp_relay_mode;
		}
	},

	vless: {
		tls: 'optional', stream: true, multiplex: true,
		fields: {
			uuid: [ 'uuid', text ],
			flow: [ 'vless_flow', vlessFlow ],
			encryption: [ 'vless_encryption', encryption ],
			...PACKET_ENCODING
		}
	},

	vmess: {
		tls: 'optional', stream: true, multiplex: true,
		fields: {
			uuid: [ 'uuid', text ],
			alter_id: [ 'vmess_alterid', count ],
			security: [ 'vmess_encrypt', (v) => text(v) == null ? null : vmessSecurity(v) ?? 'auto' ],
			global_padding: [ 'vmess_global_padding', flag ],
			authenticated_length: [ 'vmess_authenticated_length', flag ],
			...PACKET_ENCODING
		}
	}
};

const address = need(host);

/* The outbounds of a dialing node, its own last. */
function outboundsOf(node, env, tag, desc) {
	if (desc.needs && !accepts(env, desc.needs))
		die(`the core has no ${desc.needs}`);
	let out = { type: node.type, tag: tag };
	if (!desc.noServer)
		out.server = address(node.address, 'address');
	out = { ...out, ...fields(node, DIAL), ...fields(node, desc.fields) };
	if (desc.noFastOpen)
		delete out.tcp_fast_open;
	if (!desc.noServer) {
		let number = port(node.port);
		if (number != null)
			out.server_port = number;
		else if (!out.server_ports)
			die('no port');
	}

	let transport = desc.stream ? transportOf(node, env) : null;
	if (transport)
		out.transport = transport;
	if (desc.tls && flag(node.tls)) {
		let quic = (desc.quic && desc.quic(out)) || transport?.type == 'quic' ||
			(transport?.type == 'xhttp' && onlyH3(strings(node.tls_alpn)));
		out.tls = tlsOf(node, env, quic);
	}
	else if (desc.tls == 'required' || transport?.type == 'quic')
		die('it needs TLS');

	let mux = desc.multiplex ? multiplexOf(node, out) : null;
	if (mux)
		out.multiplex = mux;
	let uot = desc.uot ? udpOverTcp(node) : null;
	if (uot)
		out.udp_over_tcp = uot;
	return [ ...((desc.finish && desc.finish(out, node, env)) ?? []), out ];
}

/* ---- WireGuard and AmneziaWG ---- */

const ENDPOINTS = [ 'wireguard', 'amneziawg' ];

function prefixes(v) {
	let out = [];
	for (let item in items(v)) {
		let m = match(whole(item, PREFIX) ?? '', PREFIX);
		let ip = m ? iptoarr(m[1]) : null;
		let bits = ip ? length(ip) * 8 : 0, size = m ? integer(0, bits)(m[3] ?? '' + bits) : null;
		if (ip && size != null)
			push(out, `${m[1]}/${size}`);
	}
	return length(out) ? out : null;
}

/* Never broaden an imported peer to the default routes on an invalid AllowedIPs entry. */
function allowedPrefixes(v) {
	let raw = items(v), addresses = prefixes(raw);
	return length(addresses) == length(raw) ? addresses : null;
}

function reservedBytes(v) {
	let list = map(split(join(',', items(v)), ','), (s) => integer(0, 255)(trim(s)));
	return (length(list) == 3 && !(null in list)) ? list : null;
}

/* Limit the expanded size too. The device allocates it on every handshake. */
function packetSpec(v) {
	let value = text(v), size = 0;
	if (!value || length(value) > 16384 || match(value, LINE_ENDS))
		return null;
	let tags = split(trim(value), '>');
	if (pop(tags) !== '')
		return null;
	for (let tag in tags) {
		let parts = match(trim(tag), PACKET_TAG);
		if (!parts)
			return null;
		let name = parts[1], arg = parts[3];
		if (name in [ 'c', 't', 'd', 'ds' ]) {
			if (arg)
				return null;
			if (name in [ 'c', 't' ])
				size += 4;
		}
		else if (name == 'b') {
			let bytes = replace(arg ?? '', /^0x/, '');
			if (!match(bytes, /^[0-9a-fA-F]+$/) || length(bytes) % 2)
				return null;
			size += length(bytes) / 2;
		}
		else if ((name in [ 'r', 'rc', 'rd', 'dz' ]) && whole(arg, /^[0-9]{1,5}$/))
			size += int(arg, 10);
		else
			return null;
		if (size > 65507)
			return null;
	}
	return size ? value : null;
}

const header = must(spanText(0, 4294967295)), timing = header;
const amountAWG = must(integer(0, 1500)), packetAWG = must(packetSpec);

const AMNEZIA = prefixed('amnezia_', {
	jc: must(integer(0, 128)), jmin: amountAWG, jmax: amountAWG, s1: amountAWG, s2: amountAWG, s3: amountAWG, s4: amountAWG,
	h1: header, h2: header, h3: header, h4: header,
	i1: packetAWG, i2: packetAWG, i3: packetAWG, i4: packetAWG, i5: packetAWG,
	header_protection_key: must(wgKey), content_padding_addition: must(spanText(0, 1500)), rekey_after_time: timing,
	rekey_timeout: timing, reject_after_time: timing, keepalive_timeout: timing, max_handshake_attempts: timing,
	random_trailers: flag, disable_cookies: flag
});

const AMNEZIA_FLAGS = [ 'random_trailers', 'disable_cookies' ];

function amneziaOf(node, env) {
	let out = fields(node, AMNEZIA);

	for (let name in AMNEZIA_FLAGS)
		if (out[name] && !accepts(env, 'awg-flags'))
			delete out[name];
	/* A broken AmneziaWG node must not turn into a plain WireGuard connection. */
	if (!length(out))
		die('no AmneziaWG options');
	if ((out.jmin ?? 0) > (out.jmax ?? 0) || (out.jc && !out.jmax))
		die('invalid AmneziaWG junk packet sizes');
	if (out.header_protection_key) {
		if (match(out.header_protection_key, /^A{42}[A-D]=$/))
			die('invalid AmneziaWG header protection key');
		for (let name in [ 's1', 's2', 's3', 's4' ])
			if ((out[name] ?? 0) < 12)
				die('AmneziaWG header protection requires s1-s4 of at least 12');
	}
	let spans = map([ 'h1', 'h2', 'h3', 'h4' ], (name, i) => span(out[name] ?? '' + (i + 1), 0, 4294967295));
	for (let i = 0; i < length(spans); i++)
		for (let j = 0; j < i; j++)
			if (spans[i][0] <= spans[j][1] && spans[j][0] <= spans[i][1])
				die('h1 to h4 overlap');
	return out;
}

const WIREGUARD = {
	address: [ 'wireguard_local_address', need(prefixes) ],
	mtu: [ 'wireguard_mtu', integer(576, 65535) ],
	private_key: [ 'wireguard_private_key', need(wgKey) ]
};

const WIREGUARD_PEER = {
	address: [ 'address', need(host) ],
	port: [ 'port', need(port) ],
	public_key: [ 'wireguard_peer_public_key', need(wgKey) ],
	pre_shared_key: [ 'wireguard_pre_shared_key', must(wgKey) ],
	allowed_ips: [ 'wireguard_allowed_ips', must(allowedPrefixes) ],
	persistent_keepalive_interval: [ 'wireguard_persistent_keepalive_interval', integer(0, 65535) ],
	reserved: [ 'wireguard_reserved', reservedBytes ]
};

function endpointOf(node, env, tag) {
	let peers = [], seen = {};
	for (let options in [ node, ...map(items(node.wireguard_extra_peers), objectOf) ]) {
		let peer = fields(options, WIREGUARD_PEER);
		if (seen[peer.public_key])
			die('duplicate WireGuard peer');
		seen[peer.public_key] = true;
		peer.allowed_ips ??= [ '0.0.0.0/0', '::/0' ];
		if (peer.reserved && !accepts(env, 'wg-reserved')) {
			delete peer.reserved;
			report(env, nameOf(node), 'the core has no reserved bytes');
		}
		push(peers, peer);
	}
	let out = { type: 'wireguard', tag: tag, system: false, ...fields(node, WIREGUARD), peers: peers };
	let amnezia = node.type == 'amneziawg' ? amneziaOf(node, env) : {};
	if (length(amnezia))
		out.amnezia = amnezia;
	return out;
}

/* ---- nodes and groups ---- */

export function nodeTag(name) {
	return `cfg-${name ?? ''}-out`;
};

function isGroup(node) {
	return node.type == 'urltest';
}

/* grouphash and label to the first node that has them and is not a group. */
function labelIndex(env) {
	let known = memo(env);
	if (known.labels)
		return known.labels;
	known.labels = {};
	for (let node in env.nodes)
		if (type(node) == 'object' && !isGroup(node) && text(node.label) != null)
			known.labels[`${text(node.grouphash) ?? ''}\n${node.label}`] ??= node;
	return known.labels;
}

/* The entries of a node that is not a group. */
function entriesOf(node, env) {
	let name = nameOf(node), tag = nodeTag(name), reason;
	try {
		if (node.type in ENDPOINTS)
			return { outbounds: [], endpoint: endpointOf(node, env, tag), endpoints: [], tag: tag };
		if (type(node.type) == 'string' && TYPES[node.type])
			return { outbounds: outboundsOf(node, env, tag, TYPES[node.type]), endpoint: null, endpoints: [], tag: tag };
		reason = 'the type is not supported';
	}
	catch (e) {
		reason = e.message;
	}
	report(env, name, reason);
	return { outbounds: [ { type: 'block', tag: tag } ], endpoint: null, endpoints: [], tag: tag };
}

/*
 * A WireGuard node that cannot be expressed is no member: its block is an outbound, and a caller that writes only
 * the endpoints of a group would leave the group with a tag of nothing.
 */
function canJoin(node, env) {
	if (!(node.type in ENDPOINTS))
		return true;
	let usable = memo(env).usable, tag = nodeTag(nameOf(node));
	usable[tag] ??= entriesOf(node, env).endpoint != null;
	return usable[tag];
}

export function groupMembers(group, env) {
	let labels = labelIndex(env), out = [], seen = {};
	for (let label in items(group?.group_members)) {
		let key = `${text(group.grouphash) ?? ''}\n${label}`, node = labels[key];
		if (node && !seen[key] && canJoin(node, env)) {
			seen[key] = true;
			push(out, node);
		}
	}
	return out;
};

function urltest(tag, tags, env) {
	return {
		type: 'urltest', tag: tag, outbounds: tags,
		...(text(env.probeUrl) == null ? {} : { url: text(env.probeUrl) }),
		interval: '180s',
		/* zero would mean the core's 50 ms, and the fastest node would never win */
		tolerance: 1,
		idle_timeout: '1800s'
	};
}

export function groupEntry(group, env) {
	group = (type(group) == 'object') ? group : {};
	let name = nameOf(group), tag = nodeTag(name);
	let tags = map(groupMembers(group, env), (node) => nodeTag(nameOf(node)));
	if (length(tags))
		return urltest(tag, tags, env);
	report(env, name, 'the group has no members');
	return { type: 'block', tag: tag };
};

/*
 * { outbounds, endpoint, endpoints, tag }. A node has its entry last in `outbounds` (helpers before it) or in
 * `endpoint`. A group has itself in `outbounds` and the endpoints of its WireGuard members in `endpoints`; its
 * other members are the caller's to write, by groupMembers(). A member may be in several groups and be used by
 * itself too, so a caller writes each endpoint once, by its tag.
 */
export function nodeEntries(node, env) {
	node = (type(node) == 'object') ? node : {};
	if (!isGroup(node))
		return entriesOf(node, env);
	let members = filter(groupMembers(node, env), (member) => member.type in ENDPOINTS);
	return {
		outbounds: [ groupEntry(node, env) ],
		endpoint: null,
		endpoints: map(members, (member) => entriesOf(member, env).endpoint),
		tag: nodeTag(nameOf(node))
	};
};

/* ---- probe and speed test ---- */

const DIRECT_TAG = 'direct-out';

function collector() {
	return { outbounds: [ { type: 'direct', tag: DIRECT_TAG } ], endpoints: [], tags: [], seen: {} };
}

/* Adds a node, a group after its members, each once; returns its tag. */
function collect(set, node, env) {
	let tag = nodeTag(nameOf(node));
	if (set.seen[tag])
		return tag;
	set.seen[tag] = true;
	if (isGroup(node))
		for (let member in groupMembers(node, env))
			collect(set, member, env);
	let entries = isGroup(node) ? { outbounds: [ groupEntry(node, env) ] } : entriesOf(node, env);
	push(set.outbounds, ...entries.outbounds);
	if (entries.endpoint)
		push(set.endpoints, entries.endpoint);
	push(set.tags, tag);
	return tag;
}

function mark(v) {
	let s = whole(v, MARK);
	let n = (s == null) ? 0 : (index(s, '0x') == 0 ? hex(s) : int(s));
	return (n > 0 && n <= 4294967295) ? n : null;
}

function configOf(set, env, final) {
	let config = {
		log: { level: 'error' },
		outbounds: set.outbounds,
		route: { auto_detect_interface: true, final: final }
	};
	let number = mark(env.selfMark);
	if (number != null)
		config.route.default_mark = number;
	if (length(set.endpoints))
		config.endpoints = set.endpoints;
	return config;
}

function mixedIn(listenPort) {
	return { type: 'mixed', tag: 'mixed-in', listen: '127.0.0.1', listen_port: listenPort };
}

export function probeConfig(env, options) {
	options ??= {};
	let set = collector();
	for (let node in options.only == null ? env.nodes : map(items(options.only), (name) => env.node(name)))
		if (type(node) == 'object')
			collect(set, node, env);
	for (let out in set.outbounds)
		if (out.type == 'urltest')
			delete out.interval;

	let config = configOf(set, env, DIRECT_TAG);
	config.experimental = { clash_api: { external_controller: `127.0.0.1:${port(options.apiPort) ?? 9092}` } };
	if (!(env.pingMode in [ 'double', 'keepalive' ]))
		config.dns = { disable_cache: true };

	let socks = port(options.socksPort);
	/* without users it would be an open proxy */
	if (socks != null && length(set.tags)) {
		config.inbounds = [ { ...mixedIn(socks), users: map(set.tags, (tag) => ({ username: tag, password: 'x' })) } ];
		config.route.rules = map(set.tags, (tag) => ({ auth_user: [ tag ], outbound: tag }));
	}
	return config;
};

function finalOf(set, env, target, pool) {
	if (target == null || target == 'nil' || target == 'direct')
		return DIRECT_TAG;
	let nodes = filter(map(items(pool), (name) => env.node(name)), (node) => type(node) == 'object');
	if (target != 'urltest') {
		let node = env.node(target);
		if (type(node) == 'object')
			return collect(set, node, env);
		report(env, text(target) ?? '', 'there is no such node');
		if (length(nodes))
			return collect(set, nodes[0], env);
	}

	let tags = [], tag = nodeTag(text(target) ?? '');
	if (target == 'urltest')
		tags = uniq(map(nodes, (node) => collect(set, node, env)));
	if (length(tags)) {
		push(set.outbounds, urltest(tag, tags, env));
		return tag;
	}
	/* never direct: its speed would be taken for the node's */
	if (target == 'urltest')
		report(env, 'urltest', 'the pool has no nodes');
	push(set.outbounds, { type: 'block', tag: tag });
	return tag;
}

export function speedtestConfig(env, options) {
	options ??= {};
	let set = collector(), final = finalOf(set, env, options.target, options.pool);
	let config = configOf(set, env, final);
	config.inbounds = [ mixedIn(port(options.port) ?? 5340) ];
	return config;
};
