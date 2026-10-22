/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// This module deliberately uses the common JS/ucode subset. Execute the actual
// policy with ucode's array builtins, without a router's UCI/ubus side effects.
const source = fs.readFileSync(path.resolve(__dirname, '../root/etc/limcore/scripts/dns_policy.uc'), 'utf8');
const scope = vm.createContext({ length: v => v.length, index: (v, x) => v.indexOf(x), push: (a, x) => a.push(x) });
vm.runInContext(source.replace('export function protect_dns', 'function protect_dns'), scope);
const apply = (config, enabled = true, target = 'main-out', dpiOnly = false) => scope.protect_dns(config, enabled, target, dpiOnly);
const plain = value => JSON.parse(JSON.stringify(value));
function fixture() {
  return {
    dns: { servers: [
      { type: 'udp', tag: 'default-dns', server: '192.0.2.53', detour: 'direct-out' },
      { type: 'local', tag: 'system-dns' },
      { type: 'udp', tag: 'russia-dns', server: '77.88.8.8', detour: 'direct-out' },
      { type: 'https', tag: 'pinned-dns', server: 'dns.example', detour: 'pinned-out' },
    ], rules: [{ domain_suffix: 'ru', server: 'russia-dns' }], final: 'system-dns' },
    inbounds: [{ type: 'direct', tag: 'dns-in', listen: '127.0.0.1', listen_port: 15353 }],
    outbounds: [
      { type: 'vless', tag: 'main-out', server: 'vpn.example', server_port: 443, uuid: 'b831381d-6324-4d53-ad4f-8cda48b30811' },
      { type: 'trojan', tag: 'pinned-out', server: 'other.example', server_port: 443, password: 'test' },
      { type: 'direct', tag: 'direct-out' },
    ],
    route: { rules: [{ outbound: 'direct-out' }], default_domain_resolver: 'default-dns', final: 'main-out' },
  };
}
const byTag = config => Object.fromEntries(config.dns.servers.map(s => [s.tag, s]));

test('all resolvers and backups use a VPN; only encrypted bootstrap goes direct', () => {
  const config = fixture();
  assert.equal(apply(config), true);
  const servers = byTag(config);
  for (const server of config.dns.servers) {
    if (server.type === 'fallback') continue;
    if (server.detour === 'direct-out' && server.tag === 'lc-dns-bootstrap-wan') {
      // The WAN resolver is only the bootstrap's last resort (VPN server names), never a general one.
      assert.deepEqual(plain(servers['lc-dns-bootstrap'].servers.slice(-1)), ['lc-dns-bootstrap-wan']);
      assert.equal(config.dns.servers.filter(s => (s.servers || []).includes(server.tag)).length, 1);
    } else if (server.detour === 'direct-out') {
      assert.equal(server.type, 'https');
      assert.match(server.server, /^(1\.1\.1\.1|8\.8\.8\.8)$/);
      assert.equal(server.tls.enabled, true);
      assert.equal(server.tls.insecure, undefined);
    } else {
      assert.ok(['main-out', 'pinned-out'].includes(server.detour));
      assert.notEqual(server.type, 'local');
      assert.notEqual(server.type, 'udp');
    }
  }
  assert.equal(servers['system-dns'].type, 'fallback');
  assert.equal(config.route.rules[0].action, 'hijack-dns');
  assert.equal(config.route.rules[0].port, 53);
  assert.equal(config.route.default_domain_resolver.server, 'lc-dns-vpn');
  assert.equal(config.outbounds[0].domain_resolver, 'lc-dns-bootstrap');
  assert.equal(config.outbounds[2].domain_resolver, undefined);
  assert.deepEqual(plain(config.dns.rules), [{ domain_suffix: 'ru', server: 'russia-dns' }]);
  const pinned = servers[servers['pinned-dns'].servers[0]];
  const backup = servers[servers['pinned-dns'].servers[1]];
  assert.equal(pinned.detour, 'pinned-out');
  for (const tag of backup.servers) assert.equal(servers[tag].detour, 'pinned-out');
});

test('a pool containing a direct fallback cannot carry protected DNS', () => {
  const config = fixture();
  config.outbounds.unshift({ type: 'selector', tag: 'mixed', outbounds: ['main-out', 'direct-out'], default: 'direct-out' });
  assert.equal(apply(config, true, 'mixed'), true);
  const protectedServers = config.dns.servers.filter(s => s.tag.startsWith('lc-dns-vpn-') && s.type === 'https');
  assert.ok(protectedServers.length);
  assert.ok(protectedServers.every(s => s.detour !== 'mixed' && s.detour !== 'direct-out'));
});

test('opt out, direct-only and DPI-only preserve the existing configuration', () => {
  for (const [enabled, dpiOnly] of [[false, false], [true, true]]) {
    const config = fixture(), original = JSON.stringify(config);
    assert.equal(apply(config, enabled, 'main-out', dpiOnly), false);
    assert.equal(JSON.stringify(config), original);
  }
  const direct = { outbounds: [{ type: 'direct', tag: 'direct-out' }] };
  const original = JSON.stringify(direct);
  assert.equal(apply(direct), false);
  assert.equal(JSON.stringify(direct), original);
});

test('custom JSON handles tag collisions and a missing direct-out', () => {
  const config = fixture();
  config.outbounds.pop();
  config.dns.servers.push({ type: 'hosts', tag: 'lc-dns-vpn', predefined: { 'local.test': '192.0.2.1' } });
  assert.equal(apply(config), true);
  const tags = config.dns.servers.map(s => s.tag);
  assert.equal(new Set(tags).size, tags.length);
  assert.ok(config.outbounds.some(s => s.type === 'direct' && s.tag === 'lc-dns-bootstrap-direct'));
  assert.equal(byTag(config)['lc-dns-vpn'].type, 'hosts');
});

test('a cyclic selector is skipped and WireGuard endpoints use encrypted bootstrap', () => {
  const config = { outbounds: [{ type: 'selector', tag: 'loop', outbounds: ['loop'] }],
    endpoints: [{ type: 'wireguard', tag: 'wg', address: ['10.0.0.2/32'], peers: [{ address: 'wg.example', port: 51820 }] }] };
  assert.equal(apply(config, true, 'loop'), true);
  assert.equal(config.endpoints[0].domain_resolver, 'lc-dns-bootstrap');
  assert.equal(byTag(config)['lc-dns-vpn-primary'].detour, 'wg');
});

if (process.env.LIMCORE_DNS_FIXTURE_DIR) {
  fs.mkdirSync(process.env.LIMCORE_DNS_FIXTURE_DIR, { recursive: true });
  const config = fixture();
  apply(config);
  fs.writeFileSync(path.join(process.env.LIMCORE_DNS_FIXTURE_DIR, 'openwrt-dns.json'), JSON.stringify(config));
}
