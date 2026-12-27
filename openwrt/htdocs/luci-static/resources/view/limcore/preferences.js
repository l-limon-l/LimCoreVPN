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
		const theme = E('select', { 'aria-label': _('Theme') }, [
			E('option', { value: 'device' }, _('System default')),
			E('option', { value: 'dark' }, _('Dark')),
			E('option', { value: 'light' }, _('Light'))
		]);
		try { theme.value = localStorage.getItem('limcore.theme') || 'device'; } catch (e) {}
		theme.addEventListener('change', () => {
			try { localStorage.setItem('limcore.theme', theme.value); } catch (e) {}
			document.documentElement.setAttribute('data-darkmode', String(theme.value === 'dark' ||
				(theme.value === 'device' && matchMedia('(prefers-color-scheme: dark)').matches)));
		});
		const nativeTheme = document.getElementById('theme-toggle') && document.documentElement.hasAttribute('data-darkmode');
		const screen = new URLSearchParams(location.search).get('screen');
		const choice = (label, key, values) => {
			const control = E('select', { 'aria-label': label }, Object.entries(values).map(([ value, text ]) =>
				E('option', { value }, text)));
			control.value = limcore.desktopOption(key);
			control.addEventListener('change', () => limcore.desktopOption(key, control.value));
			return E('label', { 'class': 'lc-pref' }, [ E('span', {}, label), control ]);
		};
		const subpage = (title, items) => E('div', { 'class': 'lc-preferences' }, [
			limcore.pageHeading(title, _('Settings')), ...items
		]);
		if (screen === 'interface') {
			return subpage(_('Interface settings'), [
				group(_('Appearance'), [
					choice(_('Row spacing'), 'density', { standard: _('Standard'), compact: _('Compact') }),
					choice(_('Setting descriptions'), 'hints', { show: _('Show'), hide: _('Hide') })
				]),
				E('p', { 'class': 'lc-caption' }, _('These preferences are saved in this browser.'))
			]);
		}
		if (screen === 'colors') {
			const palette = { neutral: _('Default'), blue: _('Blue'), green: _('Green'), orange: _('Orange'), violet: _('Purple'), rose: _('Pink') };
			const swatches = Object.entries(palette).map(([ key, label ]) => E('button', {
				type: 'button', 'class': 'lc-swatch', 'data-lc-accent': key, 'aria-label': label, title: label,
				'aria-pressed': String(key === limcore.desktopOption('accent')),
				click: () => {
					limcore.desktopOption('accent', key);
					for (const button of swatches) button.setAttribute('aria-pressed', String(button.dataset.lcAccent === key));
				}
			}));
			return subpage(_('Colors'), [
				group(_('Preview'), [ E('div', { 'class': 'lc-palette-preview' }, [
					E('strong', {}, 'LimCore'), E('span', {}, _('Servers')), E('span', {}, _('Settings'))
				]) ]),
				group(_('Accent color'), [ E('div', { 'class': 'lc-swatches' }, swatches) ]),
				E('p', { 'class': 'lc-caption' }, _('These preferences are saved in this browser.'))
			]);
		}
		const stored = (section, key) => uci.get('limcore', section, key);
		const devices = row(_('Device Control'), 'devices/control');
		const ping = stored('config', 'ping_type') || 'get';
		const subCount = L.toArray(stored('subscription', 'subscription_url')).length;
		const ip = stored('config', 'ipv6_support') === '1' ? 'IPv4 + IPv6' : 'IPv4';
		return E('div', { 'class': 'lc-preferences' }, [
			limcore.pageHeading(_('Settings')),
			group(_('Interface'), [
				E('a', { 'class': 'lc-pref', href: L.url('admin/system/system') }, [
					E('span', {}, nativeTheme ? _('Language') : _('Language and theme')),
					E('small', {}, document.documentElement.lang === 'ru' ? 'Русский' : document.documentElement.lang || 'LuCI'), E('span', {}, '›')
				]),
				nativeTheme ? E('label', { 'class': 'lc-pref' }, [ E('span', {}, _('Theme')), theme ]) : '',
				row(_('Colors'), 'settings?screen=colors'),
				row(_('Interface settings'), 'settings?screen=interface')
			]),
			group(_('Tunnel'), [
				row(_('Routing Rules'), 'routing?tab=routing', modes[mode] || mode),
				row(_('DNS Settings'), 'dns?tab=dns_main', stored('config', 'dns_through_vpn') === '1' ? _('DNS through VPN') : ''),
				row(_('Proxy mode'), 'routing?tab=routing&field=proxy_mode', ({ redirect: 'Redirect', redirect_tproxy: 'Redirect + TProxy', redirect_tun: 'Redirect + TUN', tun: 'TUN' })[stored('config', 'proxy_mode') || 'redirect_tproxy']),
				row(_('IP version'), 'routing?tab=routing&field=ipv6_support', ip)
			]),
			group(_('Router'), [
				devices,
				row(_('Access policies'), 'devices/access'),
				row(_('Server Settings'), 'system/server')
			]),
			group(_('More settings'), [
				row(_('Subscriptions'), 'node?tab=subscription', String(subCount)),
				row(_('Ping settings'), 'node?tab=ping', ping.toUpperCase()),
				row(_('Core and updates'), 'system/core', dev ? _('beta') : _('Stable'))
			]),
			group(_('Other'), [
				row(_('Logs'), 'system/core?panel=logs'),
				row(_('Diagnostics'), 'system/diagnostics'),
				row(_('About'), 'system/support', 'LimCore')
			])
		]);
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
