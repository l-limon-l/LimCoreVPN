/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - raw option values to values the core takes. Copyright (C) 2026 l_limon_l */
'use strict';

/* ucode compiles a regex literal every time it is evaluated. */
const ALNUM = /^[0-9A-Za-z]$/;
const BASE64 = /^[A-Za-z0-9+\/]+={0,2}$/;
const CONTROL = /[\x01-\x1f\x7f]/;
const CONTROLS = /[\x01-\x1f\x7f]/g;
const DOT_SEGMENT = /(^|\/)\.\.(\/|$)/;
const DURATION = /^([0-9]+|([0-9]+(\.[0-9]+)?(ns|us|ms|s|m|h|d))+)$/;
const DURATION_PARTS = /([0-9.]+)([a-z]+)/g;
const HEADER_LINE = /^([A-Za-z0-9!#$%&'*+.^_`|~-]+):[ \t]*(.*)$/;
const HEADER_NAME = /^[A-Za-z0-9!#$%&'*+.^_`|~-]+$/;
const HEX_BYTE = /^[0-9A-Fa-f][0-9A-Fa-f]$/;
const HOST_NAME = /^[A-Za-z0-9_]([A-Za-z0-9_.-]*[A-Za-z0-9_.])?$/;
const HTTP_URL = /^https?:\/\/[A-Za-z0-9_.@\[-][^ "<>\\^`{|}]*$/;
const INTEGER = /^-?[0-9]+$/;
const INTERFACE = /^[A-Za-z0-9_.@-]{1,15}$/;
const PORT_RANGE = /^([0-9]{0,5}):([0-9]{0,5})$/;
const PREFIX = /^([^\/]+)(\/([0-9]{1,3}))?$/;
const REPEAT = /^\{([0-9]+)(,([0-9]*))?\}/;
const URL_PORT = /^https?:\/\/([^\/?#@]*@)?([^:\/?#\[]+|\[[0-9A-Fa-f:.]+\])(:[0-9]{1,5})?([\/?#]|$)/;

/* ---- plain readers: a value, or null ---- */

/* A NUL would end a regex match and a C string early. */
function text(v) {
	if (type(v) == 'int')
		return '' + v;
	return (type(v) == 'string' && length(v) && v != 'nil' && index(v, '\x00') < 0) ? v : null;
}

/* A list option of an old config may hold a single string. */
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

const strategy = oneOf([ 'prefer_ipv4', 'prefer_ipv6', 'ipv4_only', 'ipv6_only' ]);
const tlsVersion = oneOf([ '1.0', '1.1', '1.2', '1.3' ]);

const UNIT_SECONDS = { ns: 1e-9, us: 1e-6, ms: 1e-3, s: 1, m: 60, h: 3600, d: 86400 };

/* Seconds in a duration, 0 for what is none. */
function seconds(v) {
	let s = whole(v, DURATION, 40), total = 0.0;
	if (s == null)
		return 0;
	if (match(s, INTEGER))
		return int(s);
	for (let part in match(s, DURATION_PARTS))
		total += +part[1] * UNIT_SECONDS[part[2]];
	return total;
}

/* Go refuses one over 292 years. */
function duration(v) {
	let s = whole(v, DURATION, 40);
	if (s == null || (match(s, INTEGER) && length(s) > 10) || seconds(s) >= 9e9)
		return null;
	return match(s, INTEGER) ? s + 's' : s;
}

function base64Text(v) {
	let s = whole(v, BASE64, 65536);
	return (s != null && length(s) % 4 == 0) ? s : null;
}

/* ---- addresses, names and paths ---- */

function ip(v) {
	let s = text(v);
	return (s != null && length(s) < 64 && iptoarr(s)) ? s : null;
}

/* With `bare` an address without a length stays one. */
function prefix(v, bare) {
	let m = match(whole(v, PREFIX) ?? '', PREFIX), address = m ? iptoarr(m[1]) : null;
	if (!address || (m[3] == null && !bare))
		return null;
	if (m[3] == null)
		return m[1];
	let size = int(m[3]);
	return size <= length(address) * 8 ? `${m[1]}/${size}` : null;
}

function cidr(v) {
	return prefix(v, true);
}

/* An address without the brackets of a URL, or a name. */
function host(v) {
	let s = text(v);
	if (s != null && length(s) > 2 && substr(s, 0, 1) == '[' && substr(s, -1) == ']')
		s = substr(s, 1, length(s) - 2);
	return ip(s) ?? whole(s, HOST_NAME, 253);
}

function iface(v) {
	return whole(v, INTERFACE);
}

/* The core refuses a URL path with a broken escape or a control character. */
function urlPath(v) {
	let s = text(v);
	if (s == null)
		return null;
	if (index(s, '%') < 0 && !match(s, CONTROL))
		return s;
	let parts = split(s, '%');
	for (let i = 1; i < length(parts); i++)
		if (!match(substr(parts[i], 0, 2), HEX_BYTE))
			parts[i] = '25' + parts[i];
	return replace(join('%', parts), CONTROLS, (c) => sprintf('%%%02X', ord(c)));
}

function httpUrl(v) {
	let s = whole(v, HTTP_URL, 2048);
	return (s != null && match(s, URL_PORT) && urlPath(s) == s) ? s : null;
}

/* An absolute path that stays where it says. */
function filePath(v) {
	let s = text(v);
	if (s == null || substr(s, 0, 1) != '/' || length(s) > 1024 || match(s, CONTROL) || match(s, DOT_SEGMENT))
		return null;
	return s;
}

/* JSON text of an object, or a list of "Name: value". */
function headers(v) {
	let all = {}, out = {};
	if (type(v) == 'string' && substr(ltrim(v), 0, 1) == '{') {
		try {
			all = json(v);
		}
		catch (e) {
		}
	}
	else {
		for (let line in items(v)) {
			let m = match(whole(line, HEADER_LINE, 8192) ?? '', HEADER_LINE);
			if (m)
				push(all[m[1]] ??= [], m[2]);
		}
	}
	for (let name, value in (type(all) == 'object') ? all : {}) {
		let list = filter(items(value), (s) => !match(s, CONTROL));
		if (length(list) && whole(name, HEADER_NAME))
			out[name] = length(list) == 1 ? list[0] : list;
	}
	return length(out) ? out : null;
}

/* ---- items of rules ---- */

/* from:to, either end may be open. */
function portRange(v) {
	let m = match(whole(v, PORT_RANGE) ?? '', PORT_RANGE);
	if (!m || !(length(m[1]) || length(m[2])))
		return null;
	let from = int(length(m[1]) ? m[1] : '0'), to = int(length(m[2]) ? m[2] : '65535');
	return (from <= to && to <= 65535) ? m[0] : null;
}

/* The end of a character class that starts after its [, or -1. Ranges of plain characters and \d \s \w only. */
function classEnd(s, i) {
	let n = length(s), before = null, dash = false;
	if (substr(s, i, 1) == '^')
		i++;
	for (let from = i; i < n; i++) {
		let c = substr(s, i, 1), point;
		if (c == ']')
			return (i > from && !dash) ? i : -1;
		if (c == '[' || ord(c) > 127)
			return -1;
		if (c == '-' && i > from && substr(s, i + 1, 1) != ']') {
			if (before == null || dash)
				return -1;
			dash = true;
			continue;
		}
		if (c == '\\') {
			c = substr(s, ++i, 1);
			if (!length(c) || ord(c) > 127)
				return -1;
			if (match(c, ALNUM)) {
				if (dash || index('dDsSwW', c) < 0)
					return -1;
				before = null;
				continue;
			}
		}
		point = ord(c);
		if (dash && point < before)
			return -1;
		before = dash ? null : point;
		dash = false;
	}
	return -1;
}

/* What Go's regexp surely compiles; one it does not compile would stop the core. */
function goRegex(v) {
	let s = text(v), n = length(s);
	if (s == null || n > 1000 || index(s, '\n') >= 0)
		return null;
	/* atom: a repeat may follow; repeated: only a lazy ? may. Go limits the product of nested repeats to 1000:
	 * inner is that of the last atom, most those of the open groups. */
	let atom = false, repeated = false, inner = 1, most = [ 1 ];
	for (let i = 0; i < n; i++) {
		let c = substr(s, i, 1), last = length(most) - 1, hadAtom = atom, hadRepeat = repeated, hadInner = inner;
		atom = true;
		repeated = false;
		inner = 1;
		if (c == '\\') {
			let next = substr(s, ++i, 1);
			if (!length(next) || ord(next) > 127 || (match(next, ALNUM) && index('dDsSwWbBAzafnrtv', next) < 0))
				return null;
		}
		else if (c == '[') {
			i = classEnd(s, i + 1);
			if (i < 0)
				return null;
		}
		else if (c == '(') {
			atom = false;
			if (substr(s, i + 1, 3) == '?i)') {
				i += 3;
				continue;
			}
			if (substr(s, i + 1, 2) == '?:')
				i += 2;
			else if (substr(s, i + 1, 1) == '?')
				return null;
			push(most, 1);
		}
		else if (c == ')') {
			if (last < 1)
				return null;
			inner = pop(most);
			most[last - 1] = max(most[last - 1], inner);
		}
		else if (c == '|') {
			atom = false;
		}
		else if (index('*+?', c) >= 0) {
			if (hadRepeat ? c != '?' : !hadAtom)
				return null;
			repeated = !hadRepeat;
			atom = false;
		}
		else if (c == '{') {
			let m = match(substr(s, i), REPEAT);
			if (!m)
				continue;
			let from = int(m[1]), to = length(m[3]) ? int(m[3]) : from;
			if (!hadAtom || length(m[0]) > 12 || from > to || max(to, 1) * hadInner > 1000)
				return null;
			most[last] = max(most[last], max(to, 1) * hadInner);
			i += length(m[0]) - 1;
			repeated = true;
			atom = false;
		}
	}
	return length(most) == 1 ? s : null;
}

/* ---- tables: core field -> [ option, reader ] ---- */

function fields(section, table) {
	let out = {};
	for (let field, spec in table) {
		let v = spec[1](section[spec[0]]);
		if (v != null)
			out[field] = v;
	}
	return out;
}

/* A table whose options are called as the core's fields. */
function sameNames(readers) {
	let out = {};
	for (let name, reader in readers)
		out[name] = [ name, reader ];
	return out;
}

/* Without nulls, empty texts, lists and objects. */
function compact(object) {
	let out = {};
	for (let name, v in object)
		if (v != null && !(type(v) in [ 'string', 'array', 'object' ] && !length(v)))
			out[name] = v;
	return out;
}

export {
	text, items, strings, first, flag, whole, integer, count, port, oneOf, strategy, tlsVersion, seconds, duration,
	base64Text, ip, prefix, cidr, host, iface, urlPath, httpUrl, filePath, headers, portRange, goRegex,
	fields, sameNames, compact
};
