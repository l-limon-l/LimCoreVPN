#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - AmneziaWG import through to the sing-box endpoint. */
'use strict';

import { nodeEntries } from 'node_outbound';
import { readBody } from 'outbound';
import { eq, done } from 'gen_lib';

const KEY = sprintf('%043d=', 1), PUBLIC = sprintf('%043d=', 2), PSK = sprintf('%043d=', 3);
const ENV = { features: { with_wireguard: true, with_gvisor: true }, accepts: () => true };
const CONF = '# Client\n[Interface]\nPrivateKey = ' + KEY + '\nAddress = 10.1.0.3/32, fd00::3\nMTU = 1280\n' +
	'Jc = 3\nJmin = 15\nJmax = 40\nS1 = 7\nH4 = 3000000000-4000000000\nI1 = <b 0x12><r 2>\nRandomTrailers = on\n' +
	'[Peer]\nPublicKey = ' + PUBLIC + '\nPresharedKey = ' + PSK + '\nEndpoint = [2001:db8::1]:51820\n' +
	'AllowedIPs = 192.0.2.0/24, fd01::/64\nPersistentKeepalive = 25\n';
const LINK = 'awg://' + KEY + '@[2001:db8::1]:51820?publicKey=' + PUBLIC + '&psk=' + PSK +
	'&address=10.1.0.3/32,fd00::3&mtu=1280&Jc=3&Jmin=15&Jmax=40&S1=7&H4=3000000000-4000000000' +
	'&i1=%3Cb%200x12%3E%3Cr%202%3E&randomTrailers=true&allowedIPs=192.0.2.0/24,fd01::/64&keepAlive=25';
const AMNEZIA = { jc: 3, jmin: 15, jmax: 40, s1: 7, h4: '3000000000-4000000000', i1: '<b 0x12><r 2>', random_trailers: true };
const ADDRESSES = [ '10.1.0.3/32', 'fd00::3/128' ], ALLOWED = [ '192.0.2.0/24', 'fd01::/64' ];
const PEER = { address: '2001:db8::1', port: 51820, public_key: PUBLIC, pre_shared_key: PSK, allowed_ips: ALLOWED, persistent_keepalive_interval: 25 };
const CORE = { type: 'wireguard', tag: 'cfg-test-out', system: false, address: ADDRESSES, mtu: 1280, private_key: KEY, peers: [ PEER ], amnezia: AMNEZIA };
const XRAY = { tag: 'proxy', protocol: 'wireguard', settings: {
	secretKey: KEY, address: ADDRESSES, mtu: 1280, amnezia: AMNEZIA, peers: [ {
		publicKey: PUBLIC, preSharedKey: PSK, endpoint: '[2001:db8::1]:51820', allowedIPs: ALLOWED, keepAlive: 25
	} ]
} };

function vpn(awg) {
	return sprintf('%J', { description: 'Москва', defaultContainer: 'amnezia-awg2', containers: [
		{ container: 'other' }, { container: 'amnezia-awg2', awg: awg }
	] });
}
const JSON = vpn({ ...AMNEZIA, last_config: sprintf('%J', { hostName: '2001:db8::1', port: 51820,
	client_priv_key: KEY, server_pub_key: PUBLIC, psk_key: PSK, client_ip: ADDRESSES[0], client_ipv6: ADDRESSES[1],
	allowed_ips: ALLOWED, persistent_keep_alive: '25-35', mtu: 1280 }) });
let bodies = {
	conf: CONF, base64conf: b64enc(CONF), links: LINK, base64links: b64enc(LINK),
	vpn: 'vpn://' + b64enc(JSON), embedded: 'vpn://' + b64enc(vpn({ last_config: { config: CONF } })),
	core: sprintf('%J', { endpoints: [ CORE ] }), xray: sprintf('%J', { outbounds: [ XRAY ] }),
	list: sprintf('%J', [ { outbounds: [ XRAY ] } ])
};
let zlib;
try { zlib = require('zlib'); }
catch (e) {}
if (zlib) {
	let packed = zlib.deflate(JSON), n = length(JSON);
	bodies.compressed = 'vpn://' + b64enc(chr(0, 0, n >> 8, n & 255) + packed);
	bodies.bare = 'vpn://' + b64enc(packed);
	for (let size in [ 0, n - 1, n + 1 ])
		eq(readBody('vpn://' + b64enc(chr(0, 0, size >> 8, size & 255) + packed), ENV).nodes, [], 'invalid qCompress length');
}
for (let name, body in bodies) {
	let parsed = readBody(body, ENV);
	eq(length(parsed.nodes), 1, name + ': one node');
	let node = parsed.nodes[0];
	eq(node?.type, 'amneziawg', name + ': detected');
	let result = nodeEntries({ '.name': 'test', ...(node ?? {}) }, ENV);
	eq(result.endpoint, CORE, name + ': generated endpoint');
}

const OTHER = sprintf('%043d=', 8);
const SECOND = { address: 'other.example', port: 11000, public_key: OTHER, allowed_ips: [ '10.5.0.0/16' ], persistent_keepalive_interval: 30 };
const MULTI = CONF + '\n[Peer]\nPublicKey = ' + OTHER + '\nEndpoint = other.example:11000\nAllowedIPs = 10.5.0.0/16\nPersistentKeepalive = 30\n';
for (let variant in [
	MULTI, 'vpn://' + b64enc(vpn({ last_config: { config: MULTI } })),
	sprintf('%J', { endpoints: [ { ...CORE, peers: [ PEER, SECOND ] } ] }),
	sprintf('%J', { outbounds: [ { ...XRAY, settings: { ...XRAY.settings, peers: [
		...XRAY.settings.peers, { publicKey: OTHER, endpoint: 'other.example:11000', allowedIPs: [ '10.5.0.0/16' ], keepAlive: 30 }
	] } } ] })
]) {
	let parsed = readBody(variant, ENV).nodes[0];
	eq(length(parsed?.wireguard_extra_peers), 1, 'one extra peer stored');
	eq(index(parsed?.wireguard_extra_peers?.[0] ?? '', '\n'), -1, 'extra peer stored as one line');
	eq(nodeEntries(parsed, ENV).endpoint?.peers, [ PEER, SECOND ], 'all routes and peers reach sing-box');
}
for (let bad in [ { amnezia_h4: '4294967296' }, { amnezia_i1: 'bad' }, { amnezia_jmax: '5' },
	{ amnezia_jc: '129' }, { amnezia_jc: '5', amnezia_jmin: '0', amnezia_jmax: '0' },
	{ amnezia_h2: '1-9' }, { amnezia_h2: '4000000000-4294967295' }, { amnezia_jmax: '1501' }, { amnezia_s2: '1501' },
	{ amnezia_i1: '<r 999999999>' }, { amnezia_i1: '<b 0xa>' }, { amnezia_i2: '<r 65000><dz 600>' },
	{ amnezia_i3: '<r 3><unknown>' }, { amnezia_i4: '<t 3>' }, { amnezia_i5: '<c>arbitrary' },
	{ amnezia_header_protection_key: PUBLIC }, { amnezia_content_padding_addition: '1400-1501' },
	{ amnezia_header_protection_key: sprintf('%064d', 0), amnezia_s1: '12', amnezia_s2: '12', amnezia_s3: '12', amnezia_s4: '12' },
	{ wireguard_private_key: 'bad' }, { wireguard_extra_peers: [ '{"address":"example.org"}' ] },
	{ wireguard_allowed_ips: [ '192.0.2.0/88' ] }, { wireguard_allowed_ips: [ 'bad', '192.0.2.0/24' ] } ]) {
	let node = { ...readBody(CONF, ENV).nodes[0], ...bad };
	eq(nodeEntries(node, ENV).outbounds[0]?.type, 'block', 'invalid field ' + keys(bad)[0]);
}
let advanced = nodeEntries({ ...readBody(CONF, ENV).nodes[0], amnezia_s1: '12', amnezia_s2: '12',
	amnezia_s3: '12', amnezia_s4: '12', amnezia_header_protection_key: sprintf('%064d', 1),
	amnezia_i5: '<r 2><rc 2><rd 3><t><c><dz 9><ds><d>', amnezia_h4: '4294967295' }, ENV);
eq(advanced.endpoint?.amnezia?.header_protection_key, 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=', 'hex key becomes padded base64');
let plain = readBody(split(CONF, 'Jc = ')[0] + '[Peer]' + split(CONF, '[Peer]')[1], ENV).nodes[0];
eq(plain?.type, 'wireguard', 'plain WireGuard stays plain');
eq(nodeEntries({ ...plain, type: 'amneziawg' }, ENV).outbounds[0]?.type, 'block', 'no silent downgrade');
eq(nodeEntries(plain, ENV).endpoint?.peers[0].allowed_ips, ALLOWED, 'plain WireGuard routes');
done();
