/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2024-2026 l_limon_l
 */

'use strict';
'require dom';
'require fs';
'require poll';
'require rpc';
'require uci';
'require ui';

'require limcore';
'require limcore.node-share as nodeShare';
'require limcore.service-catalog as serviceCatalog';

/* The server list and connection pane share the router's saved node, pool and live
 * selection. Statistics uses the same service and core counters. */
const callPromo = rpc.declare({ object: 'luci.limcore', method: 'promo', nobatch: true, expect: { '': {} } });

function promoStrip() {
	const strip = E('div', { 'class': 'lc-promo-strip' });
	strip.hidden = true;
	const lang = (document.documentElement.lang || navigator.language || 'en').split(/[-_]/)[0].toLowerCase();
	const text = value => {
		const str = typeof value === 'string' ? value : value?.[lang] || value?.en || value?.ru;
		return typeof str === 'string' ? str.trim() : '';
	};
	const visible = obj => obj && obj.show !== false && obj.show !== 0;
	function card(item) {
		if (!visible(item) || (Array.isArray(item.platforms) && item.platforms.length && !item.platforms.includes('openwrt'))) return null;
		let url;
		try { url = new URL(item.url); } catch (_) { return null; }
		if (url.protocol !== 'https:' || url.username || url.password) return null;
		const link = E('a', { 'class': 'lc-promo', href: url.href, target: '_blank', rel: 'noopener noreferrer' });
		const icon = E('span', { 'class': 'lc-promo-icon' });
		const title = text(item.title) || url.hostname;
		icon.textContent = Array.from(title)[0].toUpperCase();
		const src = text(item.icon);
		if (/^icons\/[\w.-]+$/.test(src) || /^https:\/\/limcore\.cc\/updates\/promo\/icons\/[\w.-]+$/.test(src)) {
			const img = E('img', { alt: '', referrerpolicy: 'no-referrer' });
			img.onload = () => icon.replaceChildren(img);
			img.src = new URL(src, 'https://limcore.cc/updates/promo/').href;
		}
		const copy = E('span', { 'class': 'lc-promo-copy' });
		const name = E('strong'), description = E('span');
		name.textContent = title;
		description.textContent = text(item.subtitle) || url.hostname;
		copy.append(name, description);
		link.append(icon, copy, E('span', { 'aria-hidden': 'true' }, '↗'));
		return link;
	}
	async function refresh(attempt = 0) {
		if (!strip.isConnected || document.hidden) return;
		const data = await L.resolveDefault(callPromo(), null);
		if (!strip.isConnected) return;
		if (data?.pending && attempt < 5) {
			setTimeout(() => refresh(attempt + 1), [500, 1000, 2000, 3000, 4000][attempt]);
			return;
		}
		const cards = visible(data) && Array.isArray(data.cards) ? data.cards.map(card).filter(Boolean) : [];
		strip.replaceChildren(...cards);
		strip.hidden = !cards.length;
	}
	setTimeout(() => refresh(), 0);
	limcore.pagePoll(() => refresh(), 900);
	return strip;
}

const callServiceList = rpc.declare({
	object: 'service',
	method: 'list',
	params: ['name'],
	reject: true,
	nobatch: true
});

const callServiceInit = rpc.declare({
	object: 'rc',
	method: 'init',
	params: ['name', 'action'],
	expect: { '': {} }
});

const callActiveNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_active_node',
	params: ['tag', 'passive'],
	nobatch: true,
	expect: { '': {} }
});

const callOverviewStats = rpc.declare({
	object: 'luci.limcore',
	method: 'overview_stats',
	nobatch: true,
	expect: { '': {} }
});

const callSessionAccess = rpc.declare({
	object: 'session', method: 'access',
	params: ['scope', 'object', 'function'], expect: { access: false }
});

const callDevices = rpc.declare({
	object: 'luci.limcore',
	method: 'devices',
	nobatch: true,
	expect: { '': {} }
});

const callSelectNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_select_node',
	params: ['tag', 'name'],
	expect: { '': {} }
});

const callNodesProbeStart = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_start',
	params: ['targets'],
	expect: { '': {} }
});

const callNodesProbeStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_status',
	expect: { '': {} }
});

const callSpeedtestStart = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_start',
	params: ['targets'],
	expect: { '': {} }
});

const callSpeedtestStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_status',
	expect: { '': {} }
});

const callSpeedtestStop = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_stop',
	expect: { '': {} }
});

const callCheckAll = rpc.declare({
	object: 'luci.limcore',
	method: 'check_all_updates',
	params: ['refresh'],
	expect: { '': {} }
});

/* Lucide icons (ISC), as the LimCore apps draw them. */
const ICONS = {
	add: '<path d="M5 12h14M12 5v14"/>',
	refresh: '<path d="M3 11a9 9 0 0 1 15-6l3 3m0-5v5h-5m5 5a9 9 0 0 1-15 6l-3-3m0 5v-5h5"/>',
	down: '<path d="m6 9 6 6 6-6"/>',
	search: '<circle cx="10.5" cy="10.5" r="7"/><path d="m16 16 5 5"/>',
	sort: '<path d="M3 6h12M3 12h8M3 18h4M17 10v11m-4-4 4 4 4-4"/>',
	spark: '<path d="M13 2 4 14h7l-1 8 10-13h-8Z"/>',
	route: '<circle cx="6" cy="6" r="3"/><circle cx="18" cy="18" r="3"/><path d="M9 6h8a3 3 0 0 1 0 6H7a3 3 0 0 0 0 6h8"/>',
	shield: '<path d="M12 2 3.5 5.5V12q0 6 8.5 10 8.5-4 8.5-10V5.5Z"/><path d="m8 12 3 3 5-6"/>',
	power: '<path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.77.04"/>',
	chevron: '<path d="m9 18 6-6-6-6"/>',
	pencil: '<path d="M21.17 6.81a1 1 0 0 0-3.99-3.99L3.84 16.17a2 2 0 0 0-.5.83l-1.32 4.35a.5.5 0 0 0 .62.62l4.35-1.32a2 2 0 0 0 .83-.5z"/>',
	share: '<path d="M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8"/><path d="m16 6-4-4-4 4"/><path d="M12 2v13"/>',
	timer: '<path d="M10 2h4"/><path d="M12 14l3-3"/><circle cx="12" cy="14" r="8"/>',
	gauge: '<path d="m12 14 4-4"/><path d="M3.34 19a10 10 0 1 1 17.32 0"/>',
	more: '<circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/><circle cx="5" cy="12" r="1"/>',
	gear: '<path d="M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z"/><circle cx="12" cy="12" r="3"/>'
};

function svgIcon(name, size) {
	const wrap = E('span', { 'aria-hidden': 'true', 'style': 'display:inline-flex' });
	wrap.innerHTML = '<svg width="%d" height="%d" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">%s</svg>'
		.format(size || 16, size || 16, ICONS[name]);
	return wrap;
}


const MODES = {
	proxy_banned_ru: _('Russia'),
	global: _('Global'),
	custom: _('Custom routing'),
	custom_json: _('Custom JSON')
};

const MODE_HINTS = {
	proxy_banned_ru: _('Blocked sites through the VPN, the rest direct'),
	global: _('Everything through the VPN'),
	custom: _('Your own rules'),
	custom_json: _('Your own core config')
};

const SOURCES = {
	refilter: 'Re:filter', itdog_russia_inside: 'itdog', youtube: 'YouTube', discord: 'Discord', telegram: 'Telegram',
	ai: _('AI'), google_ai: 'Google AI', spotify: 'Spotify', github: 'GitHub', aws: 'AWS', meta: 'Meta', twitter: 'X'
};

const PROTOCOLS = {
	vless: 'VLESS', vmess: 'VMess', trojan: 'Trojan', shadowsocks: 'Shadowsocks', hysteria: 'Hysteria',
	hysteria2: 'Hysteria2', tuic: 'TUIC', wireguard: 'WireGuard', amneziawg: 'AmneziaWG', socks: 'SOCKS',
	http: 'HTTP', ssh: 'SSH', anytls: 'AnyTLS', shadowtls: 'ShadowTLS', naive: 'Naive', trusttunnel: 'TrustTunnel',
	openvpn: 'OpenVPN', openconnect: 'OpenConnect', urltest: _('Group')
};

const TRANSPORTS = { ws: 'WS', grpc: 'gRPC', xhttp: 'XHTTP', httpupgrade: 'HTTPUpgrade', http: 'HTTP', quic: 'QUIC' };

function nodeLabel(sid) {
	return uci.get('limcore', sid, 'label') || sid;
}

/* "VLESS · Reality", "Trojan · TLS", "VLESS · XHTTP": what the server is, at a glance. */
function protoLabel(n) {
	const parts = [ PROTOCOLS[n.type] || (n.type || '').toUpperCase() ];
	if (n.type === 'urltest') {
		const members = L.toArray(n.urltest_nodes).length;
		return members ? '%s · %d'.format(parts[0], members) : parts[0];
	}
	if (n.transport) parts.push(TRANSPORTS[n.transport] || n.transport.toUpperCase());
	else if (['vless', 'vmess', 'trojan'].includes(n.type)) parts.push('TCP');
	if (n.tls_reality === '1') parts.push('REALITY');
	else if (n.tls === '1' && !n.transport) parts.push('TLS');
	return parts.join(' / ');
}

/* The node behind a sing-box outbound tag, as the settings pages name it. */
function tagLabel(tag) {
	const m = tag && tag.match(/^cfg-(.+)-out$/);
	return m ? nodeLabel(m[1]) : tag;
}

function fmtBytes(b) {
	if (b < 1024) return _('%d B').format(b);
	if (b < 1048576) return _('%s kB').format(Math.round(b / 1024));
	const gb = b / 1073741824;
	if (gb >= 100) return _('%d GB').format(Math.round(gb));
	if (gb >= 1) return _('%s GB').format(gb.toFixed(1));
	return _('%d MB').format(Math.round(b / 1048576));
}

function fmtRate(bytesPerSec) {
	const mbit = bytesPerSec * 8 / 1000000;
	if (mbit >= 100) return _('%s Mbit/s').format(mbit.toFixed(0));
	if (mbit >= 0.1) return _('%s Mbit/s').format(mbit.toFixed(1));
	return _('%s kbit/s').format((bytesPerSec * 8 / 1000).toFixed(0));
}

function fmtUptime(s) {
	const d = Math.floor(s / 86400), h = Math.floor(s % 86400 / 3600), m = Math.floor(s % 3600 / 60);
	if (d) return _('%d d %d h').format(d, h);
	if (h) return _('%d h %d min').format(h, m);
	return _('%d min').format(m);
}

// Show the saved setting immediately. The overview snapshot reports the kernel
// modules without launching sing-box to inspect its build tags.
function modePicker(mode) {
	const custom = mode === 'custom_json';
	const routing = E('a', {
		'class': 'lc-mode', title: _('Routing'),
		href: L.url('admin/vpn/limcore/routing') + '?tab=routing' + (custom ? '' : '&field=proxy_mode')
	}, [ E('span', {}, MODES[mode] || mode), svgIcon('chevron', 15) ]);
	if (custom) return { el: routing, update() {} };

	const names = {
		redirect: _('Redirect TCP'), redirect_tproxy: _('Redirect TCP + TProxy UDP'),
		redirect_tun: _('Redirect TCP + Tun UDP'), tun: _('Tun TCP/UDP')
	};
	let saved = uci.get('limcore', 'config', 'proxy_mode') || 'redirect_tproxy';
	const label = (key) => names[key] || key;
	const caption = E('span', { 'aria-hidden': 'true' }, label(saved));
	const select = E('select', { 'class': 'lc-mode-select', 'aria-label': _('Proxy mode'), disabled: '' },
		E('option', { value: saved }, label(saved)));
	const note = E('small', { 'class': 'lc-mode-warning', role: 'status' });
	const el = E('div', { 'class': 'lc-modes' }, [
		E('div', { 'class': 'lc-quick-mode' }, [ caption, svgIcon('down', 15), select ]),
		routing, note
	]);
	const available = new Set();
	const update = async ({ lc_has_tproxy: tproxy, lc_has_tun: tun }) => {
		if (typeof tproxy !== 'boolean' || typeof tun !== 'boolean') {
			note.textContent = _('LimCore RPC did not report kernel modules. The saved mode is shown. Reload the page to retry.');
			return;
		}
		available.add('redirect');
		if (tproxy) available.add('redirect_tproxy');
		if (tun) { available.add('redirect_tun'); available.add('tun'); }
		if (!available.has(saved))
			note.textContent = _('The saved mode is unavailable on this router.');
		select.replaceChildren(...Array.from(new Set([saved, ...available]), key =>
			E('option', { value: key, disabled: available.has(key) ? null : '' }, label(key))));
		select.value = saved;
		// Check the same package write permission as a LuCI form.Map. The
		// connection and list remain usable while this answer is pending.
		if (select.options.length > 1 && L.hasViewPermission())
			select.disabled = !await L.resolveDefault(callSessionAccess('uci', 'limcore', 'write'), false);
	};
	select.addEventListener('change', async () => {
		const next = select.value;
		select.value = saved;
		if (select.disabled || next === saved || !available.has(next)) return;
		if (!await limcore.ask(_('Switch to %s? The VPN connection may drop for a few seconds.').format(label(next)), _('Switch mode'))) return;
		select.disabled = true;
		try {
			// LuCI applies all pending packages. Never include unrelated changes
			// when using the shortcut. Leave routing, UDP and DNS settings intact.
			if (await limcore.hasPendingChanges()) {
				ui.addNotification(null, E('p', {}, _('Apply or revert the pending LuCI changes first.')), 'warning');
				return;
			}
			await uci.callSet('limcore', 'config', { proxy_mode: next });
			await ui.changes.apply(true);
			saved = next;
			caption.textContent = label(next);
			select.value = next;
			note.textContent = '';
		} catch (err) {
			ui.addNotification(null, E('p', {}, [ _('Could not save: %s').format(err.message || _('RPC error')) ]), 'error');
		} finally {
			select.disabled = false;
		}
	});
	return { el, update };
}

return limcore.configView({
	render() {
		// The list renders from UCI without waiting for the background checks.
		let running = null, info = null;
		const classic = limcore.desktopOption('layout') === 'classic';
		const statsOnly = new URLSearchParams(location.search).get('panel') === 'stats';
		const mode = uci.get('limcore', 'config', 'routing_mode') || 'proxy_banned_ru';
		/* The servers inside a provider's auto-select group are its business, not choices of
		 * their own: they are reached through the group. The stats panel looks up the
		 * current server by ID and needs neither a list of cards nor their actions. */
		const nodes = statsOnly ? [] : uci.sections('limcore', 'node').filter((n) => !n.member_of);
		const subscriptions = statsOnly ? [] : L.toArray(uci.get('limcore', 'subscription', 'subscription_url'));
		const mainNode = uci.get('limcore', 'config', 'main_node') || 'nil';
		const main = uci.get('limcore', mainNode);
		const hasMain = main?.['.type'] === 'node' && !main.member_of;
		const channel = uci.get('limcore', 'config', 'update_channel') === 'dev' ? 'dev' : 'release';

		/* --- status ------------------------------------------------------------------- */
		const powerBtn = E('button', { 'class': 'lc-ov-power', 'type': 'button' }, [ svgIcon('power', 68), svgIcon('shield', 68) ]);
		const titleEl = E('div', { 'class': 'lc-ov-title', 'role': 'status' }, '…');
		const viaName = E('strong', {}, '');
		const badge = E('div', { 'class': 'lc-badge' });
		const showName = (label) => {
			const name = limcore.renderNodeLabel(label);
			const flag = name.querySelector('.lc-node-flag');
			dom.content(badge, flag || svgIcon('route', 26));
			dom.content(viaName, name);
		};
		const viaPing = E('span', { 'class': 'lc-ov-ping mono' }, '');
		const jump = classic && !statsOnly ? E('button', {
			type: 'button', 'class': 'lc-locate', disabled: '',
			title: _('Show in server list'), 'aria-label': _('Show in server list')
		}, [ viaName, svgIcon('chevron', 14) ]) : null;
		const viaEl = E('div', { 'class': 'lc-ov-via' }, [ jump || viaName, viaPing ]);
		const howEl = E('div', { 'class': 'muted', 'style': 'font-size:12px' }, '');
		const offEl = E('div', { 'class': 'muted lc-state-detail', 'style': 'display:none' }, '');
		let howText = '', uptimeText = '';
		const paintHow = () => { howEl.textContent = [ howText, uptimeText ].filter((x) => x).join(' · '); };

		const meter = (label, totalLabel) => {
			const v = E('div', { 'class': 'v' }, '—');
			const total = E('span', {}, '—');
			const line = document.createElementNS('http://www.w3.org/2000/svg', 'polyline');
			line.setAttribute('fill', 'none');
			line.setAttribute('stroke', 'currentColor');
			line.setAttribute('stroke-width', '1.5');
			line.setAttribute('stroke-linejoin', 'round');
			line.setAttribute('opacity', '.6');
			line.setAttribute('points', '0,22 120,22');
			const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
			svg.setAttribute('viewBox', '0 0 120 24');
			svg.setAttribute('preserveAspectRatio', 'none');
			svg.setAttribute('aria-hidden', 'true');
			svg.appendChild(line);
			return { v, total, line, hist: [], el: E('div', { 'class': 'lc-ov-meter' }, [
				E('div', { 'class': 'muted' }, label), v, svg,
				E('div', { 'class': 'lc-meter-total' }, [ E('span', { 'class': 'muted' }, totalLabel), total ])
			]) };
		};
		const downM = meter(_('Download speed'), _('Downloaded')), upM = meter(_('Upload speed'), _('Uploaded'));
		const drawMeter = (m, rate) => {
			m.hist.push(rate);
			if (m.hist.length > 30) m.hist.shift();
			m.v.textContent = (rate == null) ? '—' : fmtRate(rate);
			const max = Math.max(1, ...m.hist.map((x) => x || 0));
			const n = m.hist.length;
			m.line.setAttribute('points', m.hist.map((x, i) =>
				'%s,%s'.format(n > 1 ? (i * 120 / (n - 1)).toFixed(1) : '120', (22 - (x || 0) / max * 20).toFixed(1))).join(' '));
		};

		let switching = false;
		const paintPower = (pending = false) => {
			if (switching) return;
			const on = running === true;
			const unknown = running == null || (!on && !info);
			const missing = mode !== 'custom' && mode !== 'custom_json' &&
				!hasMain && mainNode !== 'urltest';
			powerBtn.disabled = unknown || (!on && (!info?.installed || missing));
			powerBtn.classList.toggle('on', on);
			titleEl.textContent = unknown ? (pending ? _('Checking…') : _('Connection status unavailable'))
				: on ? _('Connected') : info.enabled ? _('Starting…') : _('Not connected');
			powerBtn.setAttribute('aria-label', unknown ? titleEl.textContent : on ? _('Turn the VPN off') : _('Turn the VPN on'));
			if (unknown) powerBtn.removeAttribute('aria-pressed');
			else powerBtn.setAttribute('aria-pressed', String(on));
			viaEl.hidden = !nodes.length;
			howEl.style.display = on ? '' : 'none';
			offEl.style.display = 'none';
			if (!unknown && !on) {
				if (!info.installed) {
					titleEl.textContent = _('Core not installed');
					dom.content(offEl, E('a', { href: L.url('admin/vpn/limcore/system/core') }, _('Core and updates')));
				} else if (missing) {
					titleEl.textContent = _('Not connected');
					offEl.textContent = nodes.length ? _('Choose a server to connect.') : _('Add a server to connect.');
				} else if (info.enabled) {
					dom.content(offEl, E('a', { href: L.url('admin/vpn/limcore/system/diagnostics') }, _('Diagnostics')));
				} else return;
				offEl.style.display = '';
			}
		};
		paintPower(true);

		powerBtn.addEventListener('click', async () => {
			const on = !powerBtn.classList.contains('on');
			if (!on && !await limcore.ask(_('Turn the VPN off? Traffic will go directly, without the VPN, until it is switched back on.'), _('Disable')))
				return;
			switching = true;
			markLive();
			powerBtn.disabled = true;
			titleEl.textContent = on ? _('Starting…') : _('Stopping…');
			/* enable/disable as well as start/stop, and first: a switch left off should stay
			 * off across a reboot, and stopping a running core outlasts rpcd's wait. */
			const steps = on ? [ 'enable', 'start' ] : [ 'disable', 'stop' ];
			return steps.reduce((p, a) => p.then(() => callServiceInit('limcore', a).then((reply) => {
				if (reply?.result === false || reply?.error) throw new Error(reply.error || a);
			})), Promise.resolve())
				.then(() => window.setTimeout(() => location.reload(), 1500))
				.catch((err) => {
					switching = false;
					running = null;
					paintPower();
					ui.addNotification(null, E('p', {}, err.message || _('Check failed')), 'error');
					return refreshSvc();
				});
		});

		const meters = E('div', {
			'class': 'lc-ov-meters',
			title: _('Only traffic handled by the main LimCore process is counted. Direct traffic bypassing it and separate server tests are excluded.')
		}, [ downM.el, upM.el ]);
		const ping = E('button', { 'class': 'lc-ping', type: 'button', disabled: '' }, _('Ping test'));
		const picker = modePicker(mode);
		const hero = E('section', { 'class': 'lc-ov-hero', 'aria-label': _('Status') }, [
			picker.el,
			E('div', { 'class': 'lc-ov-state' }, [ powerBtn, titleEl, howEl, offEl ]),
			meters,
			nodes.length ? E('div', { 'class': 'lc-selected' }, [ badge, viaEl, ping ]) : ''
		]);
		meters.hidden = true;

		/* Speed from the core's byte counters, two polls apart. */
		const duration = E('span', {}, '—');
		let lastStats = null, readingStats = false;
		const refreshStats = async () => {
			if (document.hidden || !running || readingStats || switching) return;
			readingStats = true;
			const st = await L.resolveDefault(callOverviewStats(), null);
			readingStats = false;
			if (!running || switching) return;
			const uptime = st?.running ? st.uptime : null;
			duration.textContent = uptime != null ? fmtUptime(uptime) : '—';
			uptimeText = uptime != null ? _('running for %s').format(duration.textContent) : '';
			paintHow();
			if (!st?.running || st.down == null || st.up == null) {
				lastStats = null;
				downM.total.textContent = upM.total.textContent = '—';
				drawMeter(downM, null); drawMeter(upM, null);
				return;
			}
			// A background tab can miss many polls. Don't turn a long gap or a
			// restarted core into a misleading instantaneous speed.
			const now = performance.now();
			if (lastStats && now - lastStats.at <= 10000 &&
				(uptime == null || lastStats.uptime == null || uptime >= lastStats.uptime) &&
				st.down >= lastStats.down && st.up >= lastStats.up && now > lastStats.at) {
				const dt = (now - lastStats.at) / 1000;
				drawMeter(downM, (st.down - lastStats.down) / dt);
				drawMeter(upM, (st.up - lastStats.up) / dt);
			} else {
				downM.hist.length = upM.hist.length = 0;
				drawMeter(downM, null); drawMeter(upM, null);
			}
			downM.total.textContent = fmtBytes(st.down);
			upM.total.textContent = fmtBytes(st.up);
			lastStats = { at: now, uptime, down: st.down, up: st.up };
		};

		/* --- nodes, in the order the subscriptions give them ------------------------------ */
		const AUTO = 'main-urltest-out';
		const isPool = (mainNode === 'urltest');
		const groupMain = hasMain && main.type === 'urltest';
		/* Only members that still exist: a pool keeps the names of nodes a removed
		 * subscription took with it. */
		const nodeIds = new Set(nodes.map(n => n['.name']));
		const pool = statsOnly ? [] : L.toArray(uci.get('limcore', 'config', 'main_urltest_nodes'))
			.filter(sid => nodeIds.has(sid));

		// Saving a main node or a URLTest pool applies the entire LuCI queue.
		// Keep a second click from starting a competing save during the check.
		let savingNode = false;
		const saveNode = async (values, report, stillEditing = () => true) => {
			if (savingNode) return;
			savingNode = true;
			try {
				if (await limcore.hasPendingChanges()) {
					report(_('Apply or revert the pending LuCI changes first.'));
					return;
				}
				if (!stillEditing()) return;
				for (const [key, value] of Object.entries(values))
					uci.set('limcore', 'config', key, value);
				await uci.save();
				await ui.changes.apply(true);
				return true;
			} catch (error) {
				report(_('Could not save: %s').format(error?.message || _('RPC error')));
			} finally {
				savingNode = false;
			}
		};

		const choose = async (tile, sid) => {
			if (savingNode || running == null || tile.classList.contains?.('busy'))
				return;
			/* Turning on a pool that has no members yet means choosing them first. */
			if (sid === null && !pool.length)
				return editPool();
			if (running && isPool && (sid === null || pool.includes(sid))) {
				/* The pool keeps running and only the pick changes: no restart. */
				tile.classList.add('busy');
				return L.resolveDefault(callSelectNode('main-out', sid ? 'cfg-' + sid + '-out' : AUTO), {}).then((ret) => {
					tile.classList.remove('busy');
					if (!ret || ret.result !== true)
						ui.addNotification(null, E('p', ret?.error || _('Could not switch')), 'error');
					return refreshActive();
				});
			}
			// Without a core, persist the main node and keep the pool list for later.
			if (mainNode === (sid || 'urltest') && !(running && isPool))
				return;
			const target = sid ? nodeLabel(sid) : _('Best node');
			if (running) {
				// An older LuCI language catalogue may still be cached after an upgrade.
				const action = _('Switch server');
				const label = action === 'Switch server' && _('Save & Apply') !== 'Save & Apply' ? _('Save & Apply') : action;
				if (!await limcore.ask(_('Make %s the main node? LimCore restarts and the connection drops for a few seconds.').format(target), label))
					return;
			}
			tile.classList.add('busy');
			return saveNode({ main_node: sid || 'urltest' },
				message => ui.addNotification(null, E('p', {}, message), 'warning'))
				.finally(() => tile.classList.remove('busy'));
		};

		const mini = (iconName, title, onClick, href, caption) => E(href ? 'a' : 'button', {
			'class': 'lc-ov-mini', 'type': href ? null : 'button', 'href': href || null,
			'title': title, 'aria-label': title,
			'click': (ev) => { ev.stopPropagation(); return onClick ? onClick(ev) : null; }
		}, [svgIcon(iconName, 16), caption ? E('span', {}, caption) : '']);

		const liveHashes = subscriptions.map(url => limcore.calcStringMD5(url.replace(/#.*$/, '')));

		const subscriptionIds = new Set(liveHashes);
		const makeTile = (sid, label, sub) => {
			const delay = E('span', { 'class': 'lc-ov-ping mono' }, '');
			const speed = E('span', { 'class': 's mono' }, '');
			const proto = E('span', { 'class': 'p mono' }, sub);
			const tools = E('span', { 'class': 'lc-ov-tools', id: 'lc-tools-' + (sid || 'pool') });
			const more = sid ? E('button', {
				'class': 'lc-ov-mini lc-ov-more', type: 'button', title: _('Show server actions'), 'aria-label': _('Show server actions') + ' · ' + label,
				'aria-expanded': 'false', 'aria-controls': tools.id,
				click: (ev) => {
					ev.stopPropagation();
					more.setAttribute('aria-expanded', String(tile.classList.toggle('open')));
				}
			}, svgIcon('chevron', 15)) : '';
			const name = limcore.renderNodeLabel(label);
			const flag = name.querySelector('.lc-node-flag');
			const select = E('button', { type: 'button', 'class': 'lc-ov-select', 'aria-pressed': 'false' }, [
				flag || svgIcon(sid ? 'route' : 'spark', 20),
				E('span', { 'class': 'lc-meta' }, [ name, proto, speed ]),
				delay
			]);
			const tile = E('div', { 'class': 'lc-ov-node' + (sid ? '' : ' auto'), 'title': label }, [ select, more, tools ]);
			const row = { sid, delay, speed, proto, tile, select, name: name.textContent.trim(), protocol: sub,
				searchText: (label + ' ' + sub).toLowerCase() };
			select.addEventListener('click', () => choose(tile, sid));
			/* One node's delay or speed on its own, without choosing it: the click stops here. */
			if (sid) {
				if (!subscriptionIds.has(uci.get('limcore', sid, 'grouphash')))
					tools.appendChild(mini('pencil', _('Edit node'), null,
						L.url('admin/vpn/limcore/node') + '?edit=' + encodeURIComponent(sid), _('Edit')));
				tools.appendChild(mini('share', _('Export node'), () => nodeShare.show(sid), null, _('Export')));
				row.delayButton = mini('timer', _('Check the delay of this node'), () => runDelay([ row ]), null, _('Ping'));
				tools.appendChild(row.delayButton);
				row.speedButton = mini('gauge', _('Check the speed of this node'), () => runSpeed([ row ]), null, _('Speed'));
				tools.appendChild(row.speedButton);
			}
			return row;
		};

		const nodeRows = nodes.map((n) => makeTile(n['.name'], nodeLabel(n['.name']), protoLabel(n)));

		/* A single shared pool can mix nodes from several subscriptions. */
		const autoTile = makeTile(null, _('Best node'), pool.length
			? _('Picks the fastest of %d and leaves a node that stops answering').format(pool.length)
			: _('Choose servers for automatic selection'));
		autoTile.proto.classList.remove('mono');
		if (pool.length) {
			const edit = mini('gear', _('Pick the nodes'), () => editPool());
			edit.classList.add('lc-pool-edit');
			autoTile.tile.appendChild(edit);
		}

		/* Which nodes the pool measures and picks from, grouped the way the tiles are. */
		const editPool = () => {
			const checks = {};
			const err = E('p', { 'class': 'lc-pool-error', role: 'alert' }, '');
			const body = groups.filter((g) => g.rows.length).map((g) => {
				const picks = orderedRows(g.rows).map((r) => {
					const cb = E('input', { 'type': 'checkbox', 'checked': pool.includes(r.sid) ? '' : null });
					checks[r.sid] = cb;
					return E('label', { 'class': 'lc-ov-pick' }, [ cb, ' ', limcore.renderNodeLabel(nodeLabel(r.sid)) ]);
				});
				const allChecked = () => g.rows.every((r) => checks[r.sid].checked);
				const toggle = E('button', { type: 'button', 'class': 'lc-pool-toggle' });
				const update = () => {
					err.textContent = '';
					toggle.textContent = allChecked() ? _('Uncheck all') : _('Check all');
				};
				toggle.addEventListener('click', () => {
					const on = !allChecked();
					for (const r of g.rows) checks[r.sid].checked = on;
					update();
				});
				update();
				return E('div', { 'class': 'lc-ov-poolgrp' }, [
					E('div', { 'class': 'lc-ov-poolhead' }, [
						E('strong', {}, limcore.renderNodeLabel(g.title)),
						picks.length > 1 ? toggle : ''
					]),
					E('div', { 'class': 'lc-ov-picks', change: update }, picks)
				]);
			});
			let cancelled = false;
			const save = async (turnOn) => {
				const chosen = nodeRows.filter((r) => checks[r.sid]?.checked).map((r) => r.sid);
				if (!chosen.length) {
					err.textContent = _('Pick at least one node.');
					return;
				}
				const values = { main_urltest_nodes: chosen };
				if (turnOn) values.main_node = 'urltest';
				const editing = () => err.isConnected && !!err.closest('.modal') && !cancelled;
				if (await saveNode(values, message => { err.textContent = message; }, editing) && editing())
					ui.hideModal();
			};
			ui.showModal(_('Best node'), [
				E('p', {}, _('Best node measures these nodes and keeps traffic on the fastest one, leaving a node that stops answering.<br>Nodes from different subscriptions can be mixed.<br>Saving restarts LimCore.')),
				E('div', { 'class': 'lc-pool-list' }, body),
				err,
				E('div', { 'class': 'right' }, [
					E('button', { 'class': 'btn', 'click': () => { cancelled = true; ui.hideModal(); } }, _('Cancel')), ' ',
					isPool
						? E('button', { 'class': 'btn cbi-button-action', 'click': () => save(false) }, _('Save'))
						: E('button', { 'class': 'btn cbi-button-action', 'click': () => save(true) }, _('Save and turn on'))
				])
			]);
		};

		const paintPing = (el, delay, tcp) => {
			el.classList.remove('good', 'mid', 'bad');
			if (!Number.isFinite(delay) || delay <= 0 || limcore.delayBand(delay) === 'dead') {
				const reached = Number.isFinite(tcp) && tcp > 0 && tcp < 65535;
				el.textContent = reached ? 'TCP ' + _('%d ms').format(tcp) : _('No answer');
				el.classList.add('bad');
				el.title = reached ? _('TCP connection only. The VPN test did not respond.') : '';
				return null;
			}
			el.textContent = _('%d ms').format(delay);
			el.title = '';
			el.classList.add(limcore.delayBand(delay) === 'good' ? 'good' : 'mid');
			return delay;
		};
		const paint = (row, delay, tcp) => {
			row.pingMs = paintPing(row.delay, delay, tcp);
			if (selected === row) paintPing(viaPing, delay, tcp);
		};

		/* Down / up in Mbit/s under the name. Below 10 is why video buffers, however well
		 * the node pings. Grey until final. */
		const paintSpeed = (row, r) => {
			const el = row.speed;
			row.download = r.state === 'done' && Number.isFinite(r.download) && r.download >= 0 ? r.download : null;
			el.title = '';
			el.style.opacity = '';
			el.classList.remove('good', 'mid', 'bad');
			if (r.state === 'error') {
				el.textContent = _('No answer');
				el.classList.add('bad');
				if (r.error) el.title = r.error;
				return;
			}
			const dl = (r.download == null) ? null : (r.download * 8) / 1000000;
			const up = (r.upload == null) ? null : (r.upload * 8) / 1000000;
			const fmt = (v) => (v == null) ? '–' : (v >= 100 ? v.toFixed(0) : v.toFixed(1));
			if (r.state !== 'done' && dl == null) {
				el.textContent = limcore.speedtestStageText(r.state);
				el.style.opacity = '.6';
				return;
			}
			el.style.opacity = (r.state !== 'done') ? '.6' : '';
			el.textContent = _('%s Mbit/s').format('↓ %s ↑ %s'.format(fmt(dl), fmt(up)));
			/* The bands the Nodes page uses: under 10 Mbit/s is why video buffers. */
			if (r.state === 'done')
				el.classList.add((dl == null || dl < 10) ? 'bad' : (dl < 50) ? 'mid' : 'good');
		};

		/* Both checks measure the group on screen. */
		let matches = null, selectedGroup = null;
		const shownRows = () => matches || nodeRows;
		const rowsById = new Map(nodeRows.map(row => [row.sid, row]));
		const rowOf = (sid) => rowsById.get(sid);
		const fixedMain = !isPool && !groupMain && hasMain && !['custom', 'custom_json'].includes(mode);

		const sweepMsg = E('span', { 'class': 'lc-progress muted', 'role': 'status', 'style': 'font-size:12px' }, '');
		let testing = false;
		const setTesting = (busy) => {
			testing = busy;
			updateSortCheck();
			ping.disabled = busy || !selected;
			sweepBtn.disabled = speedBtn.disabled = speedShortcut.disabled = busy || !shownRows().length;
			for (const g of groups)
				for (const button of g.tests) button.disabled = busy;
			for (const row of nodeRows) row.delayButton.disabled = row.speedButton.disabled = busy;
		};
		const runDelay = (rows) => {
			if (testing || !rows.length) return Promise.resolve();
			setTesting(true);
			const previous = rows.map(row => [row, row.delay.textContent, row.delay.className, row.delay.title]);
			for (const r of rows) { r.delay.textContent = '…'; r.delay.title = ''; r.delay.classList.remove('good', 'mid', 'bad'); }
			sweepMsg.style.color = '';
			sweepMsg.textContent = _('Testing…');
			return callNodesProbeStart(rows.map((r) => r.sid).join(' ')).then((res) => {
				if (!res || res.result !== true)
					throw new Error(res?.error || _('could not start the test'));
				const total = res.total || rows.length;
				/* The router checks 12 nodes at a time, up to ~13 s for a dead one. */
				const deadline = Date.now() + 90000 + Math.ceil(total / 12) * 13000;
				const step = () => new Promise((ok) => window.setTimeout(ok, 1500))
					.then(callNodesProbeStatus)
					.then((st) => {
						if (typeof st?.running !== 'boolean') throw new Error(_('RPC error'));
						for (const r of (st?.results || [])) {
							const row = rowOf(r.section);
							if (row) paint(row, r.delay, r.tcp);
						}
						const seen = (st?.results || []).length;
						if (!st || st.running !== true) {
							sweepMsg.textContent = _('Tested %d of %d nodes.').format(seen, total);
							return;
						}
						sweepMsg.textContent = _('Testing… %d of %d').format(seen, total);
						if (Date.now() > deadline) {
							sweepMsg.textContent = _('Test timed out.');
							return;
						}
						return step();
					});
				return step();
			}).catch((e) => { sweepMsg.style.color = 'var(--lc-err)'; sweepMsg.textContent = e.message || _('Test failed'); })
				.finally(() => {
					for (const [row, text, cls, title] of previous) {
						if (row.delay.textContent !== '…') continue;
						// The initial snapshot may have arrived while this check was running.
						if (!text && info?.last && row.sid in info.last) paint(row, info.last[row.sid], info.tcp?.[row.sid]);
						else {
							row.delay.textContent = text;
							row.delay.className = cls;
							row.delay.title = title;
						}
					}
					setTesting(false);
					if (sort.value === 'ping') applyOrder();
				});
		};
		const sweepBtn = E('button', {
			'class': 'lc-ov-btn', 'type': 'button',
			'disabled': nodes.length ? null : '',
			'click': () => runDelay(shownRows()),
			'title': _('Check delay for all visible servers'), 'aria-label': _('Check delay for all visible servers')
		}, [svgIcon('timer', 19), E('span', { 'class':'lc-test-label' }, _('Ping'))]);

		/* One local job owns the progress and stop controls. The router may
		 * queue our request behind an existing job from another client. */
		let speedStopped = false;
		const stopBtn = E('button', {
			'class': 'lc-ov-btn stop', 'type': 'button',
			'style': 'display:none',
			'click': () => {
				speedStopped = true;
				stopBtn.disabled = true;
				stopBtn.textContent = _('Stopping…');
				return L.resolveDefault(callSpeedtestStop(), {}).then((result) => {
					if (result?.result === true || !stopBtn.disabled) return;
					speedStopped = false;
					stopBtn.disabled = false;
					stopBtn.textContent = _('Stop');
					ui.addNotification(null, E('p', {}, _('Could not stop the test.')), 'error');
				});
			}
		}, [ _('Stop') ]);
		const showStop = (on) => {
			stopBtn.style.display = on ? '' : 'none';
			if (on) { stopBtn.disabled = false; stopBtn.textContent = _('Stop'); }
		};

		const runSpeed = (rows) => {
			if (testing || !rows.length) return Promise.resolve();
			setTesting(true);
			const mine = {};
			const unfinished = new Set();
			for (const r of rows) mine[r.sid] = true;

			speedStopped = false;
			sweepMsg.style.color = '';
			sweepMsg.textContent = _('Starting…');

			return callSpeedtestStart(rows.map((r) => r.sid).join(' ')).then((res) => {
				const attached = (res && res.result !== true && res.running === true);
				const queued = (res && res.result === true && res.queued === true);
				if (!res || (res.result !== true && !attached))
					throw new Error(res?.error || _('could not start the test'));

				showStop(true);
				if (attached)
					sweepMsg.textContent = _('A test was already running — showing it.');
				else {
					if (queued)
						sweepMsg.textContent = _('Queued — these nodes are measured once the running test finishes.');
					for (const r of rows) {
						unfinished.add(r);
						r.download = null;
						r.speed.textContent = '…';
						r.speed.classList.remove('good', 'mid', 'bad');
						r.speed.title = '';
					}
				}

				const total = rows.length;
				const timedOut = limcore.speedtestTimeout(queued || attached);

				const step = () => new Promise((ok) => window.setTimeout(ok, 1500))
					.then(callSpeedtestStatus)
					.then((st) => {
						if (typeof st?.running !== 'boolean') throw new Error(_('RPC error'));
						const results = st.results || [];
						for (const r of results) {
							const row = rowOf(r.section);
							if (row) {
								paintSpeed(row, r);
								if (r.state === 'done' || r.state === 'error') unfinished.delete(row);
								else unfinished.add(row);
							}
						}
						const ours = results.filter((r) => mine[r.section]);

						if (!st || st.running !== true) {
							const done = ours.filter((r) => r.state === 'done').length;
							sweepMsg.textContent = speedStopped
								? _('Stopped — %d of %d nodes measured.').format(done, total)
								: _('Tested %d of %d nodes.').format(done, total);
							return;
						}

						const waiting = (st.pending || []).filter((sec) => mine[sec]).length;
						sweepMsg.textContent = (!ours.length && waiting)
							? _('Queued — %d nodes waiting for the running test.').format(waiting)
							: _('Testing… %d of %d').format(ours.length, total);

						if (timedOut(results)) {
							sweepMsg.style.color = 'var(--lc-err)';
							sweepMsg.textContent = _('Test timed out.');
							return;
						}
						return step();
					});
				return step();
			}).catch((e) => {
				sweepMsg.style.color = 'var(--lc-err)';
				sweepMsg.textContent = e.message || _('Test failed');
			}).finally(() => {
				showStop(false);
				setTesting(false);
				for (const row of unfinished) {
					row.speed.textContent = '';
					row.speed.style.opacity = '';
				}
				if (sort.value === 'speed') applyOrder();
			});
		};

		const checkSpeed = () => runSpeed(shownRows());
		const speedShortcut = E('button', {
			'class': 'lc-ov-btn lc-speed-all', type: 'button', click: checkSpeed,
			title: _('Check speed for all visible servers'), 'aria-label': _('Check speed for all visible servers')
		}, [svgIcon('gauge', 20), E('span', { 'class':'lc-test-label' }, _('Speed'))]);
		const speedBtn = E('button', {
			'class': 'lc-ov-btn', 'type': 'button',
			'disabled': nodes.length ? null : '',
			'click': checkSpeed,
			'title': _('Check speed'), 'aria-label': _('Check speed')
		}, _('Check speed'));

		/* Nodes grouped by subscription, named after the provider's profile-title when it
		 * sends one and after the URL fragment or host otherwise. Own nodes come first,
		 * split by the folders the Nodes page sorts them into. */
		const byHash = (option) => {
			const out = {};
			for (const e of L.toArray(uci.get('limcore', 'subscription', option))) {
				const m = e.match(/^([0-9a-f]{32}) (.+)$/);
				if (m) out[m[1]] = m[2];
			}
			return out;
		};
		const titles = byHash('subscription_title');
		const infos = byHash('subscription_info');
		// A fragment only names the subscription. Each provider owns one
		// list of tiles, even when the same URL has several display names.
		const providers = new Map(), folders = new Map();
		subscriptions.forEach((url, index) => {
			const hash = liveHashes[index];
			if (providers.has(hash)) return;
			let fallback = _('Subscriptions');
			try {
				const u = new URL(url);
				fallback = u.hostname || fallback;
				if (u.hash) fallback = decodeURIComponent(u.hash.slice(1)) || fallback;
			} catch (e) {}
			providers.set(hash, { hash, title: titles[hash] || fallback, info: infos[hash] || null, rows: [] });
		});
		// Index once rather than scanning every node for every subscription.
		for (const row of nodeRows) {
			let group = providers.get(uci.get('limcore', row.sid, 'grouphash'));
			if (!group) {
				const folder = String(uci.get('limcore', row.sid, 'folder') || '').trim();
				if (!folders.has(folder))
					folders.set(folder, { hash: null, folder, title: folder || _('My servers'), rows: [] });
				group = folders.get(folder);
			}
			group.rows.push(row);
			row.group = group;
		}
		const groups = [...folders.values()].sort((a, b) => a.folder.localeCompare(b.folder));
		groups.push(...providers.values());
		/* The order the tabs were dragged into; a group it does not name keeps its place
		 * behind the ones it does. */
		const groupKey = (g) => g.hash || ('folder:' + g.folder);
		const savedOrder = L.toArray(uci.get('limcore', 'config', 'group_order'));
		if (savedOrder.length) {
			const at = new Map(groups.map((g, i) => [ g, i ]));
			const rank = (g) => { const i = savedOrder.indexOf(groupKey(g)); return (i < 0) ? savedOrder.length + at.get(g) : i; };
			groups.sort((a, b) => rank(a) - rank(b));
		}

		// Sort copies so ties and the original order always follow the subscription
		// or manual order. UCI, the selection and the pool keep their original IDs.
		const orders = {
			original: _('Original order'), ping: _('By ping'), speed: _('By download speed'),
			name: _('By name'), protocol: _('By protocol')
		};
		const sort = E('select', { 'class': 'lc-sort-select', 'aria-label': _('Sort servers') },
			Object.entries(orders).map(([value, label]) => E('option', { value }, label)));
		sort.value = limcore.desktopOption('server-sort');
		const sortCaption = E('span', { 'class': 'lc-sort-caption', 'aria-hidden': 'true' });
		const sortControl = E('div', { 'class': 'lc-sort' }, [ svgIcon('sort', 18), sortCaption, sort ]);
		const showOrder = () => {
			const active = sort.value !== 'original';
			sortControl.classList.toggle('active', active);
			sortControl.title = _('Sort servers') + ' · ' + orders[sort.value];
			sortCaption.textContent = !active ? _('Sort') : sort.value === 'speed' ? _('By speed') : orders[sort.value];
		};
		showOrder();
		const collator = new Intl.Collator(document.documentElement.lang.replace(/_/g, '-') || undefined,
			{ numeric: true, sensitivity: 'base' });
		const comparisons = {
			ping: (a, b) => (a.pingMs ?? Number.MAX_SAFE_INTEGER) - (b.pingMs ?? Number.MAX_SAFE_INTEGER),
			speed: (a, b) => (b.download ?? -1) - (a.download ?? -1),
			name: (a, b) => collator.compare(a.name, b.name),
			protocol: (a, b) => collator.compare(a.protocol, b.protocol)
		};
		const orderedRows = rows => sort.value === 'original' ? rows : rows.slice().sort(comparisons[sort.value]);
		// Move only rows that changed position, once per completed check.
		const applyOrder = () => {
			for (const g of groups) {
				if (g.rows.length < 2) continue;
				let next = g.list.firstElementChild;
				for (const row of orderedRows(g.rows)) {
					if (row.tile === next) next = next.nextElementSibling;
					else if (g.list.moveBefore) g.list.moveBefore(row.tile, next);
					else g.list.insertBefore(row.tile, next);
				}
			}
		};
		const sortCheck = E('button', {
			'class': 'lc-sort-check', type: 'button', hidden: '',
			click: () => (sort.value === 'ping' ? runDelay : runSpeed)(shownRows())
		});
		const updateSortCheck = () => {
			const rows = shownRows();
			const key = sort.value === 'ping' ? 'pingMs' : sort.value === 'speed' ? 'download' : null;
			sortCheck.hidden = !key || testing || rows.length < 2 || rows.some(row => row[key] != null);
			if (!sortCheck.hidden) sortCheck.textContent = key === 'pingMs' ? _('Check ping') : _('Check speed');
		};
		const promo = statsOnly ? null : promoStrip();
		const gridEl = E('div', { 'class': 'lc-ov-grid', 'aria-label': _('Servers') });
		const resetResults = () => {
			if (!classic) gridEl.scrollTop = 0;
		};
		sort.addEventListener('change', () => {
			limcore.desktopOption('server-sort', sort.value);
			showOrder();
			applyOrder();
			updateSortCheck();
			resetResults();
		});
		updateSortCheck();
		let restoreGroup;
		try {
			restoreGroup = sessionStorage.getItem('limcore-ov-group');
			sessionStorage.removeItem('limcore-ov-group');
		} catch (e) {}

		const updateSub = async (g, btn) => {
			if (!await limcore.ask(_('Update subscription %s? If the provider changed anything, the core restarts at the end and the connection drops for a moment.').format(g.title), _('Update')))
				return;
			btn.disabled = true;
			dom.content(btn, '…');
			return fs.exec_direct('/etc/limcore/scripts/update_subscriptions.uc', [ g.hash ])
				.then((out) => {
					if (!String(out).includes('LIMCORE_SUB_OK'))
						throw new Error(_('the update did not finish, the LimCore log has the details'));
					/* Back on this subscription after the reload, not on the main node's. */
					try { sessionStorage.setItem('limcore-ov-group', g.hash); } catch (e) {}
					location.reload();
				})
				.catch((err) => {
					btn.disabled = false;
					dom.content(btn, svgIcon('refresh', 16));
					ui.addNotification(null, E('p', _('An error occurred during updating subscriptions: %s').format(err?.message || err)), 'error');
				});
		};

		/* Traffic used and left, and until when, as the provider reports them in the
		 * subscription-userinfo header. */
		const quotaEl = (info) => {
			if (!info) return '';
			const [ up, down, total, expire ] = info.split(' ').map((x) => +x || 0);
			const used = up + down;
			const usedText = fmtBytes(used) + ' / ' + (total ? fmtBytes(total) : '∞');
			const width = total > 0 ? Math.max(0, Math.min(100, used * 100 / total)) : 0;
			const days = Math.ceil((expire * 1000 - Date.now()) / 86400000);
			const until = !expire ? '' : days > 0 ? _('Expires in %d days').format(days)
				: _('until %s').format(new Date(expire * 1000).toLocaleDateString(document.documentElement.lang || undefined));
			if (classic) {
				// A provider reporting no cap has no percentage to draw.
				const label = _('%s used').format(usedText);
				return E('div', { 'class': 'lc-quota' }, [
					E('span', { 'class': 'lc-usage' }, label),
					until ? E('span', { 'class': 'lc-expiry' }, until) : '',
					total > 0 ? E('div', {
						'class': 'lc-usage-bar', 'style': '--used:' + width + '%',
						'aria-hidden': 'true'
					}) : ''
				]);
			}
			return E('div', { 'class': 'lc-quota' }, [
				E('span', { 'class': 'lc-track', style: '--used:' + width + '%' }, usedText), until
			]);
		};

		const search = E('input', { type: 'search', 'class': 'lc-search', placeholder: _('Search'), 'aria-label': _('Search servers') });
		const groupUrl = L.url('admin/vpn/limcore/node');
		const hours = uci.get('limcore', 'subscription', 'auto_update') === '1' && uci.get('limcore', 'subscription', 'auto_update_interval');
		const reorder = limcore.groupReorder(groups.map(groupKey), order => {
			const focused = document.activeElement;
			groups.sort((a, b) => order.indexOf(groupKey(a)) - order.indexOf(groupKey(b)));
			gridEl.replaceChildren(...(promo ? [promo] : []), ...groups.map(g => g.card));
			if (tabs) tabs.replaceChildren(tabs.firstElementChild, ...groups.map(g => g.tab));
			if (gridEl.contains(focused) || tabs?.contains(focused)) focused.focus({ preventScroll:true });
		});
		for (const g of groups) {
			const title = g.title;
			g.searchTitle = title.toLowerCase();
			const detail = [ _('%d servers').format(g.rows.length) ];
			if (hours && g.hash) detail.push(_('Auto update') + ' ' + hours + ' ' + _('hours'));
			g.detailText = detail.join(' · ');
			g.detail = E('small', {}, g.detailText);
			g.inUse = E('span', { 'class': 'lc-in-use', hidden: '' }, _('In use'));
			const toggle = E('button', {
				'class': 'lc-group-title', type: 'button', 'aria-expanded': 'true', title,
				click: () => {
					const closed = g.card.classList.toggle('closed');
					toggle.setAttribute('aria-expanded', String(!closed));
				}
			}, [ svgIcon('down', 16), E('span', { 'class': 'lc-meta' }, [
				E('span', { 'class': 'lc-group-name' }, [ limcore.renderNodeLabel(title), g.inUse ]),
				g.detail
			]) ]);
			g.toggle = toggle;
			// A collapsed group still includes every server matching the search.
			const targets = () => g.rows.filter(row => !row.tile.hidden);
			g.tests = g.rows.length ? [
				mini('timer', _('Check delay in this group'), () => runDelay(targets())),
				mini('gauge', _('Check speed in this group'), () => runSpeed(targets()))
			] : [];
			const header = E('div', { 'class': 'lc-group-head' }, [
				toggle,
				E('div', { 'class': 'lc-group-actions' }, [
					g.hash ? mini('refresh', _('Update subscription'), (ev) => updateSub(g, ev.currentTarget)) : '',
					...g.tests,
					mini('gear', g.hash ? _('Edit subscription settings') : _('View local nodes'), null, groupUrl + (g.hash ? '?tab=subscription' : '?tab=node&focus=folders'))
				])
			]);
			reorder(header, groupKey(g));
			g.list = g.rows.length ? E('div', { 'class': 'lc-list' }, orderedRows(g.rows).map(row => row.tile)) : null;
			g.card = E('section', { 'class': 'lc-group' }, [
				header, quotaEl(g.info), g.list || E('p', { 'class': 'lc-group-empty' }, _('No servers in this subscription yet.'))
			]);
			gridEl.appendChild(g.card);
			if (restoreGroup && restoreGroup === g.hash)
				requestAnimationFrame(() => {
					if (classic) g.card.scrollIntoView({ block: 'start' });
					else gridEl.scrollTop = g.card.offsetTop;
				});
		}
		const nothing = E('div', { 'class': 'lc-empty', hidden: '' }, [
			E('span', { role: 'status' }, _('No matching servers')),
			E('button', { type: 'button', 'class': 'btn', click: () => { search.value = ''; filter(); search.focus(); } }, _('Clear search'))
		]);
		const filter = () => {
			const term = search.value.trim().toLowerCase();
			matches = term || selectedGroup ? [] : null;
			for (const g of groups) {
				const included = !selectedGroup || selectedGroup === g;
				const wholeGroup = !term || g.searchTitle.includes(term);
				let count = 0;
				for (const row of g.rows) {
					const show = included && (wholeGroup || row.searchText.includes(term));
					if (show === row.tile.hidden) row.tile.hidden = !show;
					if (!show) continue;
					count++;
					if (matches) matches.push(row);
				}
				g.card.hidden = !included || (!!term && !count);
				g.detail.textContent = term ? _('%d servers').format(count) + ' / ' + g.rows.length : g.detailText;
				if (term && g.wasClosed == null) g.wasClosed = g.card.classList.contains('closed');
				if (term || g.wasClosed != null) {
					const closed = !term && g.wasClosed;
					g.card.classList.toggle('closed', !!closed);
					g.toggle.setAttribute('aria-expanded', String(!closed));
					if (!term) g.wasClosed = null;
				}
			}
			const count = shownRows().length;
			updateSortCheck();
			sweepBtn.disabled = speedBtn.disabled = speedShortcut.disabled = testing || !count;
			if (!testing) sweepMsg.textContent = '';
			nothing.hidden = !term || !!count;
			gridEl.hidden = !nothing.hidden;
			resetResults();
		};
		// Resolve the initial group once. Late URLTest replies and polls must
		// never overwrite an explicit choice, including All or a search.
		let initialGroupPending = true;
		search.addEventListener('input', () => { initialGroupPending = false; filter(); });
		const showGroup = group => {
			initialGroupPending = false;
			selectedGroup = group;
			const current = group?.tab || tabs.firstElementChild;
			for (const tab of tabs.children)
				tab.setAttribute('aria-pressed', String(tab === current));
			if (group) {
				if (group.wasClosed != null) group.wasClosed = false;
				group.card.classList.remove('closed');
				group.toggle.setAttribute('aria-expanded', 'true');
			}
			filter();
		};
		const tabs = classic && groups.length > 1 ? E('div', {
			'class': 'lc-group-tabs', role: 'group', 'aria-label': _('Servers')
		}, [ null, ...groups ].map(group => E('button', {
			type: 'button', 'aria-pressed': String(!group),
			click: () => showGroup(group)
		}, group ? [ limcore.renderNodeLabel(group.title), ' · ' + group.rows.length ] : _('All')))) : null;
		if (tabs) {
			groups.forEach((g, index) => {
				g.tab = tabs.children[index + 1];
				reorder(g.tab, groupKey(g));
			});
			const restored = providers.get(restoreGroup);
			if (restored) showGroup(restored);
		}
		const markLive = () => {
			for (const g of groups) {
				const live = !!running && selected?.group === g;
				g.inUse.hidden = !live;
				if (tabs) {
					const tab = g.tab;
					tab.classList.toggle('lc-live', !!live);
					const label = live ? g.title + ' · ' + _('In use') : g.title;
					tab.title = label + ' · ' + _('Drag to change the order');
					tab.setAttribute('aria-label', label + ' · ' + g.rows.length);
				}
			}
			for (const row of [ ...nodeRows, autoTile ]) {
				row.select.setAttribute('aria-pressed', String(row.tile.classList.contains('active')));
				row.select.disabled = running == null || switching;
			}
		};
		autoTile.select.addEventListener('click', () => { if (pool.length) ui.hideModal(); });
		const actions = () => {
			const close = E('button', { type: 'button', 'class': 'btn', click: ui.hideModal }, _('Close'));
			const content = shownRows().length > 1 ? [ speedBtn, close ] : [ close ];
			if (nodes.length) content.unshift(autoTile.tile);
			ui.showModal(_('Actions'), [ E('div', { 'class': 'lc-server-actions' }, content) ]);
		};
		speedBtn.addEventListener('click', () => ui.hideModal());

		/* Asked of the core after the page is up: the name, protocol and delay of the node
		 * the traffic is on. */
		let activeTag = null, selected = null;
		if (jump) jump.addEventListener('click', () => {
			if (!selected) return;
			const tile = selected.tile;
			const group = selected.group;
			if (!group) return;
			if (tile.hidden || group.card.hidden) {
				search.value = '';
				if (tabs) showGroup(group);
				else filter();
			}
			if (group.card.classList.contains('closed')) group.toggle.click();
			// Focus the tile itself. Enter must not reselect a node or restart VPN.
			tile.tabIndex = -1;
			tile.focus({ preventScroll: true });
			tile.scrollIntoView({ block: 'center', behavior: 'instant' });
		});
		const selectForPing = (sid) => {
			const next = rowOf(sid);
			if (tabs && initialGroupPending && next?.group) showGroup(next.group);
			if (selected !== next) {
				// The connection card already tests this server. Keep the inline
				// action available for every other server, even after a live switch.
				if (selected) selected.delayButton.hidden = false;
				selected = next;
				if (selected) selected.delayButton.hidden = true;
			}
			if (jump) jump.disabled = !selected;
			ping.hidden = !selected;
			ping.disabled = testing || !selected;
		};
		ping.addEventListener('click', async () => {
			if (!selected || testing) return;
			const row = selected;
			ping.disabled = true;
			viaPing.classList.remove('good', 'mid', 'bad');
			viaPing.title = '';
			viaPing.textContent = '…';
			try { await runDelay([ row ]); }
			finally {
				ping.disabled = !selected;
				if (selected === row) {
					viaPing.className = row.delay.className;
					viaPing.textContent = row.delay.textContent;
					viaPing.title = row.delay.title;
				}
			}
		});
		let readingNode = false;
		const refreshActive = () => {
			// A fixed main node is already known. Only a selector or a custom
			// configuration needs the local API to identify the current member.
			if (!running || fixedMain) {
				selectForPing(mainNode);
				showName(hasMain ? nodeLabel(mainNode) : isPool ? _('Best node') : _('No active node'));
				viaPing.textContent = selected?.delay.textContent || '';
				viaPing.className = selected?.delay.className || 'lc-ov-ping mono';
				viaPing.title = selected?.delay.title || '';
				howText = running ? _('Main node') : '';
				paintHow();
				for (const row of nodeRows) row.tile.classList.toggle('active', row.sid === mainNode);
				autoTile.tile.classList.toggle('active', isPool);
				markLive();
				return Promise.resolve();
			}
			if (readingNode || switching) return Promise.resolve();
			readingNode = true;
			return L.resolveDefault(callActiveNode('main-out', true), {}).then((ret) => {
				if (!running || switching) return;
				if (!ret || ret.error || !ret.node) {
					showName(_('No active node'));
					viaPing.textContent = '';
					activeTag = null;
					selectForPing(null);
				} else {
					/* With a single node as the main one there is no group to ask: the answer
					 * is main-out itself, and the node behind it is the one configured. */
					activeTag = /^cfg-.+-out$/.test(ret.node) ? ret.node
						: (/^(nil|urltest)$/.test(mainNode) ? ret.node : 'cfg-' + mainNode + '-out');
					/* A provider's group is named the way its app names it; the member it is on
					 * carries the provider's internal tag, which means nothing to anyone. */
					const sid = groupMain ? mainNode : (activeTag.match(/^cfg-(.+)-out$/) || [])[1];
					selectForPing(sid);
					showName(groupMain ? nodeLabel(mainNode) : tagLabel(activeTag));
					if (limcore.delayBand(ret.delay) === 'none') {
						viaPing.textContent = selected?.delay.textContent || '';
						viaPing.className = selected?.delay.className || 'lc-ov-ping mono';
						viaPing.title = selected?.delay.title || '';
					}
					else paintPing(viaPing, ret.delay);
				}
				/* In the pool the pick is either held on a node or left to URLTest. */
				const held = isPool && /^cfg-.+-out$/.test(ret?.selected || '');
				howText = isPool ? (held ? _('Held on this node by hand') : _('Best node picked it'))
					: groupMain ? _('The provider\'s group picks the server') : _('Main node');
				paintHow();
				for (const row of nodeRows)
					row.tile.classList.toggle('active', groupMain ? row.sid === mainNode
					                                              : activeTag === 'cfg-' + row.sid + '-out');
				autoTile.tile.classList.toggle('active', isPool && !held);
				markLive();
			}).finally(() => { readingNode = false; });
		};

		if (promo && groups.length) gridEl.prepend(promo);
		const nodesBlock = E('section', { 'class': 'lc-ov-main', 'aria-label': _('Servers') }, [
			E('div', { 'class': 'lc-server-heading' }, [
				E('h2', { 'class': 'lc-ov-h' }, _('Servers')),
				E('a', { 'class': 'lc-add', href: groupUrl + '?tab=node' }, [ svgIcon('add', 17), _('Add') ])
			]),
			E('div', { 'class': 'lc-server-links' }, [
				E('a', { href: groupUrl + '?tab=subscription' }, _('Subscriptions')),
				E('a', { href: groupUrl + '?tab=node&focus=folders' }, _('Own nodes and folders')),
				nodes.length ? E('button', { type: 'button', 'class': 'lc-best', click: editPool },
					[ svgIcon('spark', 15), _('Best node') ]) : ''
			]),
			nodes.length ? E('div', { 'class': 'lc-toolbar' }, [
				E('label', { 'class': 'lc-find' }, [ search, svgIcon('search', 16) ]),
				nodes.length > 1 ? sortControl : '',
				sweepBtn, speedShortcut, mini('more', _('Actions'), actions)
			]) : '',
			sortCheck,
			E('div', { 'class': 'lc-progress-line' }, [sweepMsg, stopBtn]), nothing,
			tabs || '',
			groups.length ? gridEl : (promo || ''),
			nodes.length ? '' : E('div', { 'class': 'lc-empty' }, [
				_('No nodes configured.'), E('a', { href: groupUrl + '?tab=subscription' }, _('Add a subscription'))
			])
		]);

		/* --- polling ------------------------------------------------------------------------ */
		// procd's service.list reads state without running /etc/init.d/limcore.
		// A failed request must not be mistaken for a stopped service. Do not
		// queue polls behind a slow reply, or make the two requests wait on one another.
		let checking = false, readingInfo = false;
		const refreshInfo = async () => {
			if (readingInfo || info || switching) return;
			readingInfo = true;
			const data = await L.resolveDefault(limcore.callOverviewInfo(), null);
			readingInfo = false;
			if (typeof data?.installed === 'boolean' && typeof data.enabled === 'boolean') {
				info = data;
				picker.update(info);
				for (const [sid, delay] of Object.entries(info.last || {})) {
					const row = rowOf(sid);
					if (row && !row.delay.textContent) paint(row, delay, info.tcp?.[sid]);
				}
				if (sort.value === 'ping') {
					applyOrder();
					updateSortCheck();
				}
			}
			paintPower(checking);
		};
		const refreshSvc = async () => {
			if (checking || switching) return;
			checking = true;
			const res = await L.resolveDefault(callServiceList('limcore'), null);
			checking = false;
			if (switching) return;
			const was = running;
			const instances = res?.limcore?.instances;
			const live = instances?.limcore?.running;
			const empty = obj => obj && typeof obj === 'object' && !Array.isArray(obj) && !Object.keys(obj).length;
			// After stop, uhttpd sends [0] for procd's empty list. LuCI returns 0
			// for that success, while rejected calls above resolve to null.
			running = typeof live === 'boolean' ? live
				: res === 0 || empty(res) || empty(res?.limcore) || empty(instances) ? false : null;
			paintPower(readingInfo);
			if (running !== was) {
				markLive();
				refreshActive();
				meters.hidden = !running;
				if (running) refreshStats();
				else {
					lastStats = null;
					downM.total.textContent = upM.total.textContent = duration.textContent = '—';
					uptimeText = '';
					paintHow();
				}
			}
		};
		const refresh = () => {
			if (document.hidden) return Promise.resolve();
			if (!statsOnly) refreshInfo();
			return refreshSvc();
		};
		refreshActive();
		refresh();
		limcore.pagePoll(refresh, 5);
		limcore.pagePoll(() => document.hidden || !running || fixedMain
			? Promise.resolve() : refreshActive(), 10);
		limcore.pagePoll(refreshStats, 3);
		if (!statsOnly && !classic)
			return E('div', { 'class': 'lc-ov lc-home' }, [ nodesBlock, hero ]);

		/* --- routing, devices --------------------------------------------------------------- */
		const rowLink = (path, k, v, sub) => {
			const [ route, query ] = path.split('?');
			const href = L.url('admin/vpn/limcore/' + route) + (query ? '?' + query : '');
			return E('a', { 'class': 'lc-ov-row', href }, [
				E('span', { 'class': 'k' }, sub ? [ k, E('small', {}, sub) ] : k),
				v,
				E('span', { 'class': 'muted', 'style': 'display:inline-flex' }, svgIcon('chevron', 16))
			]);
		};
		const rules = uci.sections('limcore', 'proxy_ru_rule').filter((r) => r.enabled !== '0' && r.source);
		const listNames = rules.map((r) => SOURCES[r.source] || serviceCatalog.names[r.source]?.split(' · ')[0] || r.source);
		const listsVal = (mode === 'proxy_banned_ru' && !rules.length)
			? E('span', { 'class': 'val warn' }, _('none: everything goes direct'))
			: E('span', { 'class': 'val' }, listNames.length ? listNames.slice(0, 3).join(', ') + (listNames.length > 3 ? ' +%d'.format(listNames.length - 3) : '') : '—');
		const devicesVal = E('span', { 'class': 'val mono' }, '…');
		const refreshDevices = async () => {
			if (document.hidden) return;
			const ret = await L.resolveDefault(callDevices(), null);
			if (!Array.isArray(ret?.devices)) {
				if (devicesVal.textContent === '…') devicesVal.textContent = '—';
				return;
			}
			const list = ret.devices;
			const online = list.filter((d) => d.online).length;
			const paused = list.filter((d) => d.paused).length;
			devicesVal.textContent = paused
				? _('%d online · %d paused').format(online, paused)
				: _('%d online of %d').format(online, list.length);
		};
		refreshDevices();
		limcore.pagePoll(refreshDevices, 30);
		const routingBlock = E('div', { 'class': 'lc-ov-block' }, [
			E('div', { 'class': 'lc-ov-bar' }, E('h2', { 'class': 'lc-ov-h' }, _('Routing'))),
			E('div', { 'class': 'lc-ov-rows' }, [
				rowLink('routing?tab=routing', MODES[mode] || mode, '', MODE_HINTS[mode]),
				mode == 'proxy_banned_ru' ? rowLink('routing?tab=ru_rules', _('Lists'), listsVal) : '',
				rowLink('devices/control', _('Devices'), devicesVal)
			].filter((x) => x))
		]);

		/* --- updates and channel -------------------------------------------------------- */
		const loading = E('div', { 'class': 'lc-ov-row muted' }, _('Collecting data...'));
		const updRows = E('div', { 'class': 'lc-ov-rows', 'role': 'status' }, loading);
		const checkUpdates = async (tries = 0) => {
			// Use the router's cached versions while it refreshes them in the background.
			const ret = await L.resolveDefault(callCheckAll(''), null);
			if (!updRows.isConnected) return;
			if ((ret?.pending || ret?.refreshing) && tries < 30) {
				window.setTimeout(() => {
					if (updRows.isConnected) checkUpdates(tries + 1);
				}, 3000);
				if (ret.pending || !ret.components?.length) return;
			}
			/* "1.14.3-extended-2.7.3-lite" is sing-box-extended 2.7.3: the part people compare. */
			const short = (v) => v ? String(v).replace(/^.*-extended-/, '').replace(/-lite$/, '') : v;
			if (!Array.isArray(ret?.components) || !ret.components.length || ret.pending) {
				updRows.replaceChildren(E('div', { 'class': 'lc-ov-row' }, [
					E('span', { 'class': 'k muted' }, _('Could not check components')),
					E('button', {
						type: 'button', 'class': 'lc-check-updates',
						click: () => { updRows.replaceChildren(loading); checkUpdates(); }
					}, _('Try again'))
				]));
				return;
			}
			const rows = ret.components.map((c) => {
				let text, warn = false;
				if (!c.latest) text = (short(c.installed) || '?') + ' · ' + _('could not check');
				else if (c.update_available) { text = '%s → %s'.format(short(c.installed), short(c.latest)); warn = true; }
				else if (!c.installed) text = '—';
				else text = short(c.installed) + ' · ' + _('latest');
				const name = (c.name === 'LimCore App') ? 'LimCore'
					: /lite/.test(c.name) ? _('Core (lite)') : _('Core');
				if (c.name === 'LimCore App' && channel === 'dev') text += ' · ' + _('beta');
				const tone = warn ? ' warn' : c.installed && c.latest ? ' ok' : '';
				return E('div', { 'class': 'lc-ov-row' }, [ E('span', { 'class': 'k' }, name), E('span', { 'class': 'val mono' + tone }, text) ]);
			});
			dom.content(updRows, rows);
		};
		checkUpdates();

		const updatesBlock = E('div', { 'class': 'lc-ov-block' }, [
			E('div', { 'class': 'lc-ov-bar' }, [
				E('h2', { 'class': 'lc-ov-h' }, E('a', { 'href': L.url('admin/vpn/limcore/system/support') },
					[ _('Core and updates'), svgIcon('chevron', 16) ]))
			]),
			updRows
		]);

		if (!statsOnly) {
			const shortcut = picker.el.querySelector('.lc-mode') || picker.el;
			const route = routingBlock.querySelector('.lc-ov-row');
			route.href = shortcut.href;
			route.classList.add('lc-mode');
			if (shortcut !== picker.el) {
				shortcut.remove();
				routingBlock.querySelector('.lc-ov-bar').after(picker.el);
			}
			const selected = hero.querySelector('.lc-selected');
			if (selected) titleEl.after(selected);
			return E('div', { 'class': 'lc-ov lc-home' }, [
				hero, nodesBlock,
				E('aside', { 'class': 'lc-overview-side', 'aria-label': _('Summary') }, [ routingBlock, updatesBlock ])
			]);
		}

		return E('div', { 'class': 'lc-ov lc-stats' }, [
			limcore.pageHeading(_('Statistics')),
			E('div', { 'class': 'lc-ov-rows' }, [
				rowLink('overview', _('Active Node'), viaName),
				E('div', { 'class': 'lc-ov-row' }, [ E('span', { 'class': 'k' }, _('Connection time')), duration ])
			]),
			meters,
			E('div', { 'class': 'lc-summary' }, [ routingBlock, updatesBlock ])
		]);
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
