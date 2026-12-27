/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require fs';
'require poll';
'require rpc';
'require uci';
'require ui';
'require limcore';
'require limcore.about as about';
'require limcore.maintenance as maintenance';

// Bookmarks to /system and /system/core open the same screen as /system/support.
if (new URLSearchParams(location.search).get('panel') !== 'logs')
	return maintenance.page(about.renderAbout);

const callLogClean = rpc.declare({
	object: 'luci.limcore', method: 'log_clean', params: ['type'], expect: { '': {} }
});

const { button, select, restoreChoice } = maintenance;

/* ---- Logs ---- */

const LEVELS = {
	trace: _('Trace'), debug: _('Debug'), info: _('Info'), warn: _('Warn'),
	error: _('Error'), fatal: _('Fatal'), panic: _('Panic')
};

function renderLog(title, type, logLevel) {
	const label = _('%s log').format(title);
	const box = E('div', { 'class': 'lc-log-view', 'role': 'region', 'tabindex': '0', 'aria-label': label },
		[ _('Collecting data...') ]);
	let shown = null;

	function show(text, hasEntries = false) {
		clean.hidden = !hasEntries;
		box.classList.toggle('lc-log-empty', !hasEntries);
		box.tabIndex = hasEntries ? 0 : -1;
		if (shown == null) {
			shown = text;
			box.textContent = text;
			box.scrollTop = box.scrollHeight;
			return;
		}

		if (text === shown)
			return;

		const atBottom = box.scrollHeight - box.scrollTop - box.clientHeight <= 30;

		shown = text;
		box.textContent = text;
		if (atBottom)
			box.scrollTop = box.scrollHeight;
	}

	const panel = E('details', { 'class': 'cbi-map lc-ui-log' }, [
		E('summary', {}, [ label ])
	]);
	let reading;
	const refresh = () => {
		if (!panel.open || document.hidden || !panel.isConnected) return Promise.resolve();
		return reading ||= Promise.resolve()
		.then(() => fs.read_direct('/var/run/limcore/%s.log'.format(type), 'text'))
		.then((text) => {
			const entries = String(text || '').trim();
			show(entries || _('Log is empty.'), !!entries);
		}, (err) => {
			const said = String(err && err.name) + ' ' + String(err && err.message) + ' ' + String(err);

			show(/NotFoundError/.test(said)
				? _('Log file does not exist.')
				: _('Unknown error: %s').format((err && err.message) || err));
		}).finally(() => { reading = null; });
	};
	panel.addEventListener('toggle', refresh);
	poll.add(refresh, L.env.pollinterval);

	const controls = [];

	if (type === 'core') {
		let level = logLevel;
		if (!LEVELS[level]) level = 'debug';
		const control = select(_('Log level'), LEVELS, level, async () => {
			const next = control.value;
			if (next === level || control.disabled) return;
			control.disabled = true;
			const proxy = control.parentElement.querySelector('.outline-select');
			if (proxy) proxy.inert = true;
			try {
				// Apply affects every staged package in this LuCI session.
				if (await limcore.hasPendingChanges()) {
					restoreChoice(control, level);
					ui.addNotification(null, E('p', {}, _('Apply or revert the pending LuCI changes first.')), 'warning');
					return;
				}
				// Use LuCI's staged write directly. uci.save() would reload every
				// server to save a single option and replace the UCI cache.
				await uci.callSet('limcore', 'config', { log_level: next });
				await ui.changes.apply(true);
				level = next;
			} catch (err) {
				restoreChoice(control, level);
				ui.addNotification(null, E('p', {}, [ _('Could not save: %s').format(err.message || _('RPC error')) ]), 'error');
			} finally {
				control.disabled = false;
				if (proxy) proxy.inert = false;
			}
		});
		control.disabled = !L.hasViewPermission();
		controls.push(E('div', { 'class': 'lc-log-level' }, [ E('span', {}, _('Log level')), control ]));
	}

	const clean = button(_('Clean log'), 'negative', async () => {
		if (!confirm(_('Clean log') + ' — ' + title + '?')) return;
		clean.disabled = true;
		try {
			const reply = await L.resolveDefault(callLogClean(type), {});
			if (reply.result !== true)
				return ui.addNotification(null, E('p', {}, [ reply.error || _('RPC error') ]), 'error');
			await reading;
			await refresh();
		} finally {
			clean.disabled = false;
		}
	});
	clean.hidden = true;
	clean.setAttribute('aria-label', _('Clean log') + ' · ' + title);
	if (controls.length) panel.appendChild(E('div', { 'class': 'lc-log-tools' }, controls));
	panel.append(box, E('div', { 'class': 'lc-log-note' }, [
		E('span', {}, [ _('Refresh every %s seconds.').format(L.env.pollinterval) ]), clean
	]));
	return panel;
}

return maintenance.page(info => {
	const main = renderLog('LimCore', 'daemon');
	main.open = true;
	return E('div', { 'class': 'cbi-map lc-sys' }, [
		limcore.pageHeading(_('Logs'), _('Settings')),
		main, renderLog(_('core client'), 'core', info.log_level)
	]);
});
