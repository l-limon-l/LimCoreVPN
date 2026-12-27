/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require fs';
'require poll';
'require rpc';
'require uci';
'require ui';
'require view';
'require limcore';

const CONFIG = 'limcore';

/* The ACL allows exactly this script, run directly (its #! line names ucode). */
const CORE_MGMT = '/usr/share/limcore/scripts/core_mgmt.uc';
const LOW_SPACE_KB = 30720;

const asObject = (reply) => (reply != null && typeof reply === 'object') ? reply : {};

/* Every call resolves; a failure gives {}. */
function safe(call) {
	return (...args) => Promise.resolve().then(() => call(...args)).then(asObject, () => ({}));
}

function coreMgmt(action, ...args) {
	return safe(() => fs.exec_direct(CORE_MGMT, [ action, ...args.map((arg) => (arg == null) ? '' : String(arg)) ], 'json'))();
}

const declare = (method, params) => safe(rpc.declare({
	object: 'luci.limcore',
	method,
	params: params || [],
	expect: { '': {} }
}));

const callRestart = declare('diag_service_restart');
const callAppCheckUpdate = declare('app_check_update');
const callCheckAllUpdates = declare('check_all_updates', ['refresh']);
const callAppSetChannel = declare('app_set_channel', ['channel']);
const callAppUpdate = declare('app_update');
const callAppUpdateStatus = declare('app_update_status');
const callDetectCustomCore = declare('detect_custom_core', ['path']);
const callLogClean = declare('log_clean', ['type']);

/* ---- Small pieces of the look ---- */

const TONES = { ok: '--lc-ok', warn: '--lc-warn', err: '--lc-err', muted: '--lc-muted' };

function paint(node, text, tone) {
	node.style.color = tone ? 'var(%s)'.format(TONES[tone]) : '';
	node.textContent = text == null ? '' : String(text);
	return node;
}

function button(label, style, handler) {
	return E('button', { 'type': 'button', 'class': 'cbi-button' + (style ? ' cbi-button-' + style : ''), 'click': handler }, [ label ]);
}

function setPositive(node, on) {
	if (on)
		node.classList.add('cbi-button-positive');
	else
		node.classList.remove('cbi-button-positive');
}

function row(title, line, controls) {
	return E('div', { 'class': 'lc-ui-row' }, [
		E('div', { 'class': 'k' }, [
			E('div', { 'class': 't' }, title),
			(line != null) ? E('div', { 'class': 's' }, line) : ''
		]),
		controls?.length ? E('div', { 'class': 'acts' }, controls) : ''
	]);
}

function card(rows, hint) {
	return E('div', { 'class': 'lc-ui-block' }, [
		E('div', { 'class': 'lc-ui-rows' }, rows),
		hint ? E('div', { 'class': 'lc-ui-hint' }, hint) : ''
	]);
}

const heading = (text) => E('h3', { 'class': 'lc-ui-h' }, [ text ]);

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

function liveMessage() {
	return E('span', { 'role': 'status' });
}

/* ---- LimCore card ---- */

function renderLimcoreCard(lock) {
	const status = liveMessage();
	const message = liveMessage();
	let channel = uci.get(CONFIG, 'config', 'update_channel') === 'dev' ? 'dev' : 'release';
	let updateTimer = null, check = 0;

	const checkButton = button(_('Check update'), null, checkNow);
	const updateButton = button(_('Update LimCore'), 'action', startUpdate);
	const channelSelect = select(_('Update channel'), { release: _('Stable'), dev: _('Beta (dev)') }, channel, changeChannel);

	function checkNow() {
		const request = ++check;
		checkButton.disabled = true;
		paint(status, _('Checking…'), 'muted');
		paint(message, '');
		return callAppCheckUpdate().then(reply => {
			if (request !== check) return;
			checkButton.disabled = false;
			if (reply.channel) {
				channel = reply.channel;
				restoreChoice(channelSelect, channel);
			}

			const known = !!reply.installed && !!reply.latest && !reply.error;
			updateButton.textContent = known && !reply.update_available ? _('Reinstall') : _('Update LimCore');
			updateButton.setAttribute('aria-label', known && !reply.update_available ? _('Reinstall') + ' LimCore' : _('Update LimCore'));
			setPositive(updateButton, known && reply.update_available);
			if (!known)
				return paint(status, reply.error || _('Check failed'), 'err');
			if (reply.update_available)
				return paint(status, _('Update available: %s → %s').format(reply.installed, reply.latest), 'warn');
			paint(status, _('Up to date (%s)').format(reply.installed), 'ok');
		});
	}

	/* Stop polling: the button comes back, the status word says how it ended. */
	function finishUpdate(word, wordTone, text, tone) {
		if (updateTimer != null) {
			clearTimeout(updateTimer);
			updateTimer = null;
		}
		lock(false);
		paint(status, word, wordTone);
		paint(message, text, tone);
	}

	function pollUpdate(polls) {
		updateTimer = setTimeout(() => {
			updateTimer = null;
			callAppUpdateStatus().then((reply) => {
				polls++;

				if (reply.finished) {
					if (Number(reply.exit_code) === 0) {
						finishUpdate(_('Updated'), 'ok', _('LimCore successfully updated! Reloading...'), 'ok');
						setTimeout(() => window.location.reload(), 2000);
					}
					else
						finishUpdate(_('Error'), 'err',
							_('Update failed (exit code %d) — see /tmp/limcore-update.log').format(reply.exit_code), 'err');
					return;
				}

				if (reply.interrupted)
					return finishUpdate(_('Error'), 'err',
						_('Update was interrupted before it finished — see /tmp/limcore-update.log'), 'err');

				if (reply.running)
					paint(message, _('Updating LimCore & dependencies in background...'), 'muted');

				if (polls >= 150)
					return finishUpdate(_('Error'), 'err',
						_('Update is still running after 5 minutes — check /tmp/limcore-update.log'), 'warn');

				pollUpdate(polls);
			});
		}, 2000);
	}

	function startUpdate() {
		lock(true);
		check++;
		checkButton.disabled = false;
		paint(status, _('Updating...'), 'warn');
		paint(message, _('Starting LimCore update...'), 'muted');

		return callAppUpdate().then((reply) => {
			/* Only a launched update is worth polling (T3). */
			if (reply.result !== true) {
				lock(false);
				paint(status, _('Error'), 'err');
				paint(message, reply.error || _('Failed to launch update process'), 'err');
				return;
			}

			pollUpdate(0);
		});
	}

	function changeChannel() {
		const next = channelSelect.value;
		if (channel === next) return;
		const question = (next === 'dev')
			? _('Switch to the beta channel? LimCore installs the newest beta build now and then follows the betas. They are tested less and may break.')
			: _('Switch to the stable channel? LimCore installs the current stable release now, even if it is older than the beta you have.');

		if (!confirm(question)) {
			restoreChoice(channelSelect, channel);
			return Promise.resolve();
		}

		lock(true);
		check++;
		checkButton.disabled = false;

		return callAppSetChannel(next).then((reply) => {
			if (!reply.result) {
				lock(false);
				paint(status, _('Error'), 'err');
				restoreChoice(channelSelect, channel);
				paint(message, reply.error || _('Could not change the channel'), 'err');
				return;
			}

			channel = next;
			return startUpdate();
		});
	}

	const node = card([
		row('LimCore', [ status, ' ', message ], [ checkButton, updateButton ]),
		row(_('Update channel'), null, [ channelSelect ])
	], _('A newer LimCore installs by itself: the router checks when the service starts and then every hour.<br>The button installs the latest release now. Pressing it again also repairs a half-finished install. The core is updated too.'));

	checkNow();

	return node;
}

/* ---- Core card ---- */

function renderCoreCard(info, lock) {
	const core = info.singbox || {};
	const pkgManager = info.pkg_manager;
	const state = {
		installed: !!core.installed,
		version: core.version || null,
		variant: core.variant || null,
		selected: (info.variant === 'lite' && info.lite_arch) ? 'lite' : 'full'
	};

	const status = liveMessage();
	const message = liveMessage();

	const checkButton = button(_('Check core version'), null, checkRemote);
	const installButton = button('', 'action', () => install());
	const removeButton = button(_('Remove'), 'negative', () => remove());
	let check = 0, current = false;
	const lockBuild = (locked) => {
		lock(locked);
		check++;
		checkButton.disabled = false;
	};

	function label() {
		if (!state.installed)
			return _('Install');
		if (state.variant && state.variant !== state.selected)
			return _('Switch');
		return current ? _('Reinstall') : _('Update');
	}

	const relabel = () => {
		installButton.textContent = label();
		installButton.setAttribute('aria-label', installButton.textContent + ' sing-box');
	};
	const enableInstall = (on) => { installButton.disabled = !on || !pkgManager; };

	function showStatus() {
		if (state.installed)
			paint(status, 'v' + (state.version || '?'), 'ok');
		else
			paint(status, _('Not installed'), 'muted');
	}

	function showRemote(version) {
		current = state.installed && (!state.variant || state.variant === state.selected) && version === state.version;
		setPositive(installButton, !current);
		relabel();
		if (!state.installed || (state.variant && state.variant !== state.selected))
			return paint(status, _('Available: v%s').format(version), 'muted');
		if (current)
			return paint(status, _('Up to date (v%s)').format(version), 'ok');
		paint(status, _('Update available: v%s → v%s').format(state.version, version), 'warn');
	}

	// Reuse the cache only for the build that is actually installed. The app
	// card already shows LimCore's version, so don't list both components twice.
	function cachedVersion(tries) {
		if (!state.installed || (state.variant && state.variant !== state.selected)) return;
		callCheckAllUpdates('').then(reply => {
			if (check) return;
			const components = Array.isArray(reply.components) ? reply.components : [];
			const component = components.find(item => item?.name?.startsWith('sing-box-extended'));
			if (component?.latest && component.installed === state.version)
				showRemote(component.latest);
			if ((reply.pending || reply.refreshing) && tries < 30)
				window.setTimeout(() => { if (!check && status.isConnected) cachedVersion(tries + 1); }, 3000);
		});
	}

	function checkRemote() {
		const request = ++check;
		checkButton.disabled = true;
		paint(message, _('Checking…'), 'muted');
		return coreMgmt('check_remote', state.selected).then(reply => {
			if (request !== check) return;
			checkButton.disabled = false;
			if (reply.error || !reply.version)
				return paint(message, reply.error || _('Check failed'), 'err');
			paint(message, '');
			showRemote(reply.version);
		});
	}

	function fail(text) {
		lockBuild(false);
		showStatus();
		enableInstall(true);
		removeButton.hidden = !state.installed;
		removeButton.disabled = false;
		paint(message, text, 'err');
	}

	async function install() {
		lockBuild(true);
		const variant = state.selected;
		const step = (text) => paint(message, text, 'muted');

		installButton.disabled = true;
		removeButton.disabled = true;
		paint(status, _('Installing...'), 'muted');

		step(_('Checking requirements...'));
		const plan = await coreMgmt('prepare_install', variant);
		if (plan.error || !plan.dl_url || !plan.tmp_path)
			return fail(plan.error || _('Check failed'));

		step(_('Downloading...'));
		const download = await coreMgmt('download_pkg', plan.dl_url, plan.tmp_path, plan.dl_size || 0, plan.sha256);
		if (!download.result)
			return fail(download.error || _('Download failed'));

		step(_('Installing package...'));
		const installed = await coreMgmt('install_pkg', plan.tmp_path, pkgManager);
		if (!installed.result)
			return fail(installed.error || _('Installation failed'));

		step(_('Installing kernel modules...'));
		const modules = await coreMgmt('install_kmods', pkgManager);

		const fresh = asObject((await coreMgmt('info')).singbox);
		if (!fresh.installed)
			return fail(_('Package installed but the sing-box binary is missing — retry the installation'));

		lockBuild(false);
		state.installed = true;
		state.version = fresh.version || null;
		state.variant = fresh.variant || variant;
		current = true;
		removeButton.hidden = false;

		paint(status, state.version ? 'v' + state.version : _('Installed'), 'ok');
		relabel();
		setPositive(installButton, false);
		enableInstall(true);
		removeButton.disabled = false;
		if (modules.result)
			paint(message, _('Installed successfully'), 'ok');
		else
			paint(message, _('Core installed. Check kmod-nft-tproxy and kmod-tun in the package manager. Module installation was not confirmed.'), 'warn');
	}

	function remove() {
		if (!confirm(_('Remove') + ' sing-box-extended?'))
			return Promise.resolve();
		installButton.disabled = true;
		removeButton.disabled = true;
		paint(message, _('Removing...'), 'muted');

		lockBuild(true);
		return coreMgmt('remove').then((reply) => {
			lockBuild(false);
			if (!reply.result) {
				enableInstall(true);
				removeButton.disabled = false;
				return paint(message, reply.error || _('Removal failed'), 'err');
			}

			state.installed = false;
			state.version = null;
			state.variant = null;
			current = false;
			removeButton.hidden = true;
			paint(status, _('Not installed'), 'muted');
			relabel();
			setPositive(installButton, false);
			paint(message, _('Removed successfully'), 'ok');
			enableInstall(true);
			removeButton.disabled = true;
		});
	}

	/* Free space: a number under what a full core needs in red (T6). */
	function space(kb) {
		if (kb == null || kb === '' || isNaN(Number(kb)))
			return E('span', {}, [ '?' ]);

		const node = E('span', {}, [ String(Math.round(Number(kb) / 1024)) ]);

		if (Number(kb) < LOW_SPACE_KB)
			node.setAttribute('style', 'color:var(--lc-err)');

		return node;
	}

	showStatus();
	relabel();
	enableInstall(true);
	removeButton.hidden = !state.installed;
	cachedVersion(0);

	const rows = [
		row('sing-box-extended', [ status, ' ', message ],
			[ checkButton, installButton, removeButton ])
	];

	if (info.lite_arch)
		rows.push(row(_('Build'),
			_('Full: every protocol, about 100 MB (45 MB on a compressing flash). Lite: the same core without NaïveProxy, ACME and features LimCore does not use (Tailscale, OpenVPN and the like), half the size, downloaded from limcore.cc.'),
			[ select(_('Build'), { full: _('Full'), lite: _('Lite') }, state.selected, (ev) => {
				state.selected = ev.target.value;
				check++;
				current = false;
				checkButton.disabled = false;
				setPositive(installButton, false);
				paint(message, '');
				showStatus();
				relabel();
			}) ]));

	rows.push(row(_('Router'), [
		pkgManager || paint(E('span'), _('No supported package manager detected'), 'warn'),
		' · ' + (info.arch || '?') + ' · ',
		_('Free /tmp'), ': ', space(info.tmp_free_kb), ' MB · ',
		_('Free overlay'), ': ', space(info.overlay_free_kb), ' MB'
	]));

	return card(rows, _('Extended sing-box with additional protocols including AmneziaWG and TrustTunnel support. Created by shtorm-7.'));
}

/* ---- No core ---- */

function renderNoCore() {
	const input = E('input', {
		'class': 'cbi-input-text',
		'type': 'text',
		'placeholder': '/path/to/sing-box',
		'aria-label': _('I have a custom core path'),
		'value': uci.get(CONFIG, 'config', 'custom_core_path') || ''
	});
	const message = liveMessage();
	const detectButton = button(_('Detect'), 'action', () => {
		const path = String(input.value || '').trim();

		if (!path)
			return Promise.resolve();

		input.disabled = detectButton.disabled = true;
		paint(message, _('Detecting...'), 'muted');

		return callDetectCustomCore(path).then((reply) => {
			input.disabled = detectButton.disabled = false;

			if (reply.result)
				paint(message, _('Detected') + ': sing-box' + (reply.version ? ' v' + reply.version : '') +
					' — ' + _('reload page to apply'), 'ok');
			else
				paint(message, reply.error || _('Detection failed'), 'err');
		});
	});

	const toggle = () => { detectButton.disabled = !input.value.trim(); };
	input.addEventListener('input', toggle);
	toggle();
	return E('div', { 'class': 'lc-ui-rows lc-core-detect' }, [
		row(paint(E('strong'), _('No core installed'), 'err'), [
			E('details', {}, [
				E('summary', {}, [ _('I have a custom core path') ]),
				E('div', { 'class': 'lc-core-probe' }, [ input, detectButton, message ])
			])
		])
	]);
}

/* ---- Service ---- */

function renderService(lock) {
	const message = liveMessage();
	const restart = button(_('Restart'), 'reset', async () => {
		if (!confirm(_('Restart LimCore now? The connection drops for a few seconds.'))) return;
		lock(true);
		paint(message, _('Restarting… (may take ~5 s)'), 'muted');
		const reply = await callRestart();
		lock(false);
		if (reply.result)
			return paint(message, _('Service restarted'), 'ok');
		paint(message, reply.error || _('Restart failed') +
			(reply.exit_code != null ? ' (exit %s)'.format(reply.exit_code) : ''), 'err');
	});
	return E('div', { 'class': 'lc-ui-rows' }, [
		row(_('Restart LimCore'), [
			_('Restarts the core with the saved settings. If it fails to start, the network loses internet until LimCore is stopped.'),
			' ', message
		], [ restart ])
	]);
}

/* ---- Logs ---- */

const LEVELS = {
	trace: _('Trace'), debug: _('Debug'), info: _('Info'), warn: _('Warn'),
	error: _('Error'), fatal: _('Fatal'), panic: _('Panic')
};

function renderLog(title, type) {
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
		let level = uci.get(CONFIG, 'config', 'log_level');
		if (!LEVELS[level]) level = 'debug';
		const control = select(_('Log level'), LEVELS, level, async () => {
			const next = control.value;
			if (next === level || control.disabled) return;
			control.disabled = true;
			const proxy = control.parentElement.querySelector('.outline-select');
			if (proxy) proxy.inert = true;
			uci.set(CONFIG, 'config', 'log_level', next);
			try {
				// This page has only this UCI value. Don't rerender the log
				// panes or replace the reader's scroll position when it changes.
				await uci.save();
				level = next;
				await ui.changes.apply(true);
			} catch (err) {
				uci.set(CONFIG, 'config', 'log_level', level);
				restoreChoice(control, level);
				ui.addNotification(null, E('p', {}, [ _('Could not save: %s').format(err.message || _('RPC error')) ]), 'error');
			} finally {
				control.disabled = false;
				if (proxy) proxy.inert = false;
			}
		});
		controls.push(E('div', { 'class': 'lc-log-level' }, [ E('span', {}, _('Log level')), control ]));
	}

	const clean = button(_('Clean log'), 'negative', async () => {
		if (!confirm(_('Clean log') + ' — ' + title + '?')) return;
		clean.disabled = true;
		try {
			const reply = await callLogClean(type);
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

return view.extend({
	load() {
		this.logs = new URLSearchParams(location.search).get('panel') === 'logs';
		if (this.logs) return uci.load(CONFIG);
		return Promise.all([ limcore.getBuiltinFeatures(), coreMgmt('info'), uci.load(CONFIG) ]);
	},

	render(data) {
		if (this.logs) {
			const main = renderLog('LimCore', 'daemon');
			main.open = true;
			return E('div', { 'class': 'cbi-map lc-sys' }, [
				limcore.pageHeading(_('Logs'), _('Settings')),
				main, renderLog(_('core client'), 'core')
			]);
		}

		// App and core installers share the package manager. Disallow
		// overlapping changes, including in the theme's proxy select widgets.
		const group = E('fieldset', { 'class': 'lc-maintenance', 'aria-label': _('Core and updates') });
		const lock = busy => {
			group.disabled = busy;
			group.setAttribute('aria-busy', String(busy));
			for (const select of group.querySelectorAll('.outline-select')) select.inert = busy;
		};
		group.append(heading(_('App')), renderLimcoreCard(lock), heading(_('Core')));
		if (!asObject(data[0]).core_type) group.append(renderNoCore());
		group.append(renderCoreCard(asObject(data[1]), lock), heading(_('Service')), renderService(lock));

		return E('div', { 'class': 'cbi-map lc-sys' }, [
			limcore.pageHeading(_('Core and updates'), _('Settings')), group
		]);
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
