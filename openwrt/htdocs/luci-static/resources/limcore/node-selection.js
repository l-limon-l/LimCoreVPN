/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require baseclass';
'require uci';
'require ui';
'require limcore';

// Preserve LuCI's handlers, disabled states and drag target. Only replace
// their contents with icons when the full, labelled node grid is present.
function compactActions(row) {
	for (const [selector, label, path] of [
		['[data-name="_check"] button', _('Check delay and speed'), 'M3 19a10 10 0 1 1 18 0M12 14l5-6M5 8l2 2M12 4v2'],
		['[data-name="_share_node"] button', _('Link / QR'), 'M12 15V3m-5 5 5-5 5 5M5 12H3v9h18v-9h-2'],
		['.cbi-button-edit', _('Edit'), 'M14 5l5 5M4 20l5-1L21 7l-4-4L5 15z'],
		['.cbi-button-remove', _('Delete'), 'M3 6h18M9 6V3h6v3m-10 0 1 15h12l1-15m-9 4v7m4-7v7']
	]) {
		const button = row.querySelector(selector);
		if (!button) continue;
		button.title = label;
		button.setAttribute('aria-label', label);
		button.classList.add('lc-node-icon');
		button.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" ' +
			'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="' + path + '"/></svg>';
	}
}

return baseclass.extend({
	create(options) {
		const selected = new Set();
		const busy = new Set();
		let root, all, count, clear, empty, checking = false, actions = [], checks = [];
		const message = E('span', { 'class': 'lc-node-progress', 'aria-live': 'polite' });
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
				const check = row.querySelector('[data-name="_check"] button');
				if (check) check.disabled = checking || options.map.readonly;
			}
			if (all) {
				const folderChecks = !!options.stopButton && !options.map.readonly;
				all.checked = shown.length > 0 && shown.every((row) => selected.has(row.getAttribute('data-sid')));
				all.indeterminate = chosen.length > 0 && !all.checked;
				all.disabled = options.map.readonly || !shown.length;
				empty.hidden = shown.length > 0;
				count.parentElement.style.display = chosen.length || checking || busy.size || (folderChecks && shown.length) ? 'flex' : 'none';
				count.textContent = chosen.length ? _('Selected: %d').format(chosen.length) : _('Own nodes');
				clear.hidden = !chosen.length;
				for (const button of actions) {
					button.hidden = !chosen.length;
					button.disabled = busy.has(button) || options.map.readonly || !chosen.length;
				}
				for (const button of checks)
					button.disabled = checking || busy.has(button) || options.map.readonly || (!chosen.length && !(folderChecks && shown.length));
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
		// The router has one probe job and the grid has one progress line. A
		// second press would interrupt the first job and overwrite its results.
		const measure = async (nodes, ...callbacks) => {
			if (checking || options.map.readonly || !nodes.length) return;
			checking = true;
			refresh();
			try {
				for (const callback of callbacks) await callback(message, nodes);
			}
			finally { checking = false; refresh(); }
		};
		// In the full node view the same two checks target the selection, or the
		// visible folder while nothing is selected. Never include a hidden folder.
		const run = (callback) => () => {
			let nodes = sections();
			if (!nodes.length && options.stopButton)
				nodes = uci.sections('limcore', 'node').filter((sec) => options.visible(sec['.name']));
			return measure(nodes, callback);
		};
		const save = async () => {
			if (options.save) await options.save();
			else await options.map.save(null, true);
			selected.clear();
			refresh();
		};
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
			checkNode(sid) {
				return measure([ { '.name': sid } ], options.delay, options.speed);
			},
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
				// Newer LuCI emits real title cells. Older releases use CSS ::before
				// and a data-title attribute, so only those releases need a new cell.
				const nativeNames = table.querySelector('tr[data-sid] > td.cbi-section-table-titles');
				for (const header of table.querySelectorAll('tr.cbi-section-table-titles, tr.cbi-section-table-descr')) {
					const title = header.classList.contains('cbi-section-table-titles');
					header.classList.remove('named');
					header.removeAttribute('data-title');
					if (!nativeNames)
						header.prepend(E('th', { 'class': 'th cbi-section-table-cell' }, title ? _('Name') : '' ));
					header.prepend(E('th', { 'class': 'th lc-node-select-cell' }, title ? all : '' ));
				}
				for (const row of rows()) {
					const sid = row.getAttribute('data-sid');
					const label = uci.get('limcore', sid, 'label') || sid;
					row.removeAttribute('data-title');
					const name = row.querySelector('td.cbi-section-table-titles') || E('td', { 'class': 'td cbi-value-field' });
					name.dataset.name = 'label';
					name.dataset.title = _('Name');
					name.replaceChildren(limcore.renderNodeLabel(label));
					if (options.describe) {
						name.appendChild(options.describe(sid));
						compactActions(row);
					}
					if (!name.parentNode) row.prepend(name);
					const cb = E('input', { 'type': 'checkbox', 'class': 'lc-node-check',
						'disabled': options.map.readonly || null,
						'aria-label': _('Select node: %s').format(label),
						'change': () => { if (cb.checked) selected.add(sid); else selected.delete(sid); refresh(); } });
					row.prepend(E('td', { 'class': 'td lc-node-select-cell', 'data-title': _('Select') }, cb));
				}
				count = E('span', { 'aria-live': 'polite' });
				const button = (label, callback, style) => E('button', {
					'type': 'button', 'class': 'btn cbi-button ' + (style || 'cbi-button-action'),
					'click': handle(callback)
				}, label);
				checks = [
					button(_('Check delay'), run(options.delay)),
					button(_('Check speed'), run(options.speed))
				];
				actions = [
					button(_('Move to folder'), move),
					button(_('Delete selected'), remove, 'cbi-button-negative')
				];
				clear = button(_('Clear selection'), () => { selected.clear(); refresh(); }, 'cbi-button-neutral');
				count.className = 'lc-node-count';
				root.insertBefore(E('div', { 'class': 'lc-node-selection' },
					[ count, clear, ...checks, options.stopButton || '', ...actions, message ]), table);
				empty = E('p', { 'class': 'lc-node-empty' }, _('This folder has no manually added or imported nodes.'));
				table.after(empty);
				refresh();
			}
		};
	}
});
