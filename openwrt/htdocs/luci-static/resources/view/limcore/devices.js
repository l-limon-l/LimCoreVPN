/* SPDX-License-Identifier: GPL-2.0-only
 *
 * Device Control — list every device the router knows about, give it a name of
 * your own, and cut or restore its internet access with one click.
 *
 * Ported into LimCore from Device-Control (luci-app-netpause) by Yany1944:
 * https://github.com/Yany1944/Device-Control
 * The backend now answers on luci.limcore instead of luci.netpause; the page
 * itself is otherwise the original.
 */

'use strict';
'require view';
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

function nodeName(sid) {
	return uci.get('limcore', sid, 'label') || uci.get('limcore', sid, 'address') || sid;
}

/* Nodes grouped the way the overview groups them: own nodes by folder first, then each
 * subscription under its profile-title (or the URL's fragment or host). */
function nodeGroups() {
	var titles = {};
	L.toArray(uci.get('limcore', 'subscription', 'subscription_title')).forEach(function(e) {
		var m = String(e).match(/^([0-9a-f]{32}) (.+)$/);
		if (m) titles[m[1]] = m[2];
	});
	var subs = L.toArray(uci.get('limcore', 'subscription', 'subscription_url')).map(function(url) {
		var hash = limcore.calcStringMD5(url.replace(/#.*$/, '')), fallback = url;
		try {
			var u = new URL(url);
			fallback = u.hash ? decodeURIComponent(u.hash.slice(1)) : u.hostname;
		} catch (e) {}
		return { hash: hash, title: titles[hash] || fallback, nodes: [] };
	});
	var byHash = {}, folders = {}, groups = [];
	subs.forEach(function(g) { byHash[g.hash] = g; });
	uci.sections('limcore', 'node').forEach(function(n) {
		/* A provider's server with a balancer is one group node; its members carry member_of
		 * and stay out of the list, as on the overview. A device pinned to a member keeps it. */
		if (n.member_of) return;
		var g = byHash[n.grouphash];
		if (g) return g.nodes.push(n['.name']);
		var f = String(n.folder || '').trim();
		(folders[f] = folders[f] || []).push(n['.name']);
	});
	Object.keys(folders).sort(function(a, b) { return a.localeCompare(b); }).forEach(function(f) {
		groups.push({ title: f || _('Own nodes'), nodes: folders[f] });
	});
	return groups.concat(subs.filter(function(g) { return g.nodes.length; }));
}

var callResumeAll = rpc.declare({
	object: 'luci.limcore',
	method: 'resume_all',
	expect: { }
});

/* Layout is a CSS grid declared here rather than LuCI's .table/.th/.td classes.
   Those classes only line up when the active theme implements them as a CSS
   table, and themes built on utility CSS frequently do not — the header cells
   then fall back to block layout and stack on top of each other while the body
   rows still look fine. Owning the grid keeps the header and the rows on
   identical columns under any theme. */
var GRID_COLUMNS = 'minmax(0,2.4fr) minmax(0,1.2fr) minmax(0,0.9fr) minmax(0,1fr) minmax(0,1.6fr)';

function gridStyle(extra) {
	return 'display:grid;grid-template-columns:' + GRID_COLUMNS +
	       ';gap:.75rem;align-items:center;' + (extra || '');
}

return view.extend({
	/* Guards the poll: a refresh landing mid-click would rebuild the table under
	   the button being pressed, and an open dialog would lose what was typed. */
	busy: false,

	load: function() {
		return Promise.all([ callDevices(), uci.load('limcore') ]).then(result => result[0]);
	},

	renderHeader: function() {
		var titles = [ _('Device'), _('IP address'), _('Status'), _('Internet'), _('Action') ];

		return E('div', {
			'style': gridStyle('font-weight:600;padding:0 .25rem .5rem;' +
			                   'border-bottom:1px solid rgba(128,128,128,.35)')
		}, titles.map(function(title, i) {
			return E('div', {
				'style': (i === titles.length - 1) ? 'text-align:right' : ''
			}, title);
		}));
	},

	renderRows: function(devices) {
		var rows = [];

		for (var i = 0; i < devices.length; i++) {
			var dev = devices[i];

			/* The name the router itself saw stays in view once a custom label
			   hides it — otherwise a renamed device is hard to match against the
			   DHCP list. Anything already used as the title is left out, so a
			   device with no name at all does not print its MAC twice. */
			var parts = [];
			if (dev.hostname && dev.hostname != dev.display)
				parts.push(dev.hostname);
			if (dev.mac != dev.display)
				parts.push(dev.mac);
			if (dev.randomised && !dev.hostname)
				parts.push(_('randomised MAC'));

			var secondary = parts.join(' · ');

			var title = [ E('strong', {}, dev.display) ];
			if (dev.note)
				title.push(E('span', { 'style': 'opacity:.7' }, ' (' + dev.note + ')'));

			var presence = dev.online
				? E('span', { 'class': 'label' }, _('Online'))
				: E('span', { 'style': 'opacity:.6' }, _('Offline'));

			var access = dev.paused
				? E('span', { 'style': 'color:#c00;font-weight:bold' }, _('Paused'))
				: (dev.vpn_mode === 'block')
					? E('span', { 'style': 'color:#c00;font-weight:bold' }, _('Black hole'))
					: E('span', { 'style': 'color:#0a0' }, _('Allowed'));

			rows.push(E('div', {
				'style': gridStyle('padding:.55rem .25rem;' +
				                   'border-bottom:1px solid rgba(128,128,128,.15)')
			}, [
				E('div', { 'style': 'min-width:0' }, [
					E('div', { 'style': 'overflow:hidden;text-overflow:ellipsis;white-space:nowrap' }, title),
					E('small', { 'style': 'opacity:.6' }, secondary)
				]),
				E('div', {}, [ E('div', {}, dev.ip || '-'), this.renderMode(dev) ]),
				E('div', {}, presence),
				E('div', {}, access),
				E('div', { 'style': 'text-align:right;white-space:nowrap' }, [
					E('button', { 'class': 'cbi-button cbi-button-neutral',
						'click': ui.createHandlerFn(this, 'handleVpnNode', dev) }, _('VPN')), ' ',
					E('button', {
						'class': 'cbi-button cbi-button-neutral',
						'click': ui.createHandlerFn(this, 'handleEdit', dev)
					}, _('Rename')),
					' ',
					E('button', {
						'class': dev.paused ? 'cbi-button cbi-button-positive' : 'cbi-button cbi-button-negative',
						'click': ui.createHandlerFn(this, 'handleToggle', dev)
					}, dev.paused ? _('Resume') : _('Pause'))
				])
			]));
		}

		if (!rows.length)
			rows.push(E('div', { 'style': 'padding:1rem .25rem;text-align:center;opacity:.6' },
				E('em', {}, _('No devices seen yet.'))));

		return rows;
	},

	renderMode: function(dev) {
		var mode = dev.vpn_mode || '', text;
		if (mode === 'node')
			text = (dev.vpn_node && uci.get('limcore', dev.vpn_node) === 'node')
				? limcore.renderNodeLabel(nodeName(dev.vpn_node))
				: E('span', { 'style': 'color:#c00' }, _('Missing node (traffic blocked)'));
		else
			text = modeInfo(mode).title;
		return E('small', { 'style': 'display:block;opacity:.85' }, [ 'VPN: ', text ]);
	},

	/* Header and body are rebuilt together: both are grid rows sharing one column
	   template, so they can never drift apart. */
	redraw: function(devices) {
		var table = document.getElementById('limcore-devices-table');
		if (table)
			dom.content(table, [ this.renderHeader() ].concat(this.renderRows(devices)));

		var resumeAll = document.getElementById('limcore-devices-resume-all');
		if (resumeAll)
			resumeAll.style.display = devices.some(function(d) { return d.paused; }) ? '' : 'none';
	},

	refresh: function() {
		if (this.busy)
			return Promise.resolve();

		var self = this;
		return callDevices().then(function(devices) { self.redraw(devices); });
	},

	handleVpnNode: function(dev) {
		var self = this;
		/* Held while the dialog is up: the poll must not redraw the table under it. */
		this.busy = true;
		var close = function() { self.busy = false; ui.hideModal(); };
		return uci.load('limcore').then(function() {
			var mode = dev.vpn_mode || '', node = dev.vpn_node || '';
			var groups = nodeGroups();
			var radios = [], picker, search, list, chosen, save;

			var refreshChosen = function() {
				dom.content(chosen, node
					? [ _('Node:') + ' ', (uci.get('limcore', node) === 'node')
						? limcore.renderNodeLabel(nodeName(node))
						: E('span', { 'style': 'color:#c00' }, _('Missing node (traffic blocked)')) ]
					: E('em', {}, _('Pick a node in the list.')));
				save.disabled = (mode === 'node' && (!node || uci.get('limcore', node) !== 'node'));
			};
			var drawList = function() {
				var q = search.value.trim().toLowerCase(), items = [];
				groups.forEach(function(g) {
					var rows = g.nodes.filter(function(sid) {
						return !q || nodeName(sid).toLowerCase().indexOf(q) >= 0 ||
							String(uci.get('limcore', sid, 'address') || '').toLowerCase().indexOf(q) >= 0;
					});
					if (!rows.length) return;
					items.push(E('div', { 'class': 'lc-dev-group' }, limcore.renderNodeLabel(g.title)));
					rows.forEach(function(sid) {
						items.push(E('button', {
							'type': 'button', 'class': 'lc-dev-node' + (sid === node ? ' on' : ''),
							'click': function() { node = sid; drawList(); refreshChosen(); }
						}, [ limcore.renderNodeLabel(nodeName(sid)),
							(uci.get('limcore', sid, 'type') === 'urltest')
								? E('small', {}, ' · ' + _('auto-select'))
								: '' ]));
					});
				});
				dom.content(list, items.length ? items
					: E('div', { 'style': 'padding:.6em;opacity:.7' }, _('No nodes found.')));
			};
			var setMode = function(id) {
				mode = id;
				radios.forEach(function(r) {
					r.input.checked = (r.id === id);
					r.box.classList.toggle('on', r.id === id);
				});
				picker.style.display = (id === 'node') ? '' : 'none';
				refreshChosen();
			};

			VPN_MODES.forEach(function(m) {
				var input = E('input', { 'type': 'radio', 'name': 'lc-dev-mode', 'value': m.id });
				var box = E('label', { 'class': 'lc-dev-mode' }, [
					input, E('div', {}, [ E('strong', {}, m.title), E('div', { 'class': 'd' }, m.descr) ])
				]);
				input.addEventListener('change', function() { setMode(m.id); });
				radios.push({ id: m.id, input: input, box: box });
			});

			search = E('input', { 'type': 'search', 'class': 'cbi-input-text', 'style': 'width:100%',
				'placeholder': _('Search by name or address') });
			search.addEventListener('input', drawList);
			list = E('div', { 'class': 'lc-dev-list' });
			chosen = E('div', { 'style': 'margin:.4em 0' });
			picker = E('div', {}, [ chosen, search, list ]);
			save = E('button', { 'class': 'btn cbi-button-action', 'click': ui.createHandlerFn(self, function() {
				return callSetDeviceNode(dev.mac, (mode === 'node') ? node : '', mode).then(function(result) {
					if (!result || !result.success)
						return ui.addNotification(null, E('p', {}, _((result && result.error) || 'Could not save the device route.')), 'error');
					close();
					if (!result.applied && mode)
						ui.addNotification(null, E('p', {}, _('Device route saved. It will apply when LimCore starts.')), 'info');
					return self.refresh();
				}).catch(function(err) {
					ui.addNotification(null, E('p', {}, _('Could not save the device route.') + ' ' + (err.message || '')), 'error');
				});
			}) }, _('Save'));

			ui.showModal(_('VPN for device'), [
				E('style', {}, '.lc-dev-mode{display:flex;gap:.6em;align-items:flex-start;padding:.55em .7em;margin:.35em 0;border:1px solid rgba(128,128,128,.35);border-radius:8px;cursor:pointer}' +
					'.lc-dev-mode.on{border-color:#2e9e5b;background:rgba(46,158,91,.12)}' +
					'.lc-dev-mode input{margin-top:.25em;flex:none;appearance:auto!important;display:inline-block!important}' +
					'.lc-dev-mode .d{font-size:.9em;opacity:.8;margin-top:.15em}' +
					'.lc-dev-list{max-height:16em;overflow-y:auto;margin-top:.4em;border:1px solid rgba(128,128,128,.25);border-radius:6px}' +
					'.lc-dev-group{font-weight:600;font-size:.85em;opacity:.75;padding:.45em .7em .2em}' +
					'.lc-dev-node{display:block;width:100%;text-align:left;font:inherit;color:inherit;background:none;border:0;padding:.4em .9em;cursor:pointer;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}' +
					'.lc-dev-node:hover{background:rgba(128,128,128,.15)}' +
					'.lc-dev-node.on{background:rgba(46,158,91,.18);font-weight:600}'),
				E('p', {}, [ E('strong', {}, dev.display), ' · ', E('code', {}, dev.mac) ]),
				E('div', {}, radios.map(function(r) { return r.box; })),
				picker,
				E('p', { 'style': 'font-size:.9em;opacity:.75' },
					_('The choice follows the device\'s MAC address when its IP changes.')),
				E('div', { 'class': 'right', 'style': 'margin-top:1em' }, [
					E('button', { 'class': 'btn', 'click': close }, _('Cancel')), ' ', save
				])
			]);
			drawList();
			setMode(mode);
		}).catch(function(err) {
			close();
			ui.addNotification(null, E('p', {}, _('Could not load VPN nodes.') + ' ' + (err.message || '')), 'error');
		});
	},

	handleEdit: function(dev) {
		var labelInput = E('input', {
			'type': 'text',
			'class': 'cbi-input-text',
			'style': 'width:100%',
			'maxlength': '48',
			'value': dev.label || '',
			'placeholder': dev.hostname || dev.mac
		});

		var noteInput = E('input', {
			'type': 'text',
			'class': 'cbi-input-text',
			'style': 'width:100%',
			'maxlength': '64',
			'value': dev.note || '',
			'placeholder': _('account, owner, specs…')
		});

		/* Held while the dialog is up, so the ten-second poll cannot redraw the
		   table and discard what is being typed. */
		this.busy = true;

		ui.showModal(_('Rename device'), [
			E('div', { 'class': 'cbi-value' }, [
				E('label', { 'class': 'cbi-value-title' }, _('Display name')),
				E('div', { 'class': 'cbi-value-field' }, [
					labelInput,
					E('div', { 'class': 'cbi-value-description' },
						_('Leave empty to fall back to the name the router sees.'))
				])
			]),
			E('div', { 'class': 'cbi-value' }, [
				E('label', { 'class': 'cbi-value-title' }, _('Note')),
				E('div', { 'class': 'cbi-value-field' }, [
					noteInput,
					E('div', { 'class': 'cbi-value-description' },
						_('Shown in brackets after the name — an account, an owner, a spec.'))
				])
			]),
			E('div', { 'class': 'cbi-value' }, [
				E('label', { 'class': 'cbi-value-title' }, _('MAC address')),
				E('div', { 'class': 'cbi-value-field' }, E('code', {}, dev.mac))
			]),
			E('div', { 'class': 'right' }, [
				E('button', {
					'class': 'btn cbi-button-neutral',
					'click': ui.createHandlerFn(this, 'handleEditCancel')
				}, _('Cancel')),
				' ',
				E('button', {
					'class': 'btn cbi-button-action',
					'click': ui.createHandlerFn(this, 'handleEditSave', dev, labelInput, noteInput)
				}, _('Save'))
			])
		]);

		labelInput.focus();
		return Promise.resolve();
	},

	handleEditCancel: function() {
		this.busy = false;
		ui.hideModal();
		return Promise.resolve();
	},

	handleEditSave: function(dev, labelInput, noteInput) {
		var self = this;

		return callSetInfo(dev.mac, labelInput.value || '', noteInput.value || '').then(function(res) {
			if (res && res.success === false)
				ui.addNotification(null,
					E('p', {}, _('Could not save: %s').format(res.error || _('unknown error'))), 'error');
		}).catch(function(err) {
			ui.addNotification(null, E('p', {}, _('Request failed: %s').format(err.message)), 'error');
		}).finally(function() {
			self.busy = false;
			ui.hideModal();
			return self.refresh();
		});
	},

	handleToggle: function(dev) {
		var self = this;
		this.busy = true;

		return callSetPaused(dev.mac, !dev.paused).then(function(res) {
			if (res && res.success === false)
				ui.addNotification(null,
					E('p', {}, _('Could not change %s: %s').format(dev.display, res.error || _('unknown error'))),
					'error');
			else
				ui.addNotification(null,
					E('p', {}, dev.paused
						? _('Internet restored for %s.').format(dev.display)
						: _('Internet paused for %s.').format(dev.display)),
					'info');
		}).catch(function(err) {
			ui.addNotification(null, E('p', {}, _('Request failed: %s').format(err.message)), 'error');
		}).finally(function() {
			self.busy = false;
			return self.refresh();
		});
	},

	handleResumeAll: function() {
		var self = this;
		this.busy = true;

		return callResumeAll().then(function(res) {
			ui.addNotification(null,
				E('p', {}, _('Resumed %d device(s).').format((res && res.resumed) || 0)), 'info');
		}).catch(function(err) {
			ui.addNotification(null, E('p', {}, _('Request failed: %s').format(err.message)), 'error');
		}).finally(function() {
			self.busy = false;
			return self.refresh();
		});
	},

	render: function(devices) {
		var self = this;

		/* The grid needs room for five columns; below that the wrapper scrolls
		   rather than letting the columns crush into each other. */
		var table = E('div', {
			'id': 'limcore-devices-table',
			'style': 'min-width:44rem'
		}, [ this.renderHeader() ].concat(this.renderRows(devices)));

		var resumeAll = E('button', {
			'id': 'limcore-devices-resume-all',
			'class': 'cbi-button cbi-button-positive',
			'style': devices.some(function(d) { return d.paused; }) ? '' : 'display:none',
			'click': ui.createHandlerFn(this, 'handleResumeAll')
		}, _('Resume all'));

		poll.add(function() { return self.refresh(); }, 10);

		return E('div', { 'class': 'cbi-map' }, [
			E('h2', { 'name': 'content' }, _('Device Control')),
			E('div', { 'class': 'cbi-map-descr' },
				_('Pause or restore internet access for any device on the network.<br>A paused device stays connected and still reaches the router, but nothing of it goes out to the internet.<br>The VPN button chooses how a device goes online: as the router, through a selected node, directly or not at all.')),
			E('div', { 'class': 'cbi-section' }, [
				E('div', { 'style': 'overflow-x:auto' }, table)
			]),
			E('div', { 'class': 'cbi-page-actions' }, resumeAll)
		]);
	},

	/* Every change applies the moment its button is pressed, so the page has no
	   pending state for the standard footer to save or revert. */
	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
