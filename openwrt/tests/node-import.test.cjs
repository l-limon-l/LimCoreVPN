/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const { deflateSync } = require('node:zlib');
const linksParse = require('./links-parse.cjs');
const { loadModule } = require('./luci-module-loader.cjs');
const share = loadModule(path.resolve(__dirname, '../htdocs/luci-static/resources/limcore/node-share.js'), { _: x => x });
const source = fs.readFileSync(path.resolve(__dirname, '../htdocs/luci-static/resources/limcore/nodes.js'), 'utf8');
function confParse(text) {
  const scripts = path.resolve(__dirname, '../root/etc/limcore/scripts');
  const code = 'import { parseConf } from "wgconf"; import { stdin } from "fs"; printf("%J", parseConf(stdin.read("all")));';
  return JSON.parse(execFileSync(process.env.UCODE || 'ucode', ['-L', scripts, '-e', code], { input: text }));
}
function fixture(initial = []) {
  const nodes = Object.fromEntries(initial.map(n => [n['.name'], { ...n }]));
  const scope = vm.createContext({
    atob, btoa, Blob, DecompressionStream, TextDecoder,
    limcore: { calcStringMD5: text => crypto.createHash('md5').update(text).digest('hex') },
    rpc: { declare: ({ method }) => method === 'conf_parse' ? confParse : async (lines, features) => linksParse(lines, features) },
    uci: {
      sections: () => Object.values(nodes), get: (_c, sid) => nodes[sid]?.['.type'],
      add: (_c, type, sid) => { assert.ok(!nodes[sid], 'must not overwrite a section'); nodes[sid] = { '.name': sid, '.type': type }; return sid; },
      set: (_c, sid, key, value) => { nodes[sid][key] = value; }
    }
  });
  vm.runInContext(source.slice(source.indexOf('const AWG3_FIELDS'), source.indexOf('const callNodesProbeStart')), scope);
  return { scope, nodes };
}
const features = { with_utls: true, with_quic: true, with_wireguard: true, with_gvisor: true };
const uri = (i, label = 'Server ' + (i % 10)) => `vless://11111111-1111-4111-8111-111111111111@node${i}.example:443?security=tls#${encodeURIComponent(label)}`;

const fakeKey = i => Buffer.alloc(32, i).toString('base64');
const awgSettings = {
  client_priv_key: fakeKey(1), server_pub_key: fakeKey(2), psk_key: fakeKey(3),
  client_ip: '10.5.0.2, fd42::2', allowed_ips: ['192.0.2.0/24', '2001:db8::/32'],
  hostName: '[2001:db8::1]', port: 51820, persistent_keep_alive: '23-27', mtu: 1280,
  Jc: 7, Jmax: 512, H1: '100-200', S4: 0, I1: '<b 0xaaff><r 5>', RandomTrailers: true
};
const protectedSettings = { ...awgSettings, S1: 12, S2: 15, S3: 20, S4: 16, HeaderProtectionKey: fakeKey(4) };
function vpnLink(awg, type = 'amnezia-awg2', lengthAdjustment = 0) {
  const json = Buffer.from(JSON.stringify({
    description: 'Москва', defaultContainer: type, containers: [{ container: 'unknown' }, { container: type, awg }]
  }));
  const size = Buffer.alloc(4);
  size.writeUInt32BE(json.length + lengthAdjustment);
  return 'vpn://' + Buffer.concat([size, deflateSync(json)]).toString('base64url');
}
test('vpn:// preserves AWG fields from last_config, ranges, IPv6 and per-peer prefixes in UCI', async () => {
  const { scope, nodes } = fixture();
  const link = vpnLink({ Jc: 4, S1: '23', last_config: JSON.stringify(awgSettings) });
  const batch = await scope.parseImportedLinks(link, features);
  assert.equal(batch.configs.length, 1);
  scope.storeImportedNodes(batch.configs, 'limcore', 'Test');
  const node = Object.values(nodes)[0];
  assert.equal(node.type, 'amneziawg');
  assert.equal(node.label, 'Москва-awg');
  assert.equal(node.address, '2001:db8::1');
  assert.equal(node.port, '51820');
  assert.deepEqual(Array.from(node.wireguard_local_address), ['10.5.0.2/32', 'fd42::2/128']);
  assert.deepEqual(Array.from(node.wireguard_allowed_ips), awgSettings.allowed_ips);
  assert.equal(node.wireguard_persistent_keepalive_interval, '23');
  assert.equal(node.wireguard_mtu, '1280');
  assert.equal(node.wireguard_pre_shared_key, fakeKey(3));
  assert.equal(node.amnezia_jc, '7');
  assert.equal(node.amnezia_s1, '23');
  assert.equal(node.amnezia_s4, '0');
  assert.equal(node.amnezia_h1, '100-200');
  assert.equal(node.amnezia_i1, awgSettings.I1);
  assert.equal(node.amnezia_random_trailers, '1');
});
test('vpn:// accepts object last_config, rejects bad keys and bounds the decompressed bytes per link', async () => {
  const { scope } = fixture();
  const batch = await scope.parseImportedLinks([
    vpnLink({ last_config: { ...awgSettings, client_priv_key: 'invalid' } }),
    vpnLink({ last_config: awgSettings }, 'amnezia-awg', -1),
    vpnLink({ last_config: awgSettings }, 'amnezia-awg', 1),
    vpnLink({ last_config: { ...protectedSettings, DisableCookies: 'on' } }, 'amnezia-awg3')
  ].join('\n'), features);
  assert.deepEqual(Array.from(batch.invalidLines), [1, 2, 3]);
  assert.equal(batch.configs.length, 1);
  assert.equal(batch.configs[0].amnezia_header_protection_key, fakeKey(4));
  assert.equal(batch.configs[0].amnezia_disable_cookies, '1');
});
test('bare zlib vpn:// and hex keys are normalized before opening the editor', async () => {
  const { scope } = fixture();
  const key = i => Buffer.alloc(32, i).toString('hex');
  const link = vpnLink({ ...protectedSettings, client_priv_key: key(1), server_pub_key: key(2), psk_key: key(3),
    HeaderProtectionKey: key(4), Jc: 128, Jmax: 1500, H1: '4294967294-4294967295', ContentPaddingAddition: '0-1500' });
  const bare = 'vpn://' + Buffer.from(link.slice(6), 'base64url').subarray(4).toString('base64url');
  const batch = await scope.parseImportedLinks(bare, features);
  assert.equal(batch.configs.length, 1);
  const node = batch.configs[0];
  assert.equal(node.wireguard_private_key, fakeKey(1));
  assert.equal(node.wireguard_peer_public_key, fakeKey(2));
  assert.equal(node.wireguard_pre_shared_key, fakeKey(3));
  assert.equal(node.amnezia_header_protection_key, fakeKey(4));
});
test('vpn:// can fill a partial embedded profile with differently named JSON fields', async () => {
  const { scope } = fixture();
  const payload = {
    defaultContainer: 'unknown',
    containers: [{ container: 'unknown' }, { container: 'amnezia-awg2', awg2: {
      Jc: 2, Jmax: 50, last_config: { clientPrivKey: fakeKey(1), serverPubKey: fakeKey(2),
        host_name: 'vpn.example', port: 51820, j_c: 3, allowedIPs: ['192.0.2.0/24'],
        config: '[Interface]\nAddress = fd42::10\nH2 = 555\n[Peer]\nPersistentKeepalive = 33' }
    } }]
  };
  const encoded = encodeURIComponent(Buffer.from('\ufeff' + JSON.stringify(payload)).toString('base64'));
  const batch = await scope.parseImportedLinks('vpn://' + encoded + '#Example', features);
  assert.equal(batch.configs.length, 1);
  const node = batch.configs[0];
  assert.equal(node.address, 'vpn.example');
  assert.equal(node.port, '51820');
  assert.equal(node.amnezia_jc, '3');
  assert.equal(node.amnezia_h2, '555');
  assert.equal(node.wireguard_allowed_ips[0], '192.0.2.0/24');
  assert.equal(node.wireguard_persistent_keepalive_interval, '33');
});
test('invalid AWG ranges, junk sizes, and header protection never become editable nodes', async () => {
  const { scope } = fixture();
  const invalid = [
    { Jc: 129 }, { Jmax: undefined }, { Jmax: 0 }, { Jmax: 1501 }, { Jmin: 513 },
    { S2: 1501 }, { S4: 11 }, { S1: -1 }, { ContentPaddingAddition: '100-1501' },
    { H3: '4294967296' }, { H4: '10-9' }, { H3: '100-300' }, { H1: '2' },
    { server_pub_key: 'x' }, { HeaderProtectionKey: fakeKey(0) }, { HeaderProtectionKey: 'ff'.repeat(31) }
  ].map(extra => vpnLink({ ...protectedSettings, ...extra }));
  invalid.push(`awg://${encodeURIComponent(fakeKey(1))}@vpn.example:51820?publicKey=${encodeURIComponent(fakeKey(2))}&Jc=3`);
  const batch = await scope.parseImportedLinks(invalid.join('\n'), features);
  assert.equal(batch.configs.length, 0);
  assert.equal(batch.invalidLines.length, invalid.length);
});
test('pasted and embedded .conf use the file parser and supply masks for the LuCI editor', async () => {
  const text = ['\ufeff# test', '; comment', '[Interface]', 'PrivateKey = ' + fakeKey(1),
    'Address = fd42::10', 'H2 = 500', '[Peer]', 'PublicKey = ' + fakeKey(2),
    'AllowedIPs = 192.0.2.1', 'Endpoint = vpn.example:51820'].join('\r\n');
  const { scope } = fixture();
  const pasted = await scope.parseImportedLinks(text, features);
  const nested = await scope.parseImportedLinks(vpnLink({ last_config: { config: text, Jc: 5, Jmax: 500 } }), features);
  for (const batch of [pasted, nested]) {
    assert.equal(batch.configs.length, 1);
    assert.equal(batch.configs[0].wireguard_local_address[0], 'fd42::10/128');
    assert.equal(batch.configs[0].wireguard_allowed_ips[0], '192.0.2.1/32');
    assert.equal(batch.configs[0].amnezia_h2, '500');
  }
  assert.equal(nested.configs[0].amnezia_jc, '5');
  assert.equal((await scope.parseImportedLinks('[Interface]\n[Peer]', features)).invalidConf, true);
});
test('AWG links, WG links with AWG options and compressed profiles all open with editable keys and CIDRs', async () => {
  const { scope } = fixture();
  const urlKey = Buffer.alloc(32, 255).toString('base64url');
  const links = ['awg', 'amneziawg', 'wg'].map(scheme =>
    `${scheme}://${urlKey}@vpn.example:51820?publicKey=${urlKey}&address=10.2.3.4&allowedIPs=fd42::10&Jc=3&Jmax=100`);
  links.push(vpnLink({ ...awgSettings, client_priv_key: urlKey, server_pub_key: urlKey, client_ip: '10.2.3.4', allowed_ips: ['fd42::10'] }));
  const batch = await scope.parseImportedLinks(links.join('\n'), features);
  assert.equal(batch.configs.length, links.length);
  for (const node of batch.configs) {
    assert.equal(node.type, 'amneziawg');
    assert.equal(node.wireguard_private_key, fakeKey(255));
    assert.equal(node.wireguard_peer_public_key, fakeKey(255));
    assert.equal(node.wireguard_local_address[0], '10.2.3.4/32');
    assert.equal(node.wireguard_allowed_ips[0], 'fd42::10/128');
  }
});
for (const type of ['wireguard', 'amneziawg']) test(type + ' extra peers survive .conf import, UCI and export', async () => {
  const text = ['[Interface]', 'PrivateKey = ' + fakeKey(1), 'Address = fd42::10/128, 10.1.0.2/32',
    type === 'amneziawg' ? 'Jc = 2\nJmax = 80' : '',
    '[Peer]', 'PublicKey = ' + fakeKey(2), 'AllowedIPs = 192.0.2.0/24', 'Endpoint = vpn.example:51820',
    '[Peer]', 'PublicKey = ' + fakeKey(3), 'PresharedKey = ' + fakeKey(4), 'AllowedIPs = fd42::/64, fd44::/64',
    'Endpoint = [2001:db8::11]:51821', 'Reserved = 7,8,9', 'PersistentKeepalive = 32',
    '[Peer]', 'PublicKey = ' + fakeKey(5), 'AllowedIPs = 198.51.100.0/24', 'Endpoint = vpn2.example:51822'].join('\n');
  const { scope, nodes } = fixture();
  const batch = await scope.parseImportedLinks(text, features);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', 'Test').added, 1);
  const node = Object.values(nodes)[0];
  assert.equal(node.type, type);
  assert.equal(node.wireguard_extra_peers.length, 2);
  const encoded = share.encode(node);
  assert.equal(encoded.match(/\[Peer\]/g).length, 3);
  const roundTrip = (await scope.parseImportedLinks(encoded, features)).configs[0];
  assert.equal(roundTrip.type, type);
  assert.equal(roundTrip.wireguard_peer_public_key, fakeKey(2));
  assert.deepEqual(Array.from(roundTrip.wireguard_allowed_ips), ['192.0.2.0/24']);
  const [second, third] = roundTrip.wireguard_extra_peers.map(JSON.parse);
  assert.equal(second.wireguard_peer_public_key, fakeKey(3));
  assert.equal(second.wireguard_pre_shared_key, fakeKey(4));
  assert.equal(second.address, '2001:db8::11');
  assert.equal(second.port, '51821');
  assert.deepEqual(second.wireguard_allowed_ips, ['fd42::/64', 'fd44::/64']);
  assert.deepEqual(second.wireguard_reserved, ['7', '8', '9']);
  assert.equal(second.wireguard_persistent_keepalive_interval, '32');
  assert.equal(third.wireguard_peer_public_key, fakeKey(5));
  assert.deepEqual(third.wireguard_allowed_ips, ['198.51.100.0/24']);
});
test('all 20 links survive repeated names and omitted default TCP transport', async () => {
  const { scope, nodes } = fixture();
  const batch = await scope.parseImportedLinks(Array.from({ length: 20 }, (_, i) => uri(i)).join('\n'), features);
  assert.equal(batch.configs.length, 20);
  assert.equal(batch.invalidLines.length, 0);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', 'Folder A', '0', 'xudp').added, 20);
  assert.equal(Object.keys(nodes).length, 20);
  assert.equal(new Set(Object.values(nodes).map(n => n.address)).size, 20);
  // Repeated names get a suffix: the node form refuses duplicate names within a folder.
  assert.equal(new Set(Object.values(nodes).map(n => n.label)).size, 20);
  assert.ok(Object.values(nodes).some(n => n.label === 'Server 3 · 2'));
});
test('the same links can exist independently in different folders; same-folder reimport is idempotent', async () => {
  const { scope, nodes } = fixture();
  const batch = await scope.parseImportedLinks(uri(0), features);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', 'A', '0', 'xudp').added, 1);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', 'B', '0', 'xudp').added, 1);
  const again = scope.storeImportedNodes(batch.configs, 'limcore', 'A', '0', 'xudp');
  assert.equal(again.added, 0); assert.equal(again.duplicates, 1);
  assert.equal(Object.keys(nodes).length, 2);
});
test('different credentials at one endpoint remain separate and subscription nodes are preserved', async () => {
  const { scope, nodes } = fixture([{ '.name': 'provider', '.type': 'node', type: 'vless', label: 'Server 0', address: 'node0.example', port: '443', grouphash: 'subscription' }]);
  const batch = await scope.parseImportedLinks(uri(0) + '\n' + uri(0).replace('11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'), features);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', 'A', '0', 'xudp').added, 2);
  assert.equal(nodes.provider.grouphash, 'subscription'); assert.equal(Object.keys(nodes).length, 3);
});

test('video regression: copying ten nodes, then two favourites leaves the source folder intact', async () => {
  const { scope, nodes } = fixture();
  const batch = await scope.parseImportedLinks(Array.from({ length: 10 }, (_, i) => uri(i)).join('\n'), features);
  scope.storeImportedNodes(batch.configs, 'limcore', 'Original', '0', 'xudp');
  const original = JSON.stringify(nodes);
  assert.equal(scope.storeImportedNodes(batch.configs, 'limcore', '777', '0', 'xudp').added, 10);
  assert.equal(scope.storeImportedNodes(batch.configs.slice(0, 2), 'limcore', '88', '0', 'xudp').added, 2);
  const folders = name => Object.values(nodes).filter(node => node.folder === name);
  assert.equal(folders('Original').length, 10);
  assert.equal(folders('777').length, 10);
  assert.equal(folders('88').length, 2);
  const originalIds = Object.keys(JSON.parse(original));
  assert.equal(JSON.stringify(Object.fromEntries(originalIds.map(id => [id, nodes[id]]))), original);
  assert.equal(scope.storeImportedNodes(batch.configs.slice(0, 2), 'limcore', '88', '0', 'xudp').added, 0);
});
test('bad lines and duplicate lines are reported by number without aborting valid lines', async () => {
  const { scope } = fixture();
  const batch = await scope.parseImportedLinks([uri(0), 'not-a-link', uri(1).replace(':443', ':99999'), uri(0), 'vpn://broken', uri(2)].join('\n'), features);
  assert.equal(batch.configs.length, 2);
  assert.deepEqual(Array.from(batch.invalidLines).sort((a, b) => a - b), [2, 3, 5]);
  assert.deepEqual(Array.from(batch.duplicateLines), [4]);
});

test('reimport after UCI reload treats numeric and string scalar options as equal', () => {
  const { scope, nodes } = fixture();
  const config = { type: 'vmess', address: 'node.example', port: 443, uuid: 'test', label: 'Test', vmess_alterid: 0 };
  scope.storeImportedNodes([config], 'limcore', 'A', '0', 'xudp');
  for (const node of Object.values(nodes)) for (const key of Object.keys(node))
    if (typeof node[key] === 'number') node[key] = String(node[key]);
  assert.equal(scope.storeImportedNodes([config], 'limcore', 'A', '0', 'xudp').added, 0);
  assert.equal(Object.keys(nodes).length, 1);
});
