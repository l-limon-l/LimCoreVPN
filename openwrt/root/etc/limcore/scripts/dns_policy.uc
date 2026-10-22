/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';

/* Runtime policy for generated and custom sing-box JSON. Provider files and
 * UCI nodes stay untouched. Only endpoint bootstrap may bypass the VPN. */
export function protect_dns(config, enabled, preferred, dpi_only) {
	if (!enabled || dpi_only) return false;
	const outbounds = [...(config.outbounds || []), ...(config.endpoints || [])];
	let nodes = {}, used = {};
	for (let i = 0; i < length(outbounds); i++) {
		const node = outbounds[i];
		nodes[node.tag] = node;
		used[node.tag] = true;
	}
	const previous = config.dns?.servers || [];
	for (let i = 0; i < length(previous); i++) used[previous[i].tag] = true;
	function unique(base) {
		let tag = base;
		while (used[tag]) tag = '_' + tag;
		used[tag] = true;
		return tag;
	}
	function tunnel(tag, visiting) {
		const node = nodes[tag];
		if (!node || visiting[tag] || tag === 'byedpi-out' || tag === 'zapret-out') return false;
		if (index(['selector', 'urltest', 'fallback', 'failover'], node.type) >= 0) {
			const children = node.outbounds || [];
			if (!length(children)) return false;
			visiting[tag] = true;
			let safe = true;
			for (let i = 0; i < length(children); i++)
				if (!tunnel(children[i], visiting)) safe = false;
			delete visiting[tag];
			return safe;
		}
		return index(['vless', 'vmess', 'trojan', 'shadowsocks', 'hysteria', 'hysteria2',
			'tuic', 'wireguard', 'amneziawg', 'socks', 'http', 'ssh', 'anytls', 'shadowtls',
			'naive', 'openvpn', 'openconnect', 'trusttunnel'], node.type) >= 0;
	}
	let target = tunnel(preferred, {}) ? preferred : null;
	for (let i = 0; !target && i < length(outbounds); i++)
		if (tunnel(outbounds[i].tag, {})) target = outbounds[i].tag;
	// A direct-only or DPI-desync setup has no tunnel to carry DNS through.
	if (!target) return false;
	config.route = config.route || {};
	config.dns = config.dns || {};
	const bootstrap = unique('lc-dns-bootstrap');
	const protected_dns = unique('lc-dns-vpn');
	let servers = [], pools = {};
	function https(tag, ip, detour) {
		return { type: 'https', tag, server: ip, server_port: 443,
			path: '/dns-query', tls: { enabled: true }, detour };
	}
	let direct = 'direct-out';
	if (!nodes[direct] || nodes[direct].type !== 'direct') {
		direct = unique('lc-dns-bootstrap-direct');
		config.outbounds = config.outbounds || [];
		push(config.outbounds, { type: 'direct', tag: direct });
	}
	const boot_primary = unique('lc-dns-bootstrap-primary');
	const boot_backup = unique('lc-dns-bootstrap-backup');
	push(servers, https(boot_primary, '1.1.1.1', direct));
	push(servers, https(boot_backup, '8.8.8.8', direct));
	let boot = [boot_primary, boot_backup];
	/* Some providers block DoH to the well-known resolvers outright. The WAN's own DNS stays the
	 * last resort for the VPN servers' names only (what it saw before this policy), so the tunnel
	 * still comes up there; everything else keeps going through the VPN. */
	for (let i = 0; i < length(previous); i++) {
		const old = previous[i];
		if (old.tag === 'default-dns' && index(['udp', 'tcp', 'tls', 'https'], old.type) >= 0 && old.server) {
			const wan = unique('lc-dns-bootstrap-wan');
			push(servers, { ...old, tag: wan, detour: direct });
			push(boot, wan);
			break;
		}
	}
	push(servers, { type: 'fallback', tag: bootstrap, servers: boot, strategy: 'sequential', timeout: '6s' });
	function pool(detour, tag) {
		if (pools[detour]) return pools[detour];
		const primary = unique('lc-dns-vpn-primary');
		const backup = unique('lc-dns-vpn-backup');
		push(servers, https(primary, '1.1.1.1', detour));
		push(servers, https(backup, '8.8.8.8', detour));
		const name = tag || unique('lc-dns-vpn-pool');
		push(servers, { type: 'fallback', tag: name, servers: [primary, backup], strategy: 'sequential', timeout: '6s' });
		pools[detour] = name;
		return name;
	}
	pool(target, protected_dns);
	// Preserve pinned exits and domain-specific DNS. A resolver gets backups
	// on its own VPN exit; system/WAN DNS becomes a protected pool alias.
	for (let i = 0; i < length(previous); i++) {
		const old = previous[i];
		if (index(['hosts', 'fakeip', 'fallback'], old.type) >= 0) {
			push(servers, old);
			continue;
		}
		if (old.tag === 'default-dns' || old.tag === 'system-dns') {
			push(servers, { type: 'fallback', tag: old.tag, servers: [protected_dns] });
			continue;
		}
		if (index(['udp', 'tcp', 'tls', 'https', 'quic', 'h3'], old.type) >= 0) {
			const detour = tunnel(old.detour, {}) ? old.detour : target;
			const backup = pool(detour, null);
			const upstream = { ...old, tag: unique('lc-dns-upstream'), detour, domain_resolver: bootstrap };
			if (upstream.type === 'udp') upstream.type = 'tcp';
			push(servers, upstream);
			push(servers, { type: 'fallback', tag: old.tag, servers: [upstream.tag, backup], strategy: 'sequential', timeout: '6s' });
		} else {
			push(servers, { type: 'fallback', tag: old.tag, servers: [protected_dns] });
		}
	}
	for (let i = 0; i < length(outbounds); i++) {
		const node = outbounds[i];
		if (tunnel(node.tag, {}) && index(['selector', 'urltest', 'fallback', 'failover'], node.type) < 0)
			node.domain_resolver = bootstrap;
	}
	config.dns.servers = servers;
	config.dns.final = config.dns.final || protected_dns;
	config.route.default_domain_resolver = { server: protected_dns };
	config.route.rules = [{ port: 53, action: 'hijack-dns' }, ...(config.route.rules || [])];
	return true;
};
