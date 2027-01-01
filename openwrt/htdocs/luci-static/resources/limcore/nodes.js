/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require baseclass';
'require form';
'require fs';
'require rpc';
'require uci';
'require ui';
'require limcore';
'require limcore.node-selection as nodeSelection';
'require limcore.node-share as nodeShare';
'require tools.widgets as widgets';

/* The Nodes page: own nodes (grid and edit dialog), their import, the subscriptions and the
 * ping settings. Blocks marked KEPT are carried over unchanged. */

/* AmneziaWG 3.x options, as the .conf (and Amnezia's own JSON) names them, with the UCI
 * option each is kept in. Values are numbers or ranges ("100-120"), the key a string. */
const AWG3_FIELDS = [
	[ 'HeaderProtectionKey',    'amnezia_header_protection_key' ],
	[ 'ContentPaddingAddition', 'amnezia_content_padding_addition' ],
	[ 'RekeyAfterTime',         'amnezia_rekey_after_time' ],
	[ 'RekeyTimeout',           'amnezia_rekey_timeout' ],
	[ 'RejectAfterTime',        'amnezia_reject_after_time' ],
	[ 'KeepaliveTimeout',       'amnezia_keepalive_timeout' ],
	[ 'MaxHandshakeAttempts',   'amnezia_max_handshake_attempts' ]
];
/* AWG 3.1 switches, written "on" by Amnezia; kept as UCI booleans. */
const AWG3_FLAGS = [
	[ 'RandomTrailers', 'amnezia_random_trailers' ],
	[ 'DisableCookies', 'amnezia_disable_cookies' ]
];
const awgFlag = (v) => /^(on|true|1|yes)$/i.test(String(v ?? '').trim()) ? '1' : null;
/* PersistentKeepalive may come as a range ("25-35"); the core takes one number. */
const awgKeepalive = (v) => (String(v ?? '').match(/^\s*(\d+)/) || [])[1] || null;

const callConfParse = rpc.declare({
	object: 'luci.limcore',
	method: 'conf_parse',
	params: [ 'text' ],
	reject: true
});

function isWgConf(text) {
	const first = text.split(/\r?\n/).map(line => line.trim()).find(line => line && !/^[#;]/.test(line));
	return /^\[interface\]\s*(?:[#;].*)?$/i.test(first || '');
}

/* ---- Amnezia vpn:// links ---- */

/* Empty strings, undefined and objects are not stored; numbers and booleans become strings. */
function scalar(value) {
	if (value == null || value === '' || typeof value === 'object')
		return null;

	return String(value);
}

function firstScalar(...values) {
	for (const value of values) {
		const text = scalar(value);

		if (text != null)
			return text;
	}

	return null;
}

function compactNode(node) {
	const result = {};

	for (const key of Object.keys(node)) {
		const value = node[key];

		if (Array.isArray(value)) {
			const list = value.map(scalar).filter((item) => item != null);

			if (list.length)
				result[key] = list;
		}
		else if (scalar(value) != null) {
			result[key] = scalar(value);
		}
	}

	return result;
}

function parseJSON(text) {
	try {
		return JSON.parse(text);
	}
	catch (err) {
		return null;
	}
}

/* Qt qCompress prefixes its zlib stream with the big-endian JSON size. Bound the
 * actual decompressed size too, as the size field comes from the pasted link. */
async function decodeVpnPayload(line) {
	const limit = 1024 * 1024;
	if (line.length > limit * 2)
		throw new Error('oversize vpn:// link');

	let data = decodeURIComponent(line.slice('vpn://'.length).split('#', 1)[0].trim())
		.replace(/-/g, '+').replace(/_/g, '/').replace(/=+$/, '');

	data += '='.repeat((4 - data.length % 4) % 4);

	const bytes = Uint8Array.from(atob(data), (char) => char.charCodeAt(0));

	if (bytes.length < 5)
		throw new Error('short vpn:// link');

	if (bytes.length <= limit && (bytes[0] === 0x7b || bytes[0] === 0xef || /\s/.test(String.fromCharCode(bytes[0]))))
		return JSON.parse(new TextDecoder().decode(bytes));

	/* Some generators omit the Qt prefix and emit the zlib stream directly. */
	const bare = (bytes[0] & 15) === 8 && (bytes[0] * 256 + bytes[1]) % 31 === 0;
	const size = bare ? limit : new DataView(bytes.buffer).getUint32(0);
	if (!size || size > limit)
		throw new Error('invalid vpn:// payload length');

	const reader = new Blob([ bare ? bytes : bytes.subarray(4) ]).stream().pipeThrough(new DecompressionStream('deflate')).getReader();
	const chunks = [];
	let offset = 0;
	for (;;) {
		const { done, value } = await reader.read();
		if (done) break;
		if (offset + value.length > size) {
			await reader.cancel();
			throw new Error('oversize vpn:// payload');
		}
		chunks.push(value);
		offset += value.length;
	}
	if (!bare && offset !== size)
		throw new Error('truncated vpn:// payload');
	return JSON.parse(await new Blob(chunks).text());
}

function awgPrefixes(value) {
	return [].concat(value || []).flatMap(item => String(item).split(','))
		.map(item => item.trim()).filter(Boolean)
		.map(ip => ip.includes('/') ? ip : ip + (ip.includes(':') ? '/128' : '/32'));
}

function wgKey(value, header = false) {
	if (/^[0-9a-f]{64}$/i.test(value))
		value = btoa(String.fromCharCode(...value.match(/../g).map(pair => parseInt(pair, 16))));
	if (!/^[A-Za-z0-9+/_-]{43}=?$/.test(value)) return null;
	const key = value.slice(0, 43).replace(/-/g, '+').replace(/_/g, '/') + '=';
	return header && !/[^\x00]/.test(atob(key)) ? null : key;
}

function awgRange(value, max = 4294967295) {
	const parts = /^(\d{1,10})(?:-(\d{1,10}))?$/.exec(value);
	if (!parts) return null;
	const low = +parts[1], high = +(parts[2] ?? parts[1]);
	return low <= high && high <= max ? [ low, high ] : null;
}

/* Requirements shared by the form, file and link imports.
 * Use the same defaults as the device for omitted magic headers. */
function awgRequirement(key, value, read) {
	if (value == null || value === '') return null;
	if (/^(jc|jmin|jmax|s[1-4])$/.test(key)) {
		const max = key === 'jc' ? 128 : 1500;
		if (!/^\d{1,10}$/.test(value) || +value > max) return '0…' + max;
		if (key === 'jc' && +value && !(+read('jmax') > 0)) return 'Jmax > 0';
		if (key === 'jmin' && +value > +(read('jmax') || 0)) return 'Jmin ≤ Jmax';
	}
	else if (/^h[1-4]$/.test(key)) {
		const range = awgRange(value);
		if (!range) return '0…4294967295';
		for (let i = 1; i <= 4; i++) {
			if (key === 'h' + i) continue;
			const other = awgRange(read('h' + i) || String(i));
			if (other && range[0] <= other[1] && other[0] <= range[1])
				return [ key.toUpperCase(), 'H' + i ];
		}
	}
	else if (key === 'header_protection_key') {
		if (!wgKey(value, true)) return 'Base64 (32 B) / HEX (64), ≠ 0';
		if ([ 's1', 's2', 's3', 's4' ].some(name => !(+read(name) >= 12))) return 'S1, S2, S3, S4 ≥ 12';
	}
	else if (AWG3_FIELDS.some(([, option]) => option === 'amnezia_' + key)) {
		const max = key === 'content_padding_addition' ? 1500 : 4294967295;
		if (!awgRange(value, max)) return '0…' + max;
	}
	return null;
}

/* Match the editor's CIDR and padded base64 inputs for all import paths. */
function editableWgNode(node) {
	if (node?.type !== 'amneziawg' && node?.type !== 'wireguard') return node;
	for (const key of [ 'wireguard_local_address', 'wireguard_allowed_ips' ])
		if (node[key]) node[key] = awgPrefixes(node[key]);
	for (const key of [ 'wireguard_private_key', 'wireguard_peer_public_key', 'wireguard_pre_shared_key', 'amnezia_header_protection_key' ]) {
		if (!node[key] && (key === 'wireguard_pre_shared_key' || key === 'amnezia_header_protection_key')) continue;
		node[key] = wgKey(node[key], key === 'amnezia_header_protection_key');
		if (!node[key]) return null;
	}
	if (node.type === 'amneziawg') {
		const fields = Object.keys(node).filter(key => key.startsWith('amnezia_') && scalar(node[key]) != null);
		if (!fields.length || fields.some(key => awgRequirement(key.slice(8), node[key], name => node['amnezia_' + name])))
			return null;
	}
	return node;
}

async function parseWgConf(text) {
	const reply = await callConfParse(text);
	if (reply?.node) reply.node = editableWgNode(reply.node);
	return reply;
}

const awgName = name => name.toLowerCase().replace(/[_-]/g, '');

/* An embedded .conf may be missing credentials that are present only as JSON.
 * Fill the missing fields of a single peer without altering its other settings. */
async function embeddedAwg(text, cfg, address) {
	const lines = text.split(/\r?\n/);
	const section = line => line.split(/[#;]/, 1)[0].trim().toLowerCase();
	const seen = new Set(lines.filter(line => line.includes('=')).map(line => awgName(line.split('=', 1)[0].trim())));
	const merged = [];
	const add = (name, value) => {
		if (!value || seen.has(awgName(name))) return;
		if (/[#;\x00-\x1f\x7f]/.test(value)) throw new Error('invalid vpn:// field');
		merged.push(name + ' = ' + value);
	};
	const singlePeer = lines.filter(line => section(line) === '[peer]').length === 1;
	for (const line of lines) {
		merged.push(line);
		if (section(line) === '[interface]') add('PrivateKey', scalar(cfg.clientprivkey));
		if (section(line) === '[peer]' && singlePeer) {
			add('PublicKey', scalar(cfg.serverpubkey));
			if (address && cfg.port) add('Endpoint', address + ':' + cfg.port);
		}
	}
	return (await callConfParse(merged.join('\n')))?.node;
}

async function amneziaAwgNode(doc, container, baseLabel) {
	const awg = container.awg && Object.keys(container.awg).length ? container.awg : (container.awg2 ?? container.awg3);

	if (!awg || typeof awg !== 'object')
		return null;

	const raw = awg.last_config;
	const last = typeof raw !== 'string' ? raw : isWgConf(raw) ? { config: raw } : parseJSON(raw);
	if (raw != null && (!last || typeof last !== 'object' || !Object.keys(last).length)) return null;
	const cfg = Object.create(null);
	for (const source of [ awg, last || {} ])
		for (const [ key, value ] of Object.entries(source))
			if (value != null && value !== '') cfg[awgName(key)] = value;
	/* Some exports put the connection only in last_config.config. Reuse the
	 * same router parser as for files. Explicit structured fields take priority. */
	const text = scalar(cfg.config);
	const embedded = text && isWgConf(text) ? await embeddedAwg(text, cfg, firstScalar(cfg.hostname, doc.hostName)) : null;
	if (text && !embedded) return null;
	const address = firstScalar(cfg.hostname, embedded?.address, doc.hostName)?.replace(/^\[|\]$/g, '');
	const port = firstScalar(cfg.port, embedded?.port);
	const clientIps = awgPrefixes([].concat(cfg.clientip || [], cfg.clientipv6 || []));
	const allowed = awgPrefixes(cfg.allowedips);
	const node = {
		...embedded,
		label: (baseLabel || address + ':' + port) + '-awg',
		type: 'amneziawg',
		address, port,
		wireguard_local_address: clientIps.length ? clientIps : embedded?.wireguard_local_address,
		wireguard_allowed_ips: allowed.length ? allowed : embedded?.wireguard_allowed_ips,
		wireguard_private_key: firstScalar(cfg.clientprivkey, embedded?.wireguard_private_key),
		wireguard_peer_public_key: firstScalar(cfg.serverpubkey, embedded?.wireguard_peer_public_key),
		wireguard_pre_shared_key: firstScalar(cfg.pskkey, embedded?.wireguard_pre_shared_key),
		wireguard_mtu: firstScalar(cfg.mtu, embedded?.wireguard_mtu),
		wireguard_persistent_keepalive_interval: awgKeepalive(cfg.persistentkeepalive ?? embedded?.wireguard_persistent_keepalive_interval)
	};

	for (const key of [ 'Jc', 'Jmin', 'Jmax', 'S1', 'S2', 'S3', 'S4', 'H1', 'H2', 'H3', 'H4', 'I1', 'I2', 'I3', 'I4', 'I5' ]) {
		const option = 'amnezia_' + key.toLowerCase();
		node[option] = firstScalar(cfg[awgName(key)], embedded?.[option]);
	}

	for (const [ key, option ] of AWG3_FIELDS)
		node[option] = firstScalar(cfg[awgName(key)], embedded?.[option]);

	for (const [ key, option ] of AWG3_FLAGS)
		node[option] = awgFlag(cfg[awgName(key)] ?? embedded?.[option]);

	if (!address || /[\s/]/.test(address) || !/^\d{1,5}$/.test(port) || +port < 1 || +port > 65535 ||
		!node.wireguard_local_address?.length || !editableWgNode(node))
		return null;

	const result = compactNode(node);
	if (Object.values(result).some(value => /[\x00-\x1f\x7f]/.test(String(value)))) return null;
	return result;
}

const XRAY_TRANSPORTS = {
	ws: 'ws', grpc: 'grpc', h2: 'http', http: 'http', httpupgrade: 'httpupgrade', xhttp: 'xhttp', splithttp: 'xhttp'
};

function amneziaXrayNode(doc, container, baseLabel) {
	const xray = container.xray;
	const conf = (xray && xray.last_config != null) ? parseJSON(xray.last_config) : null;

	if (!conf || typeof conf !== 'object')
		return null;

	const outbound = (Array.isArray(conf.outbounds) ? conf.outbounds : []).find((ob) =>
		ob && ![ 'freedom', 'blackhole', 'dns' ].includes(ob.protocol));

	if (!outbound)
		return null;

	const stream = outbound.streamSettings || {};
	const settings = outbound.settings || {};
	const transport = XRAY_TRANSPORTS[stream.network] || null;
	const node = {
		label: (baseLabel || '%s:%s'.format(doc.hostName, xray.port)) + '-XRay',
		transport: transport
	};

	let secure = false;

	if (stream.security === 'reality') {
		const reality = stream.realitySettings || {};

		secure = true;
		Object.assign(node, {
			tls: '1', tls_reality: '1', tls_sni: reality.serverName, tls_utls: reality.fingerprint,
			tls_reality_public_key: reality.publicKey, tls_reality_short_id: reality.shortId
		});
	}
	else if (stream.security === 'tls') {
		const tls = stream.tlsSettings || {};

		secure = true;
		Object.assign(node, {
			tls: '1', tls_sni: tls.serverName, tls_insecure: tls.allowInsecure ? '1' : '0', tls_utls: tls.fingerprint
		});
	}

	if (transport === 'ws') {
		const ws = stream.wsSettings || {};

		node.ws_path = ws.path;
		node.ws_host = ws.headers?.Host;
	}
	else if (transport === 'grpc') {
		node.grpc_servicename = (stream.grpcSettings || {}).serviceName;
	}
	else if (transport === 'xhttp') {
		const xs = stream.xhttpSettings || stream.splithttpSettings || {};

		Object.assign(node, {
			http_path: xs.path,
			http_host: xs.host,
			xhttp_mode: xs.mode,
			xhttp_padding_bytes: firstScalar(xs.xPaddingBytes, xs.x_padding_bytes),
			xhttp_sc_max_each_post_bytes: firstScalar(xs.scMaxEachPostBytes, xs.sc_max_each_post_bytes),
			xhttp_sc_min_posts_interval_ms: firstScalar(xs.scMinPostsIntervalMs, xs.sc_min_posts_interval_ms)
		});
	}

	switch (outbound.protocol) {
	case 'vless':
	case 'vmess': {
		const server = Array.isArray(settings.vnext) ? settings.vnext[0] : null;

		if (!server)
			return null;

		const user = (Array.isArray(server.users) ? server.users[0] : null) || {};

		Object.assign(node, { type: outbound.protocol, address: server.address, port: scalar(server.port), uuid: user.id });

		if (outbound.protocol === 'vless')
			node.vless_flow = secure ? user.flow : null;
		else
			node.vmess_alterid = String(user.alterId || 0);
		break;
	}
	case 'trojan':
	case 'shadowsocks': {
		const server = Array.isArray(settings.servers) ? settings.servers[0] : null;

		if (!server)
			return null;

		Object.assign(node, { type: outbound.protocol, address: server.address, port: scalar(server.port), password: server.password });

		if (outbound.protocol === 'shadowsocks')
			node.shadowsocks_encrypt_method = server.method;
		break;
	}
	default:
		return null;
	}

	return compactNode(node);
}

/* Amnezia's own share format. Throws or returns null for what it cannot read. */
async function parseVpnLink(line) {
	const doc = await decodeVpnPayload(line);

	if (!doc || typeof doc !== 'object')
		return null;

	const containers = Array.isArray(doc.containers) ? doc.containers : [];
	const supported = containers.filter(c => [ 'amnezia-awg', 'amnezia-awg2', 'amnezia-awg3', 'amnezia-xray' ].includes(c?.container));
	const container = supported.find(c => c.container === doc.defaultContainer) || supported[0];

	if (!container || typeof container !== 'object')
		return null;

	const baseLabel = scalar(doc.description) || scalar(doc.hostName) || null;

	switch (container.container) {
	case 'amnezia-awg':
	case 'amnezia-awg2':
	case 'amnezia-awg3':
		return amneziaAwgNode(doc, container, baseLabel);
	case 'amnezia-xray':
		return amneziaXrayNode(doc, container, baseLabel);
	default:
		return null;
	}
}

const callLinksParse = rpc.declare({
	object: 'luci.limcore',
	method: 'links_parse',
	params: ['lines', 'features'],
	reject: true
});

/* Share links are parsed on the router (link.uc), the same way as subscriptions. */
async function parseShareLinks(lines, features) {
	const nodes = [];
	for (let i = 0; i < lines.length; i += 100) {
		const answer = await callLinksParse(lines.slice(i, i + 100), features);
		if (!Array.isArray(answer?.results)) throw new Error(answer?.error || 'links_parse');
		answer.results.forEach(result => nodes.push(editableWgNode(result.node) || null));
	}
	return nodes;
}

/* Share-link batches keep distinct configurations even when labels or folders repeat. */
function importedNodeValue(value) {
	if (Array.isArray(value)) return value.map(importedNodeValue);
	if (value && typeof value === 'object')
		return Object.keys(value).sort().map(k => [k, importedNodeValue(value[k])]);
	// UCI reloads scalar options as strings, including numeric ports from JSON links.
	return value == null ? value : String(value);
}

function importedNodeKey(config) {
	const omit = ['grouphash', 'bind_interface'];
	return limcore.calcStringMD5(JSON.stringify(Object.keys(config)
		.filter(k => !k.startsWith('.') && !omit.includes(k) && config[k] != null && config[k] !== '')
		.sort().map(k => [k, importedNodeValue(config[k])])));
}

async function parseImportedLinks(text, features) {
	if (isWgConf(text)) {
		const reply = await parseWgConf(text);
		return { configs: reply?.node ? [ reply.node ] : [], invalidConf: !reply?.node,
			warnings: reply?.warnings, duplicateLines: [], invalidLines: [] };
	}

	const seen = new Set(), duplicateLines = [], invalidLines = [], entries = [];
	text.split(/\r?\n/).forEach((raw, i) => {
		const line = raw.trim();
		if (!line) return;
		if (seen.has(line)) return duplicateLines.push(i + 1);
		seen.add(line);
		entries.push({ line, number: i + 1 });
	});

	const isVpn = entry => /^vpn:\/\//i.test(entry.line);
	const links = entries.filter(entry => !isVpn(entry));
	const parsed = links.length ? await parseShareLinks(links.map(entry => entry.line), features) : [];
	links.forEach((entry, i) => { entry.config = parsed[i]; });
	/* One malformed line must not abort the rest of the batch. */
	await Promise.all(entries.filter(isVpn).map(async entry => {
		entry.config = await parseVpnLink(entry.line).catch(() => null);
	}));

	const configs = [];
	entries.forEach(({ config, number }) => {
		if (config?.type && config.address && config.port) configs.push(config);
		else invalidLines.push(number);
	});
	return { configs, duplicateLines, invalidLines };
}

function storeImportedNodes(configs, configName, folder, allowInsecure, packetEncoding) {
	const own = uci.sections(configName, 'node').filter(n => !n.grouphash);
	const existing = new Set(own.map(importedNodeKey));
	/* Two servers may share a name, but the node form wants names unique within a folder
	 * (Save & Apply refused the whole page otherwise), so a repeated one gets " · 2". */
	const labels = new Set(own.filter(n => String(n.folder || '').trim() === (folder || ''))
		.map(n => n.label).filter(Boolean));
	let added = 0, duplicates = 0;
	configs.forEach(source => {
		const config = Object.assign({}, source);
		if (config.tls === '1' && allowInsecure === '1') config.tls_insecure = '1';
		if (['vless', 'vmess'].includes(config.type)) config.packet_encoding = packetEncoding;
		if (folder) config.folder = folder;
		const key = importedNodeKey(config);
		if (existing.has(key)) { duplicates++; return; }
		if (config.label && labels.has(config.label)) {
			let n = 2;
			while (labels.has(config.label + ' · ' + n)) n++;
			config.label = config.label + ' · ' + n;
		}
		if (config.label) labels.add(config.label);
		let sid = key, attempt = 0;
		// Never overwrite a subscription node or a different existing configuration.
		while (uci.get(configName, sid)) sid = limcore.calcStringMD5(key + '|' + (++attempt));
		sid = uci.add(configName, 'node', sid);
		Object.keys(config).forEach(k => { if (config[k] != null) uci.set(configName, sid, k, config[k]); });
		existing.add(key);
		added++;
	});
	return { added, duplicates };
}
/* KEPT K3: carried over word for word */
const callNodesProbeStart = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_start',
	params: ['targets'],
	expect: { '': {} }
});

const callNodesProbeStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_status',
	expect: { '': {} }
});

/* Cells are written into directly rather than re-rendered through the form, because the
 * nodes are spread over several tabs (own nodes, then one tab per subscription) and a
 * sweep covers all of them at once. Writing straight into the cells fills in the tabs the
 * user is not looking at too, so switching to one afterwards shows results already there.
 *
 * Addressed by the row's data-sid and the cell's data-name, both of which the table
 * already carries. An id placed on a <span> returned from cfgvalue() looked like the
 * obvious handle and silently never worked: a GridSection renders its rows through
 * textvalue(), which stringifies whatever cfgvalue() returns, so the element never
 * reached the DOM and every lookup for it came back empty. The sweep ran, reported all
 * twelve nodes, and left the column blank. */
function delayCell(section_id) {
	return document.querySelector('tr[data-sid="%s"] [data-name="_delay"]'.format(section_id));
}

function paintDelay(section_id, delay, tcp) {
	const el = delayCell(section_id);
	if (!el)
		return;

	el.removeAttribute('aria-busy');
	el.title = '';
	if (delay == null || limcore.delayBand(delay) === 'dead') {
		const reached = Number.isFinite(tcp) && tcp > 0 && tcp < 65535;
		el.textContent = reached ? 'TCP ' + _('%d ms').format(tcp) : _('No answer');
		if (reached) el.title = _('TCP connection only. The VPN test did not respond.');
		el.style.color = limcore.delayColor(65535);
		return;
	}

	el.textContent = _('%d ms').format(delay);
	/* Bands rather than a number alone: the useful question is "which of these should I
	 * switch to", and a column of bare figures makes the reader do the sorting. The bands
	 * live in the shared helper so the pool table on the client page paints the same
	 * figure the same colour. */
	el.style.color = limcore.delayColor(delay);
}

function speedCell(section_id) {
	return document.querySelector('tr[data-sid="%s"] [data-name="_speed"]'.format(section_id));
}

/* Down and up in one cell, in that order: a column each would push the address and port
 * off the visible width, and the pair is read as one figure anyway. */
function paintSpeed(section_id, row) {
	const el = speedCell(section_id);
	if (!el)
		return;

	el.title = '';
	if (row.state === 'done' || row.state === 'error') el.removeAttribute('aria-busy');
	else el.setAttribute('aria-busy', 'true');

	if (row.state === 'error') {
		el.textContent = '–';
		el.style.color = limcore.delayColor(65535);
		if (row.error)
			el.title = row.error;
		return;
	}

	/* A running transfer reports what it has averaged so far, and that figure climbs as the
	 * streams reach their ceiling. Showing it beats showing the word "download…" for the
	 * length of the test: the number people trust is the one they watched settle, and on a
	 * serial sweep there is a lot of waiting to fill. Grey until it is final, so a figure
	 * still on its way up is not read as the answer. */
	const running = (row.state !== 'done');
	if (running && row.download == null) {
		el.textContent = limcore.speedtestStageText(row.state);
		el.style.color = 'var(--lc-muted)';
		return;
	}

	const dl = (row.download == null) ? null : (row.download * 8) / 1000000;
	const up = (row.upload == null) ? null : (row.upload * 8) / 1000000;

	el.textContent = '%s / %s'.format(fmtMbit(dl), fmtMbit(up));
	el.title = _('%s down, %s up, measured against %s').format(fmtMbit(dl), fmtMbit(up), row.server || row.host || '?');
	if (running) {
		el.style.color = 'var(--lc-muted)';
		return;
	}
	/* Same shape of banding as the delay column, on the figure that decides whether media
	 * loads: below 10 Mbit/s a node is why video buffers, however well it pings. */
	el.style.color = (dl == null) ? limcore.delayColor(65535) : (dl >= 50) ? limcore.delayColor(50) : (dl >= 10) ? limcore.delayColor(200) : limcore.delayColor(65535);
}

// A test can stop before reporting all its results. Clear unfinished cells on
// every exit path, keeping the measurements that already arrived.
function startCells(sections, cell) {
	for (const sec of sections) {
		const el = cell(sec['.name']);
		if (!el) continue;
		el.setAttribute('aria-busy', 'true');
		el.textContent = '…';
		el.style.color = '';
		el.title = '';
	}
}

function finishCells(column) {
	// Joined jobs may also have painted nodes outside the current folder.
	for (const el of document.querySelectorAll('.lc-node-table [data-name="%s"][aria-busy="true"]'.format(column))) {
		el.removeAttribute('aria-busy');
		el.textContent = '–';
		el.style.color = '';
		el.title = '';
	}
}

function runNodeSweep(msgEl, sections) {
	msgEl.style.color = '';
	msgEl.textContent = _('Testing…');

	return callNodesProbeStart(sections.map((sec) => sec['.name']).join(' ')).then((res) => {
		if (!res || res.result !== true)
			return Promise.reject(new Error(res?.error || _('could not start the test')));

		startCells(sections, delayCell);
		const total = res.total || sections.length;
		/* The router checks 12 nodes at a time, up to ~13 s for a dead one. */
		const deadline = Date.now() + 90000 + Math.ceil(total / 12) * 13000;

		const poll = () => new Promise((resolve) => window.setTimeout(resolve, 1500))
			.then(callNodesProbeStatus)
			.then((st) => {
				for (const r of (st?.results || []))
					paintDelay(r.section, r.delay, r.tcp);

				if (!st || st.running !== true) {
					const seen = (st?.results || []).length;
					msgEl.textContent = _('Tested %d of %d nodes.').format(seen, total);
					return;
				}

				msgEl.textContent = _('Testing… %d of %d').format((st.results || []).length, total);

				/* A deadline, not an attempt count: the poll interval is the only thing
				 * that would otherwise bound this, and a probe core that never came up
				 * would leave the button disabled for as long as the page stayed open. */
				if (Date.now() > deadline) {
					msgEl.style.color = 'var(--lc-err)';
					msgEl.textContent = _('Test timed out.');
					return;
				}
				return poll();
			});

		return poll();
	}).catch((e) => {
		msgEl.style.color = 'var(--lc-err)';
		msgEl.textContent = e.message || _('Test failed');
	}).finally(() => finishCells('_delay'));
}

const callSpeedtestStart = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_start',
	params: ['targets'],
	expect: { '': {} }
});

const callSpeedtestStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_status',
	expect: { '': {} }
});

const callSpeedtestStop = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_stop',
	expect: { '': {} }
});

/* The sweep runs on the router and the only way out of one used to be to wait: a dozen
 * nodes is ten minutes of held uplink for someone who changed their mind after the second.
 *
 * The selection toolbar points at that single running check. */
let speedtestStopped = false;
let stopButton;

function makeSpeedtestStopButton() {
	const btn = E('button', {
		type: 'button', 'class': 'btn cbi-button cbi-button-negative',
		'style': 'display:none',
		'click': function() {
			speedtestStopped = true;
			btn.disabled = true;
			btn.textContent = _('Stopping…');
			return L.resolveDefault(callSpeedtestStop(), {});
		}
	}, [ _('Stop') ]);

	stopButton = btn;
	return btn;
}

function showSpeedtestStop(show) {
	if (!stopButton) return;
	stopButton.style.display = show ? '' : 'none';
	if (show) {
		stopButton.disabled = false;
		stopButton.textContent = _('Stop');
	}
}

/* Speedtest reports bytes per second and everybody reads their line in megabits, so the
 * conversion happens before this and what is left is the rounding: three digits of Mbit/s
 * in a grid cell is noise, and a node doing 278 does not need the .3. */
function fmtMbit(mbit) {
	if (mbit == null)
		return '–';
	return (mbit >= 100) ? mbit.toFixed(0) : mbit.toFixed(1);
}

/* A speed test, next to the reachability sweep, because latency alone answers the wrong
 * question. A node fronted by a CDN pings from the nearest edge and can still stall real
 * transfers — which is how a pool ends up parked on its "fastest" node while media loads
 * badly on it. This is the measurement that tells those apart.
 *
 * Every node in turn, one at a time: two transfers sharing the uplink measure each other,
 * so the sweep is necessarily serial and is worth watching while it runs. Everything goes
 * through a node — there is no direct run to choose, because Ookla is unreachable from
 * Russia without one and a direct attempt reports a blank rather than a baseline.
 *
 * Results are written straight into the grid's speed column, the same way the delay sweep
 * writes into its own, so nodes on the tabs the user is not looking at are filled in too. */
function runSpeedtestSweep(msgEl, sections) {
	msgEl.style.color = '';
	msgEl.textContent = _('Starting…');

	speedtestStopped = false;
	showSpeedtestStop(true);

	const targets = sections.map((sec) => sec['.name']).join(' ');

	return callSpeedtestStart(targets).then((res) => {
		/* A sweep outlives the page: it runs on the router, and reloading mid-run used to
		 * leave it there with the button answering "already running" and no way to see how
		 * far it had got. A run in flight is something to join, not an error — so poll it
		 * and paint what it reports, rather than starting a second one on top. */
		const attached = (res && res.result !== true && res.running === true);
		/* Pressed while another tab's sweep was in flight: these nodes are now behind it
		 * rather than dropped, which is what the second press used to amount to. */
		const queued = (res && res.result === true && res.queued === true);

		if (!res || (res.result !== true && !attached))
			return Promise.reject(new Error(res?.error || _('could not start the test')));

		if (attached)
			msgEl.textContent = _('A test was already running — showing it.');
		else if (queued)
			msgEl.textContent = _('Queued — these nodes are measured once the running test finishes.');

		// A joined run may have already filled in some of these cells.
		if (!attached)
			startCells(sections, speedCell);

		const total = sections.length;
		const timedOut = limcore.speedtestTimeout(queued || attached);

		/* Rows for other tabs are painted too — that is how a sweep fills in the tabs
		 * nobody is looking at — but the progress line counts only what this press asked
		 * for, or a queued run reports somebody else's nodes as its own. */
		const mine = {};
		for (const sec of sections)
			mine[sec['.name']] = true;

		const poll = () => new Promise((resolve) => window.setTimeout(resolve, 1500))
			.then(callSpeedtestStatus)
			.then((st) => {
				const results = st?.results || [];

				for (const r of results)
					paintSpeed(r.section, r);

				const ours = results.filter((r) => mine[r.section]);

				if (!st || st.running !== true) {
					const done = ours.filter((r) => r.state === 'done').length;
					msgEl.textContent = speedtestStopped
						? _('Stopped — %d of %d nodes measured.').format(done, total)
						: _('Tested %d of %d nodes.').format(done, total);
					return;
				}

				/* Still waiting behind another tab's sweep: say so, rather than showing
				 * "0 of 6" as though this run had stalled on its first node. */
				const waiting = (st.pending || []).filter((sec) => mine[sec]).length;
				if (!ours.length && waiting)
					msgEl.textContent = _('Queued — %d nodes waiting for the running test.').format(waiting);
				else
					msgEl.textContent = _('Testing… %d of %d').format(ours.length, total);

				if (timedOut(results)) {
					msgEl.style.color = 'var(--lc-err)';
					msgEl.textContent = _('Test timed out.');
					return;
				}
				return poll();
			});

		return poll();
	}).catch((e) => {
		msgEl.style.color = 'var(--lc-err)';
		msgEl.textContent = e.message || _('Test failed');
	}).finally(() => {
		showSpeedtestStop(false);
		finishCells('_speed');
	});
}

/* Folders of own nodes, the way PassWall groups them: a name in the node's `folder` option,
 * nothing more. Subscription nodes are grouped by their subscription already; the own ones
 * all landed in one heap, AmneziaWG next to a dozen VLESS. A folder exists while a node is
 * in it. `null` shows them all. */
let ownFolder = null, newFolder = null;
try {
	const f = sessionStorage.getItem('limcore-node-folder');
	if (f != null) ownFolder = f;
} catch (e) {}

const nodeFolder = (sid) => String(uci.get('limcore', sid, 'folder') || '').trim();

function ownFolders(belongs) {
	const names = new Set();
	for (const sec of uci.sections('limcore', 'node'))
		if (belongs(sec['.name']) && nodeFolder(sec['.name']))
			names.add(nodeFolder(sec['.name']));
	return [...names].sort((a, b) => a.localeCompare(b));
}

/* Hides the grid rows outside the folder on screen. Rows rather than the section's filter,
 * so a folder switch needs no re-render of the whole page. */
function applyOwnFolder(root, belongs) {
	const rows = (root || document).querySelectorAll('#cbi-limcore-node tr.cbi-section-table-row[data-sid]');
	for (const tr of rows) {
		const sid = tr.getAttribute('data-sid');
		tr.style.display = (!belongs(sid) || ownFolder == null || nodeFolder(sid) === ownFolder) ? '' : 'none';
	}
}

/* A text field offering the folders there are, for the import dialogs. */
function folderInput(belongs) {
	const id = 'lc-folders-' + Math.random().toString(36).slice(2);
	return E('div', { 'style': 'margin:.6em 0' }, [
		E('label', { for: id + '-input', 'style': 'display:block;margin-bottom:.2em' }, _('Folder')),
		E('input', { id: id + '-input', 'type': 'text', 'class': 'cbi-input-text', 'list': id,
			'placeholder': _('No folder'), 'value': ownFolder || '' }),
		E('datalist', { 'id': id }, [...new Set([ ...ownFolders(belongs), ...(newFolder ? [ newFolder ] : []) ])]
			.map((f) => E('option', { 'value': f })))
	]);
}

function addFolderBar(s, tabname, belongs, onChange) {
	const o = s.taboption(tabname, form.DummyValue, '_node_folders', _('Folders'));
	o.cfgvalue = function() {
		const bar = E('div', { 'class': 'lc-folders' });
		const order = limcore.nodeGroups(false, true).map(group => group.key);
		let saved = order.filter(key => key.startsWith('folder:'));
		const draw = () => {
			const folders = ownFolders(belongs);
			/* One made here stays on screen while empty, so nodes can be put into it. */
			if (newFolder && !folders.includes(newFolder))
				folders.push(newFolder);
			if (ownFolder != null && ownFolder !== '' && !folders.includes(ownFolder))
				ownFolder = null;
			const own = uci.sections('limcore', 'node').filter((sec) => belongs(sec['.name']));
			const count = (f) => own.filter((sec) => f == null || nodeFolder(sec['.name']) === f).length;
			if (ownFolder === '' && !count('')) ownFolder = null;
			const main = uci.get('limcore', 'config', 'main_node');
			const pick = (f) => {
				ownFolder = f;
				try {
					if (f == null) sessionStorage.removeItem('limcore-node-folder');
					else sessionStorage.setItem('limcore-node-folder', f);
				} catch (e) {}
				draw();
				applyOwnFolder(document, belongs);
				if (onChange) onChange();
			};
			const btn = (f, title) => E('button', {
				type: 'button', 'aria-pressed': String(ownFolder === f),
				'class': 'lc-folder' +
					((f != null && own.some((sec) => sec['.name'] === main && nodeFolder(main) === f)) ? ' live' : ''),
				click: () => { pick(f); bar.querySelector('[aria-pressed="true"]')?.focus(); }
			}, [ limcore.renderNodeLabel(title), ' (%d)'.format(count(f)) ]);
			const items = [];
			if (folders.length) {
				items.push(btn(null, _('All')));
				if (count('') > 0) folders.unshift('');
				const names = new Set(folders);
				const keys = saved.filter(key => names.has(key.slice(7)));
				const reorder = limcore.groupReorder(keys, next => {
					saved = next;
					draw();
				}, order);
				const sorted = keys.map(key => key.slice(7));
				for (const f of sorted.concat(folders.filter(f => !sorted.includes(f)))) {
					const button = btn(f, f || _('No folder'));
					if (!s.map.readonly) reorder(button, 'folder:' + f);
					items.push(button);
				}
			}
			const addEl = E('button', {
				type: 'button', 'class': 'lc-folder add', disabled: s.map.readonly || null,
				title: _('A folder appears once a node is in it: imports and new nodes go into the folder on screen.'),
				click: () => {
					const cancel = () => { editor.replaceWith(addEl); addEl.focus(); };
					const submit = () => {
						const name = input.value.trim();
						if (!name) return;
						newFolder = name;
						pick(name);
						bar.querySelector('[aria-pressed="true"]')?.focus();
					};
					const save = E('button', { type: 'button', 'class': 'lc-folder', disabled: true, click: submit }, _('Add'));
					const input = E('input', {
						type: 'text', 'class': 'cbi-input-text lc-folder-name', 'aria-label': _('Folder name'),
						placeholder: _('Folder name'), input: () => { save.disabled = !input.value.trim(); },
						keydown: (ev) => {
							if (ev.isComposing || !['Enter', 'Escape'].includes(ev.key)) return;
							ev.preventDefault();
							if (ev.key === 'Enter') submit(); else cancel();
						}
					});
					const editor = E('div', { 'class': 'lc-folder-editor' }, [
						input, save, E('button', { type: 'button', 'class': 'lc-folder', click: cancel }, _('Cancel'))
					]);
					addEl.replaceWith(editor);
					input.focus();
				}
			}, '+ ' + _('New folder'));
			bar.replaceChildren(...items, addEl);
		};
		draw();
		return bar;
	};
	o.description = _('Choose a folder for new nodes and imports.');
}

/* END KEPT K3 */

/* ---- Small helpers ---- */

const expecting = (what) => _('Expecting: %s').format(what);

const notify = (text, kind) => ui.addNotification(null, E('p', {}, [ text ]), kind);

/* The dialog's elements, by LuCI's ids. */
const widgetOf = (sid, option) => document.getElementById('cbid.limcore.%s.%s'.format(sid, option));

const checkboxOf = (sid, option) => widgetOf(sid, option)?.querySelector('input[type="checkbox"]') || null;

function descriptionOf(sid, option) {
	return widgetOf(sid, option)?.closest('.cbi-value')?.querySelector('.cbi-value-description');
}

function setDescription(sid, option, html) {
	const el = descriptionOf(sid, option);

	if (el)
		el.innerHTML = html;
}

/* A flag that lowers TLS checks asks first; declined, the box is unchecked again. */
async function confirmInsecure(ev, sid, value) {
	if (value === '1' && !await limcore.ask(_('Are you sure to allow insecure?'), _('Enable'))) {
		const box = checkboxOf(sid, this.option);

		if (box)
			box.checked = false;
	}
}

/* One depends() per type, each with the same extra conditions. */
function dependsTypes(o, types, extra) {
	for (const type of types)
		o.depends(Object.assign({ type }, extra || {}));
}

function addValues(o, pairs) {
	for (const pair of pairs) {
		if (Array.isArray(pair))
			o.value(pair[0], pair[1]);
		else
			o.value(pair);
	}
}

const TLS_FORCED = [ 'anytls', 'hysteria', 'hysteria2', 'shadowtls', 'tuic' ];
const PASSWORD_REQUIRED = [ 'anytls', 'shadowsocks', 'shadowtls', 'trojan' ];
const CERT_PATH = '/etc/limcore/certs/client_ca.pem';
const ECH_PATH = '/etc/limcore/certs/client_ech_conf.pem';
const UPDATE_SCRIPT = '/etc/limcore/scripts/update_subscriptions.uc';

const D1 = () => _('Specifies the period of time (in seconds) after which a health check will be performed using a ping frame if no frames have been received on the connection.<br/>Please note that a ping response is considered a received frame, so if there is no other traffic on the connection, the health check will be executed every interval.');
const D2 = () => _('Specifies the timeout duration (in seconds) after sending a PING frame, within which a response must be received.<br/>If a response to the PING frame is not received within the specified timeout duration, the connection will be closed.');

/* ---- Which nodes are own ---- */

let liveCache = { key: null, hashes: new Set() };

function liveSubscriptions() {
	const urls = L.toArray(uci.get('limcore', 'subscription', 'subscription_url')).map(String);
	const key = urls.join('\n');

	if (liveCache.key !== key) {
		const hashes = urls.map((url) => {
			const cut = url.indexOf('#');

			return limcore.calcStringMD5(cut < 0 ? url : url.slice(0, cut));
		});

		liveCache = { key, hashes: new Set(hashes) };
	}

	return liveCache.hashes;
}

/* No grouphash, or that of a subscription no longer listed. */
function ownNode(sid) {
	const hash = uci.get('limcore', sid, 'grouphash');

	return !hash || !liveSubscriptions().has(hash);
}

function shownOwn(sid) {
	return ownNode(sid) && (ownFolder == null || nodeFolder(sid) === ownFolder);
}

function isOwnNodeSection(sid) {
	return uci.get('limcore', sid, '.type') === 'node' && ownNode(sid);
}

/* ---- Imports ---- */

function folderValue(folderEl) {
	return String(folderEl.querySelector('input')?.value || '').trim();
}

// These dialogs explicitly stage their own changes. Calling map.save() here
// also parses and writes unrelated edits on the subscription and ping tabs.
function saveStagedChanges(map) {
	return limcore.preserveFormEdits(map, async () => {
		await uci.save();
		await map.load();
		await map.reset();
	});
}

function showSubscriptionDevice(map, automaticHwid) {
	const fields = [
		[ 'hwid', _('HWID'), automaticHwid ],
		[ 'device_os', _('OS'), 'Android' ],
		[ 'device_os_version', _('OS version'), '15' ],
		[ 'device_model', _('Model'), 'Android' ]
	];
	const inputs = fields.map(([option, label, placeholder]) => {
		const input = E('input', {
			id: 'limcore-sub-device-' + option, class: 'cbi-input-text', type: 'text', style: 'width:100%',
			value: uci.get('limcore', 'subscription', option) || '', placeholder: placeholder,
			autocomplete: 'off', spellcheck: 'false'
		});
		return { option, input, row: E('p', {}, [ E('label', { for: input.id }, label), E('br'), input ]) };
	});
	const hwid = inputs[0].input;
	const updatePlaceholders = () => {
		const android = (inputs[1].input.value.trim() || 'Android').toLowerCase() === 'android';
		inputs[2].input.placeholder = android ? '15' : '';
		inputs[3].input.placeholder = android ? 'Android' : '';
	};
	inputs[1].input.addEventListener('input', updatePlaceholders);
	updatePlaceholders();
	const status = E('span', { role: 'status' });
	const copy = async () => {
		const original = hwid.value, value = original.trim() || automaticHwid;
		if (!value) return;
		let copied = false;
		if (navigator.clipboard && window.isSecureContext) {
			try { await navigator.clipboard.writeText(value); copied = true; }
			catch (e) { /* Fall back to the selected field below. */ }
		}
		if (!copied) {
			hwid.value = value;
			hwid.focus();
			hwid.select();
			try { copied = document.execCommand('copy'); }
			catch (e) { /* Report the failure in the dialog. */ }
			finally { hwid.value = original; }
		}
		status.textContent = copied ? _('Copied') : _('Could not copy');
	};
	const copyButton = E('button', { type: 'button', class: 'btn', click: ui.createHandlerFn(this, copy) }, _('Copy'));
	const updateCopy = () => {
		copyButton.disabled = !hwid.value.trim() && !automaticHwid;
		status.textContent = '';
	};
	hwid.addEventListener('input', updateCopy);
	updateCopy();
	const reset = () => {
		for (const { input } of inputs)
			input.value = '';
		updatePlaceholders();
		updateCopy();
	};
	const save = () => {
		for (const { option, input } of inputs) {
			const value = input.value.trim();
			if (value)
				uci.set('limcore', 'subscription', option, value);
			else
				uci.unset('limcore', 'subscription', option);
		}
		return saveStagedChanges(map).then(() => ui.hideModal());
	};
	ui.showModal(_('Device data'), [
		E('p', {}, _('Subscription panels see these values. Empty fields use the defaults. Changing your HWID may register another device.')),
		inputs[0].row,
		E('p', {}, [
			E('button', { class: 'btn', click: () => {
				hwid.value = Array.from(crypto.getRandomValues(new Uint8Array(8)), b => b.toString(16).padStart(2, '0')).join('');
				updateCopy();
			} }, _('Random')),
			' ', copyButton, ' ', status
		]),
		...inputs.slice(1).map(({ row }) => row),
		E('div', { class: 'right' }, [
			E('button', { class: 'btn', click: reset }, _('Reset')),
			' ', E('button', { class: 'btn', click: ui.hideModal }, _('Cancel')),
			' ', E('button', { class: 'btn cbi-button-apply', click: ui.createHandlerFn(this, save) }, _('Save'))
		])
	]);
}

function showImportDialog(title, description, widget, folder, handler) {
	const input = widget.querySelector('textarea') || widget;
	input.setAttribute('aria-label', title);
	input.spellcheck = false;
	const status = E('p', { role: 'status' });
	const report = (message) => { status.textContent = message; };
	const submit = E('button', { type: 'button', 'class': 'btn cbi-button-action',
		click: ui.createHandlerFn(null, () => handler(report))
	}, _('Import'));
	const update = () => {
		submit.disabled = input.type === 'file' ? !input.files?.length : !input.value.trim();
		report('');
	};
	input.addEventListener(input.type === 'file' ? 'change' : 'input', update);
	update();
	ui.showModal(title, [
		E('p', {}, description), widget, folder, status,
		E('div', { 'class': 'right' }, [
			E('button', { type: 'button', 'class': 'btn', click: ui.hideModal }, _('Cancel')),
			' ', submit
		])
	]);
	input.focus();
}

function showLinkImport(map, features) {
	const textarea = new ui.Textarea('', { rows: 10, placeholder: 'vless://…\nawg://…\nvpn://…' });
	const folderEl = folderInput(ownNode);

	const doImport = (report) => {
		const folder = folderValue(folderEl);
		return parseImportedLinks(String(textarea.getValue() || ''), features).then((batch) => {
			if (batch.invalidConf) {
				report(_('No valid WireGuard/AmneziaWG config found.'));
				return;
			}
			const result = storeImportedNodes(batch.configs, 'limcore', folder,
				uci.get('limcore', 'subscription', 'allow_insecure'),
				uci.get('limcore', 'subscription', 'packet_encoding'));

			const summary = _('Imported: %s. Already present: %s. Invalid or unsupported: %s.').format(
				result.added, result.duplicates + batch.duplicateLines.length, batch.invalidLines.length);
			const invalid = batch.invalidLines.length
				? _('Could not import lines: %s. Check the link format and protocol support.').format(
					batch.invalidLines.slice().sort((a, b) => a - b).join(', ')) : '';

			if (!result.added) {
				report([summary, invalid].filter(Boolean).join(' '));
				return;
			}

			return saveStagedChanges(map).then(() => {
				ui.hideModal();
				notify(summary, 'info');
				if (invalid) notify(invalid, 'info');
				for (const warning of batch.warnings || []) notify(String(warning), 'info');
			});
		}).catch(() => {
			report(_('Could not save imported nodes. No successful import was confirmed.'));
		});
	};

	showImportDialog(_('Import share links'),
		_('Supported: Amnezia (vpn://), Hysteria, Mieru, NaïveProxy (naive://), Shadowsocks (ss://), SSH, Trojan, v2rayN (VMess), WireGuard and VLESS (vless://).') +
			' AmneziaWG (awg://, amneziawg://, .conf).',
		textarea.render(), folderEl, doImport);
}

/* A label already used anywhere gets -2, -3… (link imports count within the folder instead). */
function freeConfLabel(label) {
	const taken = new Set(uci.sections('limcore', 'node').map((sec) => sec.label).filter(Boolean));

	if (!taken.has(label))
		return label;

	let n = 2;

	while (taken.has(label + '-' + n))
		n++;

	return label + '-' + n;
}

function storeConfNode(node, folder) {
	const config = Object.assign({}, node);

	if (config.label)
		config.label = freeConfLabel(String(config.label));

	if (folder)
		config.folder = folder;

	const sid = uci.add('limcore', 'node');

	for (const key of Object.keys(config)) {
		const value = config[key];

		if (value == null)
			continue;

		uci.set('limcore', sid, key, Array.isArray(value) ? value.map(String) : String(value));
	}

	return config;
}

function readFileText(file) {
	if (typeof file.text === 'function')
		return file.text();

	return new Promise((resolve, reject) => {
		const reader = new FileReader();

		reader.onload = () => resolve(String(reader.result));
		reader.onerror = () => reject(reader.error);
		reader.readAsText(file);
	});
}

function showConfImport(map) {
	const fileEl = E('input', { 'type': 'file', 'accept': '.conf' });
	const folderEl = folderInput(ownNode);

	const doImport = (report) => {
		const file = fileEl.files?.[0];

		if (!file) return;

		const folder = folderValue(folderEl);

		return readFileText(file)
			.then((text) => parseWgConf(text))
			.catch(() => null)
			.then((reply) => {
				if (!reply || reply.error || !reply.node || typeof reply.node !== 'object') {
					report(_('No valid WireGuard/AmneziaWG config found.'));
					return;
				}

				let stored;

				try {
					stored = storeConfNode(reply.node, folder);
				}
				catch (err) {
					return Promise.reject(err);
				}

				return saveStagedChanges(map).then(() => {
					ui.hideModal();
					notify(_('Successfully imported node: %s').format(stored.label ?? ''), 'info');

					const warnings = L.toArray(reply.warnings).filter((w) => w != null && w !== '');

					if (warnings.length)
						ui.addNotification(null, warnings.map((w) => E('p', {}, [ String(w) ])), 'info');
				});
			})
			.catch(() => {
				report(_('Could not save imported nodes. No successful import was confirmed.'));
			});
	};

	showImportDialog(_('Import .conf file'), _('Select a WireGuard or AmneziaWG .conf file.'),
		fileEl, folderEl, doImport);
}

/* ---- The own nodes grid and its dialog ---- */

function typeChoices(features) {
	const types = [ [ 'direct', _('Direct') ], [ 'anytls', _('AnyTLS') ], [ 'http', _('HTTP') ] ];

	if (features.with_quic)
		types.push([ 'hysteria', _('Hysteria') ], [ 'hysteria2', _('Hysteria2') ], [ 'mieru', _('Mieru') ]);

	types.push([ 'shadowsocks', _('Shadowsocks') ], [ 'shadowtls', _('ShadowTLS') ]);

	if (features.with_naive_outbound)
		types.push([ 'naive', _('NaïveProxy') ]);

	types.push([ 'socks', _('Socks') ], [ 'ssh', _('SSH') ], [ 'trojan', _('Trojan') ]);

	if (features.with_quic)
		types.push([ 'tuic', _('Tuic') ]);

	if (features.with_wireguard && features.with_gvisor)
		types.push([ 'wireguard', _('WireGuard') ]);

	types.push([ 'amneziawg', _('AmneziaWG') ], [ 'vless', _('VLESS') ], [ 'vmess', _('VMess') ]);

	return types;
}

function onTransportChange(features, ev, sid, value) {
	setDescription(sid, 'transport',
		(value === 'http') ? _('TLS is not enforced. If TLS is not configured, plain HTTP 1.1 is used.') :
		(value === 'quic') ? _('No additional encryption support: It\'s basically duplicate encryption.') :
		_('No TCP transport, plain HTTP is merged into the HTTP transport.'));

	const tls = !!checkboxOf(sid, 'tls')?.checked;
	let idle = null, ping = null;

	if ((value === 'http' && tls) || (value === 'grpc' && !features.with_grpc)) {
		idle = D1();
		ping = D2();
	}
	else if (value === 'grpc' && features.with_grpc) {
		idle = _('If the transport doesn\'t see any activity after a duration of this time (in seconds), it pings the client to check if the connection is still active.');
		ping = _('The timeout (in seconds) that after performing a keepalive check, the client will wait for activity. If no activity is detected, the connection will be closed.');
	}

	if (idle != null) {
		setDescription(sid, 'http_idle_timeout', idle);
		setDescription(sid, 'http_ping_timeout', ping);
	}
}

function validateAwgField(sid, value) {
	const requirement = awgRequirement(this.option.slice(8), value, name => this.section.formvalue(sid, 'amnezia_' + name));
	if (Array.isArray(requirement))
		return _('Header ranges %s and %s overlap.').format(...requirement);
	return requirement ? expecting(requirement) : true;
}

function peerEndpoints(entries) {
	return [].concat(entries || []).map((text, index) => {
		const peer = parseJSON(text);
		const host = scalar(peer?.address)?.replace(/^\[|\]$/g, '');
		if (!host || !/^\d+$/.test(peer?.port)) return '[Peer ' + (index + 2) + '] ?';
		return '[Peer ' + (index + 2) + '] ' + (host.includes(':') ? '[' + host + ']' : host) + ':' + peer.port;
	});
}

function validateVlessEncryption(sid, value) {
	const text = String(value ?? '').trim();

	if (!text || text === 'none')
		return true;

	const parts = text.split('.');

	if (!parts[0].startsWith('mlkem'))
		return _('Unsupported encryption scheme — sing-box only implements ML-KEM here.');

	if (parts.length < 4)
		return _('Incomplete encryption string: expected suite.mode.rtt.key');

	return true;
}

// Only four columns belong to the list. LuCI would otherwise load over a
// hundred modal fields (including device selectors) for every manual node,
// even when the user is just opening the Subscriptions tab.
function buildNodeColumns(ss, selection) {
	let o;

	o = ss.option(form.DummyValue, '_delay', _('Delay'));
	o.cfgvalue = () => '–';
	o.modalonly = false;

	o = ss.option(form.DummyValue, '_speed', _('Speed, Mbit/s'));
	o.cfgvalue = () => '–';
	o.modalonly = false;

	o = ss.option(form.Button, '_check', _('Check'));
	o.editable = true;
	o.inputstyle = 'action';
	o.inputtitle = _('Check');
	o.modalonly = false;
	o.onclick = (ev, sid) => selection.checkNode(sid);

	/* Last column of the grid. */
	o = ss.option(form.Button, '_share_node', _('Export node'));
	o.editable = true;
	o.inputtitle = _('Link / QR');
	o.modalonly = false;
	o.onclick = function(ev, sid) { return nodeShare.show(sid); };
}

function buildNodeEditor(ss, features) {
	let o;

	/* General */
	o = ss.option(form.Value, 'label', _('Label'));
	o.load = function(sid) { return limcore.loadDefaultLabel('limcore', sid); };
	o.validate = function(sid, value) { return limcore.validateUniqueValue('limcore', 'node', 'label', sid, value); };
	o.modalonly = true;

	o = ss.option(form.Value, 'folder', _('Folder'),
		_('Own nodes with the same folder are shown together, here and on the overview. Empty: no folder.'));
	o.modalonly = true;
	o.load = function(sid) {
		const value = uci.get('limcore', sid, 'folder');

		/* A node just added lands in the folder on screen. */
		if (value == null && uci.get('limcore', sid, 'type') == null)
			return ownFolder || null;

		return value;
	};
	/* A plain field: LuCI's combobox jumped the dialog to its top. */
	o.renderWidget = function(sid, index, value) {
		const field = new ui.Textfield(value, {
			id: this.cbid(sid), placeholder: _('No folder'), optional: true,
			validate: this.getValidator?.(sid) ?? this.validate?.bind(this, sid)
		}).render();
		const names = [ ...new Set([ ...ownFolders(ownNode), ...(newFolder ? [ newFolder ] : []) ]) ];

		field.querySelector('input')?.setAttribute('list', 'lc-folder-list');
		field.appendChild(E('datalist', { 'id': 'lc-folder-list' }, names.map((f) => E('option', { 'value': f }))));

		return field;
	};

	o = ss.option(form.ListValue, 'type', _('Type'));
	o.modalonly = true;
	addValues(o, typeChoices(features));
	o.rmempty = false;

	o = ss.option(form.Value, 'address', _('Address'));
	o.modalonly = true;
	o.datatype = 'host';
	o.rmempty = false;
	o.depends({ type: 'direct', '!reverse': true });

	o = ss.option(form.Value, 'port', _('Port'));
	o.modalonly = true;
	o.datatype = 'port';
	o.rmempty = false;
	dependsTypes(o, [ 'anytls', 'http', 'hysteria', 'hysteria2', 'naive', 'shadowsocks', 'shadowtls', 'socks',
		'ssh', 'trojan', 'tuic', 'vless', 'vmess', 'wireguard', 'amneziawg' ]);

	o = ss.option(form.Value, 'username', _('Username'));
	o.modalonly = true;
	dependsTypes(o, [ 'http', 'mieru', 'naive', 'socks', 'ssh' ]);

	o = ss.option(form.Value, 'password', _('Password'));
	o.password = true;
	o.modalonly = true;
	dependsTypes(o, [ 'anytls', 'http', 'hysteria2', 'mieru', 'naive', 'shadowsocks', 'ssh', 'trojan', 'tuic' ]);
	o.depends({ type: 'shadowtls', shadowtls_version: '2' });
	o.depends({ type: 'shadowtls', shadowtls_version: '3' });
	o.depends({ type: 'socks', socks_version: '5' });
	o.validate = function(sid, value) {
		const type = this.section.formvalue(sid, 'type');

		if (value || !PASSWORD_REQUIRED.includes(type))
			return true;

		if (type === 'shadowsocks' && this.section.formvalue(sid, 'shadowsocks_encrypt_method') === 'none')
			return true;

		return expecting(_('non-empty value'));
	};

	o = ss.option(form.ListValue, 'proxy_protocol', _('Proxy protocol'), _('Write proxy protocol in the connection header.'));
	addValues(o, [ [ '', _('Disable') ], [ '1', _('v1') ], [ '2', _('v2') ] ]);
	o.modalonly = true;
	o.depends('type', 'direct');

	/* AnyTLS */
	for (const [ option, title, description, placeholder ] of [
		[ 'anytls_idle_session_check_interval', _('Idle session check interval'),
			_('Interval checking for idle sessions, in seconds.'), '30' ],
		[ 'anytls_idle_session_timeout', _('Idle session check timeout'),
			_('In the check, close sessions that have been idle for longer than this, in seconds.'), '30' ],
		[ 'anytls_min_idle_session', _('Minimum idle sessions'),
			_('In the check, at least the first <code>n</code> idle sessions are kept open.'), '0' ]
	]) {
		o = ss.option(form.Value, option, title, description);
		o.datatype = 'uinteger';
		o.placeholder = placeholder;
		o.modalonly = true;
		o.depends('type', 'anytls');
	}

	/* Hysteria / Hysteria2 */
	o = ss.option(form.DynamicList, 'hysteria_hopping_port', _('Hopping port'));
	o.validate = function(sid, value) { return limcore.validatePortRange(sid, value); };
	o.modalonly = true;
	dependsTypes(o, [ 'hysteria', 'hysteria2' ]);

	o = ss.option(form.Value, 'hysteria_hop_interval', _('Hop interval'), _('Port hopping interval in seconds.'));
	o.datatype = 'uinteger';
	o.placeholder = '30';
	o.modalonly = true;
	dependsTypes(o, [ 'hysteria', 'hysteria2' ], { hysteria_hopping_port: /\S/ });

	o = ss.option(form.ListValue, 'hysteria_protocol', _('Protocol'));
	o.value('udp');
	o.default = 'udp';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'hysteria');

	o = ss.option(form.ListValue, 'hysteria_auth_type', _('Authentication type'));
	addValues(o, [ [ '', _('Disable') ], [ 'base64', _('Base64') ], [ 'string', _('String') ] ]);
	o.modalonly = true;
	o.depends('type', 'hysteria');

	o = ss.option(form.Value, 'hysteria_auth_payload', _('Authentication payload'));
	o.password = true;
	o.rmempty = false;
	o.modalonly = true;
	o.depends({ type: 'hysteria', hysteria_auth_type: /\S/ });

	o = ss.option(form.ListValue, 'hysteria_obfs_type', _('Obfuscate type'));
	addValues(o, [ [ '', _('Disable') ], [ 'salamander', _('Salamander') ] ]);
	o.modalonly = true;
	o.depends('type', 'hysteria2');

	o = ss.option(form.Value, 'hysteria_obfs_password', _('Obfuscate password'));
	o.password = true;
	o.modalonly = true;
	o.depends('type', 'hysteria');
	o.depends({ type: 'hysteria2', hysteria_obfs_type: /\S/ });

	o = ss.option(form.Value, 'hysteria_down_mbps', _('Max download speed'), _('Max download speed in Mbps.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	dependsTypes(o, [ 'hysteria', 'hysteria2' ]);

	o = ss.option(form.Value, 'hysteria_up_mbps', _('Max upload speed'), _('Max upload speed in Mbps.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	dependsTypes(o, [ 'hysteria', 'hysteria2' ]);

	o = ss.option(form.Value, 'hysteria_recv_window_conn', _('QUIC stream receive window'),
		_('The QUIC stream-level flow control window for receiving data.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('type', 'hysteria');

	/* Spelled so: the generator reads this name. */
	o = ss.option(form.Value, 'hysteria_revc_window', _('QUIC connection receive window'),
		_('The QUIC connection-level flow control window for receiving data.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('type', 'hysteria');

	o = ss.option(form.Flag, 'hysteria_disable_mtu_discovery', _('Disable Path MTU discovery'),
		_('Disables Path MTU Discovery (RFC 8899). Packets will then be at most 1252 (IPv4) / 1232 (IPv6) bytes in size.'));
	o.modalonly = true;
	o.depends('type', 'hysteria');

	/* Shadowsocks, ShadowTLS, Socks */
	o = ss.option(form.ListValue, 'shadowsocks_encrypt_method', _('Encrypt method'));
	addValues(o, [ ...limcore.shadowsocks_encrypt_methods,
		'aes-128-ctr', 'aes-192-ctr', 'aes-256-ctr', 'aes-128-cfb', 'aes-192-cfb', 'aes-256-cfb',
		'chacha20', 'chacha20-ietf', 'rc4-md5' ]);
	o.default = 'aes-128-gcm';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'shadowsocks');

	o = ss.option(form.ListValue, 'shadowsocks_plugin', _('Plugin'));
	addValues(o, [ [ '', _('none') ], 'obfs-local', 'v2ray-plugin' ]);
	o.modalonly = true;
	o.depends('type', 'shadowsocks');

	o = ss.option(form.Value, 'shadowsocks_plugin_opts', _('Plugin opts'));
	o.modalonly = true;
	o.depends('shadowsocks_plugin', 'obfs-local');
	o.depends('shadowsocks_plugin', 'v2ray-plugin');

	o = ss.option(form.Flag, 'shadowtls_enabled', _('ShadowTLS transport'),
		_('Wrap this Shadowsocks connection in ShadowTLS for TLS camouflage.'));
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'shadowsocks');

	o = ss.option(form.Value, 'shadowtls_password', _('ShadowTLS password'));
	o.password = true;
	o.modalonly = true;
	o.depends({ type: 'shadowsocks', shadowtls_enabled: '1' });

	o = ss.option(form.ListValue, 'shadowtls_version', _('ShadowTLS version'));
	addValues(o, [ [ '1', _('v1') ], [ '2', _('v2') ], [ '3', _('v3') ] ]);
	o.default = '1';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'shadowtls');
	o.depends({ type: 'shadowsocks', shadowtls_enabled: '1' });

	o = ss.option(form.ListValue, 'socks_version', _('Socks version'));
	addValues(o, [ [ '4', _('Socks4') ], [ '4a', _('Socks4A') ], [ '5', _('Socks5') ] ]);
	o.default = '5';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'socks');

	/* SSH */
	o = ss.option(form.Value, 'ssh_client_version', _('Client version'), _('Random version will be used if empty.'));
	o.modalonly = true;
	o.depends('type', 'ssh');

	o = ss.option(form.DynamicList, 'ssh_host_key', _('Host key'), _('Accept any if empty.'));
	o.modalonly = true;
	o.depends('type', 'ssh');

	o = ss.option(form.DynamicList, 'ssh_host_key_algo', _('Host key algorithms'));
	o.modalonly = true;
	o.depends('type', 'ssh');

	o = ss.option(form.DynamicList, 'ssh_priv_key', _('Private key'));
	o.password = true;
	o.modalonly = true;
	o.depends('type', 'ssh');

	o = ss.option(form.Value, 'ssh_priv_key_pp', _('Private key passphrase'));
	o.password = true;
	o.modalonly = true;
	o.depends('type', 'ssh');

	/* Mieru */
	o = ss.option(form.ListValue, 'mieru_protocol', _('Protocol'));
	addValues(o, [ [ 'TCP', _('TCP') ], [ 'UDP', _('UDP') ], [ 'TCP_AND_UDP', _('TCP and UDP') ] ]);
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'mieru');

	o = ss.option(form.Value, 'mieru_port_range', _('Port range'),
		_('Port range for the Mieru connection, e.g. %s.').format('<code>8080-8180</code>'));
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'mieru');

	o = ss.option(form.ListValue, 'mieru_multiplexing', _('Multiplexing'));
	addValues(o, [ [ '', _('Default') ], [ 'MULTIPLEXING_OFF', _('Off') ], [ 'MULTIPLEXING_LOW', _('Low') ],
		[ 'MULTIPLEXING_MIDDLE', _('Middle') ], [ 'MULTIPLEXING_HIGH', _('High') ] ]);
	o.modalonly = true;
	o.depends('type', 'mieru');

	/* TUIC, VLESS, VMess */
	o = ss.option(form.Value, 'uuid', _('UUID'));
	o.password = true;
	o.validate = function(sid, value) { return limcore.validateUUID(sid, value); };
	o.modalonly = true;
	dependsTypes(o, [ 'tuic', 'vless', 'vmess' ]);

	o = ss.option(form.ListValue, 'tuic_congestion_control', _('Congestion control algorithm'),
		_('QUIC congestion control algorithm.'));
	addValues(o, [ [ 'cubic', _('CUBIC') ], [ 'new_reno', _('New Reno') ], [ 'bbr', _('BBR') ] ]);
	o.default = 'cubic';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'tuic');

	o = ss.option(form.ListValue, 'tuic_udp_relay_mode', _('UDP relay mode'), _('UDP packet relay mode.'));
	addValues(o, [ [ '', _('Default') ], [ 'native', _('Native') ], [ 'quic', _('QUIC') ] ]);
	o.modalonly = true;
	o.depends('type', 'tuic');

	o = ss.option(form.Flag, 'tuic_udp_over_stream', _('UDP over stream'),
		_('This is the TUIC port of the UDP over TCP protocol, designed to provide a QUIC stream based UDP relay mode that TUIC does not provide.'));
	o.modalonly = true;
	o.depends({ type: 'tuic', tuic_udp_relay_mode: '' });

	o = ss.option(form.Flag, 'tuic_enable_zero_rtt', _('Enable 0-RTT handshake'),
		_('Enable 0-RTT QUIC connection handshake on the client side. This is not impacting much on the performance, as the protocol is fully multiplexed.<br/>Disabling this is highly recommended, as it is vulnerable to replay attacks.'));
	o.modalonly = true;
	o.depends('type', 'tuic');

	o = ss.option(form.Value, 'tuic_heartbeat', _('Heartbeat interval'),
		_('Interval for sending heartbeat packets for keeping the connection alive (in seconds).'));
	o.datatype = 'uinteger';
	o.default = '10';
	o.modalonly = true;
	o.depends('type', 'tuic');

	o = ss.option(form.ListValue, 'vless_flow', _('Flow'));
	addValues(o, [ [ '', _('None') ], 'xtls-rprx-vision' ]);
	o.modalonly = true;
	o.depends('type', 'vless');

	o = ss.option(form.TextValue, 'vless_encryption', _('Encryption'),
		_('Post-quantum VLESS encryption (ML-KEM), as the server issued it. Leave empty for a plain VLESS handshake.<br>Padding parameters Xray keeps here have no sing-box equivalent and are dropped by themselves; suite, mode, the 0-RTT flag and the key are kept.'));
	o.rows = 3;
	o.monospace = true;
	o.validate = validateVlessEncryption;
	o.modalonly = true;
	o.depends('type', 'vless');

	o = ss.option(form.Value, 'vmess_alterid', _('Alter ID'),
		_('Legacy protocol support (VMess MD5 Authentication) is provided for compatibility purposes only, use of alterId > 1 is not recommended.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('type', 'vmess');

	o = ss.option(form.ListValue, 'vmess_encrypt', _('Encrypt method'));
	addValues(o, [ 'auto', 'none', 'zero', 'aes-128-gcm', 'chacha20-poly1305' ]);
	o.default = 'auto';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'vmess');

	o = ss.option(form.Flag, 'vmess_global_padding', _('Global padding'),
		_('Protocol parameter. Will waste traffic randomly if enabled (enabled by default in v2ray and cannot be disabled).'));
	o.default = '1';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'vmess');

	o = ss.option(form.Flag, 'vmess_authenticated_length', _('Authenticated length'),
		_('Protocol parameter. Enable length block encryption.'));
	o.modalonly = true;
	o.depends('type', 'vmess');

	/* Transport */
	o = ss.option(form.ListValue, 'transport', _('Transport'),
		_('No TCP transport, plain HTTP is merged into the HTTP transport.'));
	addValues(o, [ [ '', _('None') ], [ 'grpc', _('gRPC') ], [ 'http', _('HTTP') ], [ 'httpupgrade', _('HTTPUpgrade') ],
		[ 'quic', _('QUIC') ], [ 'ws', _('WebSocket') ], [ 'xhttp', _('XHTTP') ] ]);
	o.onchange = function(ev, sid, value) { return onTransportChange(features, ev, sid, value); };
	o.modalonly = true;
	dependsTypes(o, [ 'trojan', 'vless', 'vmess' ]);

	o = ss.option(form.Value, 'grpc_servicename', _('gRPC service name'));
	o.modalonly = true;
	o.depends('transport', 'grpc');

	if (features.with_grpc) {
		o = ss.option(form.Flag, 'grpc_permit_without_stream', _('gRPC permit without stream'),
			_('If enabled, the client transport sends keepalive pings even with no active connections.'));
		o.modalonly = true;
		o.depends('transport', 'grpc');
	}

	o = ss.option(form.DynamicList, 'http_host', _('Host'));
	o.datatype = 'hostname';
	o.modalonly = true;
	o.depends('transport', 'http');
	o.depends('transport', 'xhttp');

	o = ss.option(form.Value, 'httpupgrade_host', _('Host'));
	o.datatype = 'hostname';
	o.modalonly = true;
	o.depends('transport', 'httpupgrade');

	o = ss.option(form.Value, 'http_path', _('Path'));
	o.modalonly = true;
	o.depends('transport', 'http');
	o.depends('transport', 'httpupgrade');
	o.depends('transport', 'xhttp');

	o = ss.option(form.Value, 'http_method', _('Method'));
	addValues(o, [ [ 'GET', _('GET') ], [ 'PUT', _('PUT') ] ]);
	o.modalonly = true;
	o.depends('transport', 'http');

	o = ss.option(form.Value, 'http_idle_timeout', _('Idle timeout'), D1());
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('transport', 'grpc');
	o.depends({ transport: 'http', tls: '1' });

	o = ss.option(form.Value, 'http_ping_timeout', _('Ping timeout'), D2());
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('transport', 'grpc');
	o.depends({ transport: 'http', tls: '1' });

	o = ss.option(form.Value, 'ws_host', _('Host'));
	o.modalonly = true;
	o.depends('transport', 'ws');

	o = ss.option(form.Value, 'ws_path', _('Path'));
	o.modalonly = true;
	o.depends('transport', 'ws');

	o = ss.option(form.Value, 'websocket_early_data', _('Early data'), _('Allowed payload size is in the request.'));
	o.datatype = 'uinteger';
	o.value('2048');
	o.modalonly = true;
	o.depends('transport', 'ws');

	o = ss.option(form.Value, 'websocket_early_data_header', _('Early data header name'));
	o.value('Sec-WebSocket-Protocol');
	o.modalonly = true;
	o.depends('transport', 'ws');

	o = ss.option(form.ListValue, 'xhttp_mode', _('XHTTP mode'));
	addValues(o, [ [ 'auto', _('Auto') ], [ 'packet-up', _('Packet up') ], [ 'packet-down', _('Packet down') ],
		[ 'stream-up', _('Stream up') ], [ 'stream-down', _('Stream down') ], [ 'bidi', _('Bidi') ] ]);
	o.modalonly = true;
	o.depends('transport', 'xhttp');

	for (const [ option, title, description, datatype ] of [
		[ 'xhttp_headers', _('Extra headers'), _('JSON object, e.g. {"X-Header": "value"}. Leave empty for none.') ],
		[ 'xhttp_padding_bytes', _('Padding bytes'), _('Random padding length range, e.g. 100-1000. Leave empty for the core default.') ],
		[ 'xhttp_sc_max_each_post_bytes', _('Max bytes per POST'), _('packet-up mode: max body size of each upload POST, e.g. 1000000-1000000.') ],
		[ 'xhttp_sc_min_posts_interval_ms', _('Min POST interval (ms)'), _('packet-up mode: minimum interval between upload POSTs in ms, e.g. 30-30.') ],
		[ 'xhttp_download_host', _('Download host'), _('Split download: host (Host header / :authority) for the download direction. Leave empty to reuse the upload host.') ],
		[ 'xhttp_download_path', _('Download path'), _('Split download: path for the download direction. Leave empty to reuse the upload path.') ],
		[ 'xhttp_download_server', _('Download server'), _('Optional separate server address for the download direction. Empty reuses the main server; set it explicitly when the download direction uses a different endpoint.'), 'host' ],
		[ 'xhttp_download_port', _('Download port'), null, 'port' ],
		[ 'xhttp_download_sni', _('Download TLS server name'), _('TLS SNI for the download direction (often a different CDN/edge host than the upload).') ]
	]) {
		o = ss.option(form.Value, option, title, description);
		if (datatype)
			o.datatype = datatype;
		o.modalonly = true;
		o.depends('transport', 'xhttp');
	}

	o = ss.option(form.ListValue, 'xhttp_download_alpn', _('Download ALPN'));
	addValues(o, [ [ '', _('Default') ], 'h2', 'h3', 'http/1.1' ]);
	o.modalonly = true;
	o.depends('transport', 'xhttp');

	o = ss.option(form.Flag, 'xhttp_download_insecure', _('Download allow insecure'),
		_('Allow insecure TLS for the download direction. Use only for testing.'));
	o.default = '0';
	o.modalonly = true;
	o.depends('transport', 'xhttp');

	o = ss.option(form.ListValue, 'packet_encoding', _('Packet encoding'));
	addValues(o, [ [ '', _('none') ], [ 'packetaddr', _('packet addr (v2ray-core v5+)') ], [ 'xudp', _('Xudp (Xray-core)') ] ]);
	o.modalonly = true;
	dependsTypes(o, [ 'vless', 'vmess' ]);

	/* WireGuard / AmneziaWG */
	const wgTypes = [ 'wireguard', 'amneziawg' ];
	const base64Key = function(sid, value) {
		return !value || wgKey(value) ? true : expecting('Base64 (32 B) / HEX (64)');
	};
	const writeKey = function(sid, value) {
		return form.Value.prototype.write.call(this, sid, wgKey(value));
	};

	o = ss.option(form.DynamicList, 'wireguard_local_address', _('Local address'),
		_('List of IP (v4 or v6) addresses prefixes to be assigned to the interface.'));
	o.datatype = 'cidr';
	o.rmempty = false;
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	o = ss.option(form.Value, 'wireguard_private_key', _('Private key'), _('WireGuard requires base64-encoded private keys.'));
	o.password = true;
	o.validate = base64Key;
	o.write = writeKey;
	o.rmempty = false;
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	/* The typo is the msgid. */
	o = ss.option(form.Value, 'wireguard_peer_public_key', _('Peer pubkic key'), _('WireGuard peer public key.'));
	o.validate = base64Key;
	o.write = writeKey;
	o.rmempty = false;
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	o = ss.option(form.Value, 'wireguard_pre_shared_key', _('Pre-shared key'), _('WireGuard pre-shared key.'));
	o.password = true;
	o.validate = base64Key;
	o.write = writeKey;
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	o = ss.option(form.DynamicList, 'wireguard_allowed_ips', 'AllowedIPs');
	o.datatype = 'cidr';
	o.placeholder = '0.0.0.0/0, ::/0';
	o.modalonly = true;
	dependsTypes(o, wgTypes);
	/* Only edit the first peer. Keep the extra peer JSON in UCI and never put
	 * its keys into the DOM, not even as hidden inputs. */
	o.renderWidget = function(sid, ...args) {
		const widget = form.DynamicList.prototype.renderWidget.call(this, sid, ...args);
		const peers = peerEndpoints(uci.get('limcore', sid, 'wireguard_extra_peers'));
		if (!peers.length) return widget;
		return E('div', {}, [ widget, E('strong', {}, _('Additional peers (read-only)')),
			...peers.map(endpoint => E('div', {}, [ endpoint ])) ]);
	};

	o = ss.option(form.DynamicList, 'wireguard_reserved', _('Reserved field bytes'));
	o.datatype = 'integer';
	o.modalonly = true;
	o.depends('type', 'wireguard');

	o = ss.option(form.Value, 'wireguard_mtu', _('MTU'));
	o.datatype = 'range(576,65535)';
	o.placeholder = '1408';
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	o = ss.option(form.Value, 'wireguard_persistent_keepalive_interval', _('Persistent keepalive interval'),
		_('In seconds. Disabled by default.'));
	o.datatype = 'range(0,65535)';
	o.modalonly = true;
	dependsTypes(o, wgTypes);

	/* Partial AWG profiles need not define every group of parameters. */
	for (const [ option, title, description ] of [
		[ 'amnezia_jc', _('Jc'), _('Junk packet count.') ],
		[ 'amnezia_jmin', _('Jmin'), _('Junk packet minimum size.') ],
		[ 'amnezia_jmax', _('Jmax'), _('Junk packet maximum size.') ],
		[ 'amnezia_s1', _('S1') ],
		[ 'amnezia_s2', _('S2') ],
		[ 'amnezia_s3', _('S3') ],
		[ 'amnezia_s4', _('S4') ]
	]) {
		o = ss.option(form.Value, option, title, description);
		o.datatype = option === 'amnezia_jc' ? 'range(0,128)' : 'range(0,1500)';
		o.validate = validateAwgField;
		o.modalonly = true;
		o.depends('type', 'amneziawg');
	}

	for (const [ option, title, description ] of [
		[ 'amnezia_h1', _('H1'), _('Magic header range, e.g. 426560850-1096521767') ],
		[ 'amnezia_h2', _('H2'), _('Magic header range, e.g. 1603445073-1836768565') ],
		[ 'amnezia_h3', _('H3'), _('Magic header range, e.g. 2047861992-2141668339') ],
		[ 'amnezia_h4', _('H4'), _('Magic header range, e.g. 2141792848-2142674170') ]
	]) {
		o = ss.option(form.Value, option, title, description);
		o.validate = validateAwgField;
		o.modalonly = true;
		o.depends('type', 'amneziawg');
	}

	for (const [ option, title, description ] of [
		[ 'amnezia_i1', _('I1'), _('Optional cookie byte sequence in &lt;b 0x...&gt; format.') ],
		[ 'amnezia_i2', _('I2') ],
		[ 'amnezia_i3', _('I3') ],
		[ 'amnezia_i4', _('I4') ],
		[ 'amnezia_i5', _('I5') ],
		[ 'amnezia_header_protection_key', _('Header protection key'), _('AmneziaWG 3.x. Leave empty unless the server sets it.') ]
	]) {
		o = ss.option(form.Value, option, title, description);
		if (option === 'amnezia_header_protection_key') {
			o.password = true;
			o.validate = validateAwgField;
			o.write = writeKey;
		}
		o.modalonly = true;
		o.depends('type', 'amneziawg');
	}

	for (const [ option, title ] of [
		[ 'amnezia_content_padding_addition', _('Content padding addition') ],
		[ 'amnezia_rekey_after_time', _('Rekey after time') ],
		[ 'amnezia_rekey_timeout', _('Rekey timeout') ],
		[ 'amnezia_reject_after_time', _('Reject after time') ],
		[ 'amnezia_keepalive_timeout', _('Keepalive timeout') ],
		[ 'amnezia_max_handshake_attempts', _('Max handshake attempts') ]
	]) {
		o = ss.option(form.Value, option, title);
		o.validate = validateAwgField;
		o.modalonly = true;
		o.depends('type', 'amneziawg');
	}

	for (const [ option, title ] of [
		[ 'amnezia_random_trailers', _('Random trailers') ],
		[ 'amnezia_disable_cookies', _('Disable cookies') ]
	]) {
		o = ss.option(form.Flag, option, title,
			_('AmneziaWG 3.1. Takes effect once the installed sing-box-extended supports it; until then it is left out of the config.'));
		o.modalonly = true;
		o.depends('type', 'amneziawg');
	}

	/* Multiplex */
	o = ss.option(form.Flag, 'multiplex', _('Multiplex'));
	o.modalonly = true;
	dependsTypes(o, [ 'shadowsocks', 'trojan', 'vless', 'vmess' ]);

	o = ss.option(form.ListValue, 'multiplex_protocol', _('Protocol'), _('Multiplex protocol.'));
	addValues(o, [ 'h2mux', 'smux', 'yamux' ]);
	o.default = 'h2mux';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('multiplex', '1');

	o = ss.option(form.Value, 'multiplex_max_connections', _('Maximum connections'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('multiplex', '1');

	o = ss.option(form.Value, 'multiplex_min_streams', _('Minimum streams'),
		_('Minimum multiplexed streams in a connection before opening a new connection.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('multiplex', '1');

	o = ss.option(form.Value, 'multiplex_max_streams', _('Maximum streams'),
		_('Maximum multiplexed streams in a connection before opening a new connection.<br/>Conflict with <code>%s</code> and <code>%s</code>.')
			.format(_('Maximum connections'), _('Minimum streams')));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends({ multiplex: '1', multiplex_max_connections: '', multiplex_min_streams: '' });

	o = ss.option(form.Flag, 'multiplex_padding', _('Enable padding'));
	o.modalonly = true;
	o.depends('multiplex', '1');

	o = ss.option(form.Flag, 'multiplex_brutal', _('Enable TCP Brutal'), _('Enable TCP Brutal congestion control algorithm'));
	o.modalonly = true;
	o.depends('multiplex', '1');

	o = ss.option(form.Value, 'multiplex_brutal_down', _('Download bandwidth'), _('Download bandwidth in Mbps.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('multiplex_brutal', '1');

	o = ss.option(form.Value, 'multiplex_brutal_up', _('Upload bandwidth'), _('Upload bandwidth in Mbps.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('multiplex_brutal', '1');

	/* TLS */
	o = ss.option(form.Flag, 'tls', _('TLS'));
	o.modalonly = true;
	dependsTypes(o, [ 'anytls', 'http', 'hysteria', 'hysteria2', 'naive', 'shadowtls', 'trojan', 'tuic', 'vless', 'vmess' ]);
	/* These types run over TLS only: the box is ticked and locked. */
	o.validate = function(sid, value) {
		const box = checkboxOf(sid, 'tls');

		if (box) {
			if (TLS_FORCED.includes(this.section.formvalue(sid, 'type'))) {
				box.checked = true;
				box.disabled = true;
			}
			else {
				box.disabled = false;
			}
		}

		return true;
	};

	const shadowTls = { type: 'shadowsocks', shadowtls_enabled: '1' };

	o = ss.option(form.Value, 'tls_sni', _('TLS SNI'),
		_('Used to verify the hostname on the returned certificates unless insecure is given.'));
	o.modalonly = true;
	o.depends('tls', '1');
	o.depends(shadowTls);

	o = ss.option(form.DynamicList, 'tls_alpn', _('TLS ALPN'),
		_('List of supported application level protocols, in order of preference.'));
	o.modalonly = true;
	o.depends('tls', '1');

	o = ss.option(form.Flag, 'tls_insecure', _('Allow insecure'),
		_('Allow insecure connection at TLS client.') + '<br/>' +
		_('This is <strong>DANGEROUS</strong>, your traffic is almost like <strong>PLAIN TEXT</strong>! Use at your own risk!'));
	o.onchange = confirmInsecure;
	o.modalonly = true;
	o.depends('tls', '1');
	o.depends(shadowTls);

	o = ss.option(form.ListValue, 'tls_min_version', _('Minimum TLS version'), _('The minimum TLS version that is acceptable.'));
	addValues(o, [ [ '', _('default') ], ...limcore.tls_versions ]);
	o.modalonly = true;
	o.depends('tls', '1');

	o = ss.option(form.ListValue, 'tls_max_version', _('Maximum TLS version'), _('The maximum TLS version that is acceptable.'));
	addValues(o, [ [ '', _('default') ], ...limcore.tls_versions ]);
	o.modalonly = true;
	o.depends('tls', '1');

	/* The description talks of curves, but it is the msgid. */
	o = ss.option(limcore.CBIStaticList, 'tls_cipher_suites', _('Cipher suites'),
		_('The elliptic curves that will be used in an ECDHE handshake, in preference order. If empty, the default will be used.'));
	addValues(o, limcore.tls_cipher_suites);
	o.optional = true;
	o.modalonly = true;
	o.depends('tls', '1');

	o = ss.option(form.Flag, 'tls_self_sign', _('Append self-signed certificate'),
		_('If you have the root certificate, use this option instead of allowing insecure.'));
	o.modalonly = true;
	o.depends('tls_insecure', '0');

	o = ss.option(form.Value, 'tls_cert_path', _('Certificate path'), _('The path to the server certificate, in PEM format.'));
	o.value(CERT_PATH);
	o.validate = function(sid, value) { return limcore.validateCertificatePath(sid, value); };
	o.rmempty = false;
	o.modalonly = true;
	o.depends('tls_self_sign', '1');

	o = ss.option(form.Button, '_upload_cert', _('Upload certificate'),
		_('<strong>Save your configuration before uploading files!</strong>'));
	o.inputstyle = 'action';
	o.inputtitle = _('Upload...');
	o.onclick = function(ev) { return limcore.uploadCertificate(_('certificate'), 'client_ca', ev); };
	o.modalonly = true;
	o.depends({ tls_self_sign: '1', tls_cert_path: CERT_PATH });

	o = ss.option(form.Flag, 'tls_ech', _('Enable ECH'),
		_('ECH (Encrypted Client Hello) is a TLS extension that allows a client to encrypt the first part of its ClientHello message.'));
	o.modalonly = true;
	o.depends('tls', '1');

	o = ss.option(form.Value, 'tls_ech_config_path', _('ECH config path'),
		_('The path to the ECH config, in PEM format. If empty, load from DNS will be attempted.'));
	o.value(ECH_PATH);
	o.modalonly = true;
	o.depends('tls_ech', '1');

	o = ss.option(form.Button, '_upload_ech_config', _('Upload ECH config'),
		_('<strong>Save your configuration before uploading files!</strong>'));
	o.inputstyle = 'action';
	o.inputtitle = _('Upload...');
	o.onclick = function(ev) { return limcore.uploadCertificate(_('ECH config'), 'client_ech_conf', ev); };
	o.modalonly = true;
	o.depends({ tls_ech: '1', tls_ech_config_path: ECH_PATH });

	if (features.with_utls) {
		o = ss.option(form.ListValue, 'tls_utls', _('uTLS fingerprint'),
			_('uTLS is a fork of "crypto/tls", which provides ClientHello fingerprinting resistance.'));
		addValues(o, [ [ '', _('Disable') ], '360', 'android', 'chrome', 'edge', 'firefox', 'ios', 'qq', 'random',
			'randomized', 'safari' ]);
		o.validate = function(sid, value) {
			const reality = this.section.formvalue(sid, 'tls_reality') === '1';
			const flow = this.section.formvalue(sid, 'vless_flow');

			if (reality && !value)
				return expecting(_('non-empty value'));

			if ((reality || flow) && [ '360', 'android' ].includes(value))
				return _('Unsupported fingerprint!');

			return true;
		};
		o.modalonly = true;
		/* QUIC types cannot be dressed as a browser. */
		o.depends({ tls: '1', type: /^(?!(?:hysteria|hysteria2|tuic)$)/ });
		o.depends(shadowTls);

		o = ss.option(form.Flag, 'tls_reality', _('REALITY'));
		o.modalonly = true;
		o.depends({ tls: '1', type: 'anytls' });
		o.depends({ tls: '1', type: 'vless' });

		o = ss.option(form.Value, 'tls_reality_public_key', _('REALITY public key'));
		o.password = true;
		o.rmempty = false;
		o.modalonly = true;
		o.depends('tls_reality', '1');

		o = ss.option(form.Value, 'tls_reality_short_id', _('REALITY short ID'));
		o.password = true;
		o.modalonly = true;
		o.depends('tls_reality', '1');
	}

	/* Extra */
	o = ss.option(form.Flag, 'tcp_fast_open', _('TCP fast open'));
	o.modalonly = true;

	o = ss.option(form.Flag, 'tcp_multi_path', _('MultiPath TCP'));
	o.modalonly = true;

	o = ss.option(form.Flag, 'udp_fragment', _('UDP Fragment'), _('Enable UDP fragmentation.'));
	o.modalonly = true;

	o = ss.option(widgets.DeviceSelect, 'bind_interface', _('Binded interface'), _('The network interface to bind to.'));
	o.multiple = false;
	o.noaliases = true;
	o.modalonly = true;

	o = ss.option(form.Flag, 'udp_over_tcp', _('UDP over TCP'),
		_('Enable the SUoT protocol, requires server support. Conflict with multiplex.'));
	o.modalonly = true;
	o.depends('type', 'socks');
	o.depends({ type: 'shadowsocks', multiplex: '0' });

	o = ss.option(form.ListValue, 'udp_over_tcp_version', _('SUoT version'));
	addValues(o, [ [ '1', _('v1') ], [ '2', _('v2') ] ]);
	o.default = '2';
	o.modalonly = true;
	o.depends('udp_over_tcp', '1');
}

/* ---- Subscriptions ---- */

// Keep the anchor for the Actions group even when the first row is
// empty. Recompute counts on every map redraw (including Save and Reset).
function subscriptionAction(button, count, label) {
	button.render = function(...args) {
		const n = count();
		this.inputtitle = label.format(n);
		return form.Button.prototype.render.apply(this, args).then((row) => {
			if (!n) row.style.display = 'none';
			return row;
		});
	};
}

function countSubscriptionNodes() {
	return uci.sections('limcore', 'node').filter((sec) => sec.grouphash && !sec.member_of).length;
}

/* Every subscription node goes, hidden members included; what pointed at them is let go. */
function removeSubscriptionNodes() {
	const removed = new Set();

	for (const sec of uci.sections('limcore', 'node'))
		if (sec.grouphash)
			removed.add(sec['.name']);

	for (const sid of removed)
		uci.remove('limcore', sid);

	for (const option of [ 'main_node', 'main_udp_node' ])
		if (removed.has(uci.get('limcore', 'config', option)))
			uci.set('limcore', 'config', option, 'nil');

	for (const option of [ 'main_urltest_nodes', 'main_udp_urltest_nodes' ]) {
		const pool = uci.get('limcore', 'config', option);

		if (pool)
			uci.set('limcore', 'config', option, [].concat(pool).filter((sid) => !removed.has(sid)));
	}

	return removed;
}

/* Only unwrap one subscription link. Keep an unencoded URL verbatim, including +, % escapes and #. */
function subscriptionUrl(value) {
	const text = String(value).trim();
	const prefix = text.match(/^(?:(?:limcore|happ|incy):\/\/add|incy:\/\/import)\//i);
	let url = prefix ? text.slice(prefix[0].length) : text;
	try {
		if (prefix && !/^https?:\/\//i.test(url))
			url = decodeURIComponent(url);
		if (!/^https?:\/\/[^/?#]/i.test(url) || /[\s\\\x00-\x1f\x7f]|%(?![0-9a-f]{2})/i.test(url))
			return null;
		const parsed = new URL(url);
		return parsed.hostname && parsed.port !== '0' ? url : null;
	}
	catch (err) { return null; }
}

function addSubscription() {
	const field = document.querySelector('#view [data-name="subscription_url"] .add-item input');
	const pane = field?.closest('[data-tab="subscription"]');
	if (!pane) return;
	const focus = () => {
		if (pane.getAttribute('data-tab-active') !== 'true') return;
		observer.disconnect();
		const row = field.closest('.cbi-value');
		if (row?.classList.contains('lc-folded')) {
			let fold = row.previousElementSibling;
			while (fold && !fold.classList.contains('lc-fold')) fold = fold.previousElementSibling;
			if (fold?.getAttribute('aria-expanded') === 'false') fold.click();
		}
		limcore.revealField(field);
		field.focus({ preventScroll: true });
	};
	// Themes can finish switching tabs after an exit animation.
	const observer = new MutationObserver(focus);
	observer.observe(pane, { attributes: true, attributeFilter: [ 'data-tab-active' ] });
	document.querySelector('#view .lc-pages li[data-tab="subscription"] a')?.click();
	focus();
}

function describeNode(sid) {
	const node = uci.get('limcore', sid) || {};
	const direct = node.type === 'direct';
	const address = (direct ? node.override_address : node.address) || '';
	const port = direct ? node.override_port : node.port;
	const endpoint = address && port ? (address.includes(':') ? '[' + address + ']' : address) + ':' + port : address;
	const detail = [ String(node.type || '').toUpperCase(), endpoint ].filter(Boolean).join(' · ');
	return E('small', { 'class': 'lc-node-endpoint' }, [ detail ]);
}

/* ---- Module ---- */

return baseclass.extend({
	page(name) {
		const builder = this;

		return limcore.configView({
			page: name,

			load() {
				return limcore.getBuiltinFeatures();
			},

			render(features) {
				/* A link from the overview: open that node's folder, then its dialog. */
				let editSid = null;

				try {
					editSid = new URLSearchParams(window.location.search).get('edit');
				}
				catch (err) { }

				if (editSid && isOwnNodeSection(editSid))
					ownFolder = nodeFolder(editSid);

				const m = new form.Map('limcore', _('Nodes'));
				const s = m.section(form.NamedSection, 'subscription', 'limcore');

				s.tab('node', _('Add'));
				s.tab('subscription', _('Subscriptions'));

				const grid = builder.buildNodeTab(m, s, features);

				builder.buildSubscriptionTab(m, s, features);
				builder.buildPingTab(s);

				// Keep one map for LuCI dependencies, but open ping from Settings only.
				const params = new URLSearchParams(location.search);
				const tabs = params.get('tab') === 'ping' ? [ 'ping' ] : [ 'node', 'subscription' ];
				return limcore.renderPage(m, s, tabs).then((node) => {
					if (editSid && /^[A-Za-z0-9_]+$/.test(editSid) && isOwnNodeSection(editSid))
						window.setTimeout(() => grid.renderMoreOptionsModal(editSid), 0);
					else if (params.get('focus') === 'folders')
						requestAnimationFrame(() => {
							const bar = document.querySelector('#view .lc-folders');
							if (!bar?.offsetWidth) return;
							limcore.revealField(bar);
							bar.querySelector('[aria-pressed=true], .add')?.focus({ preventScroll: true });
						});

					return node;
				});
			}
		});
	},

	buildNodeTab(m, s, features) {
		const selection = nodeSelection.create({
			map: m,
			save: () => saveStagedChanges(m),
			visible: shownOwn,
			folder: () => ownFolder,
			folders: () => ownFolders(ownNode),
			delay: runNodeSweep,
			speed: runSpeedtestSweep,
			stopButton: makeSpeedtestStopButton(),
			describe: describeNode
		});

		// Keep the same import dialogs and the native grid's validated UCI name field.
		const add = s.taboption('node', form.DummyValue, '_add_config');
		add.render = () => {
			const action = (label, fn) => E('button', {
				type: 'button', 'class': 'lc-pref', disabled: m.readonly || null,
				click: ui.createHandlerFn(this, fn)
			}, [ E('span', {}, label), E('span', { 'aria-hidden': 'true' }, '›') ]);
			// The create row belongs with the action that opens it. LuCI still
			// validates the identifier and handles adding and editing the section.
			const row = limcore.renderSectionAdd(ss);
			const field = row.querySelector('.cbi-section-create-name');
			const submit = row.querySelector('.cbi-button-add');
			const open = (value) => {
				toggle.setAttribute('aria-expanded', String(value));
				editor.hidden = !value;
				if (value) field.focus(); else toggle.focus();
			};
			const toggle = action(_('Add a node'), () => open(editor.hidden));
			toggle.setAttribute('aria-controls', 'lc-node-create');
			toggle.setAttribute('aria-expanded', 'false');
			field.id = 'lc-node-id';
			field.removeAttribute('aria-label');
			field.removeAttribute('placeholder');
			field.setAttribute('aria-describedby', 'lc-node-id-hint');
			submit.title = submit.textContent = _('Next');
			field.addEventListener('keydown', (ev) => {
				if (ev.isComposing || ev.key !== 'Escape') return;
				ev.preventDefault();
				open(false);
			});
			const editor = E('div', { id: 'lc-node-create', hidden: true }, [
				E('label', { for: field.id }, _('Node ID')), row,
				E('small', { id: 'lc-node-id-hint' }, _('Use Latin letters, numbers and underscores.'))
			]);
			return E('div', { 'class': 'lc-preferences lc-add-config' }, [
				E('section', {}, [ E('div', {}, [
					action(_('Import share links'), () => showLinkImport(m, features)),
					action(_('Import .conf file'), () => showConfImport(m)),
					action(_('Add a subscription'), addSubscription),
					toggle, editor
				]) ])
			]);
		};

		addFolderBar(s, 'node', ownNode, () => selection.refresh());

		const sv = s.taboption('node', form.SectionValue, '_node', form.GridSection, 'node');
		const ss = sv.subsection;

		ss.addremove = true;
		ss.rowcolors = true;
		ss.sortable = true;
		ss.nodescriptions = true;
		// The grid contains only readouts and actions, with no dependencies.
		// LuCI otherwise rescans the entire DOM for each cell on every change.
		// The separate editor map keeps its normal validation and dependencies.
		ss.checkDepends = () => false;
		ss.addModalOptions = (section) => buildNodeEditor(section, features);
		limcore.preserveModalEdits(ss);
		ss.filter = ownNode;
		ss.modaltitle = (sid) => limcore.loadModalTitle(_('Node'), _('Add a node'), 'limcore', sid);
		ss.sectiontitle = (sid) => limcore.loadDefaultLabel('limcore', sid);

		ss.renderSectionAdd = () => E([]);

		ss.renderContents = function(...args) {
			return Promise.resolve(form.GridSection.prototype.renderContents.apply(this, args)).then((node) => {
				applyOwnFolder(node, ownNode);
				selection.attach(node);
				return node;
			});
		};

		buildNodeColumns(ss, selection);

		return ss;
	},

	buildSubscriptionTab(m, s, features) {
		let o;

		o = s.taboption('subscription', form.Flag, 'auto_update', _('Auto update'),
			_('Auto update subscriptions and geodata.'));
		o.rmempty = false;

		o = s.taboption('subscription', form.ListValue, 'auto_update_interval', _('Update interval'),
			_('The connection is not interrupted when the provider has changed nothing; when it has, LimCore restarts for a few seconds.'));
		o.value('1', _('Every hour'));
		for (const hours of [ 2, 3, 4, 6, 12 ])
			o.value(String(hours), _('Every %d hours').format(hours));
		o.value('24', _('Once a day'));
		o.default = '1';
		o.retain = true;
		o.depends('auto_update', '1');

		o = s.taboption('subscription', form.ListValue, 'auto_update_time', _('Update time'));
		for (let hour = 0; hour < 24; hour++)
			o.value(String(hour), '%d:00'.format(hour));
		o.default = '2';
		o.retain = true;
		o.depends('auto_update_interval', '24');

		o = s.taboption('subscription', form.Flag, 'update_via_proxy', _('Update via proxy'),
			_('Update subscriptions via proxy.'));
		o.rmempty = false;

		o = s.taboption('subscription', form.DynamicList, 'subscription_url', _('Subscription URL-s'),
			_('Support Hysteria, Shadowsocks, Trojan, v2rayN (VMess), and XTLS (VLESS) online configuration delivery standard.'));
		o.validate = (_sid, value) => !value || subscriptionUrl(value) ? true : expecting(_('an http:// or https:// address'));
		o.renderWidget = function(sid, ...args) {
			const widget = form.DynamicList.prototype.renderWidget.call(this, sid, ...args);
			// Pasting followed by Enter adds the row before LuCI's first keyup or blur.
			ui.addValidator(widget.querySelector('.add-item input'), 'string', true, this.validate.bind(this, sid), 'input');
			return widget;
		};
		o.write = function(sid, values) {
			// DynamicList returns both committed rows and the pending input.
			const urls = L.toArray(values).map(subscriptionUrl);
			if (urls.includes(null))
				return Promise.reject(new TypeError(expecting(_('an http:// or https:// address'))));
			return form.DynamicList.prototype.write.call(this, sid, Array.from(new Set(urls)));
		};

		o = s.taboption('subscription', form.Value, 'user_agent', _('User-Agent'),
			_('Leave blank to use the default for the selected OS.'));

		const routerHwid = uci.get('limcore', 'config', 'hwid') || '';
		const automaticHwid = routerHwid ? limcore.calcStringMD5('android:' + routerHwid).slice(0, 16) : '';
		o = s.taboption('subscription', form.Button, '_device_data', _('Device data'));
		o.inputtitle = _('Edit');
		o.onclick = () => showSubscriptionDevice(m, automaticHwid);

		/* KEPT K5: carried over word for word */
		/* A HWID of its own per saved subscription, as the apps have: "<hash> <hwid>" entries in
		 * subscription_hwid, the hash being the nodes' grouphash. Providers with device limits
		 * count each HWID as a device. A subscription added just now gets its field once saved. */
		const subHwids = () => {
			const r = {};
			for (const e of L.toArray(uci.get('limcore', 'subscription', 'subscription_hwid'))) {
				const mm = String(e).match(/^([0-9a-f]{32}) +(\S+)/);
				if (mm) r[mm[1]] = mm[2];
			}
			return r;
		};
		const subTitles = {};
		for (const e of L.toArray(uci.get('limcore', 'subscription', 'subscription_title'))) {
			const mm = String(e).match(/^([0-9a-f]{32}) (.+)$/);
			if (mm) subTitles[mm[1]] = mm[2];
		}
		const savedSubs = L.toArray(uci.get('limcore', 'subscription', 'subscription_url')).map((url) => {
			const hash = limcore.calcStringMD5(url.replace(/#.*$/, ''));
			let fallback = url;
			try {
				const u = new URL(url);
				fallback = u.hash ? decodeURIComponent(u.hash.slice(1)) : u.hostname;
			} catch (e) {}
			return { hash, title: subTitles[hash] || fallback };
		}).filter((sub, i, all) => all.findIndex((x) => x.hash === sub.hash) === i);
		const setSubHwid = (hash, value) => {
			const r = subHwids();
			if (value) r[hash] = value; else delete r[hash];
			const list = savedSubs.filter((sub) => r[sub.hash]).map((sub) => sub.hash + ' ' + r[sub.hash]);
			if (list.length)
				uci.set('limcore', 'subscription', 'subscription_hwid', list);
			else
				uci.unset('limcore', 'subscription', 'subscription_hwid');
		};
		for (const sub of savedSubs) {
			o = s.taboption('subscription', form.Value, '_hwid_' + sub.hash, _('HWID: %s').format(sub.title),
				sub === savedSubs[0] ? _('Leave HWID fields blank to use the common device ID.') : null);
			o.placeholder = uci.get('limcore', 'subscription', 'hwid') || automaticHwid;
			o.load = () => subHwids()[sub.hash] || '';
			o.write = (_sid, value) => setSubHwid(sub.hash, String(value).trim());
			o.remove = () => setSubHwid(sub.hash, '');
			o.validate = (_sid, value) => /\s/.test(String(value || '').trim())
				? _('Expecting: %s').format(_('no spaces')) : true;
		}
		/* END KEPT K5 */

		o = s.taboption('subscription', form.Flag, 'allow_insecure', _('Allow insecure'),
			_('Allow insecure connection by default when add nodes from subscriptions.') + '<br/>' +
			_('This is <strong>DANGEROUS</strong>, your traffic is almost like <strong>PLAIN TEXT</strong>! Use at your own risk!'));
		o.rmempty = false;
		o.onchange = confirmInsecure;

		o = s.taboption('subscription', form.ListValue, 'packet_encoding', _('Default packet encoding'));
		addValues(o, [ [ '', _('none') ], [ 'packetaddr', _('packet addr (v2ray-core v5+)') ], [ 'xudp', _('Xudp (Xray-core)') ] ]);

		// Save and apply lives in the standard LuCI form footer.
		o = s.taboption('subscription', form.Button, '_update_subscriptions', _('Update nodes from subscriptions'),
			_('NOTE: Save current settings before updating subscriptions.'));
		o.inputstyle = 'apply';
		subscriptionAction(o, () => L.toArray(uci.get('limcore', 'subscription', 'subscription_url')).length,
			_('Update %s subscriptions'));
		o.onclick = function() {
			ui.showModal(_('Updating subscriptions'), [
				E('p', { 'class': 'spinning' }, _('Fetching nodes, please wait...'))
			]);

			return Promise.resolve()
				.then(() => fs.exec_direct(UPDATE_SCRIPT))
				.then((output) => {
					if (String(output ?? '').includes('LIMCORE_SUB_OK')) {
						window.location.reload();
						return;
					}

					throw new Error(_('the update did not finish, the LimCore log has the details'));
				})
				.catch((err) => {
					ui.hideModal();
					ui.addNotification(null, E('p', {},
						_('An error occurred during updating subscriptions: %s').format(err?.message ?? err)), 'error');
				});
		};

		o = s.taboption('subscription', form.Button, '_remove_subscriptions', _('Remove all nodes from subscriptions'));
		o.inputstyle = 'reset';
		subscriptionAction(o, countSubscriptionNodes, _('Remove %s nodes'));
		o.onclick = function() {
			const n = countSubscriptionNodes();
			if (!n) return;
			const remove = () => {
				removeSubscriptionNodes();
				return saveStagedChanges(m).then(() => {
					ui.hideModal();
					notify(_('%s nodes removed').format(n), 'info');
				});
			};
			ui.showModal(_('Remove all nodes from subscriptions'), [
				E('p', {}, _('Remove %s nodes').format(n) + '?'),
				E('div', { 'class': 'right' }, [
					E('button', { type: 'button', 'class': 'btn', click: ui.hideModal }, _('Cancel')),
					' ', E('button', { type: 'button', 'class': 'btn cbi-button-negative',
						click: ui.createHandlerFn(this, remove) }, _('Delete'))
				])
			]);
		};
	},

	buildPingTab(s) {
		let ss, o;

		/* KEPT K6: carried over word for word */
		/* Ping settings start */
		/* How every delay on these pages and the overview is taken - the choices Happ offers.
		 * Read by rpcd on each check, so a saved change counts from the next press and the
		 * core is not restarted for it. */
		/* Its own title: the plain "Ping" is taken by LuCI's base catalogue, as "Пинг-запрос". */
		s.tab('ping', _('Ping settings'));
		let pingSV = s.taboption('ping', form.SectionValue, '_ping', form.NamedSection, 'config', 'limcore');
		ss = pingSV.subsection;
		ss.anonymous = true;
		ss.addremove = false;

		o = ss.option(form.ListValue, 'ping_type', _('Ping type'),
			_('<b>Through the node</b> — a request goes through the node to the test URL, the way a browser would feel it.<br><b>TCP</b> and <b>ICMP</b> — only the way from the router to the node\'s server, without the node\'s own handshake.<br>Nodes over UDP (Hysteria, TUIC, WireGuard) are always measured through the node.'));
		o.widget = 'radio';
		o.orientation = 'vertical';
		o.value('get', _('Through the node, GET'));
		o.value('head', _('Through the node, HEAD'));
		o.value('tcp', 'TCP');
		o.value('icmp', 'ICMP');
		o.default = 'get';
		o.rmempty = false;

		o = ss.option(form.ListValue, 'ping_mode', _('Mode (through the node)'),
			_('The lower of two measurements is shown.<br><b>New session</b> opens a new connection and resolves the server address again for each request.<br><b>Two connections</b> includes a separate handshake for each request.<br><b>One connection</b> reuses the connection for the second request, excluding the handshake.'));
		o.value('default', _('New session'));
		o.value('double', _('Two connections'));
		o.value('keepalive', _('One connection'));
		o.default = 'default';
		o.rmempty = false;
		/* Hidden for TCP and ICMP, but kept: LuCI drops a hidden option on save otherwise. */
		o.retain = true;
		o.depends('ping_type', 'get');
		o.depends('ping_type', 'head');

		o = ss.option(form.Value, 'ping_url', _('Test URL (through the node)'),
			_('Use an address that responds quickly without a response body.'));
		o.placeholder = 'https://www.gstatic.com/generate_204';
		o.default = 'https://www.gstatic.com/generate_204';
		o.rmempty = false;
		o.retain = true;
		/* Wide enough to read the whole address. The theme's field column is what holds it to
		 * about 230px, so that is widened, for this row only, and the input fills it. */
		o.render = function(/* ... */) {
			return form.Value.prototype.render.apply(this, arguments).then((row) => {
				const field = row?.querySelector?.('.cbi-value-field');
				if (field) {
					field.style.width = '26em';
					field.style.maxWidth = '100%';
					field.style.flex = '0 1 26em';
					field.querySelectorAll('input').forEach((el) => {
						el.style.width = '100%';
						if (el.parentElement !== field) el.parentElement.style.width = '100%';
					});
				}
				return row;
			});
		};
		o.depends('ping_type', 'get');
		o.depends('ping_type', 'head');
		o.validate = function(section_id, value) {
			if (!value)
				return true;
			return /^https?:\/\/[^\s'"`$\\]+$/.test(value) ? true : _('Expecting: %s').format(_('an http:// or https:// address'));
		};
		/* Ping settings end */
		/* END KEPT K6 */
	}
});
