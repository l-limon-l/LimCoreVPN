/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';

/* MAC matching follows DHCP address changes. A deleted target fails closed. */
function device_routes(config, devices, resolve) {
	let chosen = {};
	for (let i = 0; i < length(devices); i++) {
		const device = devices[i], mac = lc(trim(device.mac || ''));
		if (device.vpn_node && match(mac, /^[0-9a-f]{2}(:[0-9a-f]{2}){5}$/)) chosen[mac] = device.vpn_node;
	}
	config.route ??= {};
	config.route.rules ??= [];
	let position = 0, count = 0;
	// DNS interception remains ahead of device routing, as in the global policy.
	while (config.route.rules[position]?.action === 'hijack-dns') position++;
	const macs = sort(keys(chosen));
	for (let i = 0; i < length(macs); i++) {
		const mac = macs[i];
		const target = resolve(chosen[mac]);
		let rule = { source_mac_address: [mac], action: target ? 'route' : 'reject' };
		if (target) rule.outbound = target;
		splice(config.route.rules, position++, 0, rule);
		count++;
	}
	return count;
}

export { device_routes };
