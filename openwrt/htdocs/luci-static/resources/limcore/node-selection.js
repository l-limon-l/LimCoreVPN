/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require baseclass';
'require uci';
'require ui';
'require limcore';

return baseclass.extend({
	create(options) {
		const selected = new Set();
		const busy = new Set();
		let root, all, count, actions = [];
		const rows = () => root ? [...root.querySelectorAll('tr.cbi-section-table-row[data-sid]')] : [];
		const visible = () => rows().filter((row) => options.visible(row.getAttribute('data-sid')));
		const sections = () => uci.sections('limcore', 'node').filter((sec) =>
			options.visible(sec['.name']) && selected.has(sec['.name']));
		const refresh = () => {
			const shown = visible();
			const chosen = sections();
			for (const row of rows()) {
				const on = selected.has(row.getAttribute('data-sid'));
				row.querySelector('.lc-node-check').checked = on;
				row.classList.toggle('lc-node-selected', on);
			}
			if (all) {
				all.checked = shown.length > 0 && shown.every((row) => selected.has(row.getAttribute('data-sid')));
				all.indeterminate = chosen.length > 0 && !all.checked;
				all.disabled = options.map.readonly || !shown.length;
				count.parentElement.style.display = chosen.length || busy.size ? 'flex' : 'none';
				count.textContent = _('Selected: %d').format(chosen.length);
				for (const button of actions) button.disabled = busy.has(button) || options.map.readonly || !chosen.length;
			}
		};
		const handle = (callback) => async (ev) => {
			const button = ev.currentTarget;
			busy.add(button);
			button.disabled = true;
			button.classList.add('spinning');
			try { await callback(); }
			catch (err) { ui.addNotification(null, E('p', {}, [ err.message || String(err) ]), 'error'); }
			finally { busy.delete(button); button.classList.remove('spinning'); button.disabled = false; refresh(); }
		};
		const run = (callback) => () => { const nodes = sections(); if (nodes.length) return callback(nodes); };
		const save = () => options.map.save(null, true).then(() => { selected.clear(); refresh(); });
		const move = () => {
			const chosen = sections();
			if (!chosen.length) return;
			const input = E('input', { 'class': 'cbi-input-text', 'type': 'text', 'list': 'lc-bulk-folders',
				'placeholder': _('No folder'), 'value': options.folder() || '' });
			ui.showModal(_('Move selected nodes'), [
				E('label', {}, [ _('Folder'), ' ', input ]),
				E('datalist', { 'id': 'lc-bulk-folders' }, options.folders().map((f) => E('option', { 'value': f }, [ f ]))),
				E('div', { 'class': 'right' }, [
					E('button', { 'class': 'btn', 'click': ui.hideModal }, _('Cancel')), ' ',
					E('button', { 'type': 'button', 'class': 'btn cbi-button-action', 'click': handle(() => {
						for (const sec of chosen) {
							if (input.value.trim()) uci.set('limcore', sec['.name'], 'folder', input.value.trim());
							else uci.unset('limcore', sec['.name'], 'folder');
						}
						return save().then(ui.hideModal);
					}) }, _('Move'))
				])
			]);
		};
		const remove = () => {
			const chosen = sections();
			if (!chosen.length) return;
			ui.showModal(_('Delete selected nodes'), [
				E('p', {}, _('Delete %d selected nodes?').format(chosen.length)),
				E('div', { 'class': 'right' }, [
					E('button', { 'class': 'btn', 'click': ui.hideModal }, _('Cancel')), ' ',
					E('button', { 'type': 'button', 'class': 'btn cbi-button-negative', 'click': handle(() => {
						const ids = new Set(chosen.map((sec) => sec['.name']));
						for (const sid of ids) uci.remove('limcore', sid);
						for (const option of [ 'main_node', 'main_udp_node' ])
							if (ids.has(uci.get('limcore', 'config', option))) uci.set('limcore', 'config', option, 'nil');
						for (const option of [ 'main_urltest_nodes', 'main_udp_urltest_nodes' ]) {
							const pool = uci.get('limcore', 'config', option);
							if (pool) uci.set('limcore', 'config', option, [].concat(pool).filter((sid) => !ids.has(sid)));
						}
						return save().then(ui.hideModal);
					}) }, _('Delete'))
				])
			]);
		};
		return {
			sections, refresh,
			attach(node) {
				root = node;
				const table = root.querySelector('table.cbi-section-table');
				if (!table || table.classList.contains('lc-node-table')) return;
				table.classList.add('lc-node-table');
				all = E('input', { 'type': 'checkbox', 'aria-label': _('Select all visible nodes'),
					'click': (ev) => ev.stopPropagation(), 'change': () => {
						for (const row of visible()) {
							const sid = row.getAttribute('data-sid');
							if (all.checked) selected.add(sid); else selected.delete(sid);
						}
						refresh();
					} });
				for (const header of table.querySelectorAll('tr.cbi-section-table-titles, tr.cbi-section-table-descr')) {
					const title = header.classList.contains('cbi-section-table-titles');
					header.classList.remove('named');
					header.removeAttribute('data-title');
					header.prepend(E('th', { 'class': 'th cbi-section-table-cell' }, title ? _('Name') : '' ));
					header.prepend(E('th', { 'class': 'th lc-node-select-cell' }, title ? all : '' ));
				}
				for (const row of rows()) {
					const sid = row.getAttribute('data-sid');
					const label = uci.get('limcore', sid, 'label') || sid;
					row.removeAttribute('data-title');
					row.prepend(E('td', { 'class': 'td cbi-value-field', 'data-name': 'label', 'data-title': _('Name') },
						limcore.renderNodeLabel(label)));
					const cb = E('input', { 'type': 'checkbox', 'class': 'lc-node-check',
						'disabled': options.map.readonly || null,
						'aria-label': _('Select node: %s').format(label),
						'change': () => { if (cb.checked) selected.add(sid); else selected.delete(sid); refresh(); } });
					row.prepend(E('td', { 'class': 'td lc-node-select-cell', 'data-title': _('Select') }, cb));
				}
				count = E('span', { 'aria-live': 'polite' });
				const message = E('span', { 'aria-live': 'polite' });
				const button = (label, callback, style) => E('button', {
					'type': 'button', 'class': 'btn cbi-button ' + (style || 'cbi-button-action'),
					'click': handle(callback)
				}, label);
				actions = [
					button(_('Check delay'), run((nodes) => options.delay(message, nodes))),
					button(_('Check speed'), run((nodes) => options.speed(message, nodes))),
					button(_('Move to folder'), move),
					button(_('Delete selected'), remove, 'cbi-button-negative')
				];
				const clear = button(_('Clear selection'), () => { selected.clear(); refresh(); }, 'cbi-button-neutral');
				root.insertBefore(E('div', { 'class': 'lc-node-selection', 'style': 'display:flex;flex-wrap:wrap;align-items:center;gap:.5em;margin:.6em 0' },
					[ count, clear, ...actions, message ]), table);
				root.appendChild(E('style', {},
					'.lc-node-table .lc-node-select-cell{width:2.5em;text-align:center;vertical-align:middle}' +
					'.lc-node-table .lc-node-select-cell input{display:inline-block!important;appearance:auto!important;width:1.1em;height:1.1em;cursor:pointer}' +
					'.lc-node-table .lc-node-selected>td{background-color:rgba(46,158,91,.12)}'));
				refresh();
			}
		};
	}
});
