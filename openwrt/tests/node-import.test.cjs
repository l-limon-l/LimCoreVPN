/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const crypto = require('node:crypto');
const source = fs.readFileSync(path.resolve(__dirname, '../htdocs/luci-static/resources/limcore/nodes.js'), 'utf8');
function fixture(initial = []) {
  const nodes = Object.fromEntries(initial.map(n => [n['.name'], { ...n }]));
  const scope = vm.createContext({ URL, URLSearchParams, TextDecoder, Uint8Array,
    limcore: { calcStringMD5: text => crypto.createHash('md5').update(text).digest('hex'),
      decodeBase64Str: text => Buffer.from(atob(text.replace(/-/g, '+').replace(/_/g, '/')), 'binary').toString('utf8'), shadowsocks_encrypt_methods: ['aes-128-gcm'] },
    parseVpnLink: async () => { throw new Error('invalid compressed link'); },
    uci: {
      sections: () => Object.values(nodes), get: (_c, sid) => nodes[sid]?.['.type'],
      add: (_c, type, sid) => { assert.ok(!nodes[sid], 'must not overwrite a section'); nodes[sid] = { '.name': sid, '.type': type }; return sid; },
      set: (_c, sid, key, value) => { nodes[sid][key] = value; }
    }
  });
  vm.runInContext(source.slice(source.indexOf('function parseShareLink('), source.indexOf('const callNodesProbeStart')), scope);
  return { scope, nodes };
}
const features = { with_utls: true, with_quic: true, with_wireguard: true, with_gvisor: true };
const uri = (i, label = 'Server ' + (i % 10)) => `vless://11111111-1111-4111-8111-111111111111@node${i}.example:443?security=tls#${encodeURIComponent(label)}`;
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
  const batch = await scope.parseImportedLinks([uri(0), 'not-a-link', uri(1) + '%ZZ', uri(0), 'vpn://broken', uri(2)].join('\n'), features);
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
