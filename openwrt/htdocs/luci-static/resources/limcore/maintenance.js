/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require baseclass';
'require rpc';
'require view';
'require limcore';

// Keep this summary out of LuCI's UCI cache. Editors must always see the
// complete configuration, even if a maintenance view loaded first.
const read = rpc.declare({
	object: 'luci.limcore.config', method: 'maintenance_info', reject: true, nobatch: true
});

function button(label, style, handler) {
	return E('button', { 'type': 'button', 'class': 'cbi-button' + (style ? ' cbi-button-' + style : ''), 'click': handler }, [ label ]);
}

function select(label, choices, value, onchange) {
	const node = E('select', { 'class': 'cbi-input-select', 'aria-label': label, 'change': onchange },
		Object.keys(choices).map((key) => E('option', { 'value': key }, [ choices[key] ])));

	node.value = value;
	return node;
}

// The theme mirrors options in its own control. A cancelled choice must reset both.
function restoreChoice(node, value) {
	node.value = value;
	for (const option of node.options) {
		if (option.value === value) option.setAttribute('selected', '');
		else option.removeAttribute('selected');
	}
}

return baseclass.extend({
	button,
	select,
	restoreChoice,
	page(render) {
		return limcore.appView({
			async load() {
				try {
					const info = await read();
					if (info?.error === 'missing')
						return { error: _('The LimCore configuration is missing.') };
					if (!info?.error && [ 'release', 'dev' ].includes(info?.channel)) return info;
				} catch (err) {
					if (/ubus code 6\b|access denied|permission denied|HTTP error 403/i.test(err?.message || err))
						return { error: _('LuCI could not read the LimCore settings. Check your account permissions.') };
				}
				return { error: _('LuCI could not read the LimCore settings.') };
			},
			render(info) {
				return info.error ? limcore.loadError(info.error) : render(info);
			},
			handleSave: null,
			handleSaveApply: null,
			handleReset: null
		});
	}
});
