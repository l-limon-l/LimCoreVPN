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
const STYLE_ID = 'lc-diag-style';

const STYLE = [
	'.diag-section{border-radius:22px;background:var(--lc-tile);border:1px solid var(--lc-edge);padding:18px 20px;margin-bottom:18px}',
	'.diag-section h3{font-size:15px;font-weight:600;margin:0 0 10px}',
	'.diag-row{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 10px;margin:4px 0}',
	'.diag-label{min-width:11em;color:var(--lc-muted);font-size:12.5px}',
	'.diag-ok{color:var(--lc-ok);font-weight:bold}',
	'.diag-warn{color:var(--lc-warn);font-weight:bold}',
	'.diag-fail{color:var(--lc-err);font-weight:bold}',
	'.diag-gray{color:var(--lc-muted)}',
	'.diag-pre{font-family:monospace;font-size:12px;background:var(--lc-well);border-radius:14px;padding:8px 10px;' +
		'margin:4px 0;max-height:16em;overflow:auto;white-space:pre-wrap;word-break:break-word}',
	'.diag-port{font-family:monospace;font-size:12px;line-height:1.5}',
	'.diag-tools{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin-bottom:10px}',
	'#diag-report-area{width:100%;height:22em;box-sizing:border-box;font-family:monospace;font-size:12px;' +
		'white-space:pre;overflow-wrap:normal;overflow:auto;border-radius:16px;padding:10px;background:var(--lc-field)}'
].join('\n');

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
const callServiceRestart = declare('diag_service_restart');
const callConnectionCheck = declare('connection_check', ['site']);
const callActiveNode = declare('clash_active_node', ['tag']);

/* ---- Common pieces ---- */

function badge(ok, text) {
	if (ok)
		return E('span', { 'class': 'diag-ok' }, [ '✓ ' + (text || _('OK')) ]);
	if (ok == null)
		return E('span', { 'class': 'diag-warn' }, [ '? ' + (text || '?') ]);
	return E('span', { 'class': 'diag-fail' }, [ '✗ ' + (text || _('FAIL')) ]);
}

const diagRow = (label, value) =>
	E('div', { 'class': 'diag-row' }, [ E('span', { 'class': 'diag-label' }, [ label ]), value ]);

const pre = (text, style) => E('pre', { 'class': 'diag-pre', 'style': style || null }, [ text ? String(text) : '(empty)' ]);

const waiting = (text) => E('em', { 'class': 'diag-gray' }, [ text || _('Testing…') ]);

const code = (text) => E('code', {}, [ String(text) ]);

const failure = (text) => E('span', { 'class': 'diag-fail' }, [ String(text) ]);

/* No reply at all: "RPC error" (D2); a reply with `error`: that error. Else null. */
function problem(reply) {
	if (reply == null)
		return failure(_('RPC error'));
	if (reply.error)
		return failure(reply.error);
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
		text += ' — %s ms'.format(reply.delay);

	return E('strong', { 'class': DELAY_CLASS[band], 'style': 'color:' + limcore.delayColor(reply.delay) }, [ text ]);
}

function section(title, tools, body) {
	return E('div', { 'class': 'diag-section' }, [
		E('h3', {}, [ title ]),
		tools ? E('div', { 'class': 'diag-tools' }, tools) : '',
		body
	]);
}

const actionButton = (label, handler, style) =>
	E('button', { 'type': 'button', 'class': 'cbi-button cbi-button-' + (style || 'action'), 'click': async (event) => {
		const button = event.currentTarget;
		button.disabled = true;
		try { await handler(); }
		finally { button.disabled = false; }
	} }, [ label ]);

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
			reply.version ? diagRow(_('Version'), pre(reply.version, 'max-height:5em')) : '',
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
			reply.check_output ? E('div', {}, [ diagRow(_('Check output'), ''), pre(reply.check_output) ]) : ''
		]);
	});
}

function checkDns(card, box) {
	dom.content(box, waiting(_('Testing DNS…')));

	return callDnsCheck().then((reply) => {
		if (reply && reply.skip) {
			card.style.display = 'none';
			return;
		}

		card.style.display = '';

		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);

		dom.content(box, [
			E('div', {}, [ E('strong', {}, [ (reply.region_label || '') + ' ' + _('DNS (direct)') ]) ]),
			diagRow(_('Server'), code(reply.region_server || '?')),
			diagRow(reply.region_domain || '?', badge(reply.region_ok,
				reply.region_ok ? _('Resolved') : _('No answer — check server address'))),
			reply.region_output ? E('div', {}, [ diagRow('nslookup ' + reply.region_domain, ''), pre(reply.region_output) ]) : '',
			E('div', { 'style': 'margin-top:8px' }, [ E('strong', {}, [ _('Secure DNS') ]) ]),
			reply.secure_server ? diagRow(_('Server'), code(reply.secure_server)) : '',
			diagRow(_('Bootstrap'), code(reply.bootstrap || '?')),
			diagRow('andrevi.ch', badge(reply.secure_ok,
				reply.secure_ok ? _('Resolved via proxy') : _('No answer — check proxy and proxy list'))),
			reply.secure_output ? E('div', {}, [ diagRow('nslookup andrevi.ch', ''), pre(reply.secure_output) ]) : ''
		]);
	});
}

function checkNftables(box) {
	dom.content(box, waiting(_('Reading nftables…')));

	return callNftCheck().then((reply) => {
		const bad = problem(reply);

		if (bad)
			return dom.content(box, bad);

		const block = (label, text) => text ? E('div', {}, [ diagRow(label, ''), pre(text) ]) : '';

		dom.content(box, [
			diagRow(_('LimCore chains'), badge(reply.nft_present,
				reply.nft_present ? _('found') : _('not found — firewall rules may be missing'))),
			block(_('Matched lines in fw4'), reply.nft_rules),
			block(_('UDP TPROXY counters (UDP into LimCore)'), reply.udp_tproxy),
			block(_('UCI firewall settings'), reply.uci_firewall)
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

		if (!document.getElementById(STYLE_ID))
			document.head.appendChild(E('style', { 'id': STYLE_ID }, [ STYLE ]));

		/* Core & System */
		const coreBox = E('div');
		const restartMessage = E('span');
		const runCore = () => checkCore(coreBox);
		const restart = () => {
			if (!confirm(_('Restart LimCore now? The connection drops for a few seconds.')))
				return Promise.resolve();
			dom.content(restartMessage, waiting(_('Restarting… (may take ~5 s)')));

			return callServiceRestart().then((reply) => {
				if (reply == null)
					return dom.content(restartMessage, failure(_('RPC error')));

				if (reply.result) {
					dom.content(restartMessage, badge(true, _('Service restarted')));
					return runCore();
				}

				dom.content(restartMessage, badge(false,
					_('Restart failed') + ((reply.exit_code != null) ? ' (exit %s)'.format(reply.exit_code) : '')));
			});
		};

		/* Configuration */
		const configBox = E('div');
		const runConfig = () => checkConfig(configBox);

		/* DNS */
		const dnsBox = E('div');
		let pendingDns;
		const runDns = () => pendingDns ||= checkDns(dnsCard, dnsBox).finally(() => { pendingDns = null; });
		const dnsCard = section(_('DNS Tests'), [ actionButton(_('Test'), runDns) ], dnsBox);
		dnsCard.style.display = 'none';

		/* nftables */
		const nftBox = E('div');
		const runNft = () => checkNftables(nftBox);

		/* Connectivity */
		const siteRuns = [];
		const siteRows = SITES.map(([ site, name ]) => {
			const result = E('span', { 'class': 'diag-gray' }, [ _('unchecked') ]);
			const run = () => checkSite(site, result);

			siteRuns.push(run);
			return diagRow(name, E('span', {}, [ actionButton(_('Check'), run), ' ', result ]));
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
		const collecting = _('Collecting diagnostics — this may take a few seconds…');
		const reportStatus = E('span');
		const area = E('textarea', {
			'id': 'diag-report-area',
			'readonly': '',
			'wrap': 'off',
			'placeholder': _('Click Generate to collect diagnostics…')
		});

		const generateReport = () => {
			copyButton.disabled = downloadButton.disabled = true;
			area.value = collecting;
			dom.content(reportStatus, '');

			return callReport().then((reply) => {
				if (reply == null)
					dom.content(reportStatus, failure(_('RPC error')));

				area.value = reply?.report || '';
				copyButton.disabled = downloadButton.disabled = !area.value.trim();
			});
		};

		const copyReport = () => {
			area.select();

			if (navigator.clipboard && navigator.clipboard.writeText)
				return navigator.clipboard.writeText(area.value).catch(() => document.execCommand('copy'));

			document.execCommand('copy');
		};

		/* Only a report is saved, never the waiting text (D3). */
		const downloadReport = () => {
			const text = area.value;

			if (!text || text === collecting || text === '(empty)')
				return;

			const url = URL.createObjectURL(new Blob([ text ], { type: 'text/plain' }));
			const link = E('a', { 'href': url, 'download': reportFileName(new Date()), 'style': 'display:none' });

			document.body.appendChild(link);
			link.click();
			document.body.removeChild(link);
			URL.revokeObjectURL(url);
		};

		const copyButton = actionButton(_('Copy'), copyReport, 'neutral');
		const downloadButton = actionButton(_('Download'), downloadReport, 'neutral');
		copyButton.disabled = downloadButton.disabled = true;

		const runAll = () => Promise.all([ runCore(), runConfig(), runDns(), runNft(), ...siteRuns.map((run) => run()) ]);

		/* The DNS card shows itself once it has something to say. */
		runDns();

		return E('div', { 'class': 'cbi-map' }, [
			limcore.pageHeading(_('Diagnostics'), _('Settings')),
			E('div', { 'class': 'cbi-section' }, [
				E('div', { 'class': 'diag-tools' }, [
					actionButton(_('Run All Tests'), runAll, 'action important')
				])
			]),
			section(_('Core & System'), [
				actionButton(_('Check'), runCore),
				actionButton(_('Restart Service'), restart, 'negative'),
				restartMessage
			], coreBox),
			section(_('Configuration'), [ actionButton(_('Check'), runConfig) ], configBox),
			dnsCard,
			section(_('Network Intercept'), [ actionButton(_('Check'), runNft) ], nftBox),
			section(_('Connectivity'), null, E('div', {}, [ ...siteRows, ...nodeRows ])),
			section(_('Diagnostics Report'), [
				actionButton(_('Generate'), generateReport),
				copyButton, downloadButton,
				E('em', { 'class': 'diag-gray' }, [ _('Sensitive values (passwords, keys, UUIDs) are redacted.') ]),
				reportStatus
			], area)
		]);
	},

	handleSave: null,
	handleSaveApply: null,
	handleReset: null
});
