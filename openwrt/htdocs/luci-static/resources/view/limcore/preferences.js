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
		return E('div', { 'class': 'lc-preferences' }, [
			E('h2', {}, _('Settings')),
			group(_('Interface'), [
				nativeTheme ? E('label', { 'class': 'lc-pref' }, [ E('span', {}, _('Theme')), theme ]) : '',
				E('a', { 'class': 'lc-pref', href: L.url('admin/system/system') }, [
					E('span', {}, nativeTheme ? _('Language') : _('Language and theme')), E('small', {}, 'LuCI'), E('span', {}, '›')
				])
			]),
			group(_('Tunnel'), [
				row(_('Routing Rules'), 'routing?tab=routing', modes[mode] || mode),
				row(_('DNS Settings'), 'dns?tab=dns_main'),
				row(_('Device Control'), 'devices/control'),
				row(_('Access policies'), 'devices/access'),
				row(_('Server Settings'), 'system/server')
			]),
			group(_('More settings'), [
				row(_('Subscriptions'), 'node?tab=subscription'),
				row(_('Ping settings'), 'node?tab=ping'),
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
