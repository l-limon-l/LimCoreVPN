/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
'use strict';
import { autoCore, coreAction, goArch } from '/etc/limcore/scripts/core_logic.uc';
import { HOSTILE, check, fakeIo, finish, logged, ran, touched } from '/etc/limcore/scripts/testing.uc';

const FULL = 'sing-box version 1.13.2-extended-2.7.3\n\nTags: with_gvisor,with_amneziawg\n';
const LITE = 'sing-box version 1.13.2-extended-2.7.3-lite\n\nTags: with_gvisor\n';
const API = 'https://api.github.com/repos/shtorm-7/sing-box-extended/releases/latest';
const UPDATES = 'https://limcore.org/updates/core/update.json';
const RELEASES = 'https://github.com/shtorm-7/sing-box-extended/releases/download/v1.13.2-extended-2.7.3/';
const SUM = 'b7f1a0c3b7f1a0c3b7f1a0c3b7f1a0c3b7f1a0c3b7f1a0c3b7f1a0c3b7f1a0c3';
const NAME = 'sing-box-extended_1.13.2_openwrt_aarch64_cortex-a53';
const APK = '/tmp/sing-box-extended.apk', IPK = '/tmp/sing-box-extended.ipk', GZ = '/tmp/sing-box-lite.gz';

function asset(name, more) {
	return { name: name, size: 25000000, digest: 'sha256:' + SUM, browser_download_url: RELEASES + name, ...(more ?? {}) };
}
const RELEASE = {
	tag_name: 'v1.13.2-extended-2.7.3',
	assets: [ asset(NAME + '_neon.apk'), asset('other_' + NAME + '.txt'), asset(NAME + '.apk'), asset(NAME + '.ipk') ]
};
const UPDATE = { version: '1.13.2-extended-2.7.3-lite', files: { arm64: { file: 'lite/sing-box-lite-arm64.gz', size: 9000000, sha256: SUM } } };

/*
 * A router. with: apk/opkg manager, core ('full', 'lite'), registered (the package's name), fs, tmp and overlay (KiB),
 * wget (url to text or null), running, and what install/remove/unpacking do.
 */
function router(with) {
	let manager = with.manager ?? 'apk', arch = with.arch ?? 'aarch64_cortex-a53', state, io;
	let files = {
		'/etc/openwrt_release': "DISTRIB_ID='OpenWrt'\nDISTRIB_ARCH='" + arch + "'\n",
		'/proc/mounts': sprintf('rootfs / squashfs ro 0 0\n/dev/ubi0 /overlay %s rw 0 0\n', with.fs ?? 'ubifs'),
		'/proc/meminfo': 'MemTotal:        256000 kB\nMemFree: 1000 kB\nMemAvailable:    90000 kB\n',
		...(with.files ?? {})
	};
	if (manager != 'none')
		files[manager == 'apk' ? '/usr/bin/apk' : '/bin/opkg'] = { exec: true };
	if (with.core)
		files['/usr/bin/sing-box'] = { exec: true, size: 100 * 1048576, mtime: 5, out: with.core == 'lite' ? LITE : FULL };
	state = { registered: with.registered, running: with.running ?? false };
	io = fakeIo({
		files: files, config: with.config, locked: with.locked,
		run: function(argv, io) {
			let line = join(' ', argv), name = argv[0], put = io.files['/usr/bin/sing-box'];
			if (argv[1] == 'version')
				return { code: io.files[name]?.out ? 0 : 1, out: io.files[name]?.out ?? io.files[name]?.data ?? '' };
			if (name == 'df')
				return {
					code: 0,
					out: 'Filesystem 1K-blocks Used Available Use% Mounted on\n/dev/very-long-name\n  200000 1 ' +
						(argv[2] == '/tmp' ? with.tmp ?? 60000 : with.overlay ?? 90000) + ' 1% ' + argv[2] + '\n'
				};
			if (name == 'wget' && argv[3] == '-') {
				let text = with.wget ? with.wget(argv[length(argv) - 1]) : null;
				return text == null ? 1 : { code: 0, out: type(text) == 'string' ? text : sprintf('%J', text) };
			}
			if (name == 'wget') {
				let f = with.file(argv[length(argv) - 1]);
				if (f == null)
					return 1;
				io.files[argv[3]] = f;
				return 0;
			}
			if (name == 'sha256sum')
				return { code: 0, out: (io.files[argv[1]]?.sum ?? 'none') + '  ' + argv[1] + '\n' };
			if (name == 'pidof')
				return state.running ? { code: 0, out: '55 66\n' } : 1;
			if (line == '/etc/init.d/limcore stop') {
				state.running = with.stubborn ?? false;
				return 0;
			}
			if (line == '/etc/init.d/limcore start') {
				state.running = true;
				return 0;
			}
			if (name == 'kill') {
				if (argv[1] == '-KILL' || with.stubborn == 'term')
					state.running = false;
				return 0;
			}
			if (substr(line, 0, 20) == 'apk list --installed')
				return { code: 0, out: state.registered == argv[3] ? argv[3] + '-1.13.2-r1 arch {x} (y) [installed]\n' : '' };
			if (substr(line, 0, 11) == 'opkg status')
				return { code: 0, out: state.registered == argv[2] ? 'Package: x\nVersion: 1.13.2\nStatus: install user installed\n' : '' };
			if (argv[1] in [ 'del', 'remove' ]) {
				if (with.stuck)
					return { code: 1, out: 'needed by x' };
				state.registered = null;
				delete io.files['/usr/bin/sing-box'];
				return 0;
			}
			if (argv[1] in [ 'add', 'install' ]) {
				if (argv[length(argv) - 1] == 'kmod-tun')
					return with.kmods ?? 0;
				if (with.install)
					return with.install(state, io);
				state.registered = 'sing-box-extended';
				io.files['/usr/bin/sing-box'] = { exec: true, size: 100 * 1048576, mtime: 9, out: FULL };
				return 0;
			}
			if (name == 'mktemp')
				return { code: 0, out: '/tmp/limcore-lite.abc123' };
			if (name == 'gzip')
				return with.backupFail ? 1 : { code: 0, out: 'backup' };
			if (argv[2] == '/tmp/limcore-lite.abc123/previous.gz')
				return with.restoreFail && argv[1] == '-c' ? 1 : { code: 0, out: 'old' };
			if (line == 'gunzip -t ' + GZ)
				return with.damaged ? 1 : 0;
			if (line == 'gunzip -c ' + GZ)
				return with.nospace ? { code: 1, out: 'x' } : { code: 0, out: 'ELF' };
			return 127;
		}
	});
	/* what was unpacked prints a version */
	let chmod = io.chmod;
	io.chmod = function(path, mode) {
		if (io.files[path])
			io.files[path].out = io.files[path].data == 'old' ? LITE : (with.unpacked ?? LITE);
		return chmod(path, mode);
	};
	io.state = state;
	return io;
}

function act(io, name, ...args) {
	return coreAction(io, name, args);
}

/* ---- architectures ---- */

for (let arch, want in {
	'aarch64_cortex-a53': 'arm64', 'aarch64_generic': 'arm64', 'arm_cortex-a7_neon-vfpv4': 'armv7', 'arm_cortex-a9': 'armv7',
	'arm_xscale': 'armv5', 'arm_arm926ej-s': 'armv5', 'arm_arm1176jzf-s_vfp': 'armv5', 'arm_mpcore_vfpv3-d16': 'armv7',
	'mipsel_24kc': 'mipsle', 'mips_24kc': 'mips', 'x86_64': 'amd64', 'i386_pentium4': '386', 'riscv64_generic': 'riscv64',
	'mips64_octeonplus': null, 'powerpc_8548': null, 'x86_64_v3': null, 'loongarch64_generic': null, '': null
})
	check('arch ' + arch, goArch(arch), want);

/* ---- info ---- */

check('info', act(router({ core: 'full', overlay: 5000 }), 'info'), {
	pkg_manager: 'apk', arch: 'aarch64_cortex-a53', tmp_free_kb: 60000, overlay_free_kb: 5000, ram_free_kb: 90000, ram_total_kb: 256000,
	full_need_kb: 32768, lite_need_kb: 24576, core_kb: 46334, lite_arch: 'arm64', variant: 'full',
	singbox: { installed: true, version: '1.13.2-extended-2.7.3', extended: true, variant: 'full' }
});
let reply = act(router({ core: 'lite', fs: 'ext4', manager: 'opkg' }), 'info');
check('info lite', [ reply.pkg_manager, reply.full_need_kb, reply.lite_need_kb, reply.core_kb, reply.variant, reply.singbox ],
	[ 'opkg', 81920, 55296, 102400, 'lite', { installed: true, version: '1.13.2-extended-2.7.3-lite', extended: false, variant: 'lite' } ]);
reply = act(router({ manager: 'none', arch: 'x$(id)' }), 'info');
check('info empty', [ reply.pkg_manager, reply.arch, reply.lite_arch, reply.core_kb, reply.variant, reply.singbox ],
	[ null, null, null, 0, 'full', { installed: false, version: null, extended: false, variant: null } ]);
check('variant set', act(router({ core: 'full', config: { config: { core_variant: 'lite' } } }), 'info').variant, 'lite');
const HELD = {
	'/proc/55/exe': { target: '/usr/bin/sing-box (deleted)', size: 100 * 1048576, inode: 7 },
	'/proc/66/exe': { target: '/usr/bin/sing-box (deleted)', size: 100 * 1048576, inode: 7 },
	'/proc/77/exe': { target: '/usr/bin/sing-box', size: 100 * 1048576, inode: 8 },
	'/proc/self/exe': { target: '/usr/bin/sing-box (deleted)', size: 1048576, inode: 9 }
};
check('held once', act(router({ files: HELD, fs: 'jffs2' }), 'info').core_kb, 46334);

/* ---- check_remote ---- */

function remote(url) {
	return url == API ? RELEASE : url == UPDATES ? UPDATE : null;
}
check('remote', act(router({ wget: remote }), 'check_remote'), { tag: RELEASE.tag_name, version: '1.13.2-extended-2.7.3', variant: 'full' });
check('remote lite', act(router({ wget: remote }), 'check_remote', 'lite'), { tag: 'v' + UPDATE.version, version: UPDATE.version, variant: 'lite' });
check('remote lite with a v', act(router({ wget: () => ({ ...UPDATE, version: 'v1.2-lite' }) }), 'check_remote', 'lite'),
	{ tag: 'v1.2-lite', version: '1.2-lite', variant: 'lite' });
check('installed lite', act(router({ wget: remote, core: 'lite' }), 'check_remote').variant, 'lite');
let io = router({ wget: () => null });
check('remote down', act(io, 'check_remote', 'full'), { error: 'GitHub does not answer', variant: 'full' });
check('two tries', [ length(ran(io, API)), io.log[0].timeout <= 12000 ], [ 2, true ]);
check('site down', act(router({ wget: () => '{' }), 'check_remote', 'lite'), { error: 'limcore.org does not answer', variant: 'lite' });
check('no version', act(router({ wget: () => ({ message: 'rate limit' }) }), 'check_remote', 'full'), { error: 'the release has no version', variant: 'full' });
check('hostile tag', act(router({ wget: () => ({ tag_name: '$(id)' }) }), 'check_remote', 'full').error, 'the release has no version');
let tries = 0;
check('second try', act(router({ wget: () => tries++ ? RELEASE : null }), 'check_remote', 'full').tag, RELEASE.tag_name);
check('illegal variant', act(router({ wget: remote }), 'check_remote', 'x;id'), { error: 'illegal variant' });

/* ---- prepare_install ---- */

const READY = {
	pkg_manager: 'apk', arch: 'aarch64_cortex-a53', variant: 'full', dl_url: RELEASES + NAME + '.apk', dl_size: 25000000, sha256: SUM,
	version: '1.13.2-extended-2.7.3', tmp_path: APK
};
check('prepare', act(router({ wget: remote }), 'prepare_install', 'full'), READY);
check('prepare opkg', act(router({ wget: remote, manager: 'opkg' }), 'prepare_install', 'full'),
	{ ...READY, pkg_manager: 'opkg', dl_url: RELEASES + NAME + '.ipk', tmp_path: IPK });
check('prepare lite', act(router({ wget: remote }), 'prepare_install', 'lite'), {
	pkg_manager: 'apk', arch: 'aarch64_cortex-a53', variant: 'lite', dl_url: 'https://limcore.org/updates/core/lite/sing-box-lite-arm64.gz',
	dl_size: 9000000, sha256: SUM, version: UPDATE.version, tmp_path: GZ
});
check('lite without a manager', act(router({ wget: remote, manager: 'none' }), 'prepare_install', 'lite').pkg_manager, null);
for (let row in [
	[ { manager: 'none' }, 'full', 'no package manager (apk or opkg)' ],
	[ { arch: 'a b' }, 'full', 'the architecture of the router is unknown' ],
	[ { arch: 'mips64_octeonplus' }, 'lite', 'there is no lite core for mips64_octeonplus' ],
	[ { arch: 'mipsel_24kc' }, 'lite', 'there is no lite core for mipsle' ],
	[ { arch: 'mipsel_24kc' }, 'full', 'the release has no package for mipsel_24kc' ],
	[ { tmp: 30719 }, 'full', 'not enough space in /tmp: 30720 KiB needed, 30719 KiB free' ],
	[ { tmp: 20479 }, 'lite', 'not enough space in /tmp: 20480 KiB needed, 20479 KiB free' ],
	[ { overlay: 32767 }, 'full', 'not enough space in the flash: 32768 KiB needed, 32767 KiB free' ],
	[ { overlay: 24575 }, 'lite', 'not enough space in the flash: 24576 KiB needed, 24575 KiB free' ],
	[ { fs: 'ext4', overlay: 81919 }, 'full', 'not enough space in the flash: 81920 KiB needed, 81919 KiB free' ],
	[ { fs: 'f2fs', overlay: 55295 }, 'lite', 'not enough space in the flash: 55296 KiB needed, 55295 KiB free' ],
	[ { overlay: 100, core: 'full' }, 'full', 'not enough space in the flash: 32768 KiB needed, 100 KiB free' ],
	[ { overlay: 14336, core: 'lite' }, 'lite', null ],
	[ { overlay: 100, core: 'full' }, 'lite', null ],
	[ { overlay: 100, files: HELD }, 'full', null ],
	[ { overlay: 32768, tmp: 30720 }, 'full', null ],
	[ {}, 'x', 'illegal variant' ],
	[ { wget: () => null }, 'full', 'GitHub does not answer' ],
	[ { wget: () => ({ ...RELEASE, assets: [ asset(NAME + '.apk', { digest: null }) ] }) }, 'full', 'the release does not say what its file must be' ],
	[ { wget: () => ({ ...RELEASE, assets: [ asset(NAME + '.apk', { size: 'x' }) ] }) }, 'full', 'the release does not say what its file must be' ],
	[ { wget: () => ({ ...RELEASE, assets: [ asset(NAME + '.apk', { browser_download_url: "https://x/'$(id)" }) ] }) }, 'full',
		'the release does not say what its file must be' ],
	[ { wget: () => ({ ...RELEASE, assets: 'x' }) }, 'full', 'the release has no package for aarch64_cortex-a53' ],
	[ { wget: () => ({ version: '1', files: { arm64: { file: '../x', size: 1, sha256: SUM } } }) }, 'lite', 'there is no lite core for arm64' ],
	[ { wget: () => ({ version: '1', files: { arm64: { file: 'x', size: 1, sha256: 'abc' } } }) }, 'lite', 'the release does not say what its file must be' ]
])
	check('prepare ' + row[1] + ': ' + row[2], act(router({ wget: remote, ...row[0] }), 'prepare_install', row[1]).error, row[2]);

for (let file in [ 'x.gz', 'lite/x.gz', 'a/b/c/x.gz', '.x/..y.gz' ])
	check('lite file ' + file, act(router({ wget: () => ({ version: '1', files: { arm64: { file: file, size: 1, sha256: SUM } } }) }),
		'prepare_install', 'lite').dl_url, 'https://limcore.org/updates/core/' + file);
for (let file in [
	'/x.gz', '//evil.org/x', 'lite//x.gz', 'lite/', '../x', 'lite/../x', 'lite/..', './x', 'lite/./x', 'lite/x?y', 'lite/x#y', 'lite/%2e%2e/x',
	'lite\\x', 'lite/x\n', 'https://evil.org/x', ...filter(HOSTILE, (v) => v !== '-rf' && v !== '--help')
])
	check('lite file ' + file, act(router({ wget: () => ({ version: '1', files: { arm64: { file: file, size: 1, sha256: SUM } } }) }),
		'prepare_install', 'lite').error, 'there is no lite core for arm64');

/* ---- download_pkg ---- */

const URL = RELEASES + NAME + '.apk', MIRROR = 'https://mirror.example/gh', PATH = substr(URL, length('https://github.com'));
const GOOD = { data: '12345', sum: SUM };
function get(url, path, size, sum, file, mirror) {
	let io = router({ file: file ?? (() => GOOD), config: { config: { github_mirror: mirror } } });
	return [ coreAction(io, 'download_pkg', [ url, path, size, sum ]), map(filter(io.log, (e) => e.argv?.[0] == 'wget'), (e) => e.argv[length(e.argv) - 1]), io ];
}
let got = get(URL, APK, '5', SUM);
check('download', [ got[0], got[1] ], [ { result: true, size: 5 }, [ URL ] ]);
check('download to', filter(got[2].log, (e) => e.argv?.[0] == 'wget')[0].argv, [ 'wget', '-q', '-O', APK, '--timeout=30', '--user-agent=LimCore', URL ]);
check('download limit', filter(got[2].log, (e) => e.argv?.[0] == 'wget')[0].timeout, 600000);
check('upper-case sum', get(URL, APK, '5', uc(SUM))[0].result, true);
for (let row in [
	[ () => null, 'the download failed' ],
	[ () => ({ data: '' }), 'the downloaded file is empty' ],
	[ () => ({ data: '123', sum: SUM }), 'the downloaded file is short: 3 of 5 bytes' ],
	[ () => ({ data: '123456', sum: SUM }), 'the downloaded file is not the released one (checksum)' ],
	[ () => ({ data: '12345', sum: 'x' + SUM }), 'the downloaded file is not the released one (checksum)' ]
]) {
	got = get(URL, APK, '5', SUM, row[0]);
	check(row[1], [ got[0], got[2].files[APK] ], [ { result: false, error: row[1] }, null ]);
}
got = get(URL, APK, '5', SUM, (url) => substr(url, 0, 14) == 'https://mirror' ? GOOD : null, MIRROR);
check('mirror', [ got[0], got[1] ], [ { result: true, size: 5 }, [ URL, MIRROR + PATH ] ]);
got = get('https://limcore.org/updates/core/x.gz', GZ, '5', SUM, () => null, MIRROR);
check('mirror for GitHub only', got[1], [ 'https://limcore.org/updates/core/x.gz' ]);
for (let url in [
	'https://api.github.com/x', 'https://objects.githubusercontent.com/x', 'https://release-assets.githubusercontent.com/x?a=b&c=%20',
	'https://limcore.org/updates/core/x.gz'
])
	check(url, get(url, APK, '5', SUM)[0].result, true);
got = get(MIRROR + PATH, APK, '5', SUM, null, MIRROR);
check('mirror itself', [ got[0].result, got[1] ], [ true, [ MIRROR + PATH ] ]);
for (let mirror in [ MIRROR + '/', MIRROR + '//' ])
	check('slashes of the mirror', get(URL, APK, '5', SUM, () => null, mirror)[1], [ URL, MIRROR + PATH ]);
check('plain host', get(URL, APK, '5', SUM, () => null, 'https://mirror.example')[1], [ URL, 'https://mirror.example' + PATH ]);
for (let url in [
	'https://api.github.com/repos/a/b/releases/latest', 'https://objects.githubusercontent.com/a/b/releases/x',
	'https://release-assets.githubusercontent.com/a/b/releases/x', 'https://github.com/a/b/archive/x.tar.gz',
	'https://github.com/a/releases/x', 'https://github.com/a/b/c/releases/x', 'https://github.com/a/b/releases',
	'https://github.com/a/b/releases/../../x'
])
	check('not for the mirror: ' + url, get(url, APK, '5', SUM, () => null, MIRROR)[1], [ url ]);
for (let mirror in [ null, '', 'ftp://mirror.example', 'mirror.example', 'http://m:80', 'https://m x', "https://m/'", {}, [ 'https://m' ] ])
	check('no mirror', get(URL, APK, '5', SUM, () => null, mirror)[1], [ URL ]);
for (let variant in [ 'full', 'lite' ]) {
	io = router({ wget: () => null, config: { config: { github_mirror: MIRROR } } });
	act(io, 'check_remote', variant);
	check('check_remote and the mirror', ran(io, 'mirror.example'), []);
}
for (let url in [
	'http://github.com/x', 'https://github.com.evil.org/x', 'https://evil.org/github.com', 'https://github.com@evil.org/x',
	'https://github.com:444/x', 'https://github.com/x y', "https://github.com/'x", 'https://github.com/$(id)', 'https://github.com/`id`',
	'https://github.com/x\ny', 'https://github.com/x\x00y', 'https://github.com\\@evil.org/', '-O/etc/passwd', 'https://mirror.example/ghx/y', MIRROR + '/x', MIRROR + 'x' + PATH,
	MIRROR + '/a/b/releases/../x', MIRROR + '/repos/a/b/releases/latest', 'ftp://github.com/x',
	'https://GITHUB.com.evil/x', ...HOSTILE
]) {
	got = get(url, APK, '5', SUM, null, MIRROR);
	check('url ' + url, [ got[0], got[1], touched(got[2]) ], [ { result: false, error: 'illegal address' }, [], [] ]);
}
for (let mirror in [ 'http://mirror.example/gh', 'http://mirror.example/gh/' ]) {
	got = get(URL, APK, '5', SUM, (url) => substr(url, 0, 7) == 'http://' ? GOOD : null, mirror);
	check('http mirror', [ got[0], got[1] ], [ { result: true, size: 5 }, [ URL, 'http://mirror.example/gh' + PATH ] ]);
	check('http mirror itself', get('http://mirror.example/gh' + PATH, APK, '5', SUM, null, mirror)[0].result, true);
	check('altered by the mirror', get(URL, APK, '5', SUM, (url) => substr(url, 0, 7) == 'http://' ? { data: '12345', sum: 'x' } : null, mirror)[0],
		{ result: false, error: 'the downloaded file is not the released one (checksum)' });
}
for (let url in [ 'http://mirror.example/x', 'http://mirror.example' + PATH + "'", 'http://mirror.example' + PATH + '\n', 'http://github.com' + PATH ])
	check('http: ' + url, get(url, APK, '5', SUM, null, 'http://mirror.example')[0].error, 'illegal address');
for (let value in [ '/tmp/x', '/tmp/sing-box-extended.apk/../x', ' ' + APK, ...HOSTILE ])
	check('path ' + value, get(URL, value, '5', SUM)[0], { result: false, error: 'illegal file' });
for (let value in [ '0', '-1', '5x', '5\x00x', SUM + '\x00x', '99999999999', ...filter(HOSTILE, (v) => v !== 7) ]) {
	check('size ' + value, get(URL, APK, value, SUM)[0], { result: false, error: 'the size or the checksum is missing' });
	check('sum ' + value, get(URL, APK, '5', value)[0], { result: false, error: 'the size or the checksum is missing' });
}

io = router({ core: 'full', running: true, registered: 'sing-box-extended', wget: remote,
	file: () => ({ size: READY.dl_size, sum: SUM }) });
const oldCore = '1.13.2-extended-2.7.2';
io.files['/usr/bin/sing-box'].out = replace(FULL, READY.version, oldCore);
check('cron skips changed target', autoCore(io, oldCore, 'other').result, false);
check('cron installs new core', autoCore(io, oldCore, READY.version), { result: true, version: READY.version, variant: 'full' });
check('cron skips changed installation', autoCore(io, oldCore, READY.version).result, false);

/* ---- install_pkg ---- */

const FILE = { [APK]: 'x', [IPK]: 'x', [GZ]: 'x', '/tmp/limcore-update-check.json': '{}' };
io = router({ files: FILE, core: 'full', registered: 'sing-box-extended', running: true });
check('apk', act(io, 'install_pkg', APK, 'apk'), { result: true, version: '1.13.2-extended-2.7.3', variant: 'full' });
check('apk order', filter(map(filter(io.log, (e) => e.argv), (e) => e.line), (line) =>
	match(line, /^(apk add|\/etc)/)), [ '/etc/init.d/limcore stop', 'apk add --allow-untrusted ' + APK, '/etc/init.d/limcore start' ]);
check('apk after', [ io.settings.config.core_variant, io.files['/tmp/limcore-update-check.json'], io.files[APK] ], [ 'full', null, null ]);
check('nothing to kill', ran(io, 'kill'), []);
io = router({ files: FILE, manager: 'opkg' });
check('opkg', act(io, 'install_pkg', IPK, 'opkg').result, true);
check('opkg command', ran(io, 'opkg install'), [ 'opkg install --force-reinstall ' + IPK ]);
check('was not running', ran(io, 'limcore start'), []);

io = router({ files: FILE, core: 'full', running: true, stubborn: 'term' });
act(io, 'install_pkg', APK, 'apk');
check('TERM', ran(io, 'kill'), [ 'kill -TERM 55 66' ]);
io = router({ files: FILE, core: 'full', running: true, stubborn: true });
act(io, 'install_pkg', APK, 'apk');
check('KILL', ran(io, 'kill'), [ 'kill -TERM 55 66', 'kill -KILL 55 66' ]);

io = router({ files: FILE, core: 'lite', running: true });
act(io, 'install_pkg', APK, 'apk');
check('lite removed first', logged(io, 'unlink /usr/bin/sing-box'), true);
io = router({ files: FILE, core: 'full' });
act(io, 'install_pkg', APK, 'apk');
check('full stays', logged(io, 'unlink /usr/bin/sing-box'), false);

let long = '';
while (length(long) < 900)
	long += 'error text ';
io = router({ files: FILE, core: 'full', running: true, install: () => ({ code: 1, out: long + 'END' }) });
reply = act(io, 'install_pkg', APK, 'apk');
check('failed', [ reply.result, length(reply.error), substr(reply.error, -3) ], [ false, 600, 'END' ]);
check('failed: started again', [ length(ran(io, 'limcore start')), io.settings.config?.core_variant ], [ 1, null ]);
io = router({
	files: FILE, running: true,
	install: function(state, io) {
		state.registered = 'sing-box-extended';
		return { code: 0, out: 'done' };
	}
});
check('rolled back', act(io, 'install_pkg', APK, 'apk'), { result: false, error: 'done' });
check('rollback', [ ran(io, 'apk del'), io.state.registered, ran(io, 'limcore start') ], [ [ 'apk del sing-box-extended' ], null, [] ]);

io = router({ files: FILE, core: 'full', registered: 'sing-box-extended', running: true });
check('lite', act(io, 'install_pkg', GZ, 'apk'), { result: true, version: '1.13.2-extended-2.7.3-lite', variant: 'lite' });
check('lite steps', [ ran(io, 'apk del'), ran(io, 'gunzip'), logged(io, 'rename /usr/bin/.sing-box.limcore-new /usr/bin/sing-box'),
	io.settings.config.core_variant, length(ran(io, 'limcore start')) ],
	[ [ 'apk del sing-box-extended' ], [ 'gunzip -t ' + GZ, 'gunzip -c ' + GZ ], true, 'lite', 1 ]);
for (let manager in [ null, '', 'apk', 'opkg' ])
	check('lite with ' + manager, act(router({ files: FILE, manager: 'none' }), 'install_pkg', GZ, manager).result, true);
for (let row in [
	[ { damaged: true, core: 'full' }, 'the downloaded file is damaged', true ],
	[ { nospace: true, core: 'lite' }, 'the core could not be unpacked: is there space on the flash?', true ],
	[ { unpacked: FULL, core: 'lite' }, 'the lite core does not run on this router', true ],
	[ { unpacked: '', core: 'lite' }, 'the lite core does not run on this router', true ],
	[ { stuck: true, core: 'full', registered: 'sing-box-extended' }, 'needed by x', true ]
]) {
	io = router({ files: FILE, running: true, ...row[0] });
	check('lite: ' + row[1], act(io, 'install_pkg', GZ, 'apk'), { result: false, error: row[1] });
	check('old core stays: ' + row[1], [ !!io.files['/usr/bin/sing-box'], io.files['/usr/bin/.sing-box.limcore-new'], io.state.running ], [ row[2], null, true ]);
}
for (let row in [
	[ APK, 'opkg', 'illegal package manager' ], [ IPK, 'apk', 'illegal package manager' ], [ IPK, 'opkg', 'this router has no opkg' ],
	[ GZ, 'x', 'illegal package manager' ], [ '/tmp/x.apk', 'apk', 'illegal file' ]
])
	check('install ' + row[2], act(router({ files: FILE }), 'install_pkg', row[0], row[1]), { result: false, error: row[2] });
for (let opts in [ {}, { nospace: true }, { backupFail: true }, { tmp: 100 }, { unpacked: FULL }, { nospace: true, restoreFail: true } ]) {
	io = router({ files: FILE, running: true, core: 'lite', overlay: 14336, ...opts });
	reply = act(io, 'install_pkg', GZ, 'apk');
	check('low flash result', reply.result, !length(keys(opts)));
	check('old core removed only after backup', logged(io, 'unlink /usr/bin/sing-box'), !(opts.backupFail || opts.tmp));
	check('rollback archive retained only on restore failure', !!io.files['/tmp/limcore-lite.abc123/previous.gz'], !!opts.restoreFail);
	check('usable core', !!io.files['/usr/bin/sing-box']?.exec, !opts.restoreFail);
	if ((opts.nospace || opts.unpacked) && !opts.restoreFail)
		check('restored bytes', io.files['/usr/bin/sing-box'].data, 'old');
}

io = router({ core: 'lite', overlay: 14336, running: true, files: { ...FILE, '/proc/meminfo': 'MemAvailable: 10000 kB\n' } });
reply = act(io, 'install_pkg', GZ, 'apk');
check('low RAM leaves Lite installed and restarts it', [ reply.result, logged(io, 'unlink /usr/bin/sing-box'), length(ran(io, 'limcore start')) ], [ false, false, 1 ]);

check('missing', act(router({}), 'install_pkg', APK, 'apk'), { result: false, error: 'the downloaded file is missing' });
check('empty', act(router({ files: { [APK]: '' } }), 'install_pkg', APK, 'apk').error, 'the downloaded file is missing');
check('link', act(router({ files: { [APK]: { data: 'x', link: true } } }), 'install_pkg', APK, 'apk').error, 'the downloaded file is missing');

/* ---- two at once ---- */

for (let args in [ [ 'install_pkg', APK, 'apk' ], [ 'remove' ], [ 'install_kmods', 'apk' ], [ 'download_pkg', URL, APK, '5', SUM ] ]) {
	io = router({ files: FILE, locked: true });
	check('locked ' + args[0], [ coreAction(io, args[0], slice(args, 1)), length(io.log) ], [ { result: false, error: 'another installation is running' }, 0 ]);
}
let second = null;
io = router({
	files: FILE,
	install: function(state, io) {
		second = act(io, 'install_pkg', APK, 'apk');
		die('broken');
	}
});
reply = act(io, 'install_pkg', APK, 'apk');
check('second', second, { result: false, error: 'another installation is running' });
check('exception', [ reply.result, index(reply.error, 'internal error') ], [ false, 0 ]);
check('the lock is given back', act(io, 'remove'), { result: true });

/* ---- install_kmods, remove ---- */

io = router({});
check('kmods', act(io, 'install_kmods', 'apk'), { result: true });
check('kmods command', io.log[0].argv, [ 'apk', 'add', 'kmod-nft-tproxy', 'kmod-tun' ]);
io = router({ manager: 'opkg', kmods: { code: 255, out: 'no such package' } });
check('kmods fail', act(io, 'install_kmods', 'opkg'), { result: false, error: 'no such package' });
check('kmods opkg', io.log[0].argv, [ 'opkg', 'install', 'kmod-nft-tproxy', 'kmod-tun' ]);
check('kmods hang', act(router({ kmods: { code: 0, out: '', takes: 999999 } }), 'install_kmods', 'apk').result, false);
for (let value in HOSTILE) {
	io = router({ files: FILE });
	check('hostile kmods', [ act(io, 'install_kmods', value).result, length(io.log) ], [ false, 0 ]);
	check('hostile install', [ act(io, 'install_pkg', value, 'apk').result, act(io, 'install_pkg', APK, value).result, length(io.log) ], [ false, false, 0 ]);
}

io = router({ files: FILE, core: 'full', registered: 'sing-box-extended', running: true });
check('remove', act(io, 'remove'), { result: true });
check('removed', [ ran(io, 'apk del'), ran(io, 'limcore'), io.files['/usr/bin/sing-box'], io.files['/tmp/limcore-update-check.json'] ],
	[ [ 'apk del sing-box-extended' ], [ '/etc/init.d/limcore stop' ], null, null ]);
io = router({ core: 'lite' });
check('remove lite', [ act(io, 'remove'), ran(io, 'apk del'), io.files['/usr/bin/sing-box'] ], [ { result: true }, [], null ]);
check('remove nothing', act(router({}), 'remove'), { result: true });
io = router({ core: 'full', registered: 'sing-box' });
check('another package stays', [ act(io, 'remove'), ran(io, 'apk del'), io.state.registered ], [ { result: true }, [], 'sing-box' ]);
io = router({ core: 'full', registered: 'sing-box-extended', stuck: true });
check('remove fails', [ act(io, 'remove'), !!io.files['/usr/bin/sing-box'] ], [ { result: false, error: 'needed by x' }, true ]);
check('opkg remove', [ act(io = router({ manager: 'opkg', core: 'full', registered: 'sing-box-extended' }), 'remove').result, ran(io, 'opkg remove') ],
	[ true, [ 'opkg remove sing-box-extended' ] ]);

/* ---- actions ---- */

for (let value in HOSTILE)
	check('hostile action', coreAction(router({}), value, [ value, value, value, value ]), { error: 'unknown action' });
let broken = {};
for (let name in keys(fakeIo({})))
	broken[name] = () => die('broken');
for (let name in [ 'info', 'check_remote', 'prepare_install', 'download_pkg', 'install_pkg', 'install_kmods', 'remove' ]) {
	check('broken ' + name, type(coreAction(broken, name, [ 'full' ]).error), 'string');
	check('no arguments ' + name, type(coreAction(router({}), name)), 'object');
}

finish('core_mgmt');
