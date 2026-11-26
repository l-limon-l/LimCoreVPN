/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * WireGuard and AmneziaWG .conf text as a node.
 */
'use strict';
import { hasControls, lines, whole } from '/etc/limcore/scripts/core_info.uc';
import { validate } from '/etc/limcore/scripts/link_env.uc';

const TEXT_LIMIT = 65536;

/* Node options by key of [Interface] in lower case. */
const AMNEZIA = {}, NUMBERS = {}, MARKS = { jc: true, jmin: true, jmax: true, h1: true };
const SWITCHES = { randomtrailers: true, disablecookies: true };
for (let name in [ 'jc', 'jmin', 'jmax', 's1', 's2', 's3', 's4', 'h1', 'h2', 'h3', 'h4' ])
	NUMBERS[name] = AMNEZIA[name] = 'amnezia_' + name;
for (let name in [ 'i1', 'i2', 'i3', 'i4', 'i5' ])
	AMNEZIA[name] = 'amnezia_' + name;
for (let name in [
	'header_protection_key', 'content_padding_addition', 'rekey_after_time', 'rekey_timeout', 'reject_after_time',
	'keepalive_timeout', 'max_handshake_attempts', 'random_trailers', 'disable_cookies'
]) {
	let key = join('', split(name, '_'));
	AMNEZIA[key] = 'amnezia_' + name;
	MARKS[key] = true;
}

const NUMBER = /^[0-9]+(-[0-9]+)?$/;
const KEY = /^[A-Za-z0-9+\/]{43}=$/;
const ADDRESS = /^[0-9A-Fa-f:.]+(\/[0-9]{1,3})?$/;
const PORT = /^[0-9]{1,5}$/;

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

/* Keys in lower case; every Address in one list, of the other keys the last one counts. */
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
		let key = lc(trim(substr(line, 0, eq))), value = trim(substr(line, eq + 1));
		if (!length(value))
			continue;
		if (key != 'address')
			current[key] = value;
		else if (current === iface)
			for (let item in split(value, ','))
				if (length(trim(item)))
					push(iface.address, trim(item));
	}
	return { iface: iface, peers: peers };
}

/* { options, marked } or { error } */
function amneziaOptions(iface) {
	let options = {}, marked = false;
	for (let key, option in AMNEZIA) {
		let value = iface[key];
		if (value == null)
			continue;
		if (NUMBERS[key] && !whole(value, NUMBER))
			return { error: 'not a number: ' + key };
		if (SWITCHES[key])
			value = (lc(value) in [ 'on', 'true', '1', 'yes' ]) ? '1' : null;
		if (value != null)
			options[option] = value;
		marked = marked || !!MARKS[key];
	}
	return { options: marked ? options : {}, marked: marked };
}

function parse(text, label) {
	if (type(text) != 'string' || !length(trim(text)))
		return { error: 'empty config' };
	if (length(text) > TEXT_LIMIT)
		return { error: 'the config is larger than 64 KiB' };
	if (hasControls(text, '\t\n\f\r'))
		return { error: 'the config is not text' };
	if (ord(text, 0) == 0xef && ord(text, 1) == 0xbb && ord(text, 2) == 0xbf)
		text = substr(text, 3);

	let conf = readSections(text), iface = conf.iface, peer = conf.peers[0], warnings = [];
	if (!iface.privatekey)
		return { error: 'no PrivateKey' };
	for (let key, name in { publickey: 'PublicKey', endpoint: 'Endpoint' })
		if (!peer?.[key])
			return { error: 'no ' + name };
	if (length(conf.peers) > 1)
		push(warnings, sprintf('the config has %d peers, only the first is used', length(conf.peers)));

	/* a malformed key would stop the whole core */
	let wgKeys = { PrivateKey: iface.privatekey, PublicKey: peer.publickey, PresharedKey: peer.presharedkey };
	for (let name, value in wgKeys)
		if (value != null && !whole(value, KEY))
			return { error: name + ' is not a key' };

	let colon = rindex(peer.endpoint, ':');
	let host = colon < 0 ? '' : substr(peer.endpoint, 0, colon), port = substr(peer.endpoint, colon + 1);
	if (substr(host, 0, 1) == '[' && substr(host, -1) == ']')
		host = substr(host, 1, length(host) - 2);
	if (!length(host) || !validate('host', host) || !validate('port', port))
		return { error: 'Endpoint is not host:port' };

	let amnezia = amneziaOptions(iface);
	if (amnezia.error)
		return amnezia;

	let addresses = filter(iface.address, (item) => whole(item, ADDRESS));
	if (length(addresses) < length(iface.address))
		push(warnings, 'an Address that is not one was left out');
	let mtu = whole(iface.mtu, PORT) ? iface.mtu : null;
	if (iface.mtu != null && mtu == null)
		push(warnings, 'MTU is not a number and was left out');
	let keepalive = match(peer.persistentkeepalive ?? '', /^[0-9]+/);

	let node = {
		label: (type(label) == 'string' && length(trim(label))) ? trim(label) : (amnezia.marked ? 'AmneziaWG' : 'WireGuard'),
		type: amnezia.marked ? 'amneziawg' : 'wireguard',
		address: host,
		port: port,
		wireguard_private_key: iface.privatekey,
		wireguard_peer_public_key: peer.publickey,
		wireguard_pre_shared_key: peer.presharedkey,
		wireguard_local_address: length(addresses) ? addresses : null,
		wireguard_mtu: mtu,
		wireguard_persistent_keepalive_interval: keepalive ? keepalive[0] : null,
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
		return parse(text, label);
	}
	catch (e) {
		return { error: 'unreadable config' };
	}
};
