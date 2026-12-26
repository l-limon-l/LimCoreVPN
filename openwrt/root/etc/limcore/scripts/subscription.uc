/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/*
 * LimCore - subscriptions: what to fetch, how fetched nodes meet the configured ones, when to restart.
 *
 * Nothing here touches the system itself. `uci` is a cursor, `io` is:
 *   run(command)      exit code             capture(command)  its output
 *   temp()            a new file's path     read(path), remove(path), exists(path)
 *   features()        the core's features   model()           the device model
 *   log(text)
 */
'use strict';

import { decodeBase64, readUrl } from 'link';
import { cleanText, fromXray, isPlaceholder, isXrayConfigs, readBody, serverOutbounds, whole } from 'outbound';

const CONFIG = 'limcore';
const SERVICE = '/etc/init.d/limcore';
const DEFAULT_AGENT = 'Wget/1.21 (LimCore, like v2rayN)';
const XRAY_AGENT = 'v2rayNG/1.9.0';

/* ---- small things ---- */

function scalar(v) {
	if (type(v) == 'array')
		v = v[0];
	return v == null ? '' : '' + v;
}

function listOf(v) {
	return type(v) == 'array' ? v : (scalar(v) === '' ? [] : [ scalar(v) ]);
}

function set(items) {
	let out = {};
	for (let item in items)
		out[item] = true;
	return out;
}

/* "key rest" lines as an object. */
function pairs(lines) {
	let out = {};
	for (let line in listOf(lines)) {
		let i = index(line, ' ');
		if (i > 0)
			out[substr(line, 0, i)] = trim(substr(line, i + 1));
	}
	return out;
}

/* ---- md5: OpenWrt 23.05 has no digest module, and md5sum is a fork per node ---- */

const SINES = map(split(
	'd76aa478 e8c7b756 242070db c1bdceee f57c0faf 4787c62a a8304613 fd469501 ' +
	'698098d8 8b44f7af ffff5bb1 895cd7be 6b901122 fd987193 a679438e 49b40821 ' +
	'f61e2562 c040b340 265e5a51 e9b6c7aa d62f105d 02441453 d8a1e681 e7d3fbc8 ' +
	'21e1cde6 c33707d6 f4d50d87 455a14ed a9e3e905 fcefa3f8 676f02d9 8d2a4c8a ' +
	'fffa3942 8771f681 6d9d6122 fde5380c a4beea44 4bdecfa9 f6bb4b60 bebfbc70 ' +
	'289b7ec6 eaa127fa d4ef3085 04881d05 d9d4d039 e6db99e5 1fa27cf8 c4ac5665 ' +
	'f4292244 432aff97 ab9423a7 fc93a039 655b59c3 8f0ccc92 ffeff47d 85845dd1 ' +
	'6fa87e4f fe2ce6e0 a3014314 4e0811a1 f7537e82 bd3af235 2ad7d2bb eb86d391', ' '), (s) => hex(s));
const SHIFTS = [ 7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21 ];
const MASK = 0xffffffff;

export function plainMd5(s) {
	let n = length(s), words = [], size = ((n + 8 >> 6) + 1) * 16;
	for (let i = 0; i < size; i++)
		words[i] = 0;
	for (let i = 0; i < n; i++)
		words[i >> 2] |= ord(s, i) << (i % 4 * 8);
	words[n >> 2] |= 0x80 << (n % 4 * 8);
	words[size - 2] = n * 8 & MASK;

	let a0 = 0x67452301, b0 = 0xefcdab89, c0 = 0x98badcfe, d0 = 0x10325476;
	for (let at = 0; at < size; at += 16) {
		let a = a0, b = b0, c = c0, d = d0;
		for (let i = 0; i < 64; i++) {
			let round = i >> 4, f, g;
			if (round == 0) {
				f = (b & c) | (~b & d);
				g = i;
			}
			else if (round == 1) {
				f = (d & b) | (~d & c);
				g = 5 * i + 1;
			}
			else if (round == 2) {
				f = b ^ c ^ d;
				g = 3 * i + 5;
			}
			else {
				f = c ^ (b | (~d & MASK));
				g = 7 * i;
			}
			let x = ((f & MASK) + a + SINES[i] + words[at + g % 16]) & MASK, by = SHIFTS[round * 4 + i % 4];
			a = d;
			d = c;
			c = b;
			b = (b + ((x << by & MASK) | x >> (32 - by))) & MASK;
		}
		a0 = (a0 + a) & MASK;
		b0 = (b0 + b) & MASK;
		c0 = (c0 + c) & MASK;
		d0 = (d0 + d) & MASK;
	}
	let out = '';
	for (let word in [ a0, b0, c0, d0 ])
		for (let i = 0; i < 4; i++)
			out += sprintf('%02x', word >> (8 * i) & 0xff);
	return out;
};

let digest = null;
try {
	digest = require('digest');
}
catch (e) {}

export function md5(s) {
	return digest?.md5 ? digest.md5(s) : plainMd5(s);
};

/* ---- commands ---- */

export function shellQuote(s) {
	s = join('', split(scalar(s), '\x00'));
	return "'" + join("'\\''", split(s, "'")) + "'";
};

function httpOptions(headers, agentFlag, agent, headerFlag) {
	return join(' ', [ ...map(headers, (h) => headerFlag + shellQuote(h)), agentFlag + shellQuote(agent) ]);
}

/* ulimit: /tmp is memory, and an answer may never end; 16384 blocks are 8 MiB. */
export function wgetCommand(url, agent, headers, file) {
	return sprintf('( ulimit -f 16384; exec /usr/bin/wget -qO %s %s --timeout=10 %s ) >/dev/null 2>&1',
		shellQuote(file), httpOptions(headers, '--user-agent=', agent, '--header='), shellQuote(url));
};

function proxyCommand(url, agent, headers, file, proxy) {
	let options = httpOptions(headers, '-A ', agent, '-H ');
	let command = sprintf("/usr/bin/curl -q -fsSLg --proxy socks5h://127.0.0.1:%d --noproxy '' %s --max-time 10 %s",
		proxy, options, shellQuote(url));
	return file ? sprintf('( ulimit -f 16384; exec %s -o %s ) >/dev/null 2>&1', command, shellQuote(file))
		: command + ' -D - -o /dev/null 2>/dev/null';
}

/* -g: no globbing in the URL */
export function curlCommand(url, agent, headers) {
	return sprintf('/usr/bin/curl -s -g -L -D - -o /dev/null %s --max-time 10 %s 2>/dev/null',
		httpOptions(headers, '-A ', agent, '-H '), shellQuote(url));
};

/* ---- what the device tells the panel ---- */

/* The first usable of the candidates. */
export function deviceModel(candidates) {
	for (let s in candidates) {
		s = cleanText(join('', split(scalar(s), '"')));
		if (length(s))
			return replace(s, /^(ASUS)(RT-|GT-|TUF-|ROG-)/i, '$1 $2');
	}
	return 'OpenWrt';
};

function requestHeaders(io, settings, hwid) {
	let model = settings.model || (settings.android ? 'Android' : deviceModel([ io.model() ]));
	let headers = [ 'x-device-os: ' + settings.os, 'x-device-model: ' + model ];
	if (settings.osVersion)
		push(headers, 'x-ver-os: ' + settings.osVersion);
	return length(hwid) ? [ 'x-hwid: ' + hwid, ...headers ] : headers;
}

/* ---- settings ---- */

export function groupUrl(url) {
	return split(scalar(url), '#', 2)[0];
};

/* The configured subscriptions, each once: { url, hash, name, hwid }. The name is for the log. */
export function subscriptions(uci) {
	let own = pairs(uci.get(CONFIG, 'subscription', 'subscription_hwid')), seen = {}, out = [];
	let automatic = cleanText(scalar(uci.get(CONFIG, 'config', 'hwid')));
	if (automatic)
		automatic = substr(md5('android:' + automatic), 0, 16);
	let common = cleanText(scalar(uci.get(CONFIG, 'subscription', 'hwid'))) || automatic;
	for (let url in listOf(uci.get(CONFIG, 'subscription', 'subscription_url'))) {
		url = groupUrl(url);
		let hash = md5(url);
		if (seen[hash] || url === '')
			continue;
		seen[hash] = true;
		push(out, {
			url: url,
			hash: hash,
			/* the rest of the URL is a secret */
			name: substr(cleanText(readUrl(url)?.host), 0, 80) || substr(hash, 0, 8),
			hwid: cleanText(own[hash] || '') || common
		});
	}
	return out;
};

/* ---- answers ---- */

/* "upload download total expire" of a subscription-userinfo header, '' without one. */
export function trafficInfo(header) {
	if (header == null)
		return '';
	let values = {};
	for (let part in split(header, ';')) {
		let item = split(part, '=', 2), value = trim(item[1] ?? '');
		if (whole(value, /^[0-9]{1,18}([.].*)?$/))
			values[lc(trim(item[0]))] = split(value, '.')[0];
	}
	return join(' ', map([ 'upload', 'download', 'total', 'expire' ], (key) => values[key] ?? '0'));
};

/* { title, info } of curl's headers, the last answer's; null when it was no success. */
export function readHeaders(answer) {
	let status = 0, headers = {};
	for (let line in split(answer ?? '', '\n')) {
		line = trim(line);
		let start = match(line, /^HTTP\/[0-9.]+ ([0-9]{3})/), i = index(line, ':');
		if (start) {
			status = int(start[1]);
			headers = {};
		}
		else if (i > 0)
			headers[lc(substr(line, 0, i))] = trim(substr(line, i + 1));
	}
	if (status < 200 || status > 299)
		return null;
	let title = headers['profile-title'] ?? '';
	if (index(title, 'base64:') == 0)
		title = decodeBase64(substr(title, 7));
	return { title: cleanText(title), info: trafficInfo(headers['subscription-userinfo']) };
};

/* ---- Xray configs as servers ---- */

function uniqueLabel(used, label) {
	let name = label;
	while (used[name])
		name = label + ' · ' + ++used[label];
	used[name] = 1;
	return name;
}

/* Whether the same config came before; JSON is made only of those that share a name. */
function isRepeat(seen, name, config) {
	let entry = seen[name];
	if (!entry) {
		seen[name] = { first: config, texts: {} };
		return false;
	}
	if (entry.first) {
		entry.texts[sprintf('%J', entry.first)] = true;
		entry.first = null;
	}
	let body = sprintf('%J', config), repeat = !!entry.texts[body];
	entry.texts[body] = true;
	return repeat;
}

/* Servers as other apps show them: an outbound is a node, a balancer a urltest node and its members. */
export function xrayServers(configs, env) {
	let used = {}, seen = {}, out = { nodes: [], messages: [] };
	for (let config in configs) {
		if (type(config) != 'object')
			continue;
		let name = cleanText(config.remarks), chosen = serverOutbounds(config);
		if (isRepeat(seen, name, config))
			continue;
		let many = length(chosen) > 1;
		let found = filter(many ? map(chosen, (o) => fromXray(o, name && name + ' · ' + cleanText(o.tag), env))
			: [ fromXray(chosen[0], name, env) ], (node) => node != null);
		let members = filter(found, (node) => !isPlaceholder(node));
		if (!length(members)) {
			if (length(found))
				push(out.messages, name || found[0].label);
			continue;
		}
		let label = uniqueLabel(used, name || members[0].label);
		if (length(members) == 1) {
			push(out.nodes, { ...members[0], label: label });
			continue;
		}
		/* after fromXray an unnamed config's members have addresses for labels */
		members = map(members, (node) => ({
			...node,
			label: uniqueLabel(used, name ? label + substr(node.label, length(name)) : label + ' · ' + node.label),
			member_of: label
		}));
		push(out.nodes, { type: 'urltest', label: label, group_members: map(members, (node) => node.label) }, ...members);
	}
	return out;
};

/* ---- nodes ---- */

/* A node's options sorted by name, without bookkeeping and those left out. */
function nodeText(node, without) {
	let out = {};
	for (let key in sort(keys(node)))
		if (substr(key, 0, 1) != '.' && key != 'grouphash' && key != without)
			out[key] = node[key];
	return sprintf('%J', out);
}

/*
 * Nodes equal in everything but the label become one. Not for Xray servers: they stay as the provider lists
 * them, two names may lead to one server.
 */
export function mergeEqual(nodes) {
	let seen = {};
	return filter(nodes, function(node) {
		let key = nodeText(node, 'label');
		if (seen[key])
			return false;
		return seen[key] = true;
	});
};

const SERVER_FIELDS = [
	'type', 'address', 'port', 'uuid', 'password', 'transport', 'tls_sni', 'tls_reality_public_key',
	'tls_reality_short_id', 'http_path'
];

/*
 * What makes a node the same server, per node. A pool has no server of its own, so its members' keys
 * stand for it; otherwise every pool would be the same server.
 */
export function serverKeys(nodes) {
	let byLabel = {}, keys = map(nodes, function(node) {
		let key = sprintf('%J', [ ...map(SERVER_FIELDS, (field) => scalar(node[field])), !!length(scalar(node.member_of)) ]);
		byLabel[scalar(node.label)] ??= key;
		return key;
	});
	return map(nodes, (node, i) => node.type != 'urltest' ? keys[i] :
		sprintf('%J', [ 'urltest', sort(uniq(map(listOf(node.group_members), (label) => byLabel[label] ?? label))) ]));
};

/* A section name for the node that is not taken(). */
export function sectionName(node, taken) {
	let name = md5(node.label);
	if (!taken(name))
		return name;
	let base = md5(nodeText(node)), n = 1;
	name = base;
	while (taken(name))
		name = base + '_' + ++n;
	return name;
};

/*
 * Pairs a group's sections with its fetched nodes. Names outside the group are in `others`.
 * Returns the section name of each node, in order, and the sections that go.
 */
export function pairNodes(sections, nodes, others) {
	let wanted = {}, home = [], claimed = {};
	for (let i, node in nodes)
		wanted[sectionName(node, (name) => others[name] || wanted[name] != null)] = i;

	let sectionKeys = serverKeys(sections), nodeKeys = serverKeys(nodes);
	let byServerAndLabel = {}, byServer = {};
	for (let i, node in nodes) {
		push(byServerAndLabel[nodeKeys[i] + node.label] ??= [], i);
		push(byServer[nodeKeys[i]] ??= [], i);
	}
	let nextFree = function(candidates) {
		while (length(candidates) && home[candidates[0]] != null)
			shift(candidates);
		return candidates?.[0];
	};

	for (let choose in [
		(name, k) => wanted[name] != null && nodeKeys[wanted[name]] == sectionKeys[k] ? wanted[name] : null,
		(name, k) => nextFree(byServerAndLabel[sectionKeys[k] + scalar(sections[k].label)]),
		(name, k) => nextFree(byServer[sectionKeys[k]]),
		(name) => wanted[name]
	])
		for (let k, section in sections) {
			let name = section['.name'], i = claimed[name] ? null : choose(name, k);
			if (i != null && home[i] == null) {
				home[i] = name;
				claimed[name] = true;
			}
		}

	let used = { ...others, ...claimed };
	for (let i, node in nodes) {
		home[i] ??= sectionName(node, (name) => used[name]);
		used[home[i]] = true;
	}
	return {
		names: home,
		remove: filter(map(sections, (section) => section['.name']), (name) => !claimed[name])
	};
};

/* ---- the configuration ---- */

/* The cursor with a note of whether anything was written. */
function openStore(uci) {
	let store = { uci: uci, dirty: false };
	store.sections = function() {
		let out = [];
		uci.foreach(CONFIG, null, function(section) {
			push(out, section);
		});
		return out;
	};
	store.nodes = () => filter(store.sections(), (section) => section['.type'] == 'node');
	store.add = function(name, kind) {
		uci.set(CONFIG, name, kind);
		store.dirty = true;
	};
	store.remove = function(...path) {
		uci.delete(CONFIG, ...path);
		store.dirty = true;
	};
	/* null or an empty list removes the option */
	store.write = function(name, option, old, value) {
		if (type(value) == 'array' && !length(value))
			value = null;
		if (sprintf('%J', old) == sprintf('%J', value))
			return;
		if (value == null)
			return store.remove(name, option);
		uci.set(CONFIG, name, option, value);
		store.dirty = true;
	};
	store.move = function(name, position) {
		uci.reorder(CONFIG, name, position);
		store.dirty = true;
	};
	return store;
}

/* The user's own options of a subscription's node. */
const KEPT_OPTIONS = [ 'bind_interface', 'folder' ];

/* Brings a group to its fetched nodes; returns their section names in order and what was done. */
function applyGroup(store, hash, nodes) {
	let mine = [], others = {}, old = {};
	for (let section in store.sections())
		if (section['.type'] == 'node' && section.grouphash === hash) {
			push(mine, section);
			old[section['.name']] = section;
		}
		else
			others[section['.name']] = true;

	let plan = pairNodes(mine, nodes, others), added = 0;
	for (let name in plan.remove)
		store.remove(name);
	for (let i, node in nodes) {
		let name = plan.names[i], section = old[name] ?? {};
		if (!old[name]) {
			store.add(name, 'node');
			added++;
		}
		for (let option in section)
			if (substr(option, 0, 1) != '.' && node[option] == null && !(option in KEPT_OPTIONS))
				store.remove(name, option);
		for (let option, value in node)
			store.write(name, option, section[option], value);
	}
	return { names: plan.names, added: added, removed: length(plan.remove) };
}

/*
 * Own nodes, subscriptions as configured, then groups no longer configured; `fresh` has the provider's order
 * of the groups updated now. Nodes trade places among themselves, other sections stay where they are.
 */
function orderNodes(store, hashes, fresh) {
	let sections = store.sections(), isNode = {}, groups = { '': [] };
	for (let section in sections)
		if (section['.type'] == 'node') {
			isNode[section['.name']] = true;
			push(groups[scalar(section.grouphash)] ??= [], section['.name']);
		}
	let known = set([ '', ...hashes ]), order = [];
	for (let hash in [ '', ...hashes, ...filter(keys(groups), (hash) => !known[hash]) ])
		push(order, ...(fresh[hash] ?? groups[hash] ?? []));

	let now = map(sections, (section) => section['.name']), last = length(now) - 1, at = 0;
	let want = map(now, (name) => isNode[name] ? order[at++] : name);
	for (let i = 0; i <= last; ) {
		if (now[i] == want[i]) {
			i++;
			continue;
		}
		/* the place of another section: the node in front of it gives way */
		let name = isNode[want[i]] ? want[i] : now[i], to = isNode[want[i]] ? i : last;
		store.move(name, to);
		splice(now, index(now, name), 1);
		splice(now, to, 0, name);
	}
}

/* ---- references to nodes ---- */

function fixReferences(store) {
	let uci = store.uci, get = (option) => uci.get(CONFIG, 'config', option);
	if (get('routing_mode') == 'custom')
		return;
	let nodes = store.nodes(), exists = set(map(nodes, (node) => node['.name'])), first = nodes[0]?.['.name'];
	let pool = map(filter(nodes, (node) => node.grouphash && node.type != 'direct' && !node.member_of),
		(node) => node['.name']);

	for (let ref in [
		[ 'main_node', 'main_urltest_nodes', [ '', 'nil' ] ],
		[ 'main_udp_node', 'main_udp_urltest_nodes', [ '', 'nil', 'same' ] ]
	]) {
		let option = ref[0], value = get(option);
		if (!first) {
			if (value != null)
				store.write('config', option, value, 'nil');
			continue;
		}
		if (scalar(value) in ref[2])
			continue;
		if (value != 'urltest') {
			if (!exists[value])
				store.write('config', option, value, first);
			continue;
		}
		let old = get(ref[1]), members = filter(listOf(old), (name) => exists[name]);
		if (!length(members))
			members = pool;
		if (!length(members))
			store.write('config', option, value, first);
		else
			store.write('config', ref[1], old, members);
	}
}

/* ---- what a restart depends on ---- */

/* The configuration as text, without names people see; pools point at sections. Order does not count. */
export function snapshot(sections) {
	let byLabel = {}, out = {};
	for (let section in sections)
		if (section['.type'] == 'node')
			byLabel[scalar(section.grouphash) + ' ' + scalar(section.label)] ??= section['.name'];

	let byName = {};
	for (let section in sections)
		byName[section['.name']] = section;
	for (let name in sort(keys(byName))) {
		let section = byName[name], kind = section['.type'], options = { type: kind };
		let group = scalar(section.grouphash) + ' ', resolve = (label) => byLabel[group + label] ?? label;
		for (let option in sort(keys(section))) {
			let value = section[option];
			if (substr(option, 0, 1) == '.' ||
			    (kind == 'node' && option == 'label') ||
			    (name == 'subscription' && (option in [ 'subscription_title', 'subscription_info' ])))
				continue;
			if (kind == 'node' && option == 'group_members')
				value = map(listOf(value), resolve);
			else if (kind == 'node' && option == 'member_of')
				value = resolve(scalar(value));
			options['o:' + option] = value;
		}
		out[name] = options;
	}
	return sprintf('%J', out);
};

/* ---- hosts ---- */

/* validate() for parseLink: most hosts are judged here, the rest by /sbin/validate_data, each once. */
export function validator(io) {
	let known = {};
	let judge = function(host) {
		if (length(host) > 253 || index(host, '\x00') >= 0 || !whole(host, /^[A-Za-z0-9_.:-]+$/))
			return false;
		if (index(host, ':') >= 0 || whole(host, /^[0-9.]+$/))
			return iptoarr(host) != null;
		if (whole(host, /^[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?([.][A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?)*$/))
			return true;
		return io.run('/sbin/validate_data host ' + shellQuote(host) + ' >/dev/null 2>&1') == 0;
	};
	return function(kind, value) {
		/* port 0 marks a placeholder, whose name is a message */
		if (kind == 'port')
			return whole(value, /^[0-9]{1,5}$/) && int(value) <= 65535;
		return known[value] ??= judge(value);
	};
};

/* ---- fetching ---- */

const LOG_LINES = 20;

/* A log for one subscription that a hostile body cannot flood. */
function quietLog(io, name) {
	let count = 0;
	return function(line) {
		if (++count <= LOG_LINES)
			io.log(name + ': ' + line);
		else if (count == LOG_LINES + 1)
			io.log(name + ': more like these');
	};
}

/* The answer's text, or null. The file goes whatever happens. */
function fetchText(io, url, agent, headers, proxy) {
	let file = null, body = null;
	try {
		file = io.temp();
		if (file && io.run(proxy ? proxyCommand(url, agent, headers, file, proxy) : wgetCommand(url, agent, headers, file)) == 0)
			body = io.read(file);
	}
	catch (e) {}
	if (file)
		io.remove(file);
	return body;
}

function readConfigs(body) {
	if (type(body) != 'string' || substr(ltrim(body), 0, 1) != '[')
		return null;
	try {
		let data = json(body);
		return isXrayConfigs(data) ? data : null;
	}
	catch (e) {
		return null;
	}
}

/* { nodes, messages, title, info }; title and info are null when they were not answered. */
function fetchOne(io, settings, sub, env) {
	let out = { nodes: [], messages: [], title: null, info: null };
	if (!whole(sub.url, /^https?:\/\/[^[:space:][:cntrl:]]+$/i)) {
		env.log('not an http or https address');
		return out;
	}
	let headers = requestHeaders(io, settings, sub.hwid), proxy = settings.proxy;
	if (proxy && !io.exists('/usr/bin/curl')) {
		env.log('proxy download requires curl');
		return out;
	}
	if (io.exists('/usr/bin/curl')) {
		let about = readHeaders(io.capture(proxy ? proxyCommand(sub.url, settings.agent, headers, null, proxy) : curlCommand(sub.url, settings.agent, headers)));
		out.title = about?.title;
		out.info = about?.info;
	}

	let xrayAgent = settings.android ? settings.agent : XRAY_AGENT;
	let response = fetchText(io, sub.url, xrayAgent, headers, proxy);
	let configs = readConfigs(response);
	let found = configs ? xrayServers(configs, env) : { nodes: [], messages: [] };
	let messages = found.messages, listed = length(found.nodes) > 0;
	if (!listed) {
		if (!settings.android)
			response = fetchText(io, sub.url, settings.agent, headers, proxy);
		found = readBody(response, env);
		if (found.kind in [ 'empty', 'html' ])
			found = readBody(fetchText(io, sub.url + '/raw', settings.agent, headers, proxy), env);
		push(messages, ...found.messages);
	}

	for (let node in found.nodes) {
		node.grouphash = sub.hash;
		if (settings.insecure && node.tls == '1')
			node.tls_insecure = '1';
		if (node.type in [ 'vless', 'vmess' ])
			node.packet_encoding ??= settings.packetEncoding;
	}
	out.nodes = listed ? found.nodes : mergeEqual(found.nodes);
	out.messages = uniq(messages);
	return out;
}

function subscriptionPort(uci) {
	let mode = uci.get(CONFIG, 'config', 'routing_mode');
	// Generated presets route delay-in straight to main-out. Custom rules own mixed-in.
	if (mode != 'custom' && mode != 'custom_json')
		return 9094;
	let port = uci.get(CONFIG, 'infra', 'mixed_port') || '5330';
	if (!whole(port, /^[0-9]{1,5}$/) || +port < 1 || +port > 65535)
		die('invalid mixed port');
	return +port;
}

function readSettings(uci) {
	let get = (option) => scalar(uci.get(CONFIG, 'subscription', option));
	let os = cleanText(get('device_os')) || 'Android';
	let android = lc(os) == 'android';
	return {
		android: android,
		os: android ? 'Android' : os,
		agent: cleanText(get('user_agent')) || (android ? XRAY_AGENT : DEFAULT_AGENT),
		model: cleanText(get('device_model')),
		osVersion: cleanText(get('device_os_version')) || (android ? '15' : ''),
		insecure: get('allow_insecure') == '1',
		packetEncoding: get('packet_encoding') || 'xudp',
		proxy: get('update_via_proxy') == '1' ? subscriptionPort(uci) : null
	};
}

/* Links of a subscription are kept even if this core cannot run them; an unknown core can do all.
 * Unknown also when the core is there but gave no version (being replaced, or too slow to answer):
 * its tags would be missing, and the update dropped every Hysteria2 node and moved the main node. */
function coreFeatures(io) {
	let found = io.features();
	return {
		...((type(found) == 'object' && found.version) ? found : { with_quic: true, with_utls: true }),
		with_naive_outbound: true, with_wireguard: true, with_gvisor: true
	};
}

function fetchAll(io, settings, subs) {
	let features = coreFeatures(io), validate = validator(io), out = {};
	for (let sub in subs) {
		let log = quietLog(io, sub.name);
		let found = fetchOne(io, settings, sub, { features: features, validate: validate, log: log });
		for (let message in found.messages)
			log('the provider says: ' + message);
		out[sub.hash] = found;
	}
	return out;
}

function service(io, action) {
	return io.run(SERVICE + ' ' + action + ' >/dev/null 2>&1');
}

/* ---- the update ---- */

function writeAbout(store, option, hashes, results, field) {
	let old = store.uci.get(CONFIG, 'subscription', option), last = pairs(old), lines = [];
	for (let hash in hashes) {
		let value = results[hash]?.[field] ?? last[hash];
		if (length(value))
			push(lines, hash + ' ' + value);
	}
	store.write('subscription', option, old == null ? null : listOf(old), lines);
}

/* Returns whether any group was updated. */
function applyAll(store, io, subs, targets, results) {
	let hashes = map(subs, (sub) => sub.hash), fresh = {};
	for (let sub in targets) {
		let nodes = results[sub.hash].nodes;
		if (!length(nodes)) {
			io.log(sub.name + ': no servers received, the present ones stay');
			continue;
		}
		let done = applyGroup(store, sub.hash, nodes);
		fresh[sub.hash] = done.names;
		io.log(sprintf('%s: %d nodes, %d new, %d removed', sub.name, length(nodes), done.added, done.removed));
	}
	writeAbout(store, 'subscription_title', hashes, results, 'title');
	writeAbout(store, 'subscription_info', hashes, results, 'info');
	if (!length(fresh))
		return false;
	orderNodes(store, hashes, fresh);
	fixReferences(store);
	return true;
}

/* An error's text may quote what it failed on; the place is enough. */
function errorPlace(e) {
	let at = e.stacktrace?.[0] ?? {};
	return sprintf('%s in %s, line %d', e.type ?? 'error', at.function ?? '?', at.line ?? 0);
}

/* Updates all subscriptions, or the one with the given hash. True when at least one was updated. */
export function update(uci, io, only) {
	let changed = false, updated = false;
	try {
		uci.load(CONFIG);
		let store = openStore(uci), settings = readSettings(uci), subs = subscriptions(uci);
		let targets = length(only) ? filter(subs, (sub) => sub.hash == only) : subs;
		if (!length(targets))
			io.log(length(only) ? 'no such subscription' : 'no subscriptions');
		else {
			let before = snapshot(store.sections()), results = fetchAll(io, settings, targets);
			updated = applyAll(store, io, subs, targets, results);
			if (store.dirty) {
				let differs = snapshot(store.sections()) != before;
				uci.commit(CONFIG);
				changed = differs;
			}
		}
	}
	catch (e) {
		updated = false;
		try {
			io.log('update failed: ' + errorPlace(e));
		}
		catch (e) {}
	}
	if (changed && service(io, 'reload') != 0) {
		io.log('subscriptions saved but reload failed');
		return false;
	}
	return updated;
};
