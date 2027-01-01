/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * WireGuard and AmneziaWG .conf text as a node.
 */
'use strict';
import { hasControls, lines, readJson, whole } from './core_info.uc';
import { validate } from './link_env.uc';

const TEXT_LIMIT = 65536;

/* CamelCase in Amnezia, snake_case in sing-box, both in links. */
export function wgName(name) {
	return replace(lc(name), /[_-]/g, '');
};

/* Node options by key of [Interface] in lower case. */
const AMNEZIA = {}, NUMBERS = {};
const SWITCHES = { randomtrailers: true, disablecookies: true };
for (let name in [ 'jc', 'jmin', 'jmax', 's1', 's2', 's3', 's4', 'h1', 'h2', 'h3', 'h4' ])
	NUMBERS[name] = AMNEZIA[name] = 'amnezia_' + name;
for (let name in [ 'i1', 'i2', 'i3', 'i4', 'i5' ])
	AMNEZIA[name] = 'amnezia_' + name;
for (let name in [
	'header_protection_key', 'content_padding_addition', 'rekey_after_time', 'rekey_timeout', 'reject_after_time',
	'keepalive_timeout', 'max_handshake_attempts', 'random_trailers', 'disable_cookies'
]) {
	let key = wgName(name);
	AMNEZIA[key] = 'amnezia_' + name;
	if (!SWITCHES[key] && key != 'headerprotectionkey')
		NUMBERS[key] = true;
}

const NUMBER = /^[0-9]{1,10}$/;
const RANGE = /^[0-9]{1,10}(-[0-9]{1,10})?$/;
const KEY = /^[A-Za-z0-9+\/_-]{43}=?$/;
const HEX_KEY = /^[A-Fa-f0-9]{64}$/;
const ADDRESS = /^[0-9A-Fa-f:.]+(\/[0-9]{1,3})?$/;
const PORT = /^[0-9]{1,5}$/;

/* sing-box accepts standard padded base64. Xray also accepts hexadecimal keys. */
export function wgKey(value) {
	if (whole(value, KEY))
		return replace(replace(substr(value, 0, 43), /-/g, '+'), /_/g, '/') + '=';
	if (!whole(value, HEX_KEY))
		return null;
	let bytes = '';
	for (let i = 0; i < 64; i += 2)
		bytes += chr(hex(substr(value, i, 2)));
	return b64enc(bytes);
};

/* '#' starts a comment anywhere; ';' only where a word starts. */
function uncommented(line) {
	for (let mark in [ '#', ' ;', '\t;' ]) {
		let at = index(line, mark);
		if (at >= 0)
			line = substr(line, 0, at);
	}
	line = trim(line);
	return substr(line, 0, 1) == ';' ? '' : line;
}

export function isWgConf(text) {
	if (length(text) > TEXT_LIMIT || index(text, '[') < 0)
		return false;
	for (let line in lines(text)) {
		line = uncommented(line);
		if (line)
			return lc(line) == '[interface]';
	}
	return false;
};

/* Collect repeated Address and AllowedIPs, of the other keys the last one counts. */
function readSections(text) {
	let iface = { address: [] }, peers = [], current = null;
	for (let line in lines(text)) {
		line = uncommented(line);
		if (substr(line, 0, 1) == '[') {
			let name = lc(line);
			current = null;
			if (name == '[interface]')
				current = iface;
			else if (name == '[peer]') {
				current = {};
				push(peers, current);
			}
			continue;
		}
		let eq = index(line, '=');
		if (!current || eq < 1)
			continue;
		let key = wgName(trim(substr(line, 0, eq))), value = trim(substr(line, eq + 1));
		if (!length(value))
			continue;
		if ((key == 'address' && current === iface) || (key == 'allowedips' && current !== iface)) {
			for (let item in split(value, ','))
				if (length(trim(item)))
					push(current[key] ??= [], trim(item));
		}
		else if (key != 'address' && key != 'allowedips')
			current[key] = value;
	}
	return { iface: iface, peers: peers };
}

/* { options, marked } or { error } */
export function amneziaOptions(iface) {
	let options = {}, marked = false;
	for (let name, value in iface) {
		let key = wgName(name), option = AMNEZIA[key];
		if (!option || value == null || value === '')
			continue;
		if (!(type(value) in [ 'string', 'int', 'bool' ]) || hasControls('' + value))
			return { error: 'invalid value: ' + key };
		value = trim('' + value);
		let count = substr(key, 0, 1) in [ 'j', 's' ];
		if (NUMBERS[key] && !whole(value, count ? NUMBER : RANGE))
			return { error: 'not a number: ' + key };
		if (key == 'headerprotectionkey') {
			value = wgKey(value);
			if (!value || whole(value, /^A{42}[A-D]=$/))
				return { error: 'invalid HeaderProtectionKey' };
		}
		if (SWITCHES[key]) {
			if (!(lc(value) in [ 'on', 'true', '1', 'yes', 'off', 'false', '0', 'no' ]))
				return { error: 'invalid switch: ' + key };
			value = (lc(value) in [ 'on', 'true', '1', 'yes' ]) ? '1' : null;
		}
		if (value != null)
			options[option] = value;
		marked = true;
	}
	return { options: options, marked: marked };
};

export function peerOptions(peer) {
	for (let key, name in { publickey: 'PublicKey', endpoint: 'Endpoint' })
		if (!peer?.[key])
			return { error: 'no ' + name };
	if (!wgKey(peer.publickey))
		return { error: 'PublicKey is not a key' };
	if (peer.presharedkey != null && !wgKey(peer.presharedkey))
		return { error: 'PresharedKey is not a key' };

	let colon = rindex(peer.endpoint, ':');
	let host = colon < 0 ? '' : substr(peer.endpoint, 0, colon), port = substr(peer.endpoint, colon + 1);
	if (substr(host, 0, 1) == '[' && substr(host, -1) == ']')
		host = substr(host, 1, length(host) - 2);
	if (!length(host) || !validate('host', host) || !validate('port', port))
		return { error: 'Endpoint is not host:port' };

	let fields = { address: host, port: port, wireguard_peer_public_key: wgKey(peer.publickey) };
	if (peer.presharedkey != null)
		fields.wireguard_pre_shared_key = wgKey(peer.presharedkey);
	if (length(peer.allowedips)) {
		for (let item in peer.allowedips)
			if (!whole(item, ADDRESS))
				return { error: 'invalid AllowedIPs' };
		fields.wireguard_allowed_ips = peer.allowedips;
	}
	if (peer.reserved)
		fields.wireguard_reserved = map(split(peer.reserved, ','), (s) => trim(s));
	if (peer.persistentkeepalive != null && lc(peer.persistentkeepalive) != 'off') {
		let s = peer.persistentkeepalive, bounds = split(s, '-');
		if (!whole(s, RANGE) || int(bounds[0], 10) > 65535 ||
		    (bounds[1] && (int(bounds[1], 10) > 65535 || int(bounds[0], 10) > int(bounds[1], 10))))
			return { error: 'invalid PersistentKeepalive' };
		fields.wireguard_persistent_keepalive_interval = bounds[0];
	}
	return fields;
};

function fromSections(conf, label) {
	let iface = conf.iface, warnings = [];
	if (!iface.privatekey)
		return { error: 'no PrivateKey' };
	let privateKey = wgKey(iface.privatekey);
	if (!privateKey)
		return { error: 'PrivateKey is not a key' };
	if (!length(conf.peers))
		return { error: 'no PublicKey' };
	let peers = [];
	for (let peer in conf.peers) {
		peer.reserved ??= iface.reserved;
		let fields = peerOptions(peer);
		if (fields.error)
			return fields;
		push(peers, fields);
	}
	let amnezia = amneziaOptions(iface);
	if (amnezia.error)
		return amnezia;

	let addresses = filter(iface.address, (item) => whole(item, ADDRESS));
	if (length(addresses) < length(iface.address))
		push(warnings, 'an Address that is not one was left out');
	let mtu = whole(iface.mtu, PORT) ? iface.mtu : null;
	if (iface.mtu != null && mtu == null)
		push(warnings, 'MTU is not a number and was left out');
	let node = {
		label: (type(label) == 'string' && length(trim(label))) ? trim(label) : (amnezia.marked ? 'AmneziaWG' : 'WireGuard'),
		type: amnezia.marked ? 'amneziawg' : 'wireguard',
		...peers[0],
		wireguard_extra_peers: length(peers) > 1 ? map(slice(peers, 1), (p) => sprintf('%J', p)) : null,
		wireguard_private_key: privateKey,
		wireguard_local_address: length(addresses) ? addresses : null,
		wireguard_mtu: mtu,
		...amnezia.options
	};
	for (let option in keys(node))
		if (node[option] == null)
			delete node[option];
	return length(warnings) ? { node: node, warnings: warnings } : { node: node };
}

/* { node, warnings? } or { error } */
export function parseConf(text, label) {
	try {
		if (type(text) != 'string' || !length(trim(text)))
			return { error: 'empty config' };
		if (length(text) > TEXT_LIMIT)
			return { error: 'the config is larger than 64 KiB' };
		if (hasControls(text, '\t\n\f\r'))
			return { error: 'the config is not text' };
		if (ord(text, 0) == 0xef && ord(text, 1) == 0xbb && ord(text, 2) == 0xbf)
			text = substr(text, 3);
		return fromSections(readSections(text), label);
	}
	catch (e) {
		return { error: 'unreadable config' };
	}
};

/* Subscription updates run without a browser. Decode Amnezia's qCompress stream
 * on routers with ucode-mod-zlib. Bound the inflated output as well as the header. */
function vpnPayload(bytes) {
	if (type(bytes) != 'string' || length(bytes) < 5)
		return null;
	if (substr(bytes, 0, 1) == '{')
		return length(bytes) <= 262144 ? readJson(bytes) : null;
	let bare = (ord(bytes, 0) & 15) == 8 && (ord(bytes, 0) * 256 + ord(bytes, 1)) % 31 == 0;
	let size = bare ? 262144 : 0;
	for (let i = 0; !bare && i < 4; i++)
		size = size * 256 + ord(bytes, i);
	if (!size || size > 262144)
		return null;
	let zlib;
	try { zlib = require('zlib'); }
	catch (e) { return { error: 'unsupported', feature: 'ucode-mod-zlib' }; }
	let stream = zlib.inflater(), parts = [], total = 0;
	for (let i = bare ? 0 : 4; i < length(bytes); i += 256) {
		let last = i + 256 >= length(bytes);
		let done = stream.write(substr(bytes, i, 256), last ? zlib.Z_FINISH : zlib.Z_NO_FLUSH);
		let part = stream.read();
		if (type(part) != 'string' || (total += length(part)) > size || (last && !done))
			return null;
		push(parts, part);
	}
	return bare || total == size ? readJson(join('', parts)) : null;
}

function vpnList(value) {
	let out = [];
	for (let item in (type(value) == 'array' ? value : [ value ]))
		if (type(item) == 'string')
			for (let s in split(item, ','))
				if (length(trim(s)))
					push(out, trim(s));
	return out;
}

function vpnFields(obj) {
	let out = {};
	if (type(obj) == 'object')
		for (let name, value in obj)
			if (value != null && value !== '')
				out[wgName(name)] = value;
	return out;
}

/* Structured fields can supplement or replace the .conf in last_config.config. */
export function parseVpnAwg(bytes, label) {
	let doc = vpnPayload(bytes), bad = { error: 'malformed' };
	if (type(doc) != 'object' || type(doc.containers) != 'array')
		return doc?.feature == 'ucode-mod-zlib' ? { error: 'unsupported', feature: 'ucode-mod-zlib' } : bad;
	let containers = filter(doc.containers, (item) => item?.container in [ 'amnezia-awg', 'amnezia-awg2', 'amnezia-awg3' ]);
	let selected = filter(containers, (item) => item.container == doc.defaultContainer)[0] ?? containers[0];
	if (!selected)
		return { error: 'unsupported', reason: 'vpn-container' };
	let awg = vpnFields(selected.awg ?? selected.awg2 ?? selected.awg3);
	if (!length(awg))
		return bad;
	let last = type(awg.lastconfig) == 'string' ? readJson(awg.lastconfig) : awg.lastconfig;
	let cfg = { ...awg, ...vpnFields(last) };
	let text = cfg.config ?? (last == null ? awg.lastconfig : null);
	if (type(text) == 'string' && (length(text) > TEXT_LIMIT || hasControls(text, '\t\n\f\r')))
		return bad;
	let conf = readSections(type(text) == 'string' ? replace(text, /^\uFEFF/, '') : '');
	let iface = conf.iface, peer = conf.peers[0] ?? {};
	conf.peers[0] = peer;
	for (let key, value in cfg)
		if (AMNEZIA[key])
			iface[key] = value;
	let ips = [ ...vpnList(cfg.clientip), ...vpnList(cfg.clientipv6) ], allowed = vpnList(cfg.allowedips);
	if (length(ips))
		iface.address = ips;
	if (length(allowed))
		peer.allowedips = allowed;
	iface.privatekey = cfg.clientprivkey || iface.privatekey;
	peer.publickey = cfg.serverpubkey || peer.publickey;
	peer.presharedkey = cfg.pskkey || peer.presharedkey;
	if (cfg.mtu)
		iface.mtu = '' + cfg.mtu;
	if (cfg.persistentkeepalive != null)
		peer.persistentkeepalive = '' + cfg.persistentkeepalive;
	let host = cfg.hostname || doc.hostName;
	if (host && cfg.port && (cfg.hostname || !peer.endpoint))
		peer.endpoint = host + ':' + cfg.port;
	let name = label || doc.description || doc.hostName;
	let result = fromSections(conf, type(name) == 'string' && !hasControls(name) && name ? name + '-awg' : null);
	if (result.node?.type != 'amneziawg' || !result.node.wireguard_local_address)
		return bad;
	return result;
};
