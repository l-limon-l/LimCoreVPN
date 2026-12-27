/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require dom';
'require poll';
'require rpc';
'require uci';
'require view';
'require limcore';

const CONFIG = 'limcore';

const SITES = [
	[ 'google', 'Google' ], [ 'youtube', 'YouTube' ], [ 'yandex', 'Yandex' ], [ 'speedtest', 'Speedtest' ]
];

const NOT_A_NODE = [ 'urltest', 'same', 'nil', '' ];

/* A failed call (no reply at all) is null. */
function declare(method, params) {
	const call = rpc.declare({ object: 'luci.limcore', method, params: params || [] });

	return (...args) => Promise.resolve().then(() => call(...args))
		.then((reply) => (reply != null && typeof reply === 'object') ? reply : null, () => null);
}

const callCoreCheck = declare('diag_core_check');
const callConfigCheck = declare('diag_config_check');
const callDnsCheck = declare('diag_dns_ru');
const callNftCheck = declare('diag_nftables');
const callReport = declare('diag_report');
const callConnectionCheck = declare('connection_check', ['site']);
const callActiveNode = declare('clash_active_node', ['tag']);

/* ---- Common pieces ---- */

function badge(ok, text) {
	if (ok)
		return E('span', { 'class': 'diag-ok' }, [ '✓ ' + (text || _('OK')) ]);
	if (ok == null)
		return E('span', { 'class': 'diag-gray' }, [ _('unchecked') ]);
	return E('span', { 'class': 'diag-fail' }, [ '✗ ' + (text || _('FAIL')) ]);
}

const diagRow = (label, value) =>
	E('div', { 'class': 'diag-row' }, [ E('span', { 'class': 'diag-label' }, [ label ]), value ]);

const pre = (text) => E('pre', { 'class': 'diag-pre' }, [ String(text) ]);

const details = (label, text, open) => text ? E('details', { 'open': open ? '' : null }, [
	E('summary', {}, [ label ]), pre(text)
]) : '';

const waiting = (text) => E('em', { 'class': 'diag-gray' }, [ text || _('Testing…') ]);

const code = (text) => E('code', {}, [ String(text) ]);

const failure = (text) => E('span', { 'class': 'diag-fail' }, [ String(text) ]);

/* No reply at all: "RPC error" (D2); a reply with `error`: that error. Else null. */
function problem(reply) {
	if (reply == null)
		return failure(_('RPC error'));
	if (reply.error)
		return failure(reply.error);
	if (!Object.keys(reply).length)
		return failure(_('No data from the router.'));
	return null;
}

function isNode(name) {
	return name != null && !NOT_A_NODE.includes(name);
}

function tagName(tag) {
	const own = /^cfg-(.+)-out$/.exec(tag || '');

	if (own)
		return uci.get(CONFIG, own[1], 'label') || tag;

	if (tag === 'main-out' || tag === 'main-udp-out') {
		const node = uci.get(CONFIG, 'config', (tag === 'main-out') ? 'main_node' : 'main_udp_node');

		if (isNode(node))
			return uci.get(CONFIG, node, 'label') || tag;
	}

	return tag;
}

const DELAY_CLASS = { good: 'diag-ok', fair: 'diag-warn', bad: 'diag-fail', dead: 'diag-fail', none: 'diag-gray' };

function activeNode(reply) {
	if (!reply || reply.error || !reply.node)
		return E('span', { 'class': 'diag-gray' }, [ _('No active node') ]);

	const band = limcore.delayBand(reply.delay);
	let text = tagName(reply.node) + (reply.type ? ' (%s)'.format(reply.type) : '');

	if (band === 'dead')
		text += ' — ' + _('timeout');
	else if (band !== 'none')
		text += ' — ' + _('%d ms').format(reply.delay);

	return E('strong', { 'class': DELAY_CLASS[band] }, [ text ]);
}

function section(title, tools, body) {
	return E('section', { 'class': 'diag-section' }, [
		E('div', { 'class': 'diag-head' }, [
			E('h3', {}, [ title ]),
			tools ? E('div', { 'class': 'diag-tools' }, tools) : ''
		]),
		...L.toArray(body)
	]);
}

/* The batch and individual actions share one pending request per test. */
function action(label, handler, context, style) {
	let pending;
	const run = () => {
		if (pending) return pending;
		button.disabled = true;
		button.setAttribute('aria-busy', 'true');
		pending = Promise.resolve().then(handler).finally(() => {
			button.disabled = false;
			button.removeAttribute('aria-busy');
			pending = null;
		});
		return pending;
	};
	const button = E('button', {
		'type': 'button',
		'class': 'cbi-button cbi-button-' + (style || 'action'),
		'aria-label': context ? label + ' · ' + context : null,
		'click': run
	}, [ label ]);
	return { button, run };
}

/* ---- Checks: each fills its own box and resolves when done ---- */

function checkCore(box) {
	dom.content(box, waiting(_('Checking core…')));

	return callCoreCheck().then((reply) => {
		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);

		let ports = reply.listen_ports;

		if (typeof ports === 'string')
			ports = ports.split('\n');
		ports = (Array.isArray(ports) ? ports : []).filter((line) => String(line).trim() !== '');

		dom.content(box, [
			diagRow('sing-box', badge(reply.singbox_installed, reply.singbox_installed ? _('installed') : _('not found'))),
			reply.binary ? diagRow(_('Active binary'), code(reply.binary)) : '',
			reply.version ? diagRow(_('Version'), pre(reply.version)) : '',
			diagRow(_('Running'), badge(reply.running,
				reply.running ? _('yes') + (reply.pid ? ' (PID %s)'.format(reply.pid) : '') : _('no'))),
			diagRow(_('Listening ports'), ports.length
				? E('div', {}, ports.map((line) => E('div', { 'class': 'diag-port' }, [ String(line) ])))
				: E('span', { 'class': 'diag-gray' }, [ _('none detected') ]))
		]);
	});
}

function checkConfig(box) {
	dom.content(box, waiting(_('Checking config…')));

	return callConfigCheck().then((reply) => {
		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);

		const stats = (reply.stats && typeof reply.stats === 'object') ? reply.stats : {};
		const stat = (label, key) => (stats[key] != null) ? diagRow(label, E('span', {}, [ String(stats[key]) ])) : '';

		dom.content(box, [
			diagRow(_('Valid'), badge(reply.valid)),
			(reply.size_bytes != null)
				? diagRow(_('Size'), E('span', {}, [ '%s KB'.format((Number(reply.size_bytes) / 1024).toFixed(1)) ]))
				: '',
			stat(_('Inbounds'), 'inbounds'),
			stat(_('Outbounds'), 'outbounds'),
			stat(_('Rules'), 'rules'),
			stat(_('DNS servers'), 'dns_servers'),
			details(_('Check output'), reply.check_output, !reply.valid)
		]);
	});
}

function checkDns(card, box) {
	dom.content(box, waiting(_('Testing DNS…')));

	return callDnsCheck().then((reply) => {
		if (reply && reply.skip) {
			card.hidden = true;
			return;
		}

		card.hidden = false;

		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);

		dom.content(box, [
			E('strong', { 'class': 'diag-group' }, [ (reply.region_label || '') + ' ' + _('DNS (direct)') ]),
			reply.region_server ? diagRow(_('Server'), code(reply.region_server)) : '',
			diagRow(reply.region_domain || _('Status'), badge(reply.region_ok,
				reply.region_ok ? _('Resolved') : _('No answer — check server address'))),
			details('nslookup ' + (reply.region_domain || ''), reply.region_output),
			E('strong', { 'class': 'diag-group' }, [ _('Secure DNS') ]),
			reply.secure_server ? diagRow(_('Server'), code(reply.secure_server)) : '',
			reply.bootstrap ? diagRow(_('Bootstrap'), code(reply.bootstrap)) : '',
			diagRow('andrevi.ch', badge(reply.secure_ok,
				reply.secure_ok ? _('Resolved via proxy') : _('No answer — check proxy and proxy list'))),
			details('nslookup andrevi.ch', reply.secure_output)
		]);
	});
}

function checkNftables(box) {
	dom.content(box, waiting(_('Reading nftables…')));

	return callNftCheck().then((reply) => {
		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);


		dom.content(box, [
			diagRow(_('LimCore chains'), badge(reply.nft_present,
				reply.nft_present ? _('found') : _('not found — firewall rules may be missing'))),
			details(_('Matched lines in fw4'), reply.nft_rules),
			details(_('UDP TPROXY counters (UDP into LimCore)'), reply.udp_tproxy),
			details(_('UCI firewall settings'), reply.uci_firewall)
		]);
	});
}

function checkSite(site, box) {
	dom.content(box, waiting(_('Testing…')));

	return callConnectionCheck(site).then((reply) => {
		const bad = problem(reply);

		dom.content(box, bad || badge(reply.result, reply.result ? _('passed') : _('failed')));
	});
}

/* ---- Report ---- */

const pad = (n) => String(n).padStart(2, '0');

function reportFileName(now) {
	return 'limcore-diagnostics-%s-%s-%s_%s-%s-%s.txt'.format(now.getFullYear(), pad(now.getMonth() + 1),
		pad(now.getDate()), pad(now.getHours()), pad(now.getMinutes()), pad(now.getSeconds()));
}

return view.extend({
	load() {
		return Promise.all([
			L.resolveDefault(Promise.resolve().then(() => limcore.getBuiltinFeatures()), {}),
			uci.load(CONFIG)
		]);
	},

	render(data) {
		const features = (data && data[0]) || {};

		const tests = [];
		const test = (label, handler, context) => {
			const check = action(label, handler, context);
			tests.push(check.run);
			return check;
		};
		const checkSection = (title, handler) => {
			const box = E('div', { 'role': 'status' });
			const check = test(_('Check'), () => handler(box), title);
			return section(title, [ check.button ], box);
		};
		const core = checkSection(_('Core & System'), checkCore);
		const config = checkSection(_('Configuration'), checkConfig);
		const network = checkSection(_('Network Intercept'), checkNftables);

		const dnsBox = E('div', { 'role': 'status' });
		const dns = test(_('Check'), () => checkDns(dnsCard, dnsBox), _('DNS Tests'));
		const dnsCard = section(_('DNS Tests'), [ dns.button ], dnsBox);
		dnsCard.hidden = true;
		dns.run();

		const siteRows = SITES.map(([ site, name ]) => {
			const result = E('span', { 'class': 'diag-gray', 'role': 'status' }, [ _('unchecked') ]);
			const check = test(_('Check'), () => checkSite(site, result), name);
			const row = diagRow(name, result);
			row.appendChild(check.button);
			return row;
		});

		const nodeRows = [];
		const watchNode = (label, tag) => {
			const value = E('span', { 'class': 'diag-gray' }, [ '—' ]);

			poll.add(() => document.hidden ? Promise.resolve() : callActiveNode(tag).then((reply) => dom.content(value, activeNode(reply))), L.env.pollinterval);
			nodeRows.push(diagRow(label, value));
		};

		if (features.core_type === 'singbox')
			watchNode(_('Active Node'), undefined);

		const udpNode = uci.get(CONFIG, 'config', 'main_udp_node');

		if (udpNode && ![ 'nil', 'same' ].includes(udpNode) && uci.get(CONFIG, 'config', 'proxy_mode') !== 'redirect')
			watchNode(_('Active UDP Node'), 'main-udp-out');

		/* Report */
		const reportStatus = E('div', { 'role': 'status' });
		const area = E('textarea', {
			'id': 'diag-report-area', 'aria-label': _('Diagnostics Report'), 'readonly': ''
		});
		const generateReport = async () => {
			preview.hidden = true;
			dom.content(reportStatus, waiting(_('Collecting diagnostics — this may take a few seconds…')));
			const reply = await callReport();
			const text = typeof reply?.report === 'string' ? reply.report : '';
			const bad = problem(reply);

			if (bad || !text.trim() || text.trim() === '(empty)')
				return dom.content(reportStatus, bad || failure(_('No data from the router.')));

			area.value = text;
			area.scrollTop = 0;
			dom.content(reportStatus, '');
			preview.hidden = false;
		};

		const copyReport = async () => {
			let copied = false;
			try {
				await navigator.clipboard.writeText(area.value);
				copied = true;
			} catch (e) {
				area.select();
				try { copied = document.execCommand('copy'); } catch (e) {}
			}
			if (!preview.hidden)
				dom.content(reportStatus, copied ? badge(true, _('Report copied.')) :
					failure(_('Could not copy. Select and copy the report manually.')));
		};

		const downloadReport = () => {
			const url = URL.createObjectURL(new Blob([ area.value ], { type: 'text/plain' }));
			const link = E('a', { 'href': url, 'download': reportFileName(new Date()), 'hidden': '' });
			document.body.appendChild(link);
			link.click();
			link.remove();
			setTimeout(() => URL.revokeObjectURL(url), 1000);
		};

		const preview = E('div', { 'class': 'diag-preview', 'hidden': '' }, [
			area,
			E('div', { 'class': 'diag-tools' }, [
				action(_('Copy'), copyReport, null, 'neutral').button,
				action(_('Download'), downloadReport, null, 'neutral').button
			])
		]);
		const runAll = () => Promise.all(tests.map((run) => run()));

		return E('div', { 'class': 'cbi-map lc-diag' }, [
			E('div', { 'class': 'diag-heading' }, [
				limcore.pageHeading(_('Diagnostics'), _('Settings')),
				E('div', { 'class': 'diag-tools' }, [
					action(_('Run All Tests'), runAll, null, 'action important').button
				])
			]),
			core, config, dnsCard, network,
			section(_('Connectivity'), null, E('div', {}, [ ...siteRows, ...nodeRows ])),
			section(_('Diagnostics Report'), [ action(_('Generate'), generateReport).button ], [
				E('p', { 'class': 'diag-gray' }, [ _('Sensitive values (passwords, keys, UUIDs) are redacted.') ]),
				reportStatus, preview
			])
		]);
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
