#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * The update card's check (rpcd check_all_updates), run in the background.
 *
 * It used to run inside the RPC call. rpcd answers one call at a time, and a check that
 * waited on GitHub - which can take 20 s and more when api.github.com answers 504 through
 * the proxy - held every other LuCI request until it was done: opening any page after the
 * overview hung. Now the call starts this script and answers from the cache at once; the
 * page asks again until the new result is there.
 *
 * Writes /tmp/limcore-update-check.json and removes the running marker when done.
 */

'use strict';

import { access, lstat, popen, readfile, rename, unlink, writefile } from 'fs';

const CACHE = '/tmp/limcore-update-check.json';
const RUNNING = '/tmp/limcore-update-check.running';
const WRT_SITE = 'https://limcore.org/updates/openwrt';
const ADDONS_SITE = 'https://limcore.org/updates/addons';
const CORE_VERSION_CACHE = '/tmp/limcore-core-version.json';

function shellquote(s) {
	return `'${replace(s, "'", "'\\''")}'`;
}

function fetch_json(url) {
	const fd = popen(`wget -qO- --timeout=12 ${shellquote(url)} 2>/dev/null`);
	if (!fd)
		return null;
	const raw = trim(fd.read('all') || '');
	fd.close();
	if (!length(raw))
		return null;
	try { return json(raw); } catch (e) { return null; }
}

/* Retried once: one missed request is not a verdict. */
function fetch_json_retry(url) {
	for (let attempt = 0; attempt < 2; attempt++) {
		const d = fetch_json(url);
		if (d != null)
			return d;
	}
	return null;
}

function wrt_latest_version() {
	return fetch_json_retry(WRT_SITE + '/update.json')?.version || null;
}

/* api.github.com is itself on the blocked-domain list, so this goes through the proxy. */
function latest_tag(repo) {
	const d = fetch_json_retry(`https://api.github.com/repos/${repo}/releases/latest`);
	return d?.tag_name ? replace(d.tag_name, /^v/, '') : null;
}

/* Packages installed from ADDONS_SITE: versions.json names the version each folder holds,
 * which is what an install would get. Read once for both packages. */
let addon_versions;
function copy_tag(pkg) {
	if (addon_versions == null)
		addon_versions = fetch_json_retry(ADDONS_SITE + '/versions.json');
	const v = (type(addon_versions) == 'object') ? addon_versions[pkg] : null;
	return v ? replace(v, /^v/, '') : null;
}

/* No regex on purpose (ucode's regexp and \S, see the rpcd script):
 *   apk : "luci-app-limcore-2026.08.10-r26 noarch {...} [installed]"
 *   opkg: "luci-app-limcore - 2026.08.10-r26" */
function pkg_version(name) {
	let fd = popen(`apk list -I ${name} 2>/dev/null | head -1`);
	if (fd) {
		const first = split(trim(fd.read('all')), ' ')[0] || '';
		fd.close();
		if (substr(first, 0, length(name) + 1) === name + '-')
			return substr(first, length(name) + 1);
	}
	fd = popen(`opkg list-installed ${name} 2>/dev/null | head -1`);
	if (fd) {
		const parts = split(trim(fd.read('all')), ' ');
		fd.close();
		if (length(parts) >= 3 && parts[1] === '-')
			return parts[2];
	}
	return null;
}

/* The core's version, from the rpcd script's cache of `sing-box version` when it is for this
 * very file: reading the 100 MB binary back from flash is what made the pages slow. */
function core_version(path) {
	const st = lstat(path);
	if (!st)
		return null;
	const key = sprintf('%s %d %d', path, st.size, st.mtime);
	let out;
	try {
		const cached = json(readfile(CORE_VERSION_CACHE) || '');
		if (cached?.key === key)
			out = cached.out;
	} catch (e) {}
	if (!length(out)) {
		const fd = popen(`${shellquote(path)} version 2>/dev/null`);
		if (fd) { out = fd.read('all') || ''; fd.close(); }
		if (length(out))
			writefile(CORE_VERSION_CACHE, sprintf('%J', { key, out }));
	}
	const m = match(out || '', /version v?(\S+)/);
	return m ? m[1] : null;
}

let components = [ {
	name: 'LimCore App',
	installed: pkg_version('luci-app-limcore'),
	latest: wrt_latest_version()
} ];

if (access('/usr/bin/sing-box')) {
	const installed = core_version('/usr/bin/sing-box');
	/* The lite core (version "...-lite") is LimCore's own build on limcore.org. */
	const lite = !!match(installed || '', /-lite$/);
	push(components, {
		name: lite ? 'sing-box-extended (lite)' : 'sing-box-extended',
		installed,
		latest: lite ? (fetch_json_retry('https://limcore.org/updates/core/update.json')?.version || null)
			: latest_tag('shtorm-7/sing-box-extended')
	});
}

if (access('/usr/bin/ciadpi'))
	push(components, {
		name: 'ByeDPI',
		installed: pkg_version('byedpi'),
		latest: copy_tag('byedpi')
	});

if (access('/opt/zapret2/nfq2/nfqws2'))
	push(components, {
		name: 'Zapret 2',
		installed: pkg_version('zapret2'),
		latest: copy_tag('zapret2')
	});

let any = false, unknown = false;
for (let c in components) {
	/* Inequality, not ordering: these tags mix date stamps and semver. */
	c.update_available = (c.installed !== null && c.latest !== null && c.installed !== c.latest);
	if (c.update_available) any = true;
	if (c.latest === null) unknown = true;
}

const tmp = CACHE + '.tmp';
writefile(tmp, sprintf('%J', {
	components,
	update_available: any,
	incomplete: unknown,
	checked_at: time()
}));
rename(tmp, CACHE);
unlink(RUNNING);
