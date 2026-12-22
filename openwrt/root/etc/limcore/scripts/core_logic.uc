/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * Installing, checking and removing the core; core_mgmt.uc is the script over it.
 */
'use strict';
import {
	CORE_PATH, coreVersion, endsWith, hasControls, isProgram, lines, memInfo, named, packageManager, packageVersion,
	readJson, startsWith, versionFacts, whole
} from '/etc/limcore/scripts/core_info.uc';

const RELEASE_API = 'https://api.github.com/repos/shtorm-7/sing-box-extended/releases/latest';
const LITE_BASE = 'https://limcore.org/updates/core/';
const DOWNLOAD_HOSTS = [
	'github.com', 'api.github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com', 'limcore.org'
];

const PACKAGES = { apk: '/tmp/sing-box-extended.apk', opkg: '/tmp/sing-box-extended.ipk' };
const LITE_FILE = '/tmp/sing-box-lite.gz';
const PACKAGE = 'sing-box-extended';
const FRESH = '/usr/bin/.sing-box.limcore-new';
const LOCK = '/tmp/limcore-core.lock';
const UPDATE_CARD = '/tmp/limcore-update-check.json';
const SERVICE = '/etc/init.d/limcore';

/* KiB */
const TMP_NEED = { full: 30720, lite: 20480 };
const FLASH_NEED = { full: 81920, lite: 55296 };
const FLASH_NEED_COMPRESSED = { full: 32768, lite: 24576 };
const COMPRESSION = 2.21;

const MANAGER_LIMIT = 300000;
const DOWNLOAD_LIMIT = 600000;

function failed(text) {
	return { result: false, error: text };
}

/* ---- the router ---- */

export function goArch(arch) {
	if (type(arch) != 'string')
		return null;
	if (startsWith(arch, 'arm_')) {
		for (let mark in [ 'cortex-a', 'neon', 'vfpv3', 'vfpv4' ])
			if (index(arch, mark) >= 0)
				return 'armv7';
		return 'armv5';
	}
	if (arch == 'x86_64')
		return 'amd64';
	for (let head, name in { aarch64_: 'arm64', mipsel_: 'mipsle', mips_: 'mips', i386_: '386', riscv64_: 'riscv64' })
		if (startsWith(arch, head))
			return name;
	return null;
};

function routerArch(io) {
	for (let line in lines(io.read('/etc/openwrt_release', 4096))) {
		let value = startsWith(line, 'DISTRIB_ARCH=') ? trim(substr(line, 13), "'\" ") : null;
		if (whole(value, /^[A-Za-z0-9_.+-]+$/))
			return value;
	}
	return null;
}

/* Free KiB: the column before the percentage, so that a wrapped line does no harm. */
function freeSpace(io, path) {
	let words = filter(split(join(' ', lines(io.capture([ 'df', '-k', path ], 5000, { quiet: true }).out)), ' '),
		(word) => length(word) > 0);
	for (let i = 1; i < length(words); i++)
		if (whole(words[i], /^[0-9]+%$/) && whole(words[i - 1], /^[0-9]+$/))
			return int(words[i - 1], 10);
	return 0;
}

function flash(io) {
	let types = {};
	for (let line in lines(io.read('/proc/mounts', 65536))) {
		let words = split(line, ' ');
		if (length(words) > 2)
			types[words[1]] = words[2];
	}
	let mount = exists(types, '/overlay') ? '/overlay' : '/';
	return { mount: mount, compresses: types[mount] in [ 'jffs2', 'ubifs' ] };
}

/* KiB that files of so many bytes take on the flash. */
function occupied(bytes, where) {
	return int(bytes / 1024 / (where.compresses ? COMPRESSION : 1));
}

/* Bytes of core files that are deleted but still run, each once. */
function heldBytes(io) {
	let sizes = {}, total = 0;
	for (let pid in io.list('/proc')) {
		if (!whole(pid, /^[0-9]+$/))
			continue;
		let exe = '/proc/' + pid + '/exe';
		if (!endsWith(io.readlink(exe) ?? '', CORE_PATH + ' (deleted)'))
			continue;
		let st = io.stat(exe);
		if (st)
			sizes[st.inode ?? pid] = st.size;
	}
	for (let inode, size in sizes)
		total += size;
	return total;
}

function installedCore(io) {
	if (!isProgram(io, CORE_PATH))
		return { installed: false, version: null, extended: false, variant: null };
	let facts = versionFacts(coreVersion(io, CORE_PATH));
	return {
		installed: true,
		version: facts.version,
		extended: index(join(',', facts.tags), 'amneziawg') >= 0,
		variant: endsWith(facts.version ?? '', '-lite') ? 'lite' : 'full'
	};
}

function survey(io) {
	let where = flash(io), core = installedCore(io), memory = memInfo(io);
	let installed = core.installed ? occupied(io.stat(CORE_PATH).size, where) : 0, held = occupied(heldBytes(io), where);
	return {
		pkg_manager: packageManager(io),
		arch: routerArch(io),
		core: core,
		need: where.compresses ? FLASH_NEED_COMPRESSED : FLASH_NEED,
		tmp: freeSpace(io, '/tmp'),
		overlay: freeSpace(io, where.mount),
		core_kb: installed + held,
		/* what there will be once the running core has gone */
		room: {
			full: held,
			lite: held + installed
		},
		ram_free: memory.MemAvailable ?? memory.MemFree ?? 0,
		ram_total: memory.MemTotal ?? 0
	};
}

function pickVariant(io, wanted, core) {
	if (wanted != null && wanted !== '')
		return (wanted in [ 'full', 'lite' ]) ? wanted : null;
	let set = io.config('config', 'core_variant');
	return (set in [ 'full', 'lite' ]) ? set : (core ?? installedCore(io)).variant ?? 'full';
}

function info(io) {
	let router = survey(io);
	return {
		pkg_manager: router.pkg_manager,
		arch: router.arch,
		tmp_free_kb: router.tmp,
		overlay_free_kb: router.overlay,
		ram_free_kb: router.ram_free,
		ram_total_kb: router.ram_total,
		full_need_kb: router.need.full,
		lite_need_kb: router.need.lite,
		core_kb: router.core_kb,
		lite_arch: goArch(router.arch),
		variant: pickVariant(io, null, router.core),
		singbox: router.core
	};
}

/* ---- releases ---- */

const PLAIN_URL = /^(https?):\/\/([A-Za-z0-9.-]+)(\/[A-Za-z0-9._~%!&()*+,;=:@\/?#-]*)?$/;

/* [ , scheme, host ] of a URL without a port, an account or anything a shell minds; or null. */
function plainUrl(url) {
	return (type(url) == 'string' && length(url) <= 2048 && !hasControls(url)) ? match(url, PLAIN_URL) : null;
}

/* The host of an https URL, or null. */
function urlHost(url) {
	let found = plainUrl(url);
	return found?.[1] == 'https' ? found[2] : null;
}

function fetchJson(io, url) {
	for (let attempt = 0; attempt < 2; attempt++) {
		let answer = io.capture([ 'wget', '-q', '-O', '-', '--timeout=8', '--user-agent=LimCore', url ], 12000,
			{ quiet: true, limit: 4194304 });
		let data = answer.code == 0 ? readJson(answer.out) : null;
		if (type(data) == 'object')
			return data;
	}
	return null;
}

function cleanVersion(v) {
	return whole(v, /^[A-Za-z0-9._+-]{1,80}$/) ? v : null;
}

/* { tag, version, release } or { error }. The full core's packages are mirrored on limcore.org
 * (update.json `full`); GitHub's own release stays the way out for a site that has no mirror yet. */
function latest(io, variant) {
	let data = fetchJson(io, LITE_BASE + 'update.json');
	if (variant == 'full' && type(data?.full) == 'object' && cleanVersion(data.full.tag)) {
		let tag = data.full.tag;
		return { tag: tag, version: startsWith(tag, 'v') ? substr(tag, 1) : tag, release: data.full };
	}
	if (variant == 'full')
		data = fetchJson(io, RELEASE_API);
	if (!data)
		return { error: (variant == 'lite' ? 'limcore.org' : 'GitHub') + ' does not answer' };
	let tag = cleanVersion(variant == 'lite' ? data.version : data.tag_name);
	if (!tag)
		return { error: 'the release has no version' };
	let version = startsWith(tag, 'v') ? substr(tag, 1) : tag;
	return { tag: variant == 'lite' ? 'v' + version : tag, version: version, release: data };
}

function checkRemote(io, wanted) {
	let variant = pickVariant(io, wanted);
	if (!variant)
		return { error: 'illegal variant' };
	let found = latest(io, variant);
	return found.error ? { error: found.error, variant: variant } : { tag: found.tag, version: found.version, variant: variant };
}

function checkedFile(url, size, sha256) {
	size = whole('' + size, /^[0-9]{1,9}$/) ? int('' + size, 10) : 0;
	if (size < 1 || !urlHost(url) || !whole(sha256, /^[0-9a-fA-F]{64}$/))
		return { error: 'the release does not say what its file must be' };
	return { dl_url: url, dl_size: size, sha256: lc(sha256) };
}

/* a/b/c.gz: nothing empty, no `.` or `..` */
function relativePath(path) {
	if (type(path) != 'string' || length(path) > 256)
		return false;
	for (let part in split(path, '/'))
		if (!whole(part, /^[A-Za-z0-9._-]+$/) || part == '.' || part == '..')
			return false;
	return true;
}

function fullFile(release, arch, ext) {
	if (type(release.files) == 'object') {
		let file = release.files[arch + '.' + ext];
		if (!relativePath(file?.file))
			return { error: 'the release has no package for ' + arch };
		return checkedFile(LITE_BASE + file.file, file.size, file.sha256);
	}
	for (let asset in (type(release.assets) == 'array' ? release.assets : []))
		if (type(asset?.name) == 'string' && endsWith(asset.name, '_openwrt_' + arch + '.' + ext)) {
			let digest = type(asset.digest) == 'string' ? asset.digest : '';
			return checkedFile(asset.browser_download_url, asset.size,
				startsWith(digest, 'sha256:') ? substr(digest, 7) : null);
		}
	return { error: 'the release has no package for ' + arch };
}

function liteFile(release, arch) {
	let file = type(release.files) == 'object' ? release.files[arch] : null;
	if (!relativePath(file?.file))
		return { error: 'there is no lite core for ' + arch };
	return checkedFile(LITE_BASE + file.file, file.size, file.sha256);
}

function spaceError(where, need, free) {
	return need > free ? sprintf('not enough space in %s: %d KiB needed, %d KiB free', where, need, free) : null;
}

function prepare(io, wanted) {
	let router = survey(io), variant = pickVariant(io, wanted, router.core);
	if (!variant)
		return { error: 'illegal variant' };
	if (!router.arch)
		return { error: 'the architecture of the router is unknown' };
	let lite = variant == 'lite', arch = lite ? goArch(router.arch) : router.arch;
	if (!arch)
		return { error: 'there is no lite core for ' + router.arch };
	if (!lite && !router.pkg_manager)
		return { error: 'no package manager (apk or opkg)' };
	let error = spaceError('/tmp', TMP_NEED[variant], router.tmp) ??
		spaceError('the flash', router.need[variant], router.overlay + router.room[variant]);
	if (error)
		return { error: error };

	let found = latest(io, variant);
	if (found.error)
		return { error: found.error };
	let file = lite ? liteFile(found.release, arch) : fullFile(found.release, arch, router.pkg_manager == 'apk' ? 'apk' : 'ipk');
	if (file.error && !lite && type(found.release.files) == 'object') {
		/* an architecture the mirror on limcore.org does not carry: GitHub's own release */
		let github = fetchJson(io, RELEASE_API);
		if (github)
			file = fullFile(github, arch, router.pkg_manager == 'apk' ? 'apk' : 'ipk');
	}
	if (file.error)
		return file;
	return {
		pkg_manager: router.pkg_manager,
		arch: router.arch,
		variant: variant,
		...file,
		version: found.version,
		tmp_path: lite ? LITE_FILE : PACKAGES[router.pkg_manager]
	};
}

/* ---- download ---- */

function knownFile(path) {
	return path === LITE_FILE || path === PACKAGES.apk || path === PACKAGES.opkg;
}

const GITHUB = 'https://github.com';
const RELEASE_PATH = /^\/[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+\/releases\//;

/* The mirror without slashes at the end, or null. Plain http will do: size and checksum are checked. */
function mirrorBase(io) {
	let base = io.config('config', 'github_mirror');
	return plainUrl(base) ? rtrim(base, '/') : null;
}

/* The path after `base` when it is a file of a GitHub release, the only thing a mirror is asked for; or null. */
function releasePath(url, base) {
	let path = (base && startsWith(url, base)) ? substr(url, length(base)) : null;
	return (whole(path, RELEASE_PATH) && !('..' in split(path, '/'))) ? path : null;
}

function download(io, url, path, size, sha256) {
	if (!knownFile(path))
		return failed('illegal file');
	let mirror = mirrorBase(io);
	if (!plainUrl(url) || !(urlHost(url) in DOWNLOAD_HOSTS || releasePath(url, mirror)))
		return failed('illegal address');
	if (!whole(size, /^[0-9]{1,9}$/) || int(size, 10) < 1 || !whole(sha256, /^[0-9a-fA-F]{64}$/))
		return failed('the size or the checksum is missing');
	size = int(size, 10);

	let sources = [ url ], file = releasePath(url, GITHUB), error = null;
	if (mirror && file)
		push(sources, mirror + file);
	for (let source in sources) {
		io.unlink(path);
		let code = io.run([ 'wget', '-q', '-O', path, '--timeout=30', '--user-agent=LimCore', source ], DOWNLOAD_LIMIT);
		let got = io.stat(path)?.size ?? 0;
		if (code != 0)
			error = 'the download failed';
		else if (!got)
			error = 'the downloaded file is empty';
		else if (got < size)
			error = sprintf('the downloaded file is short: %d of %d bytes', got, size);
		else {
			let sum = io.capture([ 'sha256sum', path ], 60000, { quiet: true, limit: 1024 });
			if (got == size && sum.code == 0 && startsWith(lc(sum.out), lc(sha256) + ' '))
				return { result: true, size: got };
			error = 'the downloaded file is not the released one (checksum)';
		}
		io.unlink(path);
	}
	return failed(error);
}

/* ---- installation ---- */

function pids(io) {
	let found = io.capture([ 'pidof', 'sing-box' ], 3000, { quiet: true, limit: 4096 });
	return found.code == 0 ? filter(split(trim(found.out), ' '), (pid) => whole(pid, /^[0-9]+$/)) : [];
}

function stopCore(io) {
	let ran = length(pids(io)) > 0;
	io.run([ SERVICE, 'stop' ], 30000);
	let left = pids(io);
	if (length(left)) {
		io.run([ 'kill', '-TERM', ...left ], 3000);
		for (let waited = 0; waited < 2000 && length(left); waited += 200) {
			io.sleep(200);
			left = pids(io);
		}
		if (length(left))
			io.run([ 'kill', '-KILL', ...left ], 3000);
	}
	return ran;
}

/* Whether the core came as a package. */
function registered(io, manager) {
	return manager != null && packageVersion(io, manager, PACKAGE) != null;
}

function removePackage(io, manager) {
	return io.capture([ manager, manager == 'apk' ? 'del' : 'remove', PACKAGE ], MANAGER_LIMIT);
}

/* What the package manager said, for the page. */
function tailOf(answer) {
	let text = trim(answer.out);
	text = length(text) > 600 ? substr(text, length(text) - 600) : text;
	return length(text) ? text : 'the package manager failed (code ' + answer.code + ')';
}

/* An error text, or null. */
function installPackage(io, path, manager) {
	if (!registered(io, manager) && installedCore(io).variant == 'lite')
		io.unlink(CORE_PATH);
	let answer = io.capture(manager == 'apk' ? [ 'apk', 'add', '--allow-untrusted', path ]
		: [ 'opkg', 'install', '--force-reinstall', path ], MANAGER_LIMIT);
	if (!isProgram(io, CORE_PATH)) {
		if (registered(io, manager))
			removePackage(io, manager);
		return tailOf(answer);
	}
	return answer.code == 0 ? null : tailOf(answer);
}

function unpackLite(io, path) {
	io.unlink(FRESH);
	if (io.run([ 'gunzip', '-c', path ], 120000, { out: FRESH }) != 0 || !io.chmod(FRESH, 0755)) {
		io.unlink(FRESH);
		return 'the core could not be unpacked: is there space on the flash?';
	}
	let answer = io.capture([ FRESH, 'version' ], 20000, { limit: 32768 });
	if (answer.code != 0 || !endsWith(versionFacts(answer.out).version ?? '', '-lite')) {
		io.unlink(FRESH);
		return 'the lite core does not run on this router';
	}
	if (!io.rename(FRESH, CORE_PATH)) {
		io.unlink(FRESH);
		return 'the core could not be put in place';
	}
	return null;
}

/* Only for Lite-to-Lite upgrades that cannot stage both binaries on flash.
 * Keep the verified rollback archive until the replacement passes its version check. */
function replaceLite(io, path) {
	let memory = memInfo(io);
	let error = spaceError('/tmp', TMP_NEED.lite, freeSpace(io, '/tmp')) ??
		spaceError('RAM', TMP_NEED.lite + 8192, memory.MemAvailable ?? memory.MemFree ?? 0);
	if (error)
		return error;
	let made = io.capture([ 'mktemp', '-d', '/tmp/limcore-lite.XXXXXX' ], 3000);
	let dir = trim(made.out ?? '');
	if (made.code != 0 || !whole(dir, /^\/tmp\/limcore-lite\.[a-zA-Z0-9]{6}$/))
		return 'cannot create a temporary backup directory';
	let backup = dir + '/previous.gz';
	try {
		if (io.run([ 'gzip', '-c', CORE_PATH ], 180000, { out: backup }) != 0 ||
		    io.run([ 'gunzip', '-t', backup ], 120000) != 0)
			error = 'cannot back up the installed lite core';
		else {
			io.unlink(CORE_PATH);
			error = io.lstat(CORE_PATH) ? 'cannot remove the installed lite core' : unpackLite(io, path);
		}
	}
	catch (e) {
		error = 'lite update failed: ' + (e.message ?? e);
	}
	if (error && !io.lstat(CORE_PATH)) {
		io.unlink(path);
		if (unpackLite(io, backup))
			return error + '; restore failed, backup kept at ' + backup;
		error += '; previous lite core restored';
	}
	io.unlink(backup);
	io.run([ 'rmdir', dir ], 3000);
	return error;
}

function installLite(io, path) {
	/* before the working core goes */
	if (io.run([ 'gunzip', '-t', path ], 60000) != 0)
		return 'the downloaded file is damaged';
	let manager = packageManager(io);
	if (registered(io, manager)) {
		let answer = removePackage(io, manager);
		if (registered(io, manager))
			return tailOf(answer);
	}
	else if (io.lstat(CORE_PATH)?.type == 'file' && installedCore(io).variant == 'lite') {
		let where = flash(io), free = freeSpace(io, where.mount);
		let need = where.compresses ? FLASH_NEED_COMPRESSED.lite : FLASH_NEED.lite;
		if (free < need) {
			let error = spaceError('the flash', need, free + occupied(io.stat(CORE_PATH).size, where));
			return error ?? replaceLite(io, path);
		}
	}
	return unpackLite(io, path);
}

function install(io, path, manager) {
	if (!knownFile(path))
		return failed('illegal file');
	let lite = path == LITE_FILE;
	if (lite ? !(manager in [ null, '', 'null', 'apk', 'opkg' ]) : named(PACKAGES, manager) !== path)
		return failed('illegal package manager');
	if (!lite && packageManager(io) != manager)
		return failed('this router has no ' + manager);
	let st = io.lstat(path);
	if (st?.type != 'file' || !st.size)
		return failed('the downloaded file is missing');

	let ran = stopCore(io), error;
	try {
		error = lite ? installLite(io, path) : installPackage(io, path, manager);
		if (!error && io.config('config', 'core_variant') != (lite ? 'lite' : 'full'))
			io.save({ config: { core_variant: lite ? 'lite' : 'full' } });
	}
	catch (e) {
		error = 'internal error: ' + (e.message ?? e);
	}
	io.unlink(UPDATE_CARD);
	io.unlink(path);
	if (ran && isProgram(io, CORE_PATH))
		io.run([ SERVICE, 'start' ], 60000);
	if (error)
		return failed(error);
	let core = installedCore(io);
	return { result: true, version: core.version, variant: lite ? 'lite' : 'full' };
}

function installModules(io, manager) {
	if (!named(PACKAGES, manager) || packageManager(io) != manager)
		return failed('illegal package manager');
	let answer = io.capture([ manager, manager == 'apk' ? 'add' : 'install', 'kmod-nft-tproxy', 'kmod-tun' ], MANAGER_LIMIT);
	return answer.code == 0 ? { result: true } : failed(tailOf(answer));
}

function remove(io) {
	stopCore(io);
	let manager = packageManager(io), answer = registered(io, manager) ? removePackage(io, manager) : null;
	io.unlink(UPDATE_CARD);
	if (answer && registered(io, manager))
		return failed(tailOf(answer));
	io.unlink(CORE_PATH);
	return io.stat(CORE_PATH) ? failed('the core could not be removed') : { result: true };
}

/* ---- actions ---- */

/* One at a time: two would share the file in /tmp and the package manager. */
function alone(io, work) {
	let release = io.lock(LOCK);
	if (!release)
		return failed('another installation is running');
	let reply;
	try {
		reply = work();
	}
	catch (e) {
		reply = failed('internal error: ' + (e.message ?? e));
	}
	release();
	return reply;
}

// Cron holds the same manager lock throughout download and installation.
export function autoCore(io, current, target) {
	return alone(io, () => {
		let core = installedCore(io);
		if (!current || !target || core.version != current)
			return failed('installed version changed');
		let plan = prepare(io, core.variant);
		if (plan.version != target || plan.variant != core.variant || !plan.sha256)
			return failed('no matching package');
		let got = download(io, plan.dl_url, plan.tmp_path, '' + plan.dl_size, plan.sha256);
		if (!got.result) return got;
		let result = install(io, plan.tmp_path, plan.pkg_manager);
		if (!result.result || result.version != target)
			return failed('installation not confirmed');
		return result;
	});
};

const ACTIONS = {
	info: (io) => info(io),
	check_remote: (io, args) => checkRemote(io, args[0]),
	prepare_install: (io, args) => prepare(io, args[0]),
	download_pkg: (io, args) => alone(io, () => download(io, args[0], args[1], args[2], args[3])),
	install_pkg: (io, args) => alone(io, () => install(io, args[0], args[1])),
	install_kmods: (io, args) => alone(io, () => installModules(io, args[0])),
	remove: (io) => alone(io, () => remove(io))
};

export function coreAction(io, name, args) {
	let action = named(ACTIONS, name);
	if (!action)
		return { error: 'unknown action' };
	try {
		return action(io, args ?? []);
	}
	catch (e) {
		return { error: 'internal error: ' + (e.message ?? e) };
	}
};
