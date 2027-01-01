/* SPDX-License-Identifier: GPL-2.0-only
 *
 * Device Control — list every device the router knows about, give it a name of
 * your own, and cut or restore its internet access with one click.
 *
 * Ported into LimCore from Device-Control (luci-app-netpause) by Yany1944:
 * https://github.com/Yany1944/Device-Control
 * The backend now answers on luci.limcore instead of luci.netpause.
 */

'use strict';
'require rpc';
'require ui';
'require poll';
'require dom';
'require uci';
'require limcore';

var callDevices = rpc.declare({
	object: 'luci.limcore',
	method: 'devices',
	expect: { devices: [] }
});

var callSetPaused = rpc.declare({
	object: 'luci.limcore',
	method: 'set_paused',
	params: [ 'mac', 'paused' ],
	expect: { }
});

var callSetInfo = rpc.declare({
	object: 'luci.limcore',
	method: 'set_info',
	params: [ 'mac', 'label', 'note' ],
	expect: { }
});

var callSetDeviceNode = rpc.declare({
	object: 'luci.limcore', method: 'set_device_node', params: [ 'mac', 'node', 'mode' ], expect: { }
});

/* The per-device VPN modes, after Deeper Connect's DPN modes. '' follows the router. */
var VPN_MODES = [
	{ id: '', title: _('As the router'),
	  descr: _('The device uses the router\'s VPN settings: the main node and the routing mode chosen on the overview.') },
	{ id: 'node', title: _('Selected node'),
	  descr: _('All of the device\'s internet traffic goes through the node chosen below, on every port and whatever the router\'s routing mode. Global DNS settings still apply.') },
	{ id: 'direct', title: _('Direct routing'),
	  descr: _('The VPN is not used for this device. Its traffic goes straight through the provider\'s connection, with the home IP address.') },
	{ id: 'block', title: _('Black hole'),
	  descr: _('The device gets no internet at all: its traffic goes neither through a node nor directly. It still reaches the router and the local network. Works with LimCore stopped too.') }
];

function modeInfo(id) {
	return VPN_MODES.filter(function(m) { return m.id === (id || ''); })[0] || VPN_MODES[0];
}

/* LuCI's uci.get(conf, sid) without an option returns the section object, not its type. */
function isNode(sid) {
	var s = sid ? uci.get('limcore', sid) : null;
	return !!(s && s['.type'] === 'node');
}

function nodeName(sid) {
	return uci.get('limcore', sid, 'label') || uci.get('limcore', sid, 'address') || sid;
}

var callResumeAll = rpc.declare({
	object: 'luci.limcore',
	method: 'resume_all',
	expect: { }
});

function blocked(dev) {
	return dev.vpn_mode === 'block' || (dev.vpn_mode === 'node' && !isNode(dev.vpn_node));
}

return limcore.configView({
	/* Guards the poll: a refresh landing mid-click would rebuild the table under
	   the button being pressed, and an open dialog would lose what was typed. */
	busy: false,
	request: 0,

	load: function() {
		/* rpcd serves one call at a time: during a service reload it may not answer in time */
		return L.resolveDefault(callDevices(), []);
	},

	renderHeader: function() {
		return E('div', { 'class': 'lc-dev-head', 'role': 'row' },
			[ _('Device'), _('IP address'), _('Status'), _('Internet'), _('Actions') ].map(title =>
				E('div', { 'role': 'columnheader' }, [ title ])));
	},

	renderRows: function(devices) {
		if (!devices.length)
			return [ E('div', { 'class': 'lc-dev-empty' }, _('No devices seen yet.')) ];

		return devices.map(dev => {
			const action = (name, label, style) => E('button', {
				'type': 'button', 'class': 'cbi-button cbi-button-' + style + ' lc-ui-sm',
				'data-action': name, 'aria-label': label + ' · ' + dev.display,
				'click': ui.createHandlerFn(this, name, dev)
			}, [ label ]);

			const parts = [];
			if (dev.hostname && dev.hostname !== dev.display) parts.push(dev.hostname);
			if (dev.mac !== dev.display) parts.push(dev.mac);
			if (dev.randomised && !dev.hostname) parts.push(_('randomised MAC'));

			const denied = blocked(dev);
			const access = dev.paused ? _('Paused') : denied ? _('Blocked') : _('Allowed');
			const actions = [
				action('handleVpnNode', _('VPN'), 'neutral'),
				action('handleEdit', _('Rename'), 'neutral')
			];
			// Pausing an already blocked client changes nothing. A separate pause can still be lifted.
			if (dev.paused || !denied)
				actions.push(action('handleToggle', dev.paused ? _('Resume') : _('Pause'), dev.paused ? 'positive' : 'negative'));

			return E('div', { 'class': 'lc-dev-row', 'role': 'row', 'data-mac': dev.mac }, [
				E('div', { 'role': 'rowheader' }, [
					E('strong', {}, [ dev.display ]),
					dev.note ? E('span', { 'class': 'lc-dev-note' }, [ ' (' + dev.note + ')' ]) : '',
					parts.length ? E('small', {}, [ parts.join(' · ') ]) : ''
				]),
				E('div', { 'role': 'cell' }, [ E('div', {}, [ dev.ip || '—' ]), this.renderMode(dev) ]),
				E('div', { 'role': 'cell', 'class': dev.online ? 'lc-dev-online' : 'lc-dev-offline' },
					dev.online ? _('Online') : _('Offline')),
				E('div', { 'role': 'cell', 'class': denied || dev.paused ? 'lc-dev-denied' : 'lc-dev-allowed' }, access),
				E('div', { 'role': 'cell', 'class': 'lc-dev-actions' }, actions)
			]);
		});
	},

	renderMode: function(dev) {
		const text = dev.vpn_mode !== 'node' ? modeInfo(dev.vpn_mode).title
			: isNode(dev.vpn_node) ? limcore.renderNodeLabel(nodeName(dev.vpn_node))
			: E('span', { 'class': 'lc-dev-denied' }, _('Missing node (traffic blocked)'));
		return E('small', {}, [ 'VPN: ', text ]);
	},

	redraw: function(devices) {
		const table = document.getElementById('limcore-devices-table');
		const snapshot = JSON.stringify(devices);
		if (!table || snapshot === this.snapshot) return;
		this.snapshot = snapshot;
		const active = table.contains(document.activeElement) ? document.activeElement : null;
		const mac = active?.closest('[data-mac]')?.dataset.mac;
		dom.content(table, [ this.renderHeader(), ...this.renderRows(devices) ]);

		const resumeAll = document.getElementById('limcore-devices-resume-all');
		if (resumeAll) resumeAll.hidden = !devices.some(d => d.paused);

		// If a poll changed a row, keep keyboard focus on the same client and action.
		if (mac) {
			const row = Array.from(table.children).find(el => el.dataset.mac === mac);
			(row?.querySelector('[data-action="' + active.dataset.action + '"]') || row?.querySelector('button'))?.focus({ preventScroll: true });
		}
	},

	refresh: function() {
		if (this.busy)
			return Promise.resolve();
		const request = ++this.request;
		// A slow poll started before a change must not undo the newer response.
		return callDevices().then(devices => {
			if (!this.busy && request === this.request) this.redraw(devices);
		}, () => {});
	},

	/* Device changes are applied immediately. Block duplicate submissions, keep
	   errors in the dialog and leave its current inputs intact for correction. */
	showDeviceDialog: function(title, content, trigger, changed, submit) {
		const close = () => {
			this.busy = false;
			ui.hideModal();
			trigger?.focus({ preventScroll: true });
		};
		const error = E('div', { 'class': 'lc-dev-error', 'role': 'alert' });
		const cancel = E('button', { 'type': 'button', 'class': 'btn cbi-button-neutral', 'click': close }, _('Cancel'));
		const save = E('button', { 'type': 'button', 'class': 'btn cbi-button-action' }, _('Save'));
		const fields = E('fieldset', { 'class': 'lc-dev-fields' }, content);
		const sync = () => { save.disabled = fields.disabled || !changed(); };

		save.addEventListener('click', async () => {
			cancel.disabled = fields.disabled = true;
			sync();
			save.classList.add('spinning');
			error.textContent = '';
			try {
				await submit();
			} catch (err) {
				error.textContent = err.message || _('RPC error');
				return;
			} finally {
				cancel.disabled = fields.disabled = false;
				save.classList.remove('spinning');
				sync();
			}
			close();
			this.refresh();
		});
		fields.addEventListener('input', sync);
		fields.addEventListener('change', sync);
		fields.addEventListener('click', sync);

		const dialog = ui.showModal(title, [
			E('div', { 'class': 'lc-dev-body' }, [ fields, error ]),
			E('div', { 'class': 'right' }, [ cancel, ' ', save ])
		], 'lc-dev-dialog');
		dialog.setAttribute('role', 'dialog');
		dialog.setAttribute('aria-modal', 'true');
		dialog.setAttribute('aria-label', title);
		sync();
		return dialog;
	},

	handleVpnNode: async function(dev, event) {
		if (this.busy) return;
		this.busy = true;
		const trigger = event.currentTarget;
		try {
			const [, delays] = await Promise.all([ uci.load('limcore'), limcore.loadNodeDelays() ]);
			const groups = limcore.nodeGroups();
			const initial = dev.vpn_mode || '';
			let mode = initial, node = dev.vpn_node || '';

			const chosen = E('div', { 'class': 'lc-dev-chosen', 'role': 'status' });
			const search = E('input', { 'type': 'search', 'class': 'cbi-input-text',
				'aria-label': _('Search by name or address'), 'placeholder': _('Search by name or address') });
			const list = E('div', { 'class': 'lc-dev-list' });
			const picker = E('div', { 'class': 'lc-dev-picker' }, [ chosen, search, list ]);

			function refreshChosen() {
				dom.content(chosen, node
					? [ _('Node:') + ' ', isNode(node)
						? limcore.renderNodeLabel(nodeName(node))
						: E('span', { 'class': 'lc-dev-denied' }, _('Missing node (traffic blocked)')) ]
					: E('em', {}, _('Pick a node in the list.')));
			}

			function drawList() {
				const q = search.value.trim().toLowerCase(), items = [];
				groups.forEach(group => {
					const rows = group.nodes.filter(sid => !q || nodeName(sid).toLowerCase().includes(q) ||
						String(uci.get('limcore', sid, 'address') || '').toLowerCase().includes(q));
					if (!rows.length) return;
					items.push(E('div', { 'class': 'lc-dev-group' }, limcore.renderNodeLabel(group.title)));
					rows.forEach(sid => {
						items.push(E('button', {
							'type': 'button', 'class': 'lc-dev-node' + (sid === node ? ' on' : ''),
							'aria-pressed': String(sid === node),
							'click': ev => {
								// Updating in place preserves focus and the user's position in a long list.
								node = sid;
								for (const item of list.querySelectorAll('.lc-dev-node')) {
									item.classList.toggle('on', item === ev.currentTarget);
									item.setAttribute('aria-pressed', String(item === ev.currentTarget));
								}
								refreshChosen();
							}
						}, [ limcore.renderNodeLabel(nodeName(sid)),
							uci.get('limcore', sid, 'type') === 'urltest' ? E('small', {}, _('auto-select')) : '',
							delays && sid in delays ? E('small', {
								'class': 'lc-dev-delay',
								style: 'color:' + limcore.delayColor(delays[sid] ?? 65535)
							}, limcore.delaySuffix(delays, sid)) : ''
						]));
					});
				});
				dom.content(list, items.length ? items : E('div', { 'class': 'lc-dev-empty' }, _('No nodes found.')));
			}
			search.addEventListener('input', drawList);
			const radios = VPN_MODES.map(m => {
				const input = E('input', { 'type': 'radio', 'name': 'lc-dev-mode', 'value': m.id });
				input.checked = mode === m.id;
				input.addEventListener('change', () => {
					mode = m.id;
					picker.hidden = mode !== 'node';
					if (!picker.hidden) picker.scrollIntoView({ block: 'nearest' });
				});
				return E('label', { 'class': 'lc-dev-mode' }, [
					input, E('span', {}, [ E('strong', {}, m.title), E('span', { 'class': 'lc-dev-help' }, m.descr) ])
				]);
			});
			picker.hidden = mode !== 'node';
			drawList();
			refreshChosen();
			const dialog = this.showDeviceDialog(_('VPN for device'), [
				E('p', {}, [ E('strong', {}, [ dev.display ]), ' · ', E('code', {}, [ dev.mac ]) ]),
				...radios,
				picker,
				E('div', { 'class': 'lc-dev-help' }, _('The choice follows the device\'s MAC address when its IP changes.'))
			], trigger, () => mode === 'node' ? isNode(node) && (mode !== initial || node !== dev.vpn_node) : mode !== initial,
			async () => {
				const result = await callSetDeviceNode(dev.mac, mode === 'node' ? node : '', mode);
				if (!result?.success)
					throw new Error(result?.error ? _(result.error) : _('Could not save the device route.'));
				if (!result.applied && mode)
					ui.addNotification(null, E('p', {}, _('Device route saved. It will apply when LimCore starts.')), 'info');
			});
			dialog.classList.add('lc-dev-vpn');
			dialog.querySelector('.lc-dev-mode input:checked')?.focus({ preventScroll: true });
		} catch (err) {
			this.busy = false;
			ui.addNotification(null, E('p', {}, [ _('Could not load VPN nodes.') + ' ' + (err.message || '') ]), 'error');
		}
	},

	handleEdit: function(dev, event) {
		if (this.busy) return;
		this.busy = true;

		const labelInput = E('input', {
			'type': 'text', 'class': 'cbi-input-text', 'maxlength': '48',
			'value': dev.label || '', 'placeholder': dev.hostname || dev.mac
		});
		const noteInput = E('input', {
			'type': 'text', 'class': 'cbi-input-text', 'maxlength': '64',
			'value': dev.note || '', 'placeholder': _('account, owner, specs…')
		});
		const field = (title, input, hint) => E('label', { 'class': 'lc-dev-field' }, [
			E('strong', {}, title), input, E('span', { 'class': 'lc-dev-help' }, hint)
		]);
		this.showDeviceDialog(_('Rename device'), [
			field(_('Display name'), labelInput, _('Leave empty to fall back to the name the router sees.')),
			field(_('Note'), noteInput, _('Shown in brackets after the name — an account, an owner, a spec.')),
			E('p', {}, [ _('MAC address') + ' · ', E('code', {}, [ dev.mac ]) ])
		], event.currentTarget, () => labelInput.value !== (dev.label || '') || noteInput.value !== (dev.note || ''),
		async () => {
			const res = await callSetInfo(dev.mac, labelInput.value, noteInput.value);
			if (!res?.success) throw new Error(_('Could not save: %s').format(res?.error || _('unknown error')));
		});
		labelInput.focus();
	},

	handleToggle: function(dev) {
		if (this.busy) return Promise.resolve();
		var self = this;
		this.busy = true;

		return callSetPaused(dev.mac, !dev.paused).then(function(res) {
			if (res?.success !== true)
				ui.addNotification(null,
					E('p', {}, [ _('Could not change %s: %s').format(dev.display, res?.error || _('unknown error')) ]),
					'error');
			else if (!dev.paused || !blocked(dev))
				ui.addNotification(null,
					E('p', {}, [ dev.paused
						? _('Internet restored for %s.').format(dev.display)
						: _('Internet paused for %s.').format(dev.display) ]),
					'info');
		}).catch(function(err) {
			ui.addNotification(null, E('p', {}, [ _('Request failed: %s').format(err.message) ]), 'error');
		}).finally(function() {
			self.busy = false;
			return self.refresh();
		});
	},

	handleResumeAll: function() {
		if (this.busy) return Promise.resolve();
		var self = this;
		this.busy = true;

		return callResumeAll().then(function(res) {
			if (res?.success !== true)
				return ui.addNotification(null, E('p', {}, [ res?.error || _('RPC error') ]), 'error');
			ui.addNotification(null,
				E('p', {}, _('Resumed %d device(s).').format((res && res.resumed) || 0)), 'info');
		}).catch(function(err) {
			ui.addNotification(null, E('p', {}, [ _('Request failed: %s').format(err.message) ]), 'error');
		}).finally(function() {
			self.busy = false;
			return self.refresh();
		});
	},

	render: function(devices) {
		var self = this;

		this.snapshot = JSON.stringify(devices);
		var table = E('div', {
			'id': 'limcore-devices-table', 'role': 'table', 'aria-label': _('Devices')
		}, [ this.renderHeader(), ...this.renderRows(devices) ]);

		var resumeAll = E('button', {
			'id': 'limcore-devices-resume-all',
			'class': 'cbi-button cbi-button-positive',
			'type': 'button', 'hidden': devices.some(d => d.paused) ? null : '',
			'click': ui.createHandlerFn(this, 'handleResumeAll')
		}, _('Resume all'));

		limcore.pagePoll(function() { return document.hidden ? Promise.resolve() : self.refresh(); }, 10);

		return E('div', { 'class': 'cbi-map' }, [
			limcore.pageHeading(_('Devices')),
			E('a', { 'class': 'lc-policy-link', href: L.url('admin/vpn/limcore/devices/access') }, [
				_('Access policies'), E('span', { 'aria-hidden': 'true' }, '›')
			]),
			E('div', { 'class': 'cbi-map-descr lc-dev-intro' },
				_('Pause or restore internet access for any device on the network.<br>A paused device stays connected and still reaches the router, but nothing of it goes out to the internet.<br>The VPN button chooses how a device goes online: as the router, through a selected node, directly or not at all.')),
			E('div', { 'class': 'cbi-section' }, [
				E('div', { 'class': 'lc-dev-table' }, table)
			]),
			E('div', { 'class': 'lc-dev-footer' }, resumeAll)
		]);
	},

	/* Every change applies the moment its button is pressed, so the page has no
	   pending state for the standard footer to save or revert. */
	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
