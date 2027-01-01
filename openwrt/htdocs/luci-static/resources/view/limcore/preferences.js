/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require limcore';
'require limcore.maintenance as maintenance';

return maintenance.page(info => {
	const row = (label, path, value) => {
		const [ route, query ] = path.split('?');
		return E('a', { 'class': 'lc-pref', href: L.url('admin/vpn/limcore/' + route) + (query ? '?' + query : '') }, [
			E('span', {}, label), E('small', {}, value || ''), E('span', { 'aria-hidden': 'true' }, '›')
		]);
	};
	const group = (title, rows) => E('section', {}, [ E('h3', {}, title), E('div', {}, rows) ]);
	// Theme and language belong to the router. These options are local to this browser.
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
		choice(_('Layout'), 'layout', { classic: _('Classic'), desktop: _('Desktop') }),
		choice(_('Row spacing'), 'density', { standard: _('Standard'), compact: _('Compact') }),
		choice(_('Setting descriptions'), 'hints', { auto: _('On demand'), show: _('Show'), hide: _('Hide') }),
		E('div', { 'class': 'lc-pref lc-accent-label' }, [ E('span', {}, _('Accent color')), value ]),
		E('div', { 'class': 'lc-swatches', role: 'group', 'aria-label': _('Accent color') }, swatches)
	]);
	appearance.appendChild(E('p', { 'class': 'lc-caption' }, _('These preferences are saved in this browser.')));
	// Keep bookmarks from builds which offered separate Appearance and Colors screens.
	if (screen === 'colors' || screen === 'interface')
		return E('div', { 'class': 'lc-preferences' }, [limcore.pageHeading(_('Interface settings'), _('Settings')), appearance]);
	const ping = String(info.ping_type || 'get').toUpperCase();
	return E('div', { 'class': 'lc-preferences' }, [
		limcore.pageHeading(_('Settings')),
		E('div', { 'class': 'lc-pref-grid' }, [
			group(_('Router'), [
				row(_('Nodes'), 'node'),
				row(_('Access policies'), 'devices/access'),
				row(_('Ping settings'), 'node?tab=ping', ping),
				row(_('Server Settings'), 'system/server'),
				row(_('Core and updates'), 'system/core'),
				row(_('Diagnostics'), 'system/diagnostics'),
				row(_('Logs'), 'system/core?panel=logs')
			]),
			appearance
		])
	]);
});
