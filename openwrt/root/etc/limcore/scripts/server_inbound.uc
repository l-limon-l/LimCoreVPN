/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - servers on the router as inbounds of the core. Copyright (C) 2026 l_limon_l */
'use strict';

import {
	text, items, strings, first, flag, whole, integer, count, port, oneOf, tlsVersion, duration, base64Text, ip, host, iface,
	urlPath, httpUrl, filePath, fields, sameNames, compact
} from 'option_values';

const KEY32 = /^[A-Za-z0-9+\/_-]{43}=?$/;
const PADDING_LINE = /^(stop=[0-9]{1,5}|[0-9]{1,5}=(c|[0-9]{1,5}-[0-9]{1,5})(,(c|[0-9]{1,5}-[0-9]{1,5}))*)$/;
const RANGE = /^([0-9]{1,9})(-([0-9]{1,9}))?$/;
const SECRET_BASE64 = /^[A-Za-z0-9_-]+$/;
const SECRET_HEX = /^ee[0-9a-f]{32}([0-9a-f]{2})+$/i;
const SHORT_ID = /^([0-9A-Fa-f][0-9A-Fa-f]){1,8}$/;
const UUID = /^([0-9A-Fa-f]{32}|[0-9A-Fa-f]{8}-([0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12})$/;

function must(v, what) {
	return v ?? die(`${what} is absent or not valid`);
}

/* ---- TLS ---- */

const CIPHER_SUITES = [
	'TLS_AES_128_GCM_SHA256', 'TLS_AES_256_GCM_SHA384', 'TLS_CHACHA20_POLY1305_SHA256',
	'TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA', 'TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA',
	'TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA', 'TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA',
	'TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256', 'TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384',
	'TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256', 'TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384',
	'TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256', 'TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256'
];

const TLS_FIELDS = {
	server_name: [ 'tls_sni', text ],
	alpn: [ 'tls_alpn', strings ],
	min_version: [ 'tls_min_version', tlsVersion ],
	max_version: [ 'tls_max_version', tlsVersion ],
	cipher_suites: [ 'tls_cipher_suites', (v) => strings(filter(items(v), (s) => s in CIPHER_SUITES)) ]
};

function acmeProvider(v) {
	let s = text(v);
	return (s in [ 'letsencrypt', 'zerossl' ] || index(httpUrl(v) ?? '', 'https://') == 0) ? s : null;
}

const ACME_FIELDS = {
	domain: [ 'tls_acme_domain', strings ],
	default_server_name: [ 'tls_acme_dsn', text ],
	email: [ 'tls_acme_email', text ],
	provider: [ 'tls_acme_provider', acmeProvider ],
	disable_http_challenge: [ 'tls_acme_dhc', flag ],
	disable_tls_alpn_challenge: [ 'tls_acme_dtac', flag ],
	alternative_http_port: [ 'tls_acme_ahp', port ],
	alternative_tls_port: [ 'tls_acme_atp', port ]
};

const DNS01 = {
	alidns: {
		access_key_id: [ 'tls_dns01_ali_akid', text ],
		access_key_secret: [ 'tls_dns01_ali_aksec', text ],
		region_id: [ 'tls_dns01_ali_rid', text ]
	},
	cloudflare: { api_token: [ 'tls_dns01_cf_api_token', text ] }
};

function challengeOf(section) {
	let provider = text(section.tls_dns01_provider), table = provider == null ? null : DNS01[provider];
	return (table && flag(section.tls_dns01_challenge)) ? { provider: provider, ...fields(section, table) } : null;
}

function acmeOf(section) {
	let out = { data_directory: '/etc/limcore/certs', ...fields(section, ACME_FIELDS) };
	must(out.domain, 'the domain of the certificate');
	let id = text(section.tls_acme_ea_keyid), mac = text(section.tls_acme_ea_mackey);
	if (flag(section.tls_acme_external_account) && id != null && mac != null)
		out.external_account = { key_id: id, mac_key: mac };
	let challenge = challengeOf(section);
	if (challenge)
		out.dns01_challenge = challenge;
	return out;
}

/* A build of the core without a feature refuses the config that uses it. */
function demand(env, name, what, sample) {
	let known = false;
	try {
		known = env.accepts(name, sample);
	}
	catch (e) {
	}
	if (!known)
		die(`the core has no ${what}`);
}

function sampleInbound(entry) {
	return { inbounds: [ { tag: 'sample', listen: '127.0.0.1', listen_port: 1, ...entry } ] };
}

const ACME_SAMPLE = sampleInbound({
	type: 'trojan', users: [ { name: 'u', password: 'p' } ],
	tls: { enabled: true, acme: { domain: [ 'example.com' ], data_directory: '/tmp' } }
});

const MTPROXY_SAMPLE = sampleInbound({
	type: 'mtproxy', users: [ { name: 'u', secret: 'ee000102030405060708090a0b0c0d0e0f6578616d706c652e636f6d' } ]
});

/* The lines of a PEM of ECH keys; another text would stop the core. */
function echKey(v) {
	let lines = filter(map(split(join('\n', items(v)), '\n'), (s) => trim(s)), length), n = length(lines);
	if (n < 3 || lines[0] != '-----BEGIN ECH KEYS-----' || lines[n - 1] != '-----END ECH KEYS-----')
		return null;
	let raw = base64Text(join('', slice(lines, 1, n - 1))), bytes = raw ? b64dec(raw) : '';
	/* pairs of a key and its config, each after its length in two bytes */
	let at = 0, parts = 0;
	while (at + 2 <= length(bytes)) {
		at += 2 + ord(bytes, at) * 256 + ord(bytes, at + 1);
		parts++;
	}
	return (parts && parts % 2 == 0 && at == length(bytes)) ? lines : null;
}

function realityOf(section) {
	let key = must(whole(section.tls_reality_private_key, KEY32), 'REALITY private key');
	let ids = items(section.tls_reality_short_id);
	for (let id in ids)
		must(whole(id, SHORT_ID), 'REALITY short id');
	return compact({
		enabled: true,
		private_key: replace(replace(substr(key, 0, 43), /\+/g, '-'), /\//g, '_'),
		short_id: ids,
		max_time_difference: duration(section.tls_reality_max_time_difference),
		handshake: {
			server: must(host(section.tls_reality_server_addr), 'REALITY server address'),
			server_port: must(port(section.tls_reality_server_port), 'REALITY server port')
		}
	});
}

function fileOf(v, env, what) {
	let file = must(filePath(v), what);
	if (type(env.exists) == 'function' && !env.exists(file))
		die(`${what} ${file} is not there`);
	return file;
}

function tlsOf(section, env) {
	let tls = { enabled: true, ...fields(section, TLS_FIELDS) };
	/* with REALITY the core refuses a certificate and ECH */
	if (flag(section.tls_reality)) {
		tls.reality = realityOf(section);
		return tls;
	}
	if (flag(section.tls_acme)) {
		tls.acme = acmeOf(section);
		demand(env, 'acme', 'ACME', ACME_SAMPLE);
	}
	else {
		tls.certificate_path = fileOf(section.tls_cert_path, env, 'certificate');
		tls.key_path = fileOf(section.tls_key_path, env, 'certificate key');
	}
	let key = text(section.tls_ech) == '0' ? null : echKey(section.tls_ech_key);
	if (key)
		tls.ech = { enabled: true, key: key };
	return tls;
}

/* ---- transport and multiplex ---- */

const HTTP_TIMEOUTS = {
	idle_timeout: [ 'http_idle_timeout', duration ],
	ping_timeout: [ 'http_ping_timeout', duration ]
};

/* The core refuses disabled padding, and a lower end of 0 counts as disabled. */
function padding(v) {
	let m = match(whole(v, RANGE) ?? '', RANGE), from = int(m?.[1]), to = int(m?.[3] ?? m?.[1]);
	return (m && from >= 1 && from <= to) ? `${from}-${to}` : null;
}

const TRANSPORTS = {
	http: (section) => fields(section, {
		host: [ 'http_host', strings ],
		path: [ 'http_path', urlPath ],
		method: [ 'http_method', (v) => whole(v, /^[A-Za-z]+$/, 16) ],
		...HTTP_TIMEOUTS
	}),

	ws: function(section) {
		let name = text(section.ws_host);
		return compact({
			...fields(section, {
				path: [ 'ws_path', urlPath ],
				max_early_data: [ 'websocket_early_data', count ],
				early_data_header_name: [ 'websocket_early_data_header', text ]
			}),
			headers: name == null ? null : { Host: name }
		});
	},

	grpc: (section) => fields(section, { service_name: [ 'grpc_servicename', text ], ...HTTP_TIMEOUTS }),

	httpupgrade: (section) => fields(section, {
		host: [ text(first(section.httpupgrade_host)) == null ? 'http_host' : 'httpupgrade_host', first ],
		path: [ 'http_path', urlPath ]
	}),

	quic: () => ({}),

	xhttp: (section) => ({
		mode: oneOf([ 'auto', 'packet-up', 'stream-up', 'stream-one' ])(section.xhttp_mode) ?? 'auto',
		...fields(section, {
			host: [ text(first(section.http_host)) == null ? 'httpupgrade_host' : 'http_host', first ],
			path: [ 'http_path', urlPath ]
		}),
		x_padding_bytes: padding(section.xhttp_padding_bytes) ?? '100-1000'
	})
};

function transportOf(section) {
	let name = text(section.transport);
	if (name == null)
		return null;
	if (!TRANSPORTS[name])
		die(`transport ${substr(name, 0, 32)} is not supported`);
	return { type: name, ...TRANSPORTS[name](section) };
}

function multiplexOf(section) {
	if (!flag(section.multiplex))
		return null;
	let up = integer(1)(section.multiplex_brutal_up), down = integer(1)(section.multiplex_brutal_down);
	return compact({
		enabled: true, padding: flag(section.multiplex_padding),
		brutal: (flag(section.multiplex_brutal) && up && down) ? { enabled: true, up_mbps: up, down_mbps: down } : null
	});
}

/* ---- types ---- */

const LISTEN = sameNames({
	bind_interface: iface, reuse_addr: flag, tcp_fast_open: flag, tcp_multi_path: flag, udp_fragment: flag,
	udp_timeout: duration
});

const NETWORK = sameNames({ network: oneOf([ 'tcp', 'udp' ]) });

const SPEED = {
	up_mbps: [ 'hysteria_up_mbps', count ],
	down_mbps: [ 'hysteria_down_mbps', count ]
};

function password(section) {
	return { password: must(text(section.password), 'password') };
}

function uuid(section) {
	return must(whole(section.uuid, UUID), 'uuid');
}

/* Types where the username is the user: without one anybody may come in. */
function account(section) {
	let name = text(section.username);
	return name == null ? null : compact({ username: name, password: text(section.password) });
}

function paddingScheme(v) {
	let lines = filter(map(split(join('\n', items(v)), '\n'), (s) => trim(s)), length), stop = false;
	for (let line in lines) {
		if (!match(line, PADDING_LINE))
			return null;
		stop = stop || index(line, 'stop=') == 0;
	}
	return stop ? lines : null;
}

function masquerade(v) {
	let s = text(v);
	if (index(s ?? '', 'file://') == 0) {
		let file = filePath(substr(s, 7));
		return (file != null && urlPath(file) == file && !match(file, /[?#% ]/)) ? s : null;
	}
	return httpUrl(v);
}

const SS_METHODS = [
	'none', 'aes-128-gcm', 'aes-192-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
	'2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305'
];

function shadowsocksKey(method, v) {
	let s = text(v);
	if (method == 'none')
		return s;
	if (index(method, '2022-') == 0 &&
	    length(b64dec(base64Text(s) ?? '')) != (method == '2022-blake3-aes-128-gcm' ? 16 : 32))
		s = null;
	return must(s, 'password');
}

/* A Fake TLS secret: the byte ee, a key of 16 bytes and a name, in hex or base64. */
function secret(v) {
	if (whole(v, SECRET_HEX, 1024))
		return v;
	let s = whole(v, SECRET_BASE64, 1024);
	let raw = s ? b64dec(replace(replace(s, /-/g, '+'), /_/g, '/') + substr('===', 0, (4 - length(s) % 4) % 4)) : null;
	return (length(raw) > 17 && ord(raw) == 0xee) ? s : null;
}

/*
 * fields     core field -> [ option, reader ]
 * user       (section) => the only user's credentials; named: the core's user has a name
 * tls        'optional', or 'required': without it the core refuses the inbound
 * stream     has a transport and multiplex; mux: multiplex alone
 * finish     (out, section, env) => last changes
 */
const TYPES = {
	anytls: {
		tls: 'optional', named: true, user: password,
		fields: { padding_scheme: [ 'anytls_padding_scheme', paddingScheme ] }
	},

	http: { tls: 'optional', user: account },

	mixed: { tls: 'optional', user: account },

	socks: { user: account },

	naive: {
		tls: 'optional', user: (section) => must(account(section), 'username'), fields: NETWORK,
		finish: function(out) {
			if (!out.tls && out.network != 'tcp')
				die('it needs TLS');
		}
	},

	hysteria: {
		tls: 'required', named: true,
		user: function(section) {
			let auth = text(section.hysteria_auth_payload);
			if (section.hysteria_auth_type == 'base64')
				return { auth: must(base64Text(auth), 'hysteria_auth_payload') };
			return compact({ auth_str: auth });
		},
		fields: {
			...SPEED,
			obfs: [ 'hysteria_obfs_password', text ],
			recv_window_conn: [ 'hysteria_recv_window_conn', count ],
			recv_window_client: [ 'hysteria_recv_window_client', count ],
			max_conn_client: [ 'hysteria_max_conn_client', count ],
			disable_mtu_discovery: [ 'hysteria_disable_mtu_discovery', flag ]
		}
	},

	hysteria2: {
		tls: 'required', named: true, user: password,
		fields: {
			...SPEED,
			ignore_client_bandwidth: [ 'hysteria_ignore_client_bandwidth', flag ],
			masquerade: [ 'hysteria_masquerade', masquerade ]
		},
		finish: function(out, section) {
			if (text(section.hysteria_obfs_type) != null)
				out.obfs = {
					type: must(oneOf([ 'salamander', 'gecko' ])(section.hysteria_obfs_type), 'hysteria_obfs_type'),
					password: must(text(section.hysteria_obfs_password), 'hysteria_obfs_password')
				};
		}
	},

	mtproxy: {
		fields: {
			concurrency: [ 'mtproxy_concurrency', integer(1) ],
			domain_fronting_port: [ 'domain_fronting_port', port ],
			domain_fronting_host: [ 'domain_fronting_host', host ],
			idle_timeout: [ 'mtproxy_idle_timeout', duration ],
			handshake_timeout: [ 'mtproxy_handshake_timeout', duration ]
		},
		finish: function(out, section, env) {
			out.users = [];
			let i = 0;
			for (let v in items(section.mtproxy_secrets)) {
				i++;
				if (secret(v) != null)
					push(out.users, { name: `user${i}`, secret: v });
				else if (type(env.log) == 'function')
					env.log(`server ${section['.name']}: secret ${i} is not valid`);
			}
			must(length(out.users) ? out.users : null, 'secret');
			demand(env, 'mtproxy', 'MTProxy', MTPROXY_SAMPLE);
		}
	},

	shadowsocks: {
		mux: true, fields: NETWORK,
		finish: function(out, section) {
			out.method = must(oneOf(SS_METHODS)(section.shadowsocks_encrypt_method), 'shadowsocks_encrypt_method');
			let key = shadowsocksKey(out.method, section.password);
			if (key != null)
				out.password = key;
		}
	},

	shadowtls: {
		finish: function(out, section) {
			out.version = integer(1, 3)(section.shadowtls_version) ?? 3;
			let own = text(section.shadowtls_password) ?? text(section.password);
			if (out.version == 2)
				out.password = must(own, 'shadowtls_password');
			else if (out.version == 3)
				out.users = [ { name: `cfg-${section['.name']}-server`, password: must(own, 'shadowtls_password') } ];
			out.handshake = {
				server: must(host(section.tls_sni), 'tls_sni'), server_port: 443
			};
		}
	},

	trojan: { tls: 'optional', stream: true, named: true, user: password },

	tuic: {
		tls: 'required', named: true,
		user: (section) => compact({ uuid: uuid(section), password: text(section.password) }),
		fields: {
			congestion_control: [ 'tuic_congestion_control', oneOf([ 'cubic', 'new_reno', 'bbr' ]) ],
			auth_timeout: [ 'tuic_auth_timeout', duration ],
			zero_rtt_handshake: [ 'tuic_enable_zero_rtt', flag ],
			heartbeat: [ 'tuic_heartbeat', duration ]
		}
	},

	vless: {
		tls: 'optional', stream: true, named: true,
		user: (section) => compact({
			uuid: must(text(section.uuid), 'uuid'), flow: oneOf([ 'xtls-rprx-vision' ])(section.vless_flow)
		})
	},

	vmess: {
		tls: 'optional', stream: true, named: true,
		user: (section) => compact({ uuid: must(text(section.uuid), 'uuid'), alterId: count(section.vmess_alterid) })
	}
};

function build(section, env, desc) {
	must(text(section['.name']), 'name');
	let address = text(section.address) == null ? '::' : must(ip(host(section.address)), 'address');
	let out = {
		type: section.type, tag: `cfg-${section['.name']}-in`,
		listen: address, listen_port: must(port(section.port), 'port'),
		...fields(section, LISTEN), ...fields(section, desc.fields ?? {})
	};
	let user = desc.user ? desc.user(section) : null;
	if (user)
		out.users = [ { ...(desc.named ? { name: `cfg-${section['.name']}-server` } : {}), ...user } ];

	let transport = desc.stream ? transportOf(section) : null;
	if (transport)
		out.transport = transport;
	if (desc.tls && flag(section.tls))
		out.tls = tlsOf(section, env);
	else if (desc.tls == 'required' || transport?.type == 'quic')
		die('it needs TLS');
	let mux = (desc.stream || desc.mux) ? multiplexOf(section) : null;
	if (mux)
		out.multiplex = mux;
	if (desc.finish)
		desc.finish(out, section, env);
	return out;
}

/* An inbound, or null with a reason in env.log: a server that cannot be written never stops the rest. */
export function serverInbound(section, env) {
	let reason = 'the type is not supported';
	section = type(section) == 'object' ? section : {};
	env = type(env) == 'object' ? env : {};
	try {
		if (type(section.type) == 'string' && TYPES[section.type])
			return build(section, env, TYPES[section.type]);
	}
	catch (e) {
		reason = e.message;
	}
	if (type(env.log) == 'function')
		env.log(`server ${section['.name'] ?? ''}: ${reason}`);
	return null;
};
