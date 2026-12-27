/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require dom';
'require form';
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

const callInitAction = rpc.declare({
	object: 'rc',
	method: 'init',
	params: ['name', 'action'],
	expect: { '': {} }
});

const callAppCheckUpdate = declare('app_check_update');
const callCheckAllUpdates = declare('check_all_updates', ['refresh']);
const callAppSetChannel = declare('app_set_channel', ['channel']);
const callAppUpdate = declare('app_update');
const callAppUpdateStatus = declare('app_update_status');
const callDetectCustomCore = declare('detect_custom_core', ['path']);
const callLogClean = declare('log_clean', ['type']);

/* ---- Small pieces of the look ---- */

const TONES = { ok: '--lc-ok', warn: '--lc-warn', err: '--lc-err', muted: '--lc-muted' };

function paint(node, text, tone, extra) {
	node.setAttribute('style', (tone ? 'color:var(%s);'.format(TONES[tone]) : '') + (extra || ''));
	dom.content(node, (text == null) ? '' : String(text));
	return node;
}

function button(label, style, handler) {
	return E('button', { 'class': 'cbi-button' + (style ? ' cbi-button-' + style : ''), 'click': handler }, [ label ]);
}

function setPositive(node, on) {
	if (on)
		node.classList.add('cbi-button-positive');
	else
		node.classList.remove('cbi-button-positive');
}

function row(title, line, controls, extraClass) {
	return E('div', { 'class': 'lc-ui-row' + (extraClass ? ' ' + extraClass : '') }, [
		E('div', { 'class': 'k' }, [
			E('div', { 'class': 't' }, title),
			(line != null) ? E('div', { 'class': 's' }, line) : ''
		]),
		E('div', { 'class': 'acts' }, controls || [])
	]);
}

function card(rows, hint, style) {
	return E('div', { 'class': 'lc-ui-block' }, [
		E('div', { 'class': 'lc-ui-rows', 'style': style || null }, rows),
		hint ? E('div', { 'class': 'lc-ui-hint' }, hint) : ''
	]);
}

const heading = (text) => E('h3', { 'class': 'lc-ui-h' }, [ text ]);

function select(choices, value, onchange, style) {
	const node = E('select', { 'class': 'cbi-input-select', 'style': style || null, 'change': onchange },
		Object.keys(choices).map((key) => E('option', { 'value': key }, [ choices[key] ])));

	node.value = value;
	return node;
}

/* ---- LimCore card ---- */

function renderLimcoreCard() {
	const status = paint(E('strong'), _('Installed'), 'ok');
	const version = E('span');
	const message = E('span');
	const components = E('div');
	let channel = (uci.get(CONFIG, 'config', 'update_channel') === 'dev') ? 'dev' : 'release';
	let componentTimer = null;
	let updateTimer = null;

	const checkButton = button(_('Check update'), null, () => checkNow());
	const updateButton = button(_('Update LimCore'), 'action', () => startUpdate());
	const channelSelect = select({ release: _('Stable'), dev: _('Beta (dev)') }, channel, () => changeChannel());

	function showVersions(reply) {
		if (reply.channel) {
			channel = reply.channel;
			channelSelect.value = reply.channel;
		}

		if (reply.error || (!reply.installed && !reply.latest))
			return paint(version, reply.error || _('Check failed'), 'err');

		if (reply.update_available) {
			paint(version, _('Update available: %s → %s').format(reply.installed, reply.latest), 'warn');
			setPositive(updateButton, true);
		}
		else {
			paint(version, _('Up to date (%s)').format(reply.installed || reply.latest), 'ok');
			setPositive(updateButton, false);
		}
	}

	const waitComponents = () => paint(components, _('Checking every installed component…'), 'muted', 'font-style:italic');

	function askComponents(refresh, tries) {
		return callCheckAllUpdates(refresh).then((reply) => showComponents(reply, tries));
	}

	function showComponents(reply, tries) {
		if (componentTimer != null) {
			clearTimeout(componentTimer);
			componentTimer = null;
		}

		if ((reply.pending || reply.refreshing) && tries < 30)
			componentTimer = setTimeout(() => {
				componentTimer = null;
				askComponents('', tries + 1);
			}, 3000);

		if (reply.pending && tries < 30)
			return waitComponents();

		if (!Array.isArray(reply.components))
			return paint(components, _('Could not check components'), 'err', 'font-style:italic');

		components.removeAttribute('style');
		dom.content(components, reply.components.map((item) => {
			if (item.latest == null)
				return paint(E('div'), _('%s — could not reach GitHub').format(item.name), 'err');
			if (item.update_available)
				return paint(E('div'), _('%s — update available: %s → %s').format(item.name, item.installed, item.latest), 'warn');
			return paint(E('div'), _('%s — up to date (%s)').format(item.name, item.installed || item.latest), 'ok');
		}));
	}

	function checkNow() {
		checkButton.disabled = true;
		paint(version, _('Checking…'), 'muted');
		waitComponents();

		return Promise.all([ callAppCheckUpdate(), callCheckAllUpdates('1') ]).then((replies) => {
			showVersions(replies[0]);
			showComponents(replies[1], 0);
			checkButton.disabled = false;
		});
	}

	/* Stop polling: the button comes back, the status word says how it ended. */
	function finishUpdate(word, wordTone, text, tone) {
		if (updateTimer != null) {
			clearTimeout(updateTimer);
			updateTimer = null;
		}
		channelSelect.disabled = updateButton.disabled = false;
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
						finishUpdate(_('Installed'), 'err',
							_('Update failed (exit code %d) — see /tmp/limcore-update.log').format(reply.exit_code), 'err');
					return;
				}

				if (reply.interrupted)
					return finishUpdate(_('Installed'), 'err',
						_('Update was interrupted before it finished — see /tmp/limcore-update.log'), 'err');

				if (reply.running)
					paint(message, _('Updating LimCore & dependencies in background...'), 'muted');

				if (polls >= 150)
					return finishUpdate(_('Installed'), 'err',
						_('Update is still running after 5 minutes — check /tmp/limcore-update.log'), 'warn');

				pollUpdate(polls);
			});
		}, 2000);
	}

	function startUpdate() {
		channelSelect.disabled = updateButton.disabled = true;
		paint(status, _('Updating...'), 'warn');
		paint(message, _('Starting LimCore update...'), 'muted');

		return callAppUpdate().then((reply) => {
			/* Only a launched update is worth polling (T3). */
			if (reply.result !== true) {
				channelSelect.disabled = updateButton.disabled = false;
				paint(status, _('Installed'), 'ok');
				paint(message, reply.error || _('Failed to launch update process'), 'err');
				return;
			}

			pollUpdate(0);
		});
	}

	function changeChannel() {
		const next = channelSelect.value;
		const question = (next === 'dev')
			? _('Switch to the beta channel? LimCore installs the newest beta build now and then follows the betas. They are tested less and may break.')
			: _('Switch to the stable channel? LimCore installs the current stable release now, even if it is older than the beta you have.');

		if (!confirm(question)) {
			channelSelect.value = channel;
			return Promise.resolve();
		}

		updateButton.disabled = channelSelect.disabled = true;

		return callAppSetChannel(next).then((reply) => {
			updateButton.disabled = channelSelect.disabled = false;

			if (!reply.result) {
				channelSelect.value = channel;
				paint(message, reply.error || _('Could not change the channel'), 'err');
				return;
			}

			channel = next;
			return startUpdate();
		});
	}

	const node = card([
		row('LimCore', [ status, ' · ', version, ' ', message ], [ checkButton, ' ', updateButton ]),
		row(_('Update channel'), null, [ channelSelect ]),
		E('div', { 'class': 'lc-ui-row lc-ui-list' }, [ components ])
	], _('A newer LimCore installs by itself: the router checks when the service starts and then every hour.<br>The button installs the latest release now. Pressing it again also repairs a half-finished install. The core is updated too.'));

	callAppCheckUpdate().then(showVersions);
	askComponents('', 0);

	return node;
}

/* ---- Core card ---- */

function renderCoreCard(info) {
	const core = info.singbox || {};
	const pkgManager = info.pkg_manager;
	const state = {
		installed: !!core.installed,
		version: core.version || null,
		variant: core.variant || null,
		selected: (info.variant === 'lite' && info.lite_arch) ? 'lite' : 'full'
	};

	const status = E('strong');
	const remote = E('span');
	const message = E('span');

	const checkButton = button(_('Check update'), null, () => checkRemote());
	const installButton = button('', 'action', () => install());
	const removeButton = button(_('Remove'), 'negative', () => remove());
	let variantSelect, changingBuild = false;
	const lockBuild = (locked) => {
		changingBuild = locked;
		if (variantSelect) variantSelect.disabled = locked;
		checkButton.disabled = locked;
	};

	if (!pkgManager)
		installButton.setAttribute('title', _('No supported package manager detected'));

	function label() {
		if (!state.installed)
			return _('Install');
		if (state.variant && state.variant !== state.selected)
			return _('Switch');
		return _('Update');
	}

	const relabel = () => dom.content(installButton, label());
	const enableInstall = (on) => { installButton.disabled = !on || !pkgManager; };

	function showStatus() {
		if (state.installed)
			paint(status, 'v' + (state.version || '?'), 'ok');
		else
			paint(status, _('Not installed'), 'muted');
	}

	function checkRemote() {
		const variant = state.selected;
		checkButton.disabled = true;
		paint(remote, _('Checking...'), 'muted');

		return coreMgmt('check_remote', variant).then((reply) => {
			if (changingBuild) return;
			checkButton.disabled = false;
			if (variant !== state.selected) return;
			setPositive(installButton, false);

			if (reply.error)
				return paint(remote, reply.error, 'err');
			if (!reply.version)
				return paint(remote, _('Check failed'), 'err');
			if (!state.installed || (state.variant && state.variant !== state.selected))
				return paint(remote, _('Available: v%s').format(reply.version), 'muted');
			if (reply.version === state.version)
				return paint(remote, _('Up to date (v%s)').format(reply.version), 'ok');

			paint(remote, _('Update available: v%s → v%s').format(state.version, reply.version), 'warn');
			setPositive(installButton, true);
		});
	}

	function fail(text) {
		lockBuild(false);
		showStatus();
		enableInstall(true);
		removeButton.disabled = !state.installed;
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
	removeButton.disabled = !state.installed;

	const rows = [
		row('sing-box-extended', [ status, ' ', remote, ' ', message ],
			[ checkButton, ' ', installButton, ' ', removeButton ])
	];

	if (info.lite_arch)
		rows.push(row(_('Build'),
			_('Full: every protocol, about 100 MB (45 MB on a compressing flash). Lite: the same core without NaïveProxy, ACME and features LimCore does not use (Tailscale, OpenVPN and the like), half the size, downloaded from limcore.cc.'),
			[ variantSelect = select({ full: _('Full'), lite: _('Lite') }, state.selected, (ev) => {
				state.selected = ev.target.value;
				setPositive(installButton, false);
				paint(remote, '');
				relabel();
			}) ]));

	rows.push(row(_('Router'), [
		(pkgManager || _('none detected')) + ' · ' + (info.arch || '?') + ' · ',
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
		'style': 'width:260px',
		'value': uci.get(CONFIG, 'config', 'custom_core_path') || ''
	});
	const message = E('span');
	const detectButton = button(_('Detect'), 'action', () => {
		const path = String(input.value || '').trim();

		if (!path)
			return Promise.resolve();

		detectButton.disabled = true;
		paint(message, _('Detecting...'), 'muted');

		return callDetectCustomCore(path).then((reply) => {
			detectButton.disabled = false;

			if (reply.result)
				paint(message, _('Detected') + ': sing-box' + (reply.version ? ' v' + reply.version : '') +
					' — ' + _('reload page to apply'), 'ok');
			else
				paint(message, reply.error || _('Detection failed'), 'err');
		});
	});

	return E('div', { 'class': 'lc-ui-rows', 'style': 'margin-bottom:12px' }, [
		row(paint(E('strong'), _('No core installed'), 'err'), [
			E('details', {}, [
				E('summary', {}, [ _('I have a custom core path') ]),
				E('div', {}, [ input, ' ', detectButton, ' ', message ])
			])
		])
	]);
}

/* ---- Service ---- */

function renderService() {
	return E('div', { 'class': 'lc-ui-rows' }, [
		row(_('Restart LimCore'),
			_('Restarts the core with the saved settings. If it fails to start, the network loses internet until LimCore is stopped.'),
			[ button(_('Restart'), 'reset', () => {
				if (!confirm(_('Restart LimCore now? The connection drops for a few seconds.')))
					return Promise.resolve();

				return callInitAction('limcore', 'restart').then((reply) => {
					if (reply?.result === false || reply?.error) throw new Error(reply.error || _('Check failed'));
					ui.addNotification(null, E('p', {}, [ _('LimCore is restarting.') ]), 'info');
				}).catch((err) => ui.addNotification(null, E('p', {}, err.message || _('Check failed')), 'error'));
			}) ])
	]);
}

/* ---- Logs ---- */

const LOG_STYLE = '.lc-log-view{height:420px;overflow:auto;margin:0;padding:8px 10px;border-radius:8px;' +
	'background:#111;color:#ddd;font-family:monospace;font-size:12px;white-space:pre-wrap;word-break:break-word;overflow-wrap:anywhere}';

const LEVELS = {
	trace: _('Trace'), debug: _('Debug'), info: _('Info'), warn: _('Warn'),
	error: _('Error'), fatal: _('Fatal'), panic: _('Panic')
};

function renderLog(map, title, type) {
	const box = E('div', { 'class': 'lc-log-view' }, [
		E('img', { 'src': L.resource('icons/loading.svg'), 'alt': _('Loading'), 'style': 'vertical-align:middle' }),
		' ', _('Collecting data...')
	]);
	let shown = null;

	function show(text) {
		if (shown == null) {
			shown = text;
			dom.content(box, text);
			box.scrollTop = box.scrollHeight;
			return;
		}

		if (text === shown)
			return;

		const atBottom = box.scrollHeight - box.scrollTop - box.clientHeight <= 30;

		shown = text;
		dom.content(box, text);
		if (atBottom)
			box.scrollTop = box.scrollHeight;
	}

	const panel = E('details', { 'class': 'cbi-map lc-ui-log' }, [
		E('summary', {}, [ _('%s log').format(title) ])
	]);
	let reading;
	const refresh = () => {
		if (!panel.open || document.hidden || !panel.isConnected) return Promise.resolve();
		return reading ||= Promise.resolve()
		.then(() => fs.read_direct('/var/run/limcore/%s.log'.format(type), 'text'))
		.then((text) => show(String(text || '').trim() || _('Log is empty.')), (err) => {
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
		const current = uci.get(CONFIG, 'config', 'log_level');

		controls.push(select(LEVELS, LEVELS[current] ? current : 'debug', (ev) => {
			uci.set(CONFIG, 'config', 'log_level', ev.target.value);
			return map.save(null, true).then(() => ui.changes.apply(true));
		}, 'width:6em'), ' ');
	}

	controls.push(button(_('Clean log'), 'action', async () => {
		if (!confirm(_('Clean log') + ' — ' + title + '?')) return;
		const reply = await callLogClean(type);
		if (reply.result !== true)
			return ui.addNotification(null, E('p', {}, reply.error || _('RPC error')), 'error');
		await reading;
		return refresh();
	}));

	panel.append(
		E('div', { 'style': 'margin-bottom:.5em' }, controls),
		box,
		E('div', { 'style': 'text-align:right' }, [
			E('small', {}, [ _('Refresh every %s seconds.').format(L.env.pollinterval) ])
		])
	);
	return panel;
}

return view.extend({
	load() {
		return Promise.all([
			limcore.getBuiltinFeatures(),
			coreMgmt('info'),
			uci.load(CONFIG)
		]);
	},

	render(data) {
		const features = asObject(data[0]);
		const info = asObject(data[1]);
		const logs = new URLSearchParams(location.search).get('panel') === 'logs';
		const m = new form.Map(CONFIG, logs ? _('Logs') : _('Core and updates'));
		let s, o;

		if (!logs) {
			s = m.section(form.NamedSection, 'config', 'limcore');
			s.anonymous = true;
			o = s.option(form.DummyValue, '_cards');
			o.render = () => E('div', { 'class': 'lc-sys' }, [
				heading('LimCore'),
				renderLimcoreCard(),
				heading(_('Core')),
				features.core_type ? '' : renderNoCore(),
				renderCoreCard(info),
				heading(_('Service')),
				renderService()
			]);
		}

		s = m.section(form.NamedSection, 'config', 'limcore');
		s.anonymous = true;
		o = s.option(form.DummyValue, '_logs');
		o.render = () => E('div', { 'class': 'lc-sys' }, [
			E('style', {}, [ LOG_STYLE ]),
			renderLog(m, 'LimCore', 'daemon'),
			renderLog(m, _('core client'), 'core')
		]);

		return m.render().then((node) => {
			limcore.settingsHeading(node);
			if (logs) {
				const first = node.querySelector('.lc-ui-log');
				if (first) first.open = true;
			}
			return node;
		});
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
