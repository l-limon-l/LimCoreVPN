/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
import { device_routes } from '../root/etc/limcore/scripts/device_routes.uc';
function check(ok, message) { if (!ok) die('Device routing: ' + message + '\n'); }
const config = { route: { rules: [{ action: 'hijack-dns', port: 53 }, { domain_suffix: ['example'], action: 'route', outbound: 'direct' }] } };
const count = device_routes(config, [
 { mac: 'AA:BB:CC:DD:EE:01', vpn_node: 'node1' },
 { mac: 'aa:bb:cc:dd:ee:02', vpn_node: 'deleted' },
 { mac: 'aa:bb:cc:dd:ee:03', vpn_node: '' },
 { mac: 'invalid', vpn_node: 'node1' }
], (sid) => sid === 'node1' ? 'cfg-node1-out' : null);
check(count === 2, 'invalid or inherited device received a route');
check(config.route.rules[0].action === 'hijack-dns', 'device rule bypassed DNS interception');
check(config.route.rules[1].source_mac_address[0] === 'aa:bb:cc:dd:ee:01', 'MAC normalization');
check(config.route.rules[1].outbound === 'cfg-node1-out', 'wrong node');
check(config.route.rules[2].action === 'reject', 'deleted node silently fell back to another route');
check(config.route.rules[3].domain_suffix[0] === 'example', 'global routing rules lost');
const unchanged = { route: { rules: [{ action: 'route', outbound: 'main-out' }] } };
check(device_routes(unchanged, [], () => null) === 0 && length(unchanged.route.rules) === 1, 'default config changed');
print('PASS: MAC routing, DNS precedence, deleted-node rejection and inherited defaults');
