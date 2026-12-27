/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Support: "Send logs to the developer" (the apps' Logs screen).
 */

'use strict';
'require dom';
'require rpc';
'require uci';
'require view';
'require limcore';

const callComponents = rpc.declare({
	object: 'luci.limcore', method: 'check_all_updates', params: ['refresh'], expect: { '': {} }
});

// Use the existing component cache, without forcing a network check or delaying the form.
function showInstalled(target, tries = 0) {
	L.resolveDefault(callComponents(''), {}).then(reply => {
		const components = Array.isArray(reply?.components) ? reply.components : [];
		const app = components.find(component => ['LimCore App', 'LimCore'].includes(component?.name));
		target.textContent = app?.installed || (reply?.pending ? _('Checking…') : '—');
		if ((reply?.pending || reply?.refreshing) && tries < 30)
			window.setTimeout(() => { if (target.isConnected) showInstalled(target, tries + 1); }, 3000);
		else if (!app?.installed)
			target.textContent = '—';
	});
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

return view.extend({
	load: function() {
		return uci.load('limcore');
	},

	render: function() {
		const beta = uci.get('limcore', 'config', 'update_channel') === 'dev';
		const installed = E('span', {}, _('Checking…'));
		showInstalled(installed);

		return E('div', { 'class': 'cbi-map lc-about' }, [
			limcore.pageHeading(_('About'), _('Settings')),
			E('section', { 'class': 'lc-ui-block' }, [
				E('h3', { 'class': 'lc-ui-h' }, 'LimCore · OpenWrt'),
				E('div', { 'class': 'lc-ui-rows' }, [
					E('div', { 'class': 'lc-ui-row' }, [
						E('span', { 'class': 'k' }, _('Version')), installed
					]),
					E('a', { 'class': 'lc-ui-row', 'href': L.url('admin/vpn/limcore/system/core') }, [
						E('span', { 'class': 'k' }, _('Update channel')),
						E('span', {}, beta ? _('beta') : _('Stable')), E('span', { 'aria-hidden': 'true' }, '›')
					])
				])
			]),
			E('section', { 'class': 'lc-ui-block' }, [
				E('h3', { 'class': 'lc-ui-h' }, _('Logs to the developer')),
				sendLogsCard()
			])
		]);
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
