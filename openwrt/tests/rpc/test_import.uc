/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
'use strict';
import { readfile, unlink, writefile } from 'fs';
import { fnv, importConf, importLinks } from '/etc/limcore/scripts/import_nodes.uc';
import { HOSTILE, check, fakeIo, finish, ran, touched } from '/etc/limcore/scripts/testing.uc';
import { parseConf } from '/etc/limcore/scripts/wgconf.uc';

const K1 = sprintf('%043d=', 1), K2 = sprintf('%043d=', 2), K3 = sprintf('%043d=', 3);

function conf(iface, peer) {
	return '[Interface]\nPrivateKey = ' + K1 + '\n' + (iface ?? '') + '\n[Peer]\nPublicKey = ' + K2 + '\n' + (peer ?? 'Endpoint = 1.2.3.4:51820\n');
}
const BASE = {
	label: 'WireGuard', type: 'wireguard', address: '1.2.3.4', port: '51820', wireguard_peer_public_key: K2, wireguard_private_key: K1
};
const AWG = { ...BASE, label: 'AmneziaWG', type: 'amneziawg' };

/* ---- wgconf ---- */

check('fnv', map([ '', 'a', 'foobar' ], (s) => fnv(s)), [ '811c9dc5', 'e40c292c', 'bf9cf968' ]);
for (let row in [
	[ 'plain', conf(), BASE ],
	[ 'CR LF', join('\r\n', split(conf(), '\n')), BASE ],
	[ 'BOM', '\xef\xbb\xbf' + conf(), BASE ],
	[ 'case', '[INTERFACE]\nprivatekey=' + K1 + '\n[peer]\nPUBLICKEY=' + K2 + '\nendpoint=1.2.3.4:51820', BASE ],
	[ 'comments', '# x = y\n; PrivateKey = z\n' + conf('MTU = 1280 # small\nAddress = 10.0.0.2/32 ; home\n'),
		{ ...BASE, wireguard_local_address: [ '10.0.0.2/32' ], wireguard_mtu: '1280' } ],
	[ 'full', conf('Address = 10.0.0.2/32, fd00::2/128\nAddress = 10.1.0.2\nDNS = 1.1.1.1\nMTU = 1420\n',
		'PresharedKey = ' + K3 + '\nAllowedIPs = 0.0.0.0/0\nEndpoint = vpn.example.org:443\nPersistentKeepalive = 25-35\n'),
		{ ...BASE, address: 'vpn.example.org', port: '443', wireguard_pre_shared_key: K3,
			wireguard_local_address: [ '10.0.0.2/32', 'fd00::2/128', '10.1.0.2' ], wireguard_mtu: '1420',
			wireguard_allowed_ips: [ '0.0.0.0/0' ], wireguard_persistent_keepalive_interval: '25' } ],
	[ 'keepalive off', conf('', 'Endpoint = 1.2.3.4:51820\nPersistentKeepalive = off\n'), BASE ],
	[ 'IPv6', conf('', 'Endpoint = [2001:db8::1]:51820\n'), { ...BASE, address: '2001:db8::1' } ],
	[ 'IPv6 bare', conf('', 'Endpoint = 2001:db8::1:51820\n'), { ...BASE, address: '2001:db8::1' } ],
	[ 'S only', conf('S1 = 5\n'), { ...AWG, amnezia_s1: '5' } ],
	[ 'I only', conf('I3 = <b 0xDEADBEEF>\n'), { ...AWG, amnezia_i3: '<b 0xDEADBEEF>' } ],
	[ 'repeated routes', conf('H2 = 55-95\n', 'Endpoint = 1.2.3.4:51820\nAllowedIPs = 10.1.0.0/16, fd01::/64\nAllowedIPs = 10.2.0.0/16'),
		{ ...AWG, amnezia_h2: '55-95', wireguard_allowed_ips: [ '10.1.0.0/16', 'fd01::/64', '10.2.0.0/16' ] } ],
	[ 'amnezia', conf('Jc = 4\nJmin = 40\nJmax = 70\nS1 = 1\nS2 = 2\nS3 = 3\nS4 = 4\nH1 = 1-5\nH2 = 6\nH3 = 7\nH4 = 8\nI1 = <b 0xc7><r 16>\nI5 = <t>\n'),
		{ ...AWG, amnezia_jc: '4', amnezia_jmin: '40', amnezia_jmax: '70', amnezia_s1: '1', amnezia_s2: '2', amnezia_s3: '3',
			amnezia_s4: '4', amnezia_h1: '1-5', amnezia_h2: '6', amnezia_h3: '7', amnezia_h4: '8', amnezia_i1: '<b 0xc7><r 16>',
			amnezia_i5: '<t>' } ],
	[ 'amnezia 3', conf('HeaderProtectionKey = ' + K3 + '\nContentPaddingAddition = 1-9\nRekeyAfterTime = 1\nRekeyTimeout = 2\nRejectAfterTime = 3\n' +
		'KeepaliveTimeout = 4\nMaxHandshakeAttempts = 5\nRandomTrailers = On\nDisableCookies = yes\n'),
		{ ...AWG, amnezia_header_protection_key: K3, amnezia_content_padding_addition: '1-9', amnezia_rekey_after_time: '1',
			amnezia_rekey_timeout: '2', amnezia_reject_after_time: '3', amnezia_keepalive_timeout: '4',
			amnezia_max_handshake_attempts: '5', amnezia_random_trailers: '1', amnezia_disable_cookies: '1' } ],
	[ 'switch off', conf('RandomTrailers = off\n'), AWG ],
	[ 'last one counts', conf('MTU = 1\nMTU = 1300\n'), { ...BASE, wireguard_mtu: '1300' } ],
	[ 'other sections', '[x]\nPrivateKey = bad\n' + conf(), BASE ]
]) {
	let got = parseConf(row[1]);
	check('conf ' + row[0], [ length(got.node), got.warnings, got.error ], [ length(row[2]), null, null ]);
	for (let option, v in row[2])
		check('conf ' + row[0] + ' ' + option, got.node?.[option], v);
}
check('label', parseConf(conf(), ' Home ').node.label, 'Home');
check('second peer incomplete', parseConf(conf() + '[Peer]\nPublicKey = x\n'), { error: 'no Endpoint' });
check('second peer', json(parseConf(conf() + '[Peer]\nPublicKey = ' + K3 + '\nEndpoint = example.org:443\nAllowedIPs = 10.1.0.0/16').node.wireguard_extra_peers[0]),
	{ address: 'example.org', port: '443', wireguard_peer_public_key: K3, wireguard_allowed_ips: [ '10.1.0.0/16' ] });
check('bad MTU', parseConf(conf('MTU = auto\n')), { node: BASE, warnings: [ 'MTU is not a number and was left out' ] });
check('bad Address', parseConf(conf('Address = $(id)\n')), { node: BASE, warnings: [ 'an Address that is not one was left out' ] });
for (let row in [
	[ '', 'empty config' ], [ null, 'empty config' ], [ {}, 'empty config' ], [ 'hello', 'no PrivateKey' ],
	[ '[Peer]\nPublicKey = ' + K2, 'no PrivateKey' ], [ '[Interface]\nPrivateKey = ' + K1, 'no PublicKey' ],
	[ conf('', 'AllowedIPs = ::/0'), 'no Endpoint' ], [ conf('', 'Endpoint = host'), 'Endpoint is not host:port' ],
	[ conf('', 'Endpoint = host:'), 'Endpoint is not host:port' ], [ conf('', 'Endpoint = host:99999'), 'Endpoint is not host:port' ],
	[ conf('', 'Endpoint = :5'), 'Endpoint is not host:port' ], [ conf('', "Endpoint = '$(id)':5"), 'Endpoint is not host:port' ],
	[ conf('', 'Endpoint = []:5'), 'Endpoint is not host:port' ],
	[ replace(conf(), K1, 'short'), 'PrivateKey is not a key' ], [ replace(conf(), K2, 'short'), 'PublicKey is not a key' ],
	[ conf('', 'Endpoint = h:1\nPresharedKey = x'), 'PresharedKey is not a key' ], [ conf('Jc = many'), 'not a number: jc' ],
	[ conf() + '\x00', 'the config is not text' ], [ conf() + '\x1b', 'the config is not text' ]
])
	check('conf error ' + row[1], parseConf(row[0]), { error: row[1] });
let big = '#';
while (length(big) <= 65536)
	big += big;
check('large', parseConf(big), { error: 'the config is larger than 64 KiB' });
for (let value in HOSTILE)
	check('hostile conf', type(parseConf(value, value).error), 'string');

/* ---- import_conf ---- */

const SID = 'awg' + fnv(conf());
let io = fakeIo({ files: { '/tmp/a.conf': conf() } });
check('import', importConf(io, '/tmp/a.conf'), { result: true, section: SID, label: 'WireGuard', type: 'wireguard' });
check('section', io.settings[SID], { '.type': 'node', ...BASE });
io.settings[SID].grouphash = 'keep';
check('again', importConf(io, '/tmp/a.conf', 'Home').section, SID);
check('updated', [ io.settings[SID].label, io.settings[SID].grouphash, length(keys(io.settings)) ], [ 'Home', 'keep', 1 ]);
check('no file', importConf(io, '/tmp/b.conf'), { error: 'cannot read the file' });
check('bad file', importConf(fakeIo({ files: { '/tmp/a.conf': 'x' } }), '/tmp/a.conf'), { error: 'no PrivateKey' });
check('read-only', importConf(fakeIo({ readonly: true, files: { '/tmp/a.conf': conf() } }), '/tmp/a.conf'), { error: 'cannot save the settings' });
check('hostile label', importConf(fakeIo({ files: { '/tmp/a.conf': conf() } }), '/tmp/a.conf', 'a\nb').label, 'WireGuard');
check('AmneziaWG', importConf(fakeIo({ files: { '/tmp/a.conf': conf('Jc = 4\n') } }), '/tmp/a.conf').type, 'amneziawg');
check('warnings', importConf(fakeIo({ files: { '/tmp/a.conf': conf('MTU = x\n') } }), '/tmp/a.conf').warnings, [ 'MTU is not a number and was left out' ]);

/* ---- import_link ---- */

const TROJAN = 'trojan://pass@example.org:443?sni=a.example#One', SECOND = 'trojan://other@example.org:443#Two';
io = fakeIo({});
let reply = importLinks(io, TROJAN), sid = reply.imported[0]?.section;
check('link', reply, { result: true, imported: [ { section: sid, label: 'One', type: 'trojan' } ], failed: 0 });
check('name', !!match(sid, /^[0-9a-f]{8}$/), true);
check('stored', [ io.settings[sid]['.type'], io.settings[sid].password, io.settings[sid].grouphash ], [ 'node', 'pass', null ]);
check('same again', importLinks(io, TROJAN).imported[0].section, sid);
io.settings[sid] = { ...io.settings[sid], grouphash: 'g', folder: 'f', bind_interface: 'wan', '.name': sid, '.anonymous': false, empty: '' };
check('same with a folder', importLinks(io, TROJAN).imported[0].section, sid);
io.settings[sid].password = 'changed';
check('clash', importLinks(io, TROJAN).imported[0].section, sid + '_1');
check('clash again', importLinks(io, TROJAN).imported[0].section, sid + '_1');
io.settings[sid + '_1'] = { '.type': 'rule' };
check('clash with another kind', importLinks(io, TROJAN).imported[0].section, sid + '_2');

io = fakeIo({});
check('label', importLinks(io, TROJAN, 'Mine').imported[0].label, 'Mine');
check('label in settings', values(io.settings)[0].label, 'Mine');
const FILE = '# list\r\n' + TROJAN + '\r\n\r\nnonsense\n' + SECOND + '\n' + TROJAN + '\n';
io = fakeIo({ files: { '/tmp/links': FILE } });
reply = importLinks(io, '/tmp/links', 'Mine');
check('file', [ reply.result, map(reply.imported, (n) => n.label), reply.failed, length(keys(io.settings)) ], [ true, [ 'One', 'Two', 'One' ], 1, 2 ]);
check('one commit', length(filter(io.log, (e) => e.saved)), 1);
io = fakeIo({ files: { '/tmp/links': '# x\n' + TROJAN + '\n' } });
check('label of a single line', importLinks(io, '/tmp/links', 'Mine').imported[0].label, 'Mine');
check('nothing', importLinks(fakeIo({}), 'nonsense'), { result: false, imported: [], failed: 1 });
check('no file', importLinks(fakeIo({}), '/tmp/none'), { error: 'cannot read the file' });
check('read-only', importLinks(fakeIo({ readonly: true }), TROJAN), { error: 'cannot save the settings' });
check('control characters', importLinks(fakeIo({}), 'trojan://pa%0Ass@example.org:443').failed, 1);

/* the core's features */
const HY2 = 'hysteria2://p@example.org:443#H';
check('no core', importLinks(fakeIo({}), HY2).result, true);
function withCore(tags) {
	return fakeIo({
		files: { '/usr/bin/sing-box': { exec: true, size: 1, mtime: 1 } },
		run: () => ({ code: 0, out: 'sing-box version 1.13\nTags: ' + tags + '\n' })
	});
}
check('core with QUIC', importLinks(withCore('with_quic'), HY2).result, true);
check('core without QUIC', importLinks(withCore('with_gvisor'), HY2), { result: false, imported: [], failed: 1 });
check('wireguard goes in anyway', importLinks(withCore('with_quic'), 'wireguard://k@example.org:5?publickey=p').result, true);

/* http://x/ is a link of a proxy */
for (let value in filter(HOSTILE, (v) => v !== 'http://x/')) {
	io = fakeIo({ run: () => 1 });
	importConf(io, value, value);
	importLinks(io, value, value);
	check('hostile import', [ ran(io, ''), touched(io), length(keys(io.settings)) ], [ [], [], 0 ]);
	check('hostile label', importLinks(fakeIo({}), TROJAN, value).result, true);
}

/* ---- the scripts themselves, with the uci of stub/ ---- */

const DIR = getenv('LIMCORE_TEST_DIR');
function script(name, argument, label) {
	let code = system(sprintf("LIMCORE_TEST_UCI='%s/uci.json' ucode -L '%s/stub' '%s/%s.uc' %s >'%s/out'", DIR, DIR, DIR, name,
		join(' ', map(filter([ argument, label ], (s) => s != null), (s) => "'" + s + "'")), DIR), 20000);
	let out = readfile(DIR + '/out'), data;
	try { data = json(out); } catch (e) { data = out; }
	return [ code, data ];
}
writefile(DIR + '/a.conf', conf());
check('script conf', script('import_conf', DIR + '/a.conf', 'My $(id) conf'),
	[ 0, { result: true, section: SID, label: 'My $(id) conf', type: 'wireguard' } ]);
check('script conf error', script('import_conf', '/nonexistent'), [ 1, { error: 'cannot read the file' } ]);
check('script conf nothing', script('import_conf'), [ 1, { error: 'cannot read the file' } ]);
let got = script('import_link', TROJAN);
check('script link', [ got[0], got[1].imported[0].label ], [ 0, 'One' ]);
check('script link error', script('import_link', 'x'), [ 1, { result: false, imported: [], failed: 1 } ]);
check('settings', sort(keys(json(readfile(DIR + '/uci.json')))), sort([ SID, got[1].imported[0].section ]));
check('script core_mgmt', script('core_mgmt', 'nonsense'), [ 0, { error: 'unknown action' } ]);
check('script core_mgmt nothing', script('core_mgmt'), [ 0, { error: 'unknown action' } ]);

finish('imports');
