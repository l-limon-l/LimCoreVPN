/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Support: "Send logs to the developer" (the apps' Logs screen).
 */

'use strict';
'require dom';
'require form';
'require rpc';
'require uci';
'require view';
'require limcore';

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
		'class': 'cbi-input-textarea', 'rows': 3, 'maxlength': 2000, 'style': 'width:100%; max-width:600px',
		'placeholder': _('What happened (optional)')
	});
	const result = E('div', { 'style': 'margin-top:8px' });
	const button = E('button', { 'class': 'btn cbi-button cbi-button-action' }, [ _('Send logs') ]);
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
					E('strong', { 'style': 'font-size:1.2em; user-select:all' }, ret.code)
				]);
			} else {
				dom.content(result, E('span', { 'style': 'color:red' }, _('Not sent: %s').format(ret?.error || _('no answer from the router'))));
			}
		});
	});
	return E('div', {}, [
		E('p', {}, _('LimCore\'s logs from the router go to the developer. Server addresses, keys, links and other personal data are removed from them first.')),
		note,
		E('div', { 'style': 'margin-top:8px' }, [ button ]),
		result
	]);
}

return view.extend({
	load: function() {
		return uci.load('limcore');
	},

	render: function() {
		const m = new form.Map('limcore', _('About'));
		const beta = uci.get('limcore', 'config', 'update_channel') === 'dev';
		const link = (label, route, detail) => E('a', { 'class': 'lc-pref', href: L.url('admin/vpn/limcore/' + route) }, [
			E('span', {}, label), E('small', {}, detail || ''), E('span', {}, '›')
		]);
		const info = E('div', { 'class': 'lc-preferences' }, [
			E('section', {}, [ E('h3', {}, 'LimCore · OpenWrt'), E('div', {}, [
				link(_('Core and updates'), 'system/core', beta ? _('beta') : _('Stable')),
				link(_('Diagnostics'), 'system/diagnostics'),
				link(_('Logs'), 'system/core?panel=logs')
			]) ])
		]);

		let s = m.section(form.NamedSection, 'config', 'limcore', _('Logs to the developer'));
		s.anonymous = true;
		let o = s.option(form.DummyValue, '_send_logs');
		o.render = function() {
			return E('div', { 'class': 'cbi-value' }, [ sendLogsCard() ]);
		};

		return m.render().then((node) => {
			node.querySelector('h2')?.after(info);
			return node;
		});
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
