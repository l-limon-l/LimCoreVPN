/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
'use strict';
import { base, baseMethods, proxyFeatures } from '/etc/limcore/scripts/rpc_base.uc';
import { HOSTILE, check, fakeIo, finish, logged, ran, touched } from '/etc/limcore/scripts/testing.uc';

const VERSION = 'sing-box version 1.13.2-extended-2.7.3\n\nEnvironment: go1.25 linux/arm64\nTags: with_gvisor,with_quic,with_amneziawg\nRevision: abc\n';
const CORE = { exec: true, size: 100, mtime: 5 };

function call(io, method, args) {
	return baseMethods(io)[method].call({ args: args });
}

/* ---- lists ---- */

let io = fakeIo({ files: { '/etc/limcore/resources/direct_list.txt': 'a\nb\n' } });
check('read', call(io, 'acllist_read', { type: 'direct_list' }), { content: 'a\nb\n' });
check('read absent', call(io, 'acllist_read', { type: 'proxy_list' }), { content: null });
check('read illegal', call(io, 'acllist_read', { type: 'other' }), { content: null, error: 'illegal type' });
check('no args', baseMethods(io).acllist_read.call({}), { content: null, error: 'illegal type' });
check('no request', baseMethods(io).acllist_read.call(), { content: null, error: 'illegal type' });

for (let row in [
	[ 'a\r\nb\rc\n\n', 'a\nb\nc\n' ], [ '  a  ', 'a\n' ], [ '', '' ], [ ' \r\n ', '' ], [ 'x', 'x\n' ]
]) {
	io = fakeIo({});
	check('write ' + row[0], call(io, 'acllist_write', { type: 'proxy_list', content: row[0] }), { result: true });
	check('written ' + row[0], io.files['/etc/limcore/resources/proxy_list.txt'].data, row[1]);
	check('folder', logged(io, 'mkdirs /etc/limcore/resources'), true);
}
let big = 'a';
while (length(big) < 1048576)
	big += big;
check('1 MiB', call(fakeIo({}), 'acllist_write', { type: 'proxy_list', content: big }), { result: true });
check('over 1 MiB', call(fakeIo({}), 'acllist_write', { type: 'proxy_list', content: big + 'a' }),
	{ result: false, error: 'the list is larger than 1 MiB' });
check('not text', call(fakeIo({}), 'acllist_write', { type: 'proxy_list', content: {} }), { result: false, error: 'illegal content' });
check('read-only', call(fakeIo({ readonly: true }), 'acllist_write', { type: 'proxy_list', content: 'a' }),
	{ result: false, error: 'cannot write the list' });

for (let value in HOSTILE) {
	io = fakeIo({});
	let reply = call(io, 'acllist_write', { type: 'direct_list', content: value });
	check('hostile content', reply.result, type(value) == 'string');
	check('hostile content touches', filter(touched(io), (line) => !(line in
		[ 'mkdirs /etc/limcore/resources', 'write /etc/limcore/resources/direct_list.txt' ])), []);
}

/* ---- certificates ---- */

const UPLOAD = '/tmp/limcore_certificate.tmp';
function pem(label, body) {
	return '-----BEGIN ' + label + '-----\n' + (body ?? 'QUJD\nREVG') + '\n-----END ' + label + '-----\n';
}
const BAD = 'this does not look like a correct PEM file', EMPTY = 'empty certificate file', BINARY = 'illegal file type: binary';
for (let row in [
	[ 'client_ca', pem('CERTIFICATE'), null ],
	[ 'client_ca', pem('CERTIFICATE') + '\n' + pem('CERTIFICATE'), null ],
	[ 'client_ca', 'subject=x\n' + pem('CERTIFICATE'), null ],
	[ 'client_ca', join('\r\n', split(pem('CERTIFICATE'), '\n')), null ],
	[ 'server_publickey', pem('CERTIFICATE'), null ],
	[ 'server_publickey', pem('PRIVATE KEY'), BAD ],
	[ 'server_publickey', pem('CERTIFICATE') + pem('PRIVATE KEY'), BAD ],
	[ 'server_privatekey', pem('PRIVATE KEY'), null ],
	[ 'server_privatekey', pem('RSA PRIVATE KEY'), null ],
	[ 'server_privatekey', pem('EC PARAMETERS') + pem('EC PRIVATE KEY'), null ],
	[ 'server_privatekey', pem('EC PARAMETERS'), BAD ],
	[ 'server_privatekey', pem('ENCRYPTED PRIVATE KEY'), BAD ],
	[ 'server_privatekey', pem('RSA PRIVATE KEY', 'Proc-Type: 4,ENCRYPTED\nQUJD'), BAD ],
	[ 'client_ech_conf', pem('ECH CONFIGS'), null ],
	[ 'client_ech_conf', pem('ECH KEYS'), BAD ],
	[ 'client_ca', '', EMPTY ], [ 'client_ca', ' \n', EMPTY ], [ 'client_ca', null, EMPTY ],
	[ 'client_ca', pem('CERTIFICATE') + '\x01', BINARY ], [ 'client_ca', '\x00' + pem('CERTIFICATE'), BINARY ],
	[ 'client_ca', 'hello', BAD ], [ 'client_ca', '-----BEGIN CERTIFICATE-----\nQUJD\n', BAD ],
	[ 'client_ca', '-----BEGIN CERTIFICATE-----
QUJD
-----END PRIVATE KEY-----
', BAD ],
	[ 'client_ca', pem('CERTIFICATE', ''), BAD ], [ 'client_ca', pem('CERTIFICATE', 'QUJ'), BAD ],
	[ 'client_ca', pem('CERTIFICATE', '$(id)'), BAD ], [ 'client_ca', '-----END CERTIFICATE-----\n' + pem('CERTIFICATE'), BAD ],
	[ 'client_ca', '-----BEGIN CERTIFICATE-----\n' + pem('CERTIFICATE'), BAD ],
	[ 'client_ca', pem('CERTIFICATE') + substr(big, 0, 262144), BAD ]
]) {
	io = fakeIo({ files: row[1] == null ? {} : { [UPLOAD]: row[1] } });
	let name = row[0] + ' ' + substr(row[1] ?? 'absent', 0, 70);
	check(name, call(io, 'certificate_write', { filename: row[0] }), row[2] ? { result: false, error: row[2] } : { result: true });
	check('temporary file: ' + name, io.files[UPLOAD], null);
	let saved = io.files['/etc/limcore/certs/' + row[0] + '.pem'];
	check('saved: ' + name, saved == null, row[2] != null);
	if (saved) {
		check('mode: ' + name, saved.mode, row[0] == 'server_privatekey' ? 0600 : 0644);
		check('LF: ' + name, index(saved.data, '\r'), -1);
	}
}
io = fakeIo({ files: { [UPLOAD]: { data: pem('CERTIFICATE'), link: true } } });
check('a link', call(io, 'certificate_write', { filename: 'client_ca' }), { result: false, error: BINARY });
check('the link goes', io.files[UPLOAD], null);
for (let name in HOSTILE) {
	io = fakeIo({ files: { [UPLOAD]: pem('CERTIFICATE') } });
	check('hostile certificate', call(io, 'certificate_write', { filename: name }), { result: false, error: 'illegal certificate filename' });
	check('hostile certificate touches', touched(io), [ 'unlink ' + UPLOAD ]);
}

/* ---- sites, logs ---- */

const URLS = {
	google: 'https://www.google.com', yandex: 'https://ya.ru',
	speedtest: 'https://www.speedtest.net', youtube: 'https://www.youtube.com'
};
for (let site, url in URLS) {
	io = fakeIo({ run: () => 0 });
	check(site, call(io, 'connection_check', { site: site }), { result: true });
	check(site + ' command', io.log[0].argv, [ 'wget', '-q', '-O', '/dev/null', '--spider', '--timeout=3', url ]);
	check(site + ' limit', io.log[0].timeout <= 3000, true);
	check(site + ' down', call(fakeIo({ run: () => 4 }), 'connection_check', { site: site }), { result: false });
	check(site + ' hangs', call(fakeIo({ run: () => ({ code: 0, takes: 9000 }) }), 'connection_check', { site: site }), { result: false });
}
check('other site', call(fakeIo({}), 'connection_check', { site: 'x' }), { result: false, error: 'illegal site' });
io = fakeIo({ files: { '/var/run/limcore/core.log': 'text' } });
check('log', call(io, 'log_clean', { type: 'core' }), { result: true });
check('log in place', [ logged(io, 'empty /var/run/limcore/core.log'), io.files['/var/run/limcore/core.log'].data ], [ true, '' ]);
check('other log', call(fakeIo({}), 'log_clean', { type: '../core' }), { result: false, error: 'illegal type' });

/* ---- generator ---- */

const ECH = pem('ECH CONFIGS') + '\n' + pem('ECH KEYS');
function core(out, code) {
	return fakeIo({ files: { '/usr/bin/sing-box': CORE }, run: () => ({ code: code ?? 0, out: out }) });
}
for (let row in [
	[ 'uuid', null, '1b4e28ba\n', { uuid: '1b4e28ba' } ],
	[ 'reality-keypair', null, 'PrivateKey: aa\nPublicKey: bb\n', { private_key: 'aa', public_key: 'bb' } ],
	[ 'vapid-keypair', null, 'PrivateKey: aa\nPublicKey: bb\n', { private_key: 'aa', public_key: 'bb' } ],
	[ 'wg-keypair', null, 'PrivateKey: aa=\r\nPublicKey: bb=\r\n', { private_key: 'aa=', public_key: 'bb=' } ],
	[ 'ech-keypair', 'example.org', ECH, { ech_cfg: trim(pem('ECH CONFIGS')), ech_key: trim(pem('ECH KEYS')) } ]
]) {
	io = core(row[2]);
	check(row[0], call(io, 'singbox_generator', { type: row[0], params: row[1] }), { result: row[3] });
	check(row[0] + ' command', io.log[0].argv, [ '/usr/bin/sing-box', 'generate', row[0], ...(row[1] ? [ row[1] ] : []) ]);
	check(row[0] + ' fails', call(core('FATAL', 1), 'singbox_generator', { type: row[0], params: row[1] }),
		{ result: false, error: 'the core could not generate it' });
	check(row[0] + ' says nothing', call(core(''), 'singbox_generator', { type: row[0], params: row[1] }),
		{ result: false, error: 'unexpected answer of the core' });
}
check('no core', call(fakeIo({}), 'singbox_generator', { type: 'uuid' }), { result: false, error: 'the core is not installed' });
io = fakeIo({
	files: { '/mnt/sb': CORE }, config: { config: { custom_core_path: '/mnt/sb' } }, run: () => ({ code: 0, out: 'u' })
});
check('custom core', [ call(io, 'singbox_generator', { type: 'uuid' }), io.log[0].argv[0] ], [ { result: { uuid: 'u' } }, '/mnt/sb' ]);
for (let value in HOSTILE) {
	io = core('x');
	check('hostile generator', call(io, 'singbox_generator', { type: value }).result, false);
	check('hostile host', call(io, 'singbox_generator', { type: 'ech-keypair', params: value }).result, false);
	check('nothing ran', length(io.log), 0);
}

/* ---- features ---- */

io = fakeIo({
	files: {
		'/usr/bin/sing-box': CORE, '/usr/libexec/ip-full': 'x', '/sys/module/brutal': { type: 'directory' },
		'/etc/modules.d/nft-tproxy': 'x', '/sys/module/tun': { type: 'directory' }
	},
	run: () => ({ code: 0, out: VERSION })
});
const FEATURES = {
	core_type: 'singbox', core_custom: false, version: '1.13.2-extended-2.7.3', with_gvisor: true, with_quic: true,
	with_amneziawg: true, lc_has_ip_full: true, lc_has_tcp_brutal: true, lc_has_tproxy: true, lc_has_tun: true,
	available_cores: [ 'singbox' ]
};
check('overview modes', proxyFeatures(io), { lc_has_tproxy: true, lc_has_tun: true });
check('overview does not run the core', length(io.log), 0);
check('features', call(io, 'singbox_get_features'), FEATURES);
check('features again', call(io, 'singbox_get_features'), FEATURES);
for (let kind in [ 'char', 'file' ]) {
	let device = fakeIo({ files: { '/dev/net/tun': { type: kind } } });
	check('tun device ' + kind, call(device, 'singbox_get_features').lc_has_tun, kind == 'char');
}
check('version read once', length(ran(io, 'version')), 1);
check('cache', json(io.files['/tmp/limcore-core-version.json'].data), { key: '/usr/bin/sing-box 100 5', out: VERSION });
io.files['/usr/bin/sing-box'].mtime = 6;
call(io, 'singbox_get_features');
check('another core is read', length(ran(io, 'version')), 2);
io.files['/tmp/limcore-core-version.json'].data = '{broken';
check('broken cache', call(io, 'singbox_get_features'), FEATURES);
check('no core', call(fakeIo({}), 'singbox_get_features'), {
	core_type: null, core_custom: false, version: null, lc_has_ip_full: false, lc_has_tcp_brutal: false,
	lc_has_tproxy: false, lc_has_tun: false, available_cores: []
});
io = fakeIo({ files: { '/mnt/sb': CORE }, config: { config: { custom_core_path: '/mnt/sb' } }, run: () => 1 });
check('custom', call(io, 'singbox_get_features').core_custom, true);
check('failing core', call(io, 'singbox_get_features').version, null);

/* ---- another core ---- */

function detect(path, file, answer) {
	let io = fakeIo({ files: file ? { [path]: file } : {}, run: () => answer });
	return [ call(io, 'detect_custom_core', { path: path }), io.settings.config?.custom_core_path, io.log[0]?.timeout ];
}
check('detect', detect('/mnt/sb', CORE, { code: 0, out: VERSION }),
	[ { result: true, type: 'singbox', version: '1.13.2-extended-2.7.3' }, '/mnt/sb', 10000 ]);
for (let row in [
	[ '/mnt/sb', CORE, { code: 0, out: 'xray 1.8 version\n' }, 'not a sing-box core' ],
	[ '/mnt/sb', CORE, { code: 1, out: VERSION }, 'not a sing-box core' ],
	[ '/mnt/sb', CORE, { code: 0, out: VERSION, takes: 20000 }, 'not a sing-box core' ],
	[ '/mnt/sb', null, 0, 'not an executable file' ],
	[ '/mnt/sb', { exec: false }, 0, 'not an executable file' ],
	[ '/mnt/sb', { exec: true, type: 'directory' }, 0, 'not an executable file' ],
	[ 'mnt/sb', CORE, 0, 'the path must be absolute' ],
	[ '/mnt/../sb', CORE, 0, 'the path must be absolute' ],
	[ '/mnt/s\nb', CORE, 0, 'the path must be absolute' ]
]) {
	let got = detect(row[0], row[1], row[2]);
	check('detect ' + row[3], [ got[0], got[1] ], [ { result: false, error: row[3] }, null ]);
}

/* ---- conf_parse ---- */

const CONF = '[Interface]\nPrivateKey = ' + sprintf('%043d=', 0) + '\n[Peer]\nPublicKey = ' + sprintf('%043d=', 1) + '\nEndpoint = 1.2.3.4:5\n';
check('conf', call(fakeIo({}), 'conf_parse', { text: CONF }).node?.address, '1.2.3.4');
check('conf error', call(fakeIo({}), 'conf_parse', { text: 'x' }), { error: 'no PrivateKey' });
check('conf too large', call(fakeIo({}), 'conf_parse', { text: CONF + substr(big, 0, 65536) }), { error: 'the config is larger than 64 KiB' });

/* ---- every method, hostile values, a broken router ---- */

for (let method, entry in baseMethods(fakeIo({}))) {
	for (let value in HOSTILE) {
		io = fakeIo({ run: () => 1 });
		let args = {};
		for (let name in keys(entry.args ?? {}))
			args[name] = value;
		let reply = call(io, method, args);
		check(method + ' replies', type(reply), 'object');
		check(method + ' runs nothing', length(ran(io, '')), 0);
		check(method + ' touches', filter(touched(io), (line) => line != 'unlink ' + UPLOAD), []);
	}
	let broken = {};
	for (let name in keys(fakeIo({})))
		broken[name] = () => die('broken');
	let reply = baseMethods(broken)[method].call({
		args: { type: 'direct_list', content: 'x', filename: 'client_ca', site: 'google', path: '/x', text: CONF }
	});
	check(method + ' does not throw', type(reply), 'object');
}
check('exported', sort(keys(base)), sort([
	'acllist_read', 'acllist_write', 'certificate_write', 'connection_check', 'log_clean', 'singbox_generator',
	'singbox_get_features', 'detect_custom_core', 'conf_parse'
]));

finish('rpc_base');
