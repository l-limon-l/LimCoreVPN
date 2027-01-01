/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';

const MAC_RE = /^[0-9a-f]{2}(:[0-9a-f]{2}){5}$/;

/* A device's VPN mode: '' follows the router, 'node' goes through its own node, 'direct'
 * skips the VPN, 'block' has no internet. Devices saved by 2.3.11 carry only vpn_node. */
function device_mode(device) {
	const mode = device?.vpn_mode;
	if (mode in ['node', 'direct', 'block'])
		return (mode !== 'node' || device.vpn_node) ? mode : '';
	return device?.vpn_node ? 'node' : '';
}

function device_mac(device) {
	const mac = lc(trim(device?.mac || ''));
	/* ^ and $ stop at newlines in some releases of ucode */
	return (length(mac) == 17 && match(mac, MAC_RE)) ? mac : null;
}

/* MAC matching follows DHCP address changes. A deleted target fails closed. */
function device_routes(config, devices, resolve, beforeRoutes) {
	let chosen = {};
	for (let i = 0; i < length(devices); i++) {
		const device = devices[i], mac = device_mac(device);
		if (mac && device_mode(device) === 'node') chosen[mac] = device.vpn_node;
	}
	config.route ??= {};
	config.route.rules ??= [];
	let position = 0, rejected = [], routes = [];
	// DNS interception remains ahead of device routing, as in the global policy.
	while (config.route.rules[position]?.action === 'hijack-dns') position++;
	// Only successful device routes may be overridden. A device whose
	// assigned node disappeared must still be rejected, even for a bypass.
	const macs = sort(keys(chosen));
	for (let i = 0; i < length(macs); i++) {
		const mac = macs[i];
		const target = resolve(chosen[mac]);
		let rule = { source_mac_address: [mac], action: target ? 'route' : 'reject' };
		if (target) rule.outbound = target;
		push(!target && length(beforeRoutes) ? rejected : routes, rule);
	}
	splice(config.route.rules, position, 0, ...rejected, ...(beforeRoutes ?? []), ...routes);
	return length(macs);
}

export { device_routes, device_mode, device_mac };
