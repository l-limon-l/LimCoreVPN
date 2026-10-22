/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Support: the anonymous daily statistics and "Send logs to the developer" (the apps' Logs screen).
 */

'use strict';
'require dom';
'require form';
'require rpc';
'require uci';
'require ui';
'require view';

const callTelemetrySet = rpc.declare({
	object: 'luci.limcore',
	method: 'telemetry_set',
	params: ['enabled'],
	expect: { '': {} }
});

const callSendLogs = rpc.declare({
	object: 'luci.limcore',
	method: 'telemetry_send_logs',
	params: ['note'],
	expect: { '': {} }
});

function sendLogsCard() {
	const note = E('textarea', {
		'class': 'cbi-input-textarea', 'rows': 3, 'style': 'width:100%; max-width:600px',
		'placeholder': _('What happened (optional)')
	});
	const result = E('div', { 'style': 'margin-top:8px' });
	const button = E('button', { 'class': 'btn cbi-button cbi-button-action' }, [ _('Send logs') ]);
	button.addEventListener('click', function() {
		button.disabled = true;
		dom.content(result, E('em', {}, _('Sending…')));
		return L.resolveDefault(callSendLogs(note.value), {}).then(function(ret) {
			button.disabled = false;
			if (ret.result) {
				note.value = '';
				dom.content(result, [
					_('Logs sent. Give this code to support:') + ' ',
					E('strong', { 'style': 'font-size:1.2em; user-select:all' }, ret.code)
				]);
			} else {
				dom.content(result, E('span', { 'style': 'color:red' }, _('Not sent: %s').format(ret.error || _('no answer from the router'))));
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
		const m = new form.Map('limcore', _('Support'),
			_('Statistics that help improve LimCore, and logs for the developer when something goes wrong.'));

		let s = m.section(form.NamedSection, 'config', 'limcore', _('Statistics'));
		s.anonymous = true;

		/* Saved at once, like auto-update (the cron line goes with it). */
		let o = s.option(form.Flag, 'telemetry', _('Anonymous statistics'),
			_('Once a day: a random install id, the LimCore and OpenWrt versions, the CPU architecture, the routing mode and the time zone (for the country). No addresses, nodes or subscriptions.'));
		o.default = o.enabled;
		o.rmempty = false;
		o.onchange = function(ev, section_id, value) {
			return L.resolveDefault(callTelemetrySet(value === '1'), {}).then((ret) => {
				if (!ret.result)
					ui.addNotification(null, E('p', _('Could not save: %s').format(ret.error || _('no answer from the router'))), 'error');
			});
		};

		s = m.section(form.NamedSection, 'config', 'limcore', _('Logs to the developer'));
		s.anonymous = true;
		o = s.option(form.DummyValue, '_send_logs');
		o.render = function() {
			return E('div', { 'class': 'cbi-value' }, [ sendLogsCard() ]);
		};

		return m.render();
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
