/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require view';
'require uci';
'require limcore';

return view.extend({
	load() { return uci.load('limcore'); },

	render() {
		const row = (label, path, value) => {
			const [ route, query ] = path.split('?');
			return E('a', { 'class': 'lc-pref', href: L.url('admin/vpn/limcore/' + route) + (query ? '?' + query : '') }, [
				E('span', {}, label), E('small', {}, value || ''), E('span', { 'aria-hidden': 'true' }, '›')
			]);
		};
		const group = (title, rows) => E('section', {}, [ E('h3', {}, title), E('div', {}, rows) ]);
		const mode = uci.get('limcore', 'config', 'routing_mode') || 'proxy_banned_ru';
		const modes = { proxy_banned_ru: _('Russia'), global: _('Global'), custom: _('Custom routing'), custom_json: _('Custom JSON') };
		const dev = uci.get('limcore', 'config', 'update_channel') === 'dev';
		// Theme and language belong to the router. These three options are local to this browser.
		const screen = new URLSearchParams(location.search).get('screen');
		const choice = (label, key, values) => {
			const control = E('select', { 'aria-label': label }, Object.entries(values).map(([ value, text ]) =>
				E('option', { value }, text)));
			control.value = limcore.desktopOption(key);
			control.addEventListener('change', () => limcore.desktopOption(key, control.value));
			return E('label', { 'class': 'lc-pref' }, [ E('span', {}, label), control ]);
		};
		const palette = { neutral: _('Default'), blue: _('Blue'), green: _('Green'), orange: _('Orange'), violet: _('Purple'), rose: _('Pink') };
		const accent = limcore.desktopOption('accent');
		const value = E('small', { 'aria-live': 'polite' }, palette[accent]);
		const swatches = Object.entries(palette).map(([ key, label ]) => E('button', {
			type: 'button', 'class': 'lc-swatch', 'data-lc-accent': key, 'aria-label': label, title: label,
			'aria-pressed': String(key === accent),
			click: () => {
				limcore.desktopOption('accent', key);
				value.textContent = label;
				for (const button of swatches) button.setAttribute('aria-pressed', String(button.dataset.lcAccent === key));
			}
		}));
		const appearance = group(_('Appearance'), [
			choice(_('Row spacing'), 'density', { standard: _('Standard'), compact: _('Compact') }),
			choice(_('Setting descriptions'), 'hints', { show: _('Show'), hide: _('Hide') }),
			E('div', { 'class': 'lc-pref lc-accent-label' }, [ E('span', {}, _('Accent color')), value ]),
			E('div', { 'class': 'lc-swatches', role: 'group', 'aria-label': _('Accent color') }, swatches)
		]);
		appearance.appendChild(E('p', { 'class': 'lc-caption' }, _('These preferences are saved in this browser.')));
		// Keep bookmarks from builds which offered separate Appearance and Colors screens.
		if (screen === 'colors' || screen === 'interface')
			return E('div', { 'class': 'lc-preferences' }, [limcore.pageHeading(_('Interface settings'), _('Settings')), appearance]);
		const stored = (section, key) => uci.get('limcore', section, key);
		const ping = stored('config', 'ping_type') || 'get';
		const subCount = L.toArray(stored('subscription', 'subscription_url')).length;
		return E('div', { 'class': 'lc-preferences' }, [
			limcore.pageHeading(_('Settings')),
			E('div', { 'class': 'lc-pref-grid' }, [
				group(_('Connection'), [
					row(_('Routing'), 'routing?tab=routing', modes[mode] || mode),
					row(_('DNS Settings'), 'dns?tab=dns_main', stored('config', 'dns_through_vpn') === '1' ? _('DNS through VPN') : ''),
					row(_('Subscriptions'), 'node?tab=subscription', String(subCount)),
					row(_('Ping settings'), 'node?tab=ping', ping.toUpperCase())
				]),
				group(_('Router'), [
					row(_('Device Control'), 'devices/control'),
					row(_('Access policies'), 'devices/access'),
					row(_('Server Settings'), 'system/server')
				]),
				group(_('Maintenance'), [
					row(_('Core and updates'), 'system/core', dev ? _('beta') : _('Stable')),
					row(_('Diagnostics'), 'system/diagnostics'),
					row(_('Logs'), 'system/core?panel=logs')
				]),
				appearance
			])
		]);
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
