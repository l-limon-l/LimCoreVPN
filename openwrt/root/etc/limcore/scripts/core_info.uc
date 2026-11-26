/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * What the rpcd methods, the core management and the imports share: the core in use, its
 * version, installed packages, and small helpers.
 */
'use strict';

export const CORE_PATH = '/usr/bin/sing-box';
export const CORE_CONFIG = '/var/run/limcore/core.json';
const VERSION_CACHE = '/tmp/limcore-core-version.json';
const VERSION_LIMIT = 20000;

/* Whether ^ and $ stop at newlines differs between releases of ucode; a NUL ends the text for a regex. */
export function whole(s, pattern) {
	return type(s) == 'string' && index(s, '\n') < 0 && index(s, '\x00') < 0 && !!match(s, pattern);
};

export function startsWith(s, head) {
	return substr(s, 0, length(head)) == head;
};

export function endsWith(s, end) {
	return length(s) >= length(end) && substr(s, length(s) - length(end)) == end;
};

export function lines(s) {
	return split(join('\n', split(join('\n', split(s ?? '', '\r\n')), '\r')), '\n');
};

/* The entry of a fixed table that a caller's value names. */
export function named(table, key) {
	return (type(key) == 'string' && exists(table, key)) ? table[key] : null;
};

export function hasControls(s, allowed) {
	for (let c = 0; c <= 0x20; c++) {
		let byte = chr(c == 0x20 ? 0x7f : c);
		if (index(allowed ?? '', byte) < 0 && index(s, byte) >= 0)
			return true;
	}
	return false;
};

export function readJson(s) {
	try {
		return type(s) == 'string' ? json(s) : null;
	}
	catch (e) {
		return null;
	}
};

/* A method that never throws. `failed`: the fields an error comes with. */
export function guarded(call, failed) {
	return function(request) {
		try {
			let args = request?.args;
			return call(type(args) == 'object' ? args : {});
		}
		catch (e) {
			return { ...(failed ?? {}), error: 'internal error: ' + (e.message ?? e) };
		}
	};
};

export function isProgram(io, path) {
	return io.stat(path)?.type == 'file' && io.executable(path);
};

/* An absolute path without surprises, or null. */
export function absolutePath(path) {
	if (type(path) != 'string' || length(path) > 1024 || substr(path, 0, 1) != '/' || hasControls(path))
		return null;
	return ('..' in split(path, '/')) ? null : path;
};

export function activeCore(io) {
	if (isProgram(io, CORE_PATH))
		return { path: CORE_PATH, type: 'singbox', proc_name: 'sing-box' };
	let path = absolutePath(io.config('config', 'custom_core_path'));
	if (!path || !isProgram(io, path))
		return null;
	let parts = split(path, '/');
	return { path: path, type: 'singbox', proc_name: parts[length(parts) - 1], custom: true };
};

/* The 100 MB binary is slow to read back once it has dropped out of the page cache. */
export function coreVersion(io, path, timeout) {
	let st = io.stat(path);
	if (!st)
		return '';
	let key = sprintf('%s %d %d', path, st.size, st.mtime), cached = readJson(io.read(VERSION_CACHE, 65536));
	if (type(cached) == 'object' && cached.key === key && type(cached.out) == 'string' && length(cached.out))
		return cached.out;
	let answer = io.capture([ path, 'version' ], timeout ?? VERSION_LIMIT, { limit: 32768 });
	if (answer.code != 0 || !length(trim(answer.out)))
		return '';
	io.write(VERSION_CACHE, sprintf('%J', { key: key, out: answer.out }));
	return answer.out;
};

const VERSION_WORD = /version[ \t]+([^ \t\r\n]+)/;

export function versionFacts(out) {
	let found = match(out ?? '', VERSION_WORD), tags = [];
	for (let line in lines(out))
		if (startsWith(line, 'Tags:'))
			for (let tag in split(substr(line, 5), ','))
				if (length(trim(tag)))
					push(tags, trim(tag));
	return { version: found ? found[1] : null, tags: tags };
};

const MEMORY_LINE = /^([A-Za-z]+):[ ]+([0-9]+) kB/;

/* KiB by name */
export function memInfo(io) {
	let out = {};
	for (let line in lines(io.read('/proc/meminfo', 16384))) {
		let found = match(line, MEMORY_LINE);
		if (found)
			out[found[1]] = int(found[2], 10);
	}
	return out;
};

/* The environment the service gives the core: 2/5 of the memory, at least 64 MiB, or the user's number. */
export function memoryLimit(io) {
	let set = io.config('infra', 'core_memlimit');
	if (whole(set, /^[0-9]{1,6}$/))
		return int(set, 10) ? { GOMEMLIMIT: int(set, 10) + 'MiB' } : {};
	let total = memInfo(io).MemTotal;
	return total ? { GOMEMLIMIT: max(64, int(total * 2 / 5 / 1024)) + 'MiB' } : {};
};

/* ---- packages ---- */

const MANAGERS = {
	apk: [ '/usr/bin/apk', '/sbin/apk', '/usr/sbin/apk' ],
	opkg: [ '/bin/opkg', '/usr/bin/opkg' ]
};

export function packageManager(io) {
	for (let name, paths in MANAGERS)
		for (let path in paths)
			if (io.executable(path))
				return name;
	return null;
};

/* The installed version of a package, or null. */
export function packageVersion(io, manager, name, timeout) {
	if (manager == 'apk') {
		for (let line in lines(io.capture([ 'apk', 'list', '--installed', name ], timeout ?? 20000).out)) {
			let rest = startsWith(line, name + '-') ? substr(line, length(name) + 1) : '';
			if (whole(rest, /^[0-9]/))
				return split(rest, ' ')[0];
		}
		return null;
	}
	if (manager != 'opkg')
		return null;
	let version = null, installed = false;
	for (let line in lines(io.capture([ 'opkg', 'status', name ], timeout ?? 20000).out)) {
		if (startsWith(line, 'Version: '))
			version = trim(substr(line, 9));
		else if (startsWith(line, 'Status: '))
			installed = endsWith(trim(line), ' installed');
	}
	return installed ? version : null;
};
