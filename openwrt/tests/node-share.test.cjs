/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const linksParse = require('./links-parse.cjs');
const { loadModule } = require('./luci-module-loader.cjs');
const os = require('node:os');
const root = path.resolve(__dirname, '../htdocs/luci-static/resources/limcore');
const qrcode = loadModule(path.join(root, 'qrcode.js'));
const share = loadModule(path.join(root, 'node-share.js'), { uci: {}, ui: {}, qrcode, _: x => x });
const features = { with_utls: true, with_quic: true, with_wireguard: true, with_gvisor: true, with_naive_outbound: true };
const common = { label: 'Тест · 日本', address: '2001:db8::1', port: '443' };
test('LuCI contract rejects the raw-object factory that broke 2.3.11', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'limcore-module-contract-'));
  try {
    const file = path.join(dir, 'broken.js');
    fs.writeFileSync(file, 'return { QrCode: function() {} };');
    assert.throws(() => loadModule(file), /LuCI factory must yield a valid constructor/);
  } finally { fs.rmSync(dir, { recursive: true }); }
});
const cases = [
  { ...common, type: 'vless', uuid: '11111111-1111-4111-8111-111111111111', tls: '1', vless_encryption: 'mlkem768x25519plus.native.0rtt.test', transport: 'xhttp', http_host: 'upload.example', http_path: '/upload', xhttp_mode: 'packet-up', xhttp_headers: '{"X-Test":"value"}', xhttp_download_server: 'download.example', xhttp_download_port: '8443', xhttp_download_security: 'reality', xhttp_download_path: '/download', xhttp_download_host: 'download.example', xhttp_download_mode: 'stream-one', xhttp_download_sni: 'example.com', xhttp_download_fp: 'chrome', xhttp_download_pbk: 'test-public', xhttp_download_sid: 'abcd' },
  { ...common, type: 'vless', uuid: '11111111-1111-4111-8111-111111111111', tls: '1', tls_reality: '1', tls_reality_public_key: 'test-public', tls_reality_short_id: 'abcd', tls_utls: 'chrome', tls_sni: 'example.com', transport: 'grpc', grpc_servicename: 'service/test' },
  { ...common, type: 'trojan', password: 'p@ss:+/', tls: '1', tls_sni: 'example.com', transport: 'ws', ws_path: '/socket', ws_host: 'example.com' },
  { ...common, type: 'vmess', uuid: '22222222-2222-4222-8222-222222222222', vmess_encrypt: 'auto', vmess_alterid: '0', tls: '1', tls_sni: 'example.com', transport: 'ws', ws_path: '/socket', ws_host: 'example.com' },
  { ...common, type: 'shadowsocks', password: 'пароль+/', shadowsocks_encrypt_method: 'aes-128-gcm' },
  { ...common, type: 'hysteria2', password: 'test-password', tls: '1', tls_sni: 'example.com', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'test-obfs' },
  { ...common, type: 'tuic', uuid: '33333333-3333-4333-8333-333333333333', password: 'test-password', tls: '1', tls_sni: 'example.com', tuic_congestion_control: 'bbr' },
  { ...common, type: 'wireguard', wireguard_private_key: Buffer.alloc(32, 255).toString('base64'), wireguard_peer_public_key: Buffer.alloc(32, 254).toString('base64'), wireguard_local_address: ['10.0.0.2/32'], wireguard_mtu: '1420',
    wireguard_allowed_ips: ['192.0.2.0/24', '2001:db8::/32'], wireguard_persistent_keepalive_interval: '25' }
];
for (const node of cases) test(node.type + ' link preserves connection values after reimport', () => {
  const encoded = share.encode(node);
  const decoded = linksParse([encoded], features).results[0].node;
  assert.ok(decoded, node.type + ' cannot be reimported');
  for (const [key, value] of Object.entries(node)) {
    if (key === 'vmess_alterid') assert.equal(String(decoded[key]), value);
    else if (key === 'xhttp_headers') assert.deepEqual(JSON.parse(decoded[key]), JSON.parse(value));
    else assert.equal(JSON.stringify(decoded[key]), JSON.stringify(value), key);
  }
});
test('AmneziaWG exports a configuration retaining extended fields', () => {
  const text = share.encode({ ...cases.at(-1), type: 'amneziawg', wireguard_allowed_ips: undefined, amnezia_s3: '15', amnezia_h1: '123', amnezia_random_trailers: '1' });
  assert.ok(text.includes('[Interface]\n')); assert.ok(text.includes('S3 = 15\n'));
  assert.ok(text.includes('RandomTrailers = on\n')); assert.ok(text.includes('Endpoint = [2001:db8::1]:443'));
  assert.ok(text.includes('AllowedIPs = 0.0.0.0/0, ::/0\n'));
});
test('AmneziaWG config keeps restricted AllowedIPs, MTU and keepalive', () => {
  const text = share.encode({ ...cases.at(-1), type: 'amneziawg', amnezia_h2: '456-789', amnezia_i1: '<r 23>' });
  assert.ok(text.includes('AllowedIPs = 192.0.2.0/24, 2001:db8::/32\n'));
  assert.ok(!text.includes('0.0.0.0/0'));
  assert.ok(text.includes('PersistentKeepalive = 25\n'));
  assert.ok(text.includes('MTU = 1420\n'));
  assert.ok(text.includes('H2 = 456-789\n'));
  assert.ok(text.includes('I1 = <r 23>\n'));
});
test('unsupported node formats fail explicitly rather than exporting a partial link', () => {
  assert.throws(() => share.encode({ ...common, type: 'urltest' }));
  assert.throws(() => share.encode({ ...common, type: 'shadowsocks', shadowtls_enabled: '1' }));
  assert.throws(() => share.encode({ ...cases.at(-1), wireguard_extra_peers: ['broken'] }), /no exportable connection/);
  assert.throws(() => share.encode({ ...cases.at(-1), wireguard_extra_peers: ['{}'] }), /no exportable connection/);
});
test('QR encoder accepts multilingual node links locally', () => {
  const link = share.encode(cases[0]);
  const qr = qrcode.QrCode.encodeText(link, qrcode.QrCode.Ecc.MEDIUM);
  assert.ok(qr.size >= 21); assert.equal(qr.getModule(0, 0), true);
  if (process.env.LIMCORE_QR_FIXTURE) fs.writeFileSync(process.env.LIMCORE_QR_FIXTURE, JSON.stringify({ text: link, size: qr.size, modules: Array.from({ length: qr.size }, (_, y) => Array.from({ length: qr.size }, (_, x) => qr.getModule(x, y))) }));
});
