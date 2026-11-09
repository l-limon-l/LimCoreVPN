/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2022-2025 ImmortalWrt.org
 */

'use strict';
'require dom';
'require form';
'require fs';
'require limcore';
'require poll';
'require rpc';
'require uci';
'require ui';
'require view';

/* Thanks to luci-app-aria2 */
const css = '\
.lc-log-window {\
	padding: 10px;\
	text-align: left;\
	max-height: 420px;\
	overflow-y: auto;\
	background: #18181b;\
	color: #e4e4e7;\
	border-radius: 6px;\
	border: 1px solid #27272a;\
	font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono", "Courier New", monospace;\
	font-size: 0.85rem;\
	line-height: 1.4;\
}\
.lc-log-window pre {\
	padding: 0;\
	word-break: break-all;\
	white-space: pre-wrap;\
	margin: 0;\
	font-family: inherit;\
	color: inherit;\
	background: transparent;\
	border: 0;\
}\
.description {\
	background-color: #33ccff;\
}';

const lc_dir = '/var/run/limcore';

/* Map a sing-box outbound tag to its human-readable UCI label */
function resolveTag(tag) {
	const m = tag && tag.match(/^cfg-(.+)-out$/);
	if (m) {
		const label = uci.get('limcore', m[1], 'label');
		if (label) return label;
	}
	/* Fixed tags: look up the backing UCI section via the 'main' config section */
	const specials = { 'main-out': 'main_node', 'main-udp-out': 'main_udp_node' };
	if (specials[tag]) {
		const section = uci.get('limcore', 'main', specials[tag]);
		if (section) {
			const label = uci.get('limcore', section, 'label');
			if (label) return label;
		}
	}
	return tag;
}

function getConnStat(o, site) {
	const callConnStat = rpc.declare({
		object: 'luci.limcore',
		method: 'connection_check',
		params: ['site'],
		expect: { '': {} }
	});

	o.default = E('div', { 'style': 'cbi-value-field' }, [
		E('button', {
			'class': 'btn cbi-button cbi-button-action',
			'click': ui.createHandlerFn(this, () => {
				return L.resolveDefault(callConnStat(site), {}).then((ret) => {
                                        let ele = o.default.firstElementChild.nextElementSibling;
					if (ret.result) {
						ele.style.setProperty('color', 'var(--lc-ok)');
                                                ele.innerHTML = _('passed');
					} else {
						ele.style.setProperty('color', 'var(--lc-err)');
                                                ele.innerHTML = _('failed');
					}
				});
			})
		}, [ _('Check') ]),
		' ',
		E('strong', { 'style': 'color:var(--lc-muted)' }, _('unchecked')),
	]);
}

function getRuntimeLog(o, name, _option_index, section_id, _in_table) {
	const filename = o.option.split('_')[1];

	let section, log_level_el;
	switch (filename) {
	case 'daemon':
		section = null;
		break;
	case 'core':
		section = 'config';
		break;
	}

	if (section) {
		const selected = uci.get('limcore', section, 'log_level') || 'warn';
		const choices = {
			trace: _('Trace'),
			debug: _('Debug'),
			info: _('Info'),
			warn: _('Warn'),
			error: _('Error'),
			fatal: _('Fatal'),
			panic: _('Panic')
		};

		log_level_el = E('select', {
			'id': o.cbid(section_id),
			'class': 'cbi-input-select',
			'style': 'margin-left: 4px; width: 6em;',
			'change': ui.createHandlerFn(this, (ev) => {
				uci.set('limcore', section, 'log_level', ev.target.value);
				return o.map.save(null, true).then(() => {
					ui.changes.apply(true);
				});
			})
		});

		Object.keys(choices).forEach((v) => {
			log_level_el.appendChild(E('option', {
				'value': v,
				'selected': (v === selected) ? '' : null
			}, [ choices[v] ]));
		});
	}

	const callLogClean = rpc.declare({
		object: 'luci.limcore',
		method: 'log_clean',
		params: ['type'],
		expect: { '': {} }
	});

	const log_textarea = E('div', {
		'id': 'log_textarea_' + filename,
		'class': 'lc-log-window'
	}, [
		E('img', {
			'src': L.resource('icons/loading.svg'),
			'alt': _('Loading'),
			'style': 'vertical-align:middle'
		}),
		' ',
		_('Collecting data...')
	]);

	let preEl = null;

	poll.add(L.bind(() => {
		return fs.read_direct(String.format('%s/%s.log', lc_dir, filename), 'text')
		.then((res) => {
			const textContent = res.trim() || _('Log is empty.');
			const isAtBottom = (log_textarea.scrollHeight - log_textarea.scrollTop - log_textarea.clientHeight) < 30;

			if (!preEl || log_textarea.querySelector('img')) {
				preEl = E('pre', {}, [ textContent ]);
				dom.content(log_textarea, preEl);
				log_textarea.scrollTop = log_textarea.scrollHeight;
			} else {
				if (preEl.textContent !== textContent) {
					preEl.textContent = textContent;
					if (isAtBottom) {
						log_textarea.scrollTop = log_textarea.scrollHeight;
					}
				}
			}
		}).catch((err) => {
			const errText = err.toString().includes('NotFoundError')
				? _('Log file does not exist.')
				: _('Unknown error: %s').format(err);

			if (!preEl || log_textarea.querySelector('img')) {
				preEl = E('pre', {}, [ errText ]);
				dom.content(log_textarea, preEl);
			} else {
				preEl.textContent = errText;
			}
		});
	}));

	return E([
		E('style', [ css ]),
		E('div', {'class': 'cbi-map lc-ui-log'}, [
			E('h3', {'name': 'content', 'style': 'align-items: center; display: flex; gap: 8px; flex-wrap: wrap;'}, [
				_('%s log').format(name),
				log_level_el || '',
				E('button', {
					'class': 'btn cbi-button cbi-button-action',
					'style': 'margin-left: 4px;',
					'click': ui.createHandlerFn(this, () => {
						return L.resolveDefault(callLogClean(filename), {});
					})
				}, [ _('Clean log') ])
			]),
			E('div', {'class': 'cbi-section'}, [
				log_textarea,
				E('div', {'style': 'text-align:right'},
					E('small', {}, _('Refresh every %s seconds.').format(L.env.pollinterval))
				)
			])
		])
	]);
}

const CORE_MGMT = '/usr/share/limcore/scripts/core_mgmt.uc';

const callServiceInit = rpc.declare({
	object: 'rc',
	method: 'init',
	params: ['name', 'action'],
	expect: { '': {} }
});

function callCoreInfo() {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'info'], 'json');
}

function callCoreCheckRemote(variant) {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'check_remote', variant || ''], 'json');
}

function callCorePrepare(variant) {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'prepare_install', variant || ''], 'json');
}

function callCoreDownload(url, tmpPath, expectedSize, sha256) {
	return fs.exec_direct('/usr/bin/ucode',
		[CORE_MGMT, 'download_pkg', url, tmpPath, String(expectedSize || 0), sha256 || ''], 'json');
}

function callCoreInstallPkg(tmpPath, pkgManager) {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'install_pkg', tmpPath, pkgManager], 'json');
}

function callCoreInstallKmods(pkgManager) {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'install_kmods', pkgManager], 'json');
}

function callCoreRemove() {
	return fs.exec_direct('/usr/bin/ucode', [CORE_MGMT, 'remove'], 'json');
}

function buildLimCoreAppCard() {
	const statusEl = E('strong', { style: 'color:var(--lc-ok)' }, _('Installed'));
	const msgEl = E('span', { style: 'margin-left:8px; font-size:0.9em' }, '');
	const setMsg = (txt, color) => { msgEl.textContent = txt; msgEl.style.color = color || 'var(--lc-muted)'; };

	const callAppUpdate = rpc.declare({
		object: 'luci.limcore',
		method: 'app_update',
		expect: { '': {} }
	});

	const callAppUpdateStatus = rpc.declare({
		object: 'luci.limcore',
		method: 'app_update_status',
		expect: { '': {} }
	});

	const callAppCheckUpdate = rpc.declare({
		object: 'luci.limcore',
		method: 'app_check_update',
		expect: { '': {} }
	});

	const callSetChannel = rpc.declare({
		object: 'luci.limcore',
		method: 'app_set_channel',
		params: ['channel'],
		expect: { '': {} }
	});

	const callCheckAll = rpc.declare({
		object: 'luci.limcore',
		method: 'check_all_updates',
		params: ['refresh'],
		expect: { '': {} }
	});

	/* One line per installed component, so "is anything out of date" is answerable at a
	   glance instead of by opening each card in turn. */
	const allEl = E('div', { style: 'margin-top:6px; font-size:0.9em' }, '');

	/* The check runs in the background on the router: while it says so, ask again every 3 s
	   and show what there is meanwhile. */
	let allPoll = null;
	const showAll = (ret, tries) => {
		tries = tries || 0;
		window.clearTimeout(allPoll);
		if (ret && (ret.pending || ret.refreshing) && tries < 30)
			allPoll = window.setTimeout(() => L.resolveDefault(callCheckAll(''), {})
				.then((next) => showAll(next, tries + 1)), 3000);
		if (ret && ret.pending && tries < 30) {
			dom.content(allEl, E('em', { style: 'color:var(--lc-muted)' }, _('Checking every installed component…')));
			return;
		}
		if (!ret || !ret.components) {
			dom.content(allEl, E('em', { style: 'color:var(--lc-err)' }, _('Could not check components')));
			return;
		}
		dom.content(allEl, ret.components.map(function(c) {
			let text, colour;
			if (c.latest === null) {
				text = _('%s — could not reach GitHub').format(c.name);
				colour = 'var(--lc-err)';
			} else if (c.update_available) {
				text = _('%s — update available: %s → %s').format(c.name, c.installed, c.latest);
				colour = 'var(--lc-warn)';
			} else {
				text = _('%s — up to date (%s)').format(c.name, c.installed || c.latest);
				colour = 'var(--lc-ok)';
			}
			return E('div', { style: 'color:' + colour }, text);
		}));
	};

	/* Release: what everyone gets. Dev: the builds being tested before they go to release.
	   Switching installs the other channel's version at once, older included. */
	const channelSel = E('select', { class: 'cbi-input-select', style: 'width:auto' }, [
		E('option', { value: 'release' }, _('Stable')),
		E('option', { value: 'dev' }, _('Beta (dev)'))
	]);
	channelSel.value = uci.get('limcore', 'config', 'update_channel') === 'dev' ? 'dev' : 'release';
	channelSel.addEventListener('change', async function() {
		const to = channelSel.value;
		const question = (to === 'dev')
			? _('Switch to the beta channel? LimCore installs the newest beta build now and then follows the betas. They are tested less and may break.')
			: _('Switch to the stable channel? LimCore installs the current stable release now, even if it is older than the beta you have.');
		if (!confirm(question)) {
			channelSel.value = (to === 'dev') ? 'release' : 'dev';
			return;
		}
		channelSel.disabled = true;
		const res = await L.resolveDefault(callSetChannel(to), {});
		channelSel.disabled = false;
		if (!res || !res.result) {
			channelSel.value = (to === 'dev') ? 'release' : 'dev';
			setMsg((res && res.error) || _('Could not change the channel'), 'var(--lc-err)');
			return;
		}
		updateBtn.click();
	});

	/* Says outright whether anything needs doing. The old wording — "Latest: v<tag>" in
	   orange — left you comparing two version strings by eye to work out which was which. */
	const versionEl = E('span', { style: 'margin-left:8px; font-size:0.9em; color:var(--lc-muted)' }, '');

	const showVersions = (ret) => {
		if (ret && ret.channel)
			channelSel.value = ret.channel;
		if (!ret || ret.error) {
			versionEl.style.color = 'var(--lc-err)';
			versionEl.textContent = (ret && ret.error) ? ret.error : _('Check failed');
			return;
		}
		if (ret.update_available) {
			versionEl.style.color = 'var(--lc-warn)';
			versionEl.textContent = _('Update available: %s → %s').format(ret.installed, ret.latest);
			updateBtn.classList.add('cbi-button-positive');
		} else {
			versionEl.style.color = 'var(--lc-ok)';
			versionEl.textContent = _('Up to date (%s)').format(ret.installed || ret.latest);
			updateBtn.classList.remove('cbi-button-positive');
		}
	};

	const checkBtn = E('button', {
		class: 'btn cbi-button',
		style: 'margin-left:4px',
		click: async function() {
			checkBtn.disabled = true;
			versionEl.style.color = 'var(--lc-muted)';
			versionEl.textContent = _('Checking…');
			dom.content(allEl, E('em', { style: 'color:var(--lc-muted)' }, _('Checking every installed component…')));
			/* refresh: the cache exists to stop page loads burning the hourly GitHub
			   budget, but pressing the button is an explicit request for fresh data. */
			const [app, all] = await Promise.all([
				L.resolveDefault(callAppCheckUpdate(), {}),
				L.resolveDefault(callCheckAll('1'), {})
			]);
			showVersions(app);
			showAll(all);
			checkBtn.disabled = false;
		}
	}, [ _('Check update') ]);

	/* Check once when the page opens, so the answer is already on screen. Cached server
	   side, so reloading the page costs no API quota. */
	L.resolveDefault(callAppCheckUpdate(), {}).then(showVersions);
	L.resolveDefault(callCheckAll(''), {}).then((ret) => showAll(ret));

	const updateBtn = E('button', {
		class: 'btn cbi-button cbi-button-action',
		style: 'margin-left:4px',
		click: async function() {
			updateBtn.disabled = true;
			statusEl.textContent = _('Updating...');
			statusEl.style.color = 'var(--lc-warn)';
			setMsg(_('Starting LimCore update...'), 'var(--lc-muted)');

			const res = await L.resolveDefault(callAppUpdate(), {});
			if (!res || res.result === false) {
				updateBtn.disabled = false;
				statusEl.textContent = _('Installed');
				statusEl.style.color = 'var(--lc-ok)';
				setMsg(res.error || _('Failed to launch update process'), 'var(--lc-err)');
				return;
			}

			const stop = (text, color, reload) => {
				clearInterval(timer);
				updateBtn.disabled = false;
				statusEl.textContent = reload ? _('Updated') : _('Installed');
				statusEl.style.color = reload ? 'var(--lc-ok)' : 'var(--lc-err)';
				setMsg(text, color);
				if (reload)
					setTimeout(() => { window.location.reload(); }, 2000);
			};

			/* Don't equate "process gone" with "update succeeded": the updater writes an
			   explicit completion marker, and its absence means it was killed mid-run. */
			let pollCount = 0;
			var timer = setInterval(async () => {
				pollCount++;
				const st = await L.resolveDefault(callAppUpdateStatus(), {});

				/* finished wins over running: the completion marker is authoritative, and
				   a stale PID file must never keep the page spinning. */
				if (st && st.finished) {
					if (st.exit_code === 0)
						stop(_('LimCore successfully updated! Reloading...'), 'var(--lc-ok)', true);
					else
						stop(_('Update failed (exit code %d) — see /tmp/limcore-update.log').format(st.exit_code),
						     'var(--lc-err)', false);
				} else if (st && st.running) {
					setMsg(_('Updating LimCore & dependencies in background...'), 'var(--lc-muted)');
				} else if (st && st.interrupted) {
					stop(_('Update was interrupted before it finished — see /tmp/limcore-update.log'), 'var(--lc-err)', false);
				}

				if (pollCount > 150)
					stop(_('Update is still running after 5 minutes — check /tmp/limcore-update.log'), 'var(--lc-warn)', false);
			}, 2000);
		}
	}, [ _('Update LimCore') ]);

	statusEl.style.fontWeight = '500';
	versionEl.style.marginLeft = '0';
	msgEl.style.marginLeft = '0';
	return E('div', { 'class': 'lc-ui-block' }, [
		E('div', { 'class': 'lc-ui-rows' }, [
			lcRow('LimCore', [ statusEl, ' · ', versionEl, msgEl ], [ checkBtn, updateBtn ]),
			lcRow(_('Update channel'), null, [ channelSel ]),
			E('div', { 'class': 'lc-ui-row lc-ui-list' }, allEl)
		]),
		E('div', { 'class': 'lc-ui-hint' },
			_('A newer LimCore installs by itself: the router checks when the service starts and then every hour.<br>The button installs the latest release now. Pressing it again also repairs a half-finished install. The core is updated too.'))
	]);
}

/* A settings row the LimCore way: the name (and a line under it) on the left, controls on
 * the right. */
function lcRow(title, sub, actions) {
	return E('div', { 'class': 'lc-ui-row' }, [
		E('div', { 'class': 'k' }, [ E('div', { 'class': 't' }, title), sub ? E('div', { 'class': 's' }, sub) : '' ]),
		(actions && actions.length) ? E('div', { 'class': 'acts' }, actions) : ''
	]);
}

function buildCoreCard(coreInfo) {
	const name = 'sing-box-extended';
	const pkgMgr = coreInfo.pkg_manager;
	const coreData = coreInfo.singbox || {};
	const canInstall = !!pkgMgr;

	const desc = _('Extended sing-box with additional protocols including AmneziaWG and TrustTunnel support. Created by shtorm-7.');

	let installed = coreData.installed || false;
	let version   = coreData.version   || null;
	let installedVariant = coreData.variant || null;

	/* Full: shtorm-7's own package from GitHub, every feature. Lite: the same source and
	 * version built by LimCore with what a router needs, half the flash, from limcore.org.
	 * Offered only where a lite build exists for the router's architecture. */
	const liteOk = !!coreInfo.lite_arch;
	let variant = (coreInfo.variant === 'lite' && liteOk) ? 'lite' : 'full';
	const variantSel = E('select', {
		class: 'cbi-input-select',
		style: 'width:auto',
		change: function() {
			variant = this.value;
			remoteEl.textContent = '';
			updateInstallLabel();
		}
	}, [
		E('option', { value: 'full', selected: variant === 'full' || null }, _('Full')),
		...(liteOk ? [ E('option', { value: 'lite', selected: variant === 'lite' || null }, _('Lite')) ] : [])
	]);
	const variantDesc = E('span', {},
		_('Full: every protocol, about 100 MB (45 MB on a compressing flash). Lite: the same core without NaïveProxy, ACME and features LimCore does not use (Tailscale, OpenVPN and the like), half the size, downloaded from limcore.org.'));

	const statusEl = E('strong', {
		style: installed ? 'color:var(--lc-ok)' : 'color:var(--lc-muted)'
	}, installed ? 'v' + version : _('Not installed'));

	const msgEl = E('span', { style: 'margin-left:8px; font-size:0.9em' }, '');
	const setMsg = (txt, color) => { msgEl.textContent = txt; msgEl.style.color = color || 'var(--lc-muted)'; };

	const remoteEl = E('span', { style: 'font-size:0.9em; color:var(--lc-muted)' }, '');

	const checkBtn = E('button', {
		class: 'btn cbi-button',
		click: async function() {
			checkBtn.disabled = true;
			remoteEl.textContent = _('Checking...');
			remoteEl.style.color = 'var(--lc-muted)';
			const ret = await L.resolveDefault(callCoreCheckRemote(variant), {});
			checkBtn.disabled = false;
			/* Say what to do, not just what exists. "Latest: v1.2.3" in orange meant the
			   reader had to compare two version strings themselves to find out whether
			   that was good news. */
			if (ret.error) {
				remoteEl.textContent = ret.error;
				remoteEl.style.color = 'var(--lc-err)';
			} else if (!installed || installedVariant !== variant) {
				remoteEl.textContent = _('Available: v%s').format(ret.version);
				remoteEl.style.color = 'var(--lc-muted)';
			} else if (version === ret.version) {
				remoteEl.textContent = _('Up to date (v%s)').format(version);
				remoteEl.style.color = 'var(--lc-ok)';
			} else {
				remoteEl.textContent = _('Update available: v%s → v%s').format(version, ret.version);
				remoteEl.style.color = 'var(--lc-warn)';
				installBtn.classList.add('cbi-button-positive');
			}
		}
	}, [ _('Check update') ]);

	const doInstall = async () => {
		const prevInstalled = installed;
		const prevVersion   = version;
		installBtn.disabled = true;
		removeBtn.disabled  = true;
		statusEl.textContent = _('Installing...');
		statusEl.style.color = 'var(--lc-muted)';

		const fail = (msg) => {
			installed = prevInstalled;
			version   = prevVersion;
			statusEl.textContent = installed ? 'v' + (version || '?') : _('Not installed');
			statusEl.style.color = installed ? 'var(--lc-ok)' : 'var(--lc-muted)';
			installBtn.disabled = false;
			removeBtn.disabled  = !installed;
			setMsg(msg, 'var(--lc-err)');
		};

		setMsg(_('Checking requirements...'), 'var(--lc-muted)');
		const prep = await L.resolveDefault(callCorePrepare(variant), {});
		if (prep.error) return fail(prep.error);

		setMsg(_('Downloading...'), 'var(--lc-muted)');
		const dl = await L.resolveDefault(callCoreDownload(prep.dl_url, prep.tmp_path, prep.dl_size, prep.sha256), {});
		if (!dl.result) return fail(dl.error || _('Download failed'));

		setMsg(_('Installing package...'), 'var(--lc-muted)');
		const inst = await L.resolveDefault(callCoreInstallPkg(prep.tmp_path, prep.pkg_manager), {});
		if (!inst.result) return fail(inst.error || _('Installation failed'));

		setMsg(_('Installing kernel modules...'), 'var(--lc-muted)');
		await L.resolveDefault(callCoreInstallKmods(prep.pkg_manager), {});

		/* Trust the fresh probe, not the installer's exit code: a package can register
		 * without its binary ever landing on disk. */
		const fresh = await L.resolveDefault(callCoreInfo(), {});
		const fd = fresh.singbox || {};
		if (!fd.installed)
			return fail(_('Package installed but the sing-box binary is missing — retry the installation'));

		installed = true;
		version   = fd.version || null;
		installedVariant = fd.variant || variant;
		statusEl.textContent = version ? 'v' + version : _('Installed');
		statusEl.style.color = 'var(--lc-ok)';
		updateInstallLabel();
		installBtn.disabled = false;
		removeBtn.disabled  = false;
		setMsg(_('Installed successfully'), 'var(--lc-ok)');
	};

	const installBtn = E('button', {
		class: 'btn cbi-button cbi-button-action',
		style: 'margin-left:4px',
		disabled: !canInstall || null,
		title: canInstall ? '' : _('No supported package manager detected'),
		click: function() { return doInstall(); }
	}, [ installed ? _('Update') : _('Install') ]);

	const updateInstallLabel = () => {
		installBtn.textContent = !installed ? _('Install')
			: (installedVariant && installedVariant !== variant) ? _('Switch') : _('Update');
	};
	updateInstallLabel();

	const removeBtn = E('button', {
		class: 'btn cbi-button cbi-button-negative',
		style: 'margin-left:4px',
		disabled: !installed || null,
		click: async function() {
			removeBtn.disabled  = true;
			installBtn.disabled = true;
			setMsg(_('Removing...'), 'var(--lc-muted)');

			const ret = await L.resolveDefault(callCoreRemove(), {});

			installBtn.disabled = false;
			if (ret.result) {
				installed = false;
				version   = null;
				installedVariant = null;
				statusEl.textContent = _('Not installed');
				statusEl.style.color = 'var(--lc-muted)';
				updateInstallLabel();
				setMsg(_('Removed successfully'), 'var(--lc-ok)');
			} else {
				removeBtn.disabled = false;
				setMsg(ret.error || _('Removal failed'), 'var(--lc-err)');
			}
		}
	}, [ _('Remove') ]);

	statusEl.style.fontWeight = '500';
	msgEl.style.marginLeft = '0';
	installBtn.style.marginLeft = '0';
	removeBtn.style.marginLeft = '0';
	const tmpMB     = coreInfo.tmp_free_kb     != null ? Math.round(coreInfo.tmp_free_kb     / 1024) : '?';
	const overlayMB = coreInfo.overlay_free_kb != null ? Math.round(coreInfo.overlay_free_kb / 1024) : '?';
	const low = (kb) => (kb != null && kb < 30720) ? 'color:var(--lc-err)' : '';
	return E('div', { 'class': 'lc-ui-block' }, [
		E('div', { 'class': 'lc-ui-rows' }, [
			lcRow(name, [ statusEl, ' ', remoteEl, ' ', msgEl ], [ checkBtn, installBtn, removeBtn ]),
			liteOk ? lcRow(_('Build'), variantDesc, [ variantSel ]) : '',
			lcRow(_('Router'), [
				(coreInfo.pkg_manager || _('none detected')) + ' · ' + (coreInfo.arch || '?') + ' · ',
				_('Free /tmp') + ': ', E('span', { style: low(coreInfo.tmp_free_kb) }, tmpMB + ' MB'), ' · ',
				_('Free overlay') + ': ', E('span', { style: low(coreInfo.overlay_free_kb) }, overlayMB + ' MB')
			], [])
		]),
		E('div', { 'class': 'lc-ui-hint' }, desc)
	]);
}

return view.extend({
	load() {
		return Promise.all([
			limcore.getBuiltinFeatures(),
			L.resolveDefault(callCoreInfo(), {}),
			uci.load('limcore')
		]);
	},

	render([features, coreInfo]) {
		let m, s, o;

		m = new form.Map('limcore', _('Core and updates'));

		let noCoreEl = '';
		if (!features.core_type) {
			const callDetectCustomCore = rpc.declare({
				object: 'luci.limcore',
				method: 'detect_custom_core',
				params: ['path'],
				expect: { '': {} }
			});

			const savedPath = uci.get('limcore', 'config', 'custom_core_path') || '';
			const pathInput = E('input', {
				'type': 'text',
				'class': 'cbi-input-text',
				'value': savedPath,
				'placeholder': '/path/to/sing-box',
				'style': 'width:260px; margin-right:4px'
			});
			const detectMsg = E('span', { 'style': 'margin-left:8px; font-size:0.9em; color:var(--lc-muted)' }, '');
			const detectBtn = E('button', {
				'class': 'btn cbi-button cbi-button-action',
				'click': async function() {
					const path = pathInput.value.trim();
					if (!path) return;
					detectBtn.disabled = true;
					detectMsg.textContent = _('Detecting...');
					detectMsg.style.color = 'var(--lc-muted)';
					const ret = await L.resolveDefault(callDetectCustomCore(path), {});
					detectBtn.disabled = false;
					if (ret.result) {
						detectMsg.textContent = _('Detected') + ': sing-box' + (ret.version ? ' v' + ret.version : '') + ' — ' + _('reload page to apply');
						detectMsg.style.color = 'var(--lc-ok)';
					} else {
						detectMsg.textContent = ret.error || _('Detection failed');
						detectMsg.style.color = 'var(--lc-err)';
					}
				}
			}, [ _('Detect') ]);

			noCoreEl = E('div', { 'class': 'lc-ui-row' }, [
				E('strong', { 'style': 'color:var(--lc-err)' }, _('No core installed')),
				E('details', { 'style': 'margin-top:6px' }, [
					E('summary', { 'style': 'cursor:pointer; color:var(--lc-muted, #666); font-size:0.9em' }, _('I have a custom core path')),
					E('div', { 'style': 'margin-top:6px' }, [ pathInput, detectBtn, detectMsg ])
				])
			]);
		}

		/* The page itself: LimCore, its core and the service, as cards of rows the way the
		 * overview draws them. The logs stay form options below: their level is a setting. */
		s = m.section(form.NamedSection, 'config', 'limcore');
		s.anonymous = true;
		o = s.option(form.DummyValue, '_system_page');
		o.render = () => {
			const restartBtn = E('button', {
				'class': 'btn cbi-button cbi-button-reset',
				'click': () => {
					if (!confirm(_('Restart LimCore now? The connection drops for a few seconds.')))
						return;
					return L.resolveDefault(callServiceInit('limcore', 'restart'), {}).then(() => {
						ui.addNotification(null, E('p', _('LimCore is restarting.')), 'info');
					});
				}
			}, _('Restart'));
			return E('div', { 'class': 'lc-sys' }, [
				E('h3', { 'class': 'lc-ui-h' }, 'LimCore'),
				buildLimCoreAppCard(),
				E('h3', { 'class': 'lc-ui-h' }, _('Core')),
				noCoreEl ? E('div', { 'class': 'lc-ui-rows', 'style': 'margin-bottom:12px' }, noCoreEl) : '',
				buildCoreCard(coreInfo),
				E('h3', { 'class': 'lc-ui-h' }, _('Service')),
				E('div', { 'class': 'lc-ui-rows' }, lcRow(_('Restart LimCore'),
					_('Restarts the core with the saved settings. If it fails to start, the network loses internet until LimCore is stopped.'),
					[ restartBtn ]))
			]);
		};


		s = m.section(form.NamedSection, 'config', 'limcore');
		s.anonymous = true;

		o = s.option(form.DummyValue, '_daemon_logview');
		o.render = L.bind(getRuntimeLog, this, o, _('LimCore'));

		o = s.option(form.DummyValue, '_core_logview');
		o.render = L.bind(getRuntimeLog, this, o, _('core client'));

		return m.render();
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
