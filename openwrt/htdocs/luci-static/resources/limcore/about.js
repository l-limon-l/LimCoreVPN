/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require fs';
'require baseclass';
'require dom';
'require rpc';
'require limcore';
'require limcore.maintenance as maintenance';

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

/* ---- Small pieces of the look ---- */

const TONES = { ok: '--lc-ok', warn: '--lc-warn', err: '--lc-err', muted: '--lc-muted' };

function paint(node, text, tone) {
	node.style.color = tone ? 'var(%s)'.format(TONES[tone]) : '';
	node.textContent = text == null ? '' : String(text);
	return node;
}

const { button, select, restoreChoice } = maintenance;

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

function liveMessage() {
	return E('span', { 'role': 'status' });
}

/* ---- LimCore card ---- */

function renderLimcoreCard(info, lock, subscribe) {
	const installed = E('span', { 'class': 'lc-installed' }, info.installed || '—');
	const status = liveMessage();
	const message = liveMessage();
	let channel = info.channel;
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

			if (reply.installed) installed.textContent = reply.installed;
			showUpdate(reply);
		});
	}

	function showUpdate(reply) {
		const known = !!reply.installed && !!reply.latest && !reply.error;
		const available = known && reply.installed !== reply.latest;
		updateButton.textContent = known && !available ? _('Reinstall') : _('Update LimCore');
		updateButton.setAttribute('aria-label', known && !available ? _('Reinstall') + ' LimCore' : _('Update LimCore'));
		setPositive(updateButton, available);
		if (!known)
			return paint(status, reply.error || _('Check failed'), 'err');
		if (available)
			return paint(status, _('Available: v%s').format(reply.latest), 'warn');
		paint(status, _('Up to date'), 'ok');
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

	async function changeChannel() {
		const next = channelSelect.value;
		if (channel === next) return;
		const question = (next === 'dev')
			? _('Switch to the beta channel? LimCore installs the newest beta build now and then follows the betas. They are tested less and may break.')
			: _('Switch to the stable channel? LimCore installs the current stable release now, even if it is older than the beta you have.');

		if (!await limcore.ask(question, _('Switch channel'))) {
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
		row([ 'LimCore · ', installed ], [ status, ' ', message ], [ checkButton, updateButton ]),
		row(_('Update channel'), null, [ channelSelect ])
	], _('A newer LimCore installs by itself: the router checks when the service starts and then every hour.<br>The button installs the latest release now. Pressing it again also repairs a half-finished install. The core is updated too.'));

	// rpcd serves calls in sequence. Only an explicit click may perform a
	// synchronous network check. Discard cached results from other installs.
	subscribe(components => {
		if (check) return;
		const app = components.find(c => [ 'LimCore App', 'LimCore' ].includes(c?.name));
		if (!app?.installed || (info.installed && app.installed !== info.installed)) return;
		installed.textContent = app.installed;
		showUpdate(app);
	});

	return node;
}

/* ---- Core card ---- */

function renderCoreCard(info, lock, subscribe, onInstalled) {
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
			return _('Switch build');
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

	subscribe(components => {
		if (check || !state.installed || (state.variant && state.variant !== state.selected)) return;
		const component = components.find(item => item?.name?.startsWith('sing-box-extended'));
		if (component?.latest && component.installed === state.version)
			showRemote(component.latest);
	});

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
		onInstalled(true);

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

	async function remove() {
		if (!await limcore.ask(_('Remove') + ' sing-box-extended?', _('Remove')))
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
			onInstalled(false);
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

	const rows = [
		row('sing-box-extended', [ status, ' ', message ],
			[ checkButton, installButton, removeButton ])
	];

	if (info.lite_arch)
		rows.push(row(_('Build'),
			E('span', { 'class': 'lc-ui-hint' }, _('Full: every protocol, about 100 MB (45 MB on a compressing flash). Lite: the same core without NaïveProxy, ACME and features LimCore does not use (Tailscale, OpenVPN and the like), half the size, downloaded from limcore.cc.')),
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

function renderNoCore(customPath) {
	const input = E('input', {
		'class': 'cbi-input-text',
		'type': 'text',
		'placeholder': '/path/to/sing-box',
		'aria-label': _('I have a custom core path'),
		'value': customPath || ''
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
		if (!await limcore.ask(_('Restart LimCore now? The connection drops for a few seconds.'), _('Restart'))) return;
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
			paint(E('span'), _('Restarts the core with the saved settings. If it fails to start, the network loses internet until LimCore is stopped.'), 'warn'),
			' ', message
		], [ restart ])
	]);
}

const callSendLogs = rpc.declare({
	object: 'luci.limcore',
	method: 'telemetry_send_logs',
	params: ['note'],
	expect: { '': {} }
});

const callStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'telemetry_logs_status',
	params: ['job'],
	expect: { '': {} }
});

async function send(note) {
	let ret = await callSendLogs(note);
	const job = ret?.job;
	const deadline = Date.now() + 10 * 60 * 1000;
	while (job && ret?.running && Date.now() < deadline) {
		await new Promise(resolve => window.setTimeout(resolve, 1500));
		ret = await callStatus(job);
	}
	return ret;
}

function sendLogsCard() {
	const note = E('textarea', {
		'class': 'cbi-input-textarea', 'rows': 3, 'maxlength': 2000, 'aria-label': _('What happened (optional)'),
		'placeholder': _('What happened (optional)')
	});
	const result = E('div', { 'role': 'status' });
	const button = E('button', { 'type': 'button', 'class': 'cbi-button cbi-button-action important' }, [ _('Send logs') ]);
	button.addEventListener('click', function() {
		note.readOnly = true;
		button.disabled = true;
		dom.content(result, E('em', {}, _('Sending…')));
		return L.resolveDefault(send(note.value), {}).then(function(ret) {
			note.readOnly = false;
			button.disabled = false;
			if (ret?.result && ret.code) {
				note.value = '';
				dom.content(result, [
					_('Logs sent. Give this code to support:') + ' ',
					E('strong', { 'style': 'user-select:all' }, [ ret.code ])
				]);
			} else {
				dom.content(result, E('span', { 'style': 'color:var(--lc-err)' }, [ _('Not sent: %s').format(ret?.error || _('no answer from the router')) ]));
			}
		});
	});
	return E('div', { 'class': 'lc-ui-rows lc-support' }, [
		E('p', { 'class': 'lc-caption' }, _('LimCore\'s logs from the router go to the developer. Server addresses, keys, links and other personal data are removed from them first.')),
		note,
		E('div', { 'class': 'lc-support-actions' }, [ result, button ])
	]);
}

// Share one background check between the two cards. The first render never
// waits for the package manager, a cold sing-box binary or the network.
function renderAbout(info) {
	const group = E('fieldset', { 'class': 'lc-maintenance', 'aria-label': _('Core and updates') });
	const lock = busy => {
		group.disabled = busy;
		group.setAttribute('aria-busy', String(busy));
		for (const select of group.querySelectorAll('.outline-select')) select.inert = busy;
	};
	const listeners = [];
	const subscribe = callback => listeners.push(callback);
	const core = E('div', { 'class': 'lc-core-info' });
	group.append(heading(_('App')), renderLimcoreCard(info, lock, subscribe), heading(_('Core')), core,
		heading(_('Service')), renderService(lock));

	async function readUpdates(attempt = 0) {
		const reply = await callCheckAllUpdates('');
		if (!group.isConnected) return;
		if (reply.pending || reply.refreshing) {
			if (attempt < 30) window.setTimeout(() => {
				if (group.isConnected) readUpdates(attempt + 1);
			}, 3000);
			return;
		}
		if (Array.isArray(reply.components))
			for (const listener of listeners) listener(reply.components);
	}

	async function readCore() {
		core.replaceChildren(paint(liveMessage(), _('Checking…'), 'muted'));
		const current = await coreMgmt('info');
		if (!current.singbox) {
			core.replaceChildren(card([ row(_('Core'), paint(liveMessage(), current.error || _('Check failed'), 'err'),
				[ button(_('Try again'), null, readCore) ]) ]));
		} else {
			// A successful install or removal changes the active core in place.
			// Keep the detection card in sync without losing the action result.
			const fallback = E('div');
			const onInstalled = async installed => {
				fallback.hidden = installed;
				if (installed) return;
				const custom = info.custom_core_path && await limcore.getBuiltinFeatures();
				if (!fallback.hidden)
					fallback.replaceChildren(custom?.core_type
						? card([ row(info.custom_core_path, custom.version || '—') ])
						: renderNoCore(info.custom_core_path));
			};
			core.replaceChildren(fallback, renderCoreCard(current, lock, subscribe, onInstalled));
			onInstalled(current.singbox.installed);
			if (group.disabled) lock(true);
		}
		readUpdates();
	}
	readCore();
	return E('div', { 'class': 'cbi-map lc-sys' }, [
		limcore.pageHeading(_('About')), group,
		E('section', { 'class': 'lc-ui-block' }, [ heading(_('Logs to the developer')), sendLogsCard() ])
	]);
}

return baseclass.extend({ renderAbout });
