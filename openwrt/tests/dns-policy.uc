/* SPDX-License-Identifier: GPL-2.0-only */
/* Run with ucode from the repository: ucode openwrt/tests/dns-policy.uc */
'use strict';
import { protect_dns } from '../root/etc/limcore/scripts/dns_policy.uc';

function check(ok, message) {
	if (!ok) die('DNS policy: ' + message + '\n');
}

const config = {
	dns: { servers: [
		{ type: 'local', tag: 'system-dns' },
		{ type: 'udp', tag: 'region-dns', server: '77.88.8.8', detour: 'direct-out' }
	], final: 'system-dns' },
	outbounds: [
		{ type: 'vless', tag: 'proxy', server: 'vpn.example' },
		{ type: 'selector', tag: 'main-out', outbounds: ['proxy', 'direct-out'], default: 'direct-out' },
		{ type: 'direct', tag: 'direct-out' }
	]
};
check(protect_dns(config, true, 'main-out', false), 'did not activate');
check(config.route.rules[0].port === 53, 'DNS rule not first');
check(config.outbounds[0].domain_resolver === 'lc-dns-bootstrap', 'missing bootstrap');
check(config.outbounds[2].domain_resolver == null, 'ordinary direct DNS uses bootstrap');
let tags = {}, servers = {};
for (let server in config.dns.servers) {
	check(!tags[server.tag], 'duplicate tag');
	tags[server.tag] = true;
	servers[server.tag] = server;
	if (server.detour === 'direct-out') {
		check(server.type === 'https' && server.tls.enabled && !server.tls.insecure, 'unsafe bootstrap');
		check(server.server in ['1.1.1.1', '8.8.8.8'], 'bootstrap needs name resolution');
	} else if (server.detour) {
		check(server.detour === 'proxy', 'unsafe selector used for DNS');
	}
}
check(servers['system-dns'].type === 'fallback', 'system resolver retained');
check(servers[servers['region-dns'].servers[0]].type === 'tcp', 'UDP upstream not converted');
const disabled = { outbounds: [{ type: 'direct', tag: 'direct-out' }] };
check(!protect_dns(disabled, true, 'direct-out', false), 'direct-only mode changed');
check(disabled.dns == null, 'direct-only mode mutated');
check(!protect_dns(config, false, 'proxy', false), 'opt out ignored');
check(!protect_dns(config, true, 'proxy', true), 'DPI-only mode changed');
print('ucode DNS policy checks passed\n');
