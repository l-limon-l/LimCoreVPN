#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2022-2025 ImmortalWrt.org
 */

'use strict';

import { access, lsdir, lstat, popen, readfile, readlink, stat } from 'fs';

function shellquote(s) {
	return `'${replace(s, "'", "'\\''")}'`;
}

/* Optional GitHub mirror (set by a provisioning tool or the user as
 * uci limcore.config.github_mirror). Used ONLY as a FALLBACK: every fetch tries
 * GitHub first and only swaps to the mirror if GitHub fails — so a healthy GitHub is
 * never bypassed, but a blocked/failed one still gets the file via the mirror. */
function gh_mirror_base() {
	let base = null;
	const fd = popen('uci -q get limcore.config.github_mirror 2>/dev/null');
	if (fd) { base = trim(fd.read('all')); fd.close(); }
	return (base && length(base)) ? replace(base, /\/+$/, '') : null;
}

function gh_mirror_of(url, base) {
	const m = match(url, /^https:\/\/github\.com(\/[^\/]+\/[^\/]+\/releases\/.+)$/);
	return m ? `${base}${m[1]}` : null;
}

function file_size(path) {
	const st = lstat(path);
	return (st && st.type === 'file') ? st.size : 0;
}

/* GitHub-first, mirror-FALLBACK download. Returns wget exit code (0 = success). */
function gh_fetch(url, dest, timeout_ms) {
	let rc = system(`wget -qO ${shellquote(dest)} --timeout=15 ${shellquote(url)} 2>/dev/null`, timeout_ms);
	if (rc !== 0) {
		const base = gh_mirror_base();
		const mu = base ? gh_mirror_of(url, base) : null;
		if (mu)
			rc = system(`wget -qO ${shellquote(dest)} --timeout=15 ${shellquote(mu)} 2>/dev/null`, timeout_ms);
	}
	return rc;
}

function detect_pkg_manager() {
	for (let p in ['/usr/bin/apk', '/sbin/apk', '/usr/sbin/apk'])
		if (access(p)) return 'apk';
	for (let p in ['/bin/opkg', '/usr/bin/opkg'])
		if (access(p)) return 'opkg';
	return null;
}

function detect_arch() {
	const os_rel = readfile('/etc/os-release') || '';
	const m = match(os_rel, /OPENWRT_ARCH="([^"]+)"/) ||
	          match(os_rel, /OPENWRT_ARCH=([^\n]+)/);
	return m ? trim(m[1]) : '';
}

function free_kb(path) {
	const fd = popen(`df -k ${path} 2>/dev/null | awk 'NR==2{print $4}'`);
	if (!fd) return 0;
	const v = int(trim(fd.read('all'))); fd.close();
	return v || 0;
}

function free_ram_kb() {
	const m = match(readfile('/proc/meminfo') || '', /MemAvailable:\s+([0-9]+)/);
	return m ? int(m[1]) : 0;
}

/* Does the overlay filesystem transparently compress? jffs2/ubifs do, ext4/f2fs do not.
 * This decides how much flash the binary actually occupies. Measured on ubifs: 81.4 MB of
 * logical content occupied 36.8 MB of blocks, a ratio of 2.21.
 *
 * Measure this with df, never du: du reports apparent size on a compressing filesystem, so
 * comparing du against du yields a ratio of 1.0 and makes compression look absent. */
function overlay_compresses() {
	const fd = popen("mount 2>/dev/null | awk '$3==\"/overlay\"{print $5; exit}'");
	let t = '';
	if (fd) { t = trim(fd.read('all')); fd.close(); }
	return (t in ['jffs2', 'ubifs']);
}

/* PIDs of live processes still running the core binary. The kernel keeps an executable's
 * inode alive for as long as a process runs it, so a core started from a since-deleted
 * binary keeps occupying flash while /usr/bin/sing-box no longer exists — the reason a
 * removal done on a running core frees nothing at all. */
function core_pids() {
	let pids = [];
	for (let ent in (lsdir('/proc') || [])) {
		if (!match(ent, /^[0-9]+$/)) continue;
		const link = readlink(`/proc/${ent}/exe`);
		if (link && match(link, /\/sing-box( \(deleted\))?$/))
			push(pids, ent);
	}
	return pids;
}

/* Raw KB of core binary that is held open by a running process but already unlinked, i.e.
 * flash that a plain `df` counts as used and that stopping the core would hand back. The
 * largest such inode, not their sum: every process of one core shares a single inode. */
function held_core_kb() {
	let held = 0;
	for (let pid in core_pids()) {
		const link = readlink(`/proc/${pid}/exe`);
		if (!link || !match(link, /\(deleted\)$/)) continue;
		/* stat() on /proc/PID/exe follows the magic link through to the deleted inode. */
		const st = stat(`/proc/${pid}/exe`);
		if (st && st.size > held) held = st.size;
	}
	return int(held / 1024);
}

/* Stop the core so the flash its binary occupies is actually released. procd's stop is the
 * normal path; anything left running outside it (a hand-started core, a stuck instance)
 * still pins the inode, so those get signalled directly. */
function stop_core() {
	if (!length(core_pids())) return;
	system('/etc/init.d/limcore stop >/dev/null 2>&1', 60000);
	let left = core_pids();
	if (!length(left)) return;
	system(`kill ${join(' ', left)} >/dev/null 2>&1; sleep 2`, 15000);
	left = core_pids();
	if (length(left))
		system(`kill -9 ${join(' ', left)} >/dev/null 2>&1; sleep 1`, 15000);
}

/* Footprint thresholds (KB). The Go binary is ~72 MB raw → ~72 MB on ext4/f2fs, and ~33 MB
 * on a compressing overlay at the measured 2.21 ratio.
 *
 * Note that ubifs reports free space pessimistically right after heavy writes, before its
 * garbage collector settles: the same device read 22 MB free immediately after a core
 * install and 54 MB free once quiescent. A check running in that window can refuse an
 * install that would in fact have fit. Retrying later is the workaround. */
const FULL_OVERLAY_RAW_KB  = 81920;   /* ~80 MB free on an uncompressed overlay */
const FULL_OVERLAY_COMP_KB = 32768;   /* ~32 MB on a compressing overlay */
const OVERLAY_COMPRESS_RATIO = 2.21;  /* measured on ubifs, see overlay_compresses() */

/* Flash that stopping the core would give back, in the units df reports for this overlay. */
function reclaimable_kb() {
	const raw = held_core_kb();
	if (!raw) return 0;
	return overlay_compresses() ? int(raw / OVERLAY_COMPRESS_RATIO) : raw;
}

const CORE_BINARY = '/usr/bin/sing-box';

/* Flash the installed full core occupies (in df's units), which switching to the lite one
 * frees before the lite one is written. */
function installed_full_kb() {
	const st = lstat(CORE_BINARY);
	if (!st || st.type !== 'file') return 0;
	const kb = int(st.size / 1024);
	return overlay_compresses() ? int(kb / OVERLAY_COMPRESS_RATIO) : kb;
}
/* shtorm-7/sing-box-extended's own OpenWrt packages (it carries AmneziaWG 3.1's
 * random_trailers / disable_cookies and the wireguard-go handshake fix since 2.7.3).
 * The release API gives every asset's size and sha256 digest. */
const RELEASE_API = 'https://api.github.com/repos/shtorm-7/sing-box-extended/releases/latest';

function github_api(url) {
	const fd = popen('wget -qO- --timeout=10 ' + shellquote(url) + ' 2>/dev/null');
	if (!fd) return { error: 'wget failed' };
	const raw = trim(fd.read('all')); fd.close();
	if (!length(raw)) return { error: 'no response from GitHub API' };
	let data;
	try { data = json(raw); } catch(e) { data = null; }
	return data ? { data } : { error: 'invalid JSON from GitHub API' };
}

/* The latest release, retried once: api.github.com is on the blocked-domain list and its
 * request through the proxy now and then misses the deadline. */
function latest_release() {
	let api;
	for (let attempt = 0; attempt < 2; attempt++) {
		api = github_api(RELEASE_API);
		if (api.data?.tag_name) return api;
	}
	return api.error ? api : { error: 'could not read the latest release from GitHub' };
}

function core_version_out() {
	if (!access(CORE_BINARY)) return '';
	const fd = popen(CORE_BINARY + ' version 2>/dev/null');
	if (!fd) return '';
	const out = fd.read('all') || ''; fd.close();
	return out;
}

function core_version() {
	const m = match(core_version_out(), /version v?(\S+)/);
	return m ? m[1] : null;
}

/* The lite core: the same shtorm-7/sing-box-extended source and version, built by LimCore with
 * only what a router needs (QUIC, WireGuard/AmneziaWG, uTLS, gVisor, Clash API, DHCP) - half
 * the full binary, and from limcore.org rather than GitHub. Its version ends in "-lite". It is
 * a plain gzipped binary per Go architecture, not a package: one file serves every OpenWrt
 * target of that architecture. tools/core-lite/build.sh makes and publishes it. */
const LITE_SITE = 'https://limcore.org/updates/core';
const LITE_FLASH_RAW_KB  = 55296;   /* ~50 MB binary on ext4/f2fs */
const LITE_FLASH_COMP_KB = 24576;   /* ~23 MB on ubifs/jffs2, measured */
const LITE_TMP = '/tmp/sing-box-lite.gz';

function is_lite_version(v) {
	return !!match(v || '', /-lite$/);
}

/* OpenWrt package architecture -> the lite build that runs on it, or null. */
function lite_arch(arch) {
	if (match(arch, /^aarch64_/)) return 'arm64';
	if (match(arch, /^arm_/))
		/* Cortex-A and anything with VFPv3+/NEON is ARMv7; the rest (ARM926, XScale,
		 * ARM1176) get the ARMv5 build, which runs on every ARM. */
		return match(arch, /cortex-a|neon|vfpv3|vfpv4/) ? 'armv7' : 'armv5';
	if (match(arch, /^mipsel_/)) return 'mipsle';
	if (match(arch, /^mips_/)) return 'mips';
	if (arch === 'x86_64') return 'amd64';
	if (match(arch, /^i386_/)) return '386';
	if (match(arch, /^riscv64_/)) return 'riscv64';
	return null;
}

function lite_manifest() {
	for (let attempt = 0; attempt < 2; attempt++) {
		const fd = popen('wget -qO- --timeout=15 ' + shellquote(LITE_SITE + '/update.json') + ' 2>/dev/null');
		if (!fd) continue;
		const raw = trim(fd.read('all') || ''); fd.close();
		let d;
		try { d = json(raw); } catch (e) { d = null; }
		if (d?.version) return { data: d };
	}
	return { error: 'could not read the lite core list from limcore.org' };
}

/* Which core an install means: the argument, else the router's choice (uci core_variant),
 * else the one installed now, else the full one. */
function wanted_variant(arg) {
	if (arg === 'lite' || arg === 'full') return arg;
	const fd = popen('uci -q get limcore.config.core_variant 2>/dev/null');
	let v = '';
	if (fd) { v = trim(fd.read('all') || ''); fd.close(); }
	if (v === 'lite' || v === 'full') return v;
	return is_lite_version(core_version()) ? 'lite' : 'full';
}

function remember_variant(v) {
	system(`uci -q set limcore.config.core_variant=${v} && uci -q commit limcore`);
}

const action = ARGV[0];
let result;

if (action === 'info') {
	const pkg_manager = detect_pkg_manager();
	const arch = detect_arch();

	const tmp_free_kb = free_kb('/tmp');
	let overlay_free_kb = free_kb('/overlay');
	if (!overlay_free_kb) overlay_free_kb = free_kb('/');
	const ram_free_kb = free_ram_kb();

	const singbox_installed = !!access(CORE_BINARY);
	let singbox_version = null;
	let singbox_extended = false;
	if (singbox_installed) {
		const out = core_version_out();
		const m = match(out, /version v?(\S+)/);
		if (m) singbox_version = m[1];
		singbox_extended = !!match(out, /amneziawg|with_amnezia/);
	}
	const mt = match(readfile('/proc/meminfo') || '', /MemTotal:\s+([0-9]+)/);

	result = {
		pkg_manager, arch, tmp_free_kb, overlay_free_kb, ram_free_kb,
		ram_total_kb: mt ? int(mt[1]) : 0,
		/* What each core needs in df's units here, counting what replacing the installed
		 * one gives back: the installer recommends the lite core when the full one won't fit. */
		full_need_kb: overlay_compresses() ? FULL_OVERLAY_COMP_KB : FULL_OVERLAY_RAW_KB,
		lite_need_kb: overlay_compresses() ? LITE_FLASH_COMP_KB : LITE_FLASH_RAW_KB,
		core_kb: installed_full_kb() + reclaimable_kb(),
		/* Whether a lite build exists for this router, and which core it is set to use. */
		lite_arch: lite_arch(arch),
		variant: wanted_variant(),
		singbox: {
			installed: singbox_installed, version: singbox_version, extended: singbox_extended,
			variant: singbox_installed ? (is_lite_version(singbox_version) ? 'lite' : 'full') : null
		}
	};

} else if (action === 'check_remote') {
	if (wanted_variant(ARGV[1]) === 'lite') {
		const m = lite_manifest();
		result = m.error ? { error: m.error } : { tag: 'v' + m.data.version, version: m.data.version, variant: 'lite' };
	} else {
		const api = latest_release();
		result = api.error ? { error: api.error } : { tag: api.data.tag_name, version: replace(api.data.tag_name, /^v/, ''), variant: 'full' };
	}

} else if (action === 'prepare_install' && wanted_variant(ARGV[1]) === 'lite') {
	const pkg_manager = detect_pkg_manager();
	const arch = detect_arch();
	const la = lite_arch(arch);
	if (!pkg_manager) {
		result = { error: 'no supported package manager found (apk or opkg)' };
	} else if (!la) {
		result = { error: `there is no lite core for ${arch || 'this architecture'}, use the full one` };
	} else {
		let overlay_free_kb = free_kb('/overlay');
		if (!overlay_free_kb) overlay_free_kb = free_kb('/');
		const need = overlay_compresses() ? LITE_FLASH_COMP_KB : LITE_FLASH_RAW_KB;
		const reclaim_kb = reclaimable_kb();
		const tmp_kb = free_kb('/tmp');
		const m = lite_manifest();
		const f = m.data?.files?.[la];
		if (tmp_kb < 20480) {
			result = { error: `not enough /tmp space: ${tmp_kb} KB free, need 20 MB` };
		} else if (m.error) {
			result = { error: m.error };
		} else if (!f?.file || !match(f.sha256 || '', /^[0-9a-f]{64}$/)) {
			result = { error: `no lite core for ${la} in the list on limcore.org` };
		} else if (overlay_free_kb + reclaim_kb + (installed_full_kb() || 0) < need) {
			result = { error: `Not enough overlay space: ${overlay_free_kb} KB free, the lite core needs ~${need} KB.` };
		} else {
			result = {
				pkg_manager, arch, variant: 'lite',
				dl_url: LITE_SITE + '/' + f.file,
				dl_size: int(f.size) || 0,
				sha256: f.sha256,
				version: m.data.version,
				/* install_pkg tells the lite core by this name */
				tmp_path: LITE_TMP
			};
		}
	}

} else if (action === 'prepare_install') {
	const pkg_manager = detect_pkg_manager();
	if (!pkg_manager) {
		result = { error: 'no supported package manager found (apk or opkg)' };
	} else {
		const arch = detect_arch();
		if (!arch || !match(arch, /^[a-zA-Z0-9_-]+$/)) {
			result = { error: 'could not detect device architecture' };
		} else {
			const tmp_free_kb = free_kb('/tmp');
			if (tmp_free_kb < 30720) {
				result = { error: `not enough /tmp space: ${tmp_free_kb} KB free, need 30 MB` };
			} else {
				let overlay_free_kb = free_kb('/overlay');
				if (!overlay_free_kb) overlay_free_kb = free_kb('/');
				const ext = pkg_manager === 'apk' ? '.apk' : '.ipk';
				const need = overlay_compresses() ? FULL_OVERLAY_COMP_KB : FULL_OVERLAY_RAW_KB;

				/* A core that is still running holds its own binary open, so df counts
				 * that flash as used even once the package is gone. install_pkg stops the
				 * core and gets it back, so count it as available here — refusing on it is
				 * what left a removed-but-still-running core impossible to reinstall. */
				const reclaim_kb = reclaimable_kb();

				/* An install that runs out of overlay mid-extraction leaves a registered
				 * package with a truncated/absent binary, so refuse up front. */
				if (overlay_free_kb + reclaim_kb < need) {
					const held = reclaim_kb ? ` (${reclaim_kb} KB more will be freed by stopping the running core)` : '';
					result = { error: `Not enough overlay space: ${overlay_free_kb} KB free${held}, sing-box-extended needs ~${need} KB.` };
				} else {
					const api = latest_release();
					/* The exact arch: a substring match took arm_cortex-a7_neon-vfpv4's
					 * package for arm_cortex-a7. */
					const suffix = `_openwrt_${arch}${ext}`;
					let f = null;
					for (let a in (api.data?.assets || []))
						if (substr(a?.name || '', -length(suffix)) === suffix) { f = a; break; }
					if (api.error) {
						result = { error: api.error };
					} else if (!f?.browser_download_url) {
						result = { error: `no package found for arch ${arch} in the latest release` };
					} else {
						const digest = match(f.digest || '', /^sha256:([0-9a-f]{64})$/);
						result = {
							pkg_manager, arch, variant: 'full',
							dl_url: f.browser_download_url,
							/* expected byte count and hash — download_pkg verifies both, so a
							 * truncated or altered transfer can never reach apk/opkg */
							dl_size: int(f.size) || 0,
							sha256: digest ? digest[1] : '',
							version: replace(api.data.tag_name, /^v/, ''),
							tmp_path: `/tmp/sing-box-extended${ext}`
						};
					}
				}
			}
		}
	}

} else if (action === 'download_pkg') {
	/* (url, tmp_path [, expected_size]). A truncated download is the classic silent
	 * failure here: wget can exit 0 on a short read, apk then registers the package but
	 * never extracts the 75 MB binary, and the UI reports "installed / not found". */
	const url      = ARGV[1];
	const tmp_path = ARGV[2];
	const expected = int(ARGV[3]) || 0;
	const want_sha = ARGV[4] || '';

	if (!url || !tmp_path) {
		result = { result: false, error: 'missing arguments' };
	} else {
		system(`rm -f ${shellquote(tmp_path)}`);
		const exit_code = gh_fetch(url, tmp_path, 300000);
		const got = file_size(tmp_path);

		if (exit_code !== 0) {
			system(`rm -f ${shellquote(tmp_path)}`);
			result = { result: false, error: 'download failed (network error or GitHub unreachable)' };
		} else if (!got) {
			system(`rm -f ${shellquote(tmp_path)}`);
			result = { result: false, error: 'download produced an empty file' };
		} else if (expected && got !== expected) {
			system(`rm -f ${shellquote(tmp_path)}`);
			result = { result: false, error: `download is incomplete: got ${got} of ${expected} bytes — retry (a mirror via GH_MIRROR may help)` };
		} else if (want_sha && !match(want_sha, /^[0-9a-f]{64}$/)) {
			system(`rm -f ${shellquote(tmp_path)}`);
			result = { result: false, error: 'invalid sha256 argument' };
		} else {
			let sha = '';
			if (want_sha) {
				const fd = popen(`sha256sum ${shellquote(tmp_path)} 2>/dev/null`);
				if (fd) { sha = split(trim(fd.read('all')), ' ')[0]; fd.close(); }
			}
			if (want_sha && sha !== want_sha) {
				system(`rm -f ${shellquote(tmp_path)}`);
				result = { result: false, error: 'download does not match the sha256 of the release' };
			} else {
				result = { result: true, size: got };
			}
		}
	}

} else if (action === 'install_pkg') {
	/* The overview's update card would show the core as it was for up to 15 minutes. */
	system('rm -f /tmp/limcore-update-check.json');
	/* (tmp_path, pkg_manager) */
	const tmp_path    = ARGV[1];
	const pkg_manager = ARGV[2];

	if (!tmp_path || !pkg_manager) {
		result = { result: false, error: 'invalid arguments' };
	} else if (!access(tmp_path)) {
		result = { result: false, error: 'package file not found — download it first' };
	} else if (tmp_path === LITE_TMP) {
		/* The lite core is a bare binary. The core is stopped and the full package removed
		 * first, so the old binary's flash is really free before the new one is written (a
		 * small overlay holds one core, not two). It is unpacked beside the target, checked
		 * to run, and only then moved into place. */
		const was_running = length(core_pids()) > 0;
		stop_core();
		const NEW = CORE_BINARY + '.new';
		const had_full = !is_lite_version(core_version()) && access(CORE_BINARY);
		if (had_full) {
			if (pkg_manager === 'apk')
				system('apk del sing-box-extended >/dev/null 2>&1', 60000);
			else
				system('opkg remove sing-box-extended >/dev/null 2>&1', 60000);
		}
		/* An older lite core, or what a removal left behind. */
		system(`rm -f ${CORE_BINARY}`);
		let rc = system(`gunzip -c ${shellquote(tmp_path)} > ${NEW} 2>/dev/null && chmod 0755 ${NEW}`, 180000);
		system(`rm -f ${shellquote(tmp_path)}`);
		let out = '';
		if (rc === 0) {
			const fd = popen(`${NEW} version 2>/dev/null`);
			if (fd) { out = fd.read('all') || ''; fd.close(); }
		}
		if (rc !== 0 || !match(out, /version [^ \n]+-lite/)) {
			system(`rm -f ${NEW}`);
			result = { result: false, error: 'the lite core did not unpack or does not run on this router' +
				(had_full ? ' (the full core was removed: install it again)' : '') };
		} else if (system(`mv -f ${NEW} ${CORE_BINARY}`) !== 0) {
			system(`rm -f ${NEW}`);
			result = { result: false, error: 'could not put the lite core in place' };
		} else {
			remember_variant('lite');
			result = { result: true, version: core_version(), variant: 'lite' };
		}
		if (was_running && access(CORE_BINARY))
			system('/etc/init.d/limcore start >/dev/null 2>&1', 60000);
	} else {
		/* Keep the manager's own diagnostics: silencing them is what turned a failed
		 * extraction into a reported success. */
		const log = '/tmp/limcore-core-install.log';
		const cmd = (pkg_manager === 'apk')
			/* sing-box-extended ships unsigned — allow-untrusted is unavoidable */
			? `apk add --allow-untrusted ${shellquote(tmp_path)}`
			: `opkg install --force-reinstall ${shellquote(tmp_path)}`;

		/* Stop the core first. Its binary is what the package replaces, and a running
		 * process pins the old copy in flash until it exits — so installing over a live
		 * core needs room for both copies at once, and on a small overlay that is exactly
		 * the "not enough space" the user is trying to escape. The package is already in
		 * /tmp by now, so nothing here needs the tunnel to be up. */
		const was_running = length(core_pids()) > 0;
		stop_core();
		/* A lite core is a file no package owns: opkg refuses to overwrite it, so it goes. */
		if (is_lite_version(core_version()))
			system(`rm -f ${CORE_BINARY}`);

		const exit_code = system(`{ ${cmd}; } >${log} 2>&1; RC=$?; rm -f ${shellquote(tmp_path)}; exit $RC`, 300000);

		/* Bring the tunnel back up on the freshly installed binary. */
		if (was_running)
			system('/etc/init.d/limcore start >/dev/null 2>&1', 60000);

		let out = trim(readfile(log) || '');
		/* Trim to the tail: apk lists every package it touched, and only the end matters. */
		if (length(out) > 600)
			out = '…' + substr(out, length(out) - 600);

		if (exit_code !== 0) {
			result = { result: false, error: length(out) ? out : 'package installation failed' };
		} else if (!access(CORE_BINARY)) {
			/* Registered but not extracted — the exact state a truncated package leaves
			 * behind. Roll the registration back so a retry actually reinstalls instead of
			 * hitting apk's "already installed" no-op. */
			if (pkg_manager === 'apk')
				system('apk del sing-box-extended >/dev/null 2>&1', 60000);
			else
				system('opkg remove sing-box-extended >/dev/null 2>&1', 60000);
			result = { result: false, error: `installation reported success but ${CORE_BINARY} is missing (package was rolled back — retry the download)` };
		} else {
			remember_variant('full');
			result = { result: true, version: core_version(), variant: 'full' };
		}
	}

} else if (action === 'install_kmods') {
	const pkg_manager = ARGV[1] || detect_pkg_manager();
	let exit_code = 1;
	/* No --no-cache: it forces apk to refetch the package index over the network
	 * (slow / >60s on poor uplinks, and the index is usually already cached from the
	 * app install). The kmods are tiny and resolve from the local index in seconds. */
	if (pkg_manager === 'apk')
		exit_code = system('apk add kmod-nft-tproxy kmod-tun >/dev/null 2>&1', 120000);
	else if (pkg_manager === 'opkg')
		exit_code = system('opkg install kmod-nft-tproxy kmod-tun >/dev/null 2>&1', 60000);
	result = (exit_code === 0)
		? { result: true }
		: { result: false, error: `kmod install failed (pkg_manager=${pkg_manager || 'none'})` };

} else if (action === 'remove') {
	/* The overview's update card would show the core as it was for up to 15 minutes. */
	system('rm -f /tmp/limcore-update-check.json');
	const pkg_manager = detect_pkg_manager();
	if (!pkg_manager) {
		result = { result: false, error: 'no supported package manager found' };
	} else {
		/* Stop the core before unregistering the package. Removing it under a running core
		 * unlinks the files but frees no flash: the kernel keeps the binary's inode alive
		 * for as long as the process runs it, so the UI reports the core as gone while
		 * ~73 MB stays occupied and the next install refuses for lack of space. */
		const lite = is_lite_version(core_version());
		stop_core();

		const exit_code = lite
			? system(`rm -f ${CORE_BINARY}`)
			: (pkg_manager === 'apk'
				? system('apk del sing-box-extended >/dev/null 2>&1', 60000)
				: system('opkg remove sing-box-extended >/dev/null 2>&1', 60000));
		result = { result: (exit_code === 0) };
	}

} else {
	result = { error: `unknown action: ${action}` };
}

printf('%s\n', result);
