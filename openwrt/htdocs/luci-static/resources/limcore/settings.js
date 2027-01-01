/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require baseclass';
'require dom';
'require form';
'require network';
'require poll';
'require rpc';
'require uci';
'require ui';
'require validation';
'require tools.firewall as fwtool';
'require tools.widgets as widgets';
'require limcore';
'require limcore.service-catalog as serviceCatalog';

/* The Routing, DNS and Access policies pages. They are one form: see buildMap(). */

const CONFIG = 'limcore';

const PAGES = {
	routing: {
		title: _('Routing'),
		tabs: [ 'routing', 'ru_rules', 'lists', 'routing_node', 'routing_rule', 'ruleset' ]
	},
	dns: {
		title: _('DNS'),
		tabs: [ 'dns_main', 'dns', 'dns_server', 'dns_rule' ]
	},
	access: {
		title: _('Access policies'),
		tabs: [ 'access' ]
	}
};

const SELECTIVE_MODES = [ 'proxy_banned_ru' ];

/* "Does not contain custom" etc. for depends that combine with another condition:
   LuCI's '!reverse' negates a whole entry, a RegExp tests one field. */
const NO_CUSTOM = /^(?!.*custom)/;
const NO_CUSTOM_NO_RU = /^(?!.*(?:custom|proxy_banned_ru))/;
const NOT_REDIRECT = /^(?!redirect$)/;
const NOT_URLTEST = /^(?!urltest$)/;

const URLTEST_TAG = 'main-urltest-out';
const POOL_TAG = 'main-out';

const EDNS_SUBNET_TEXT = _('Append a <code>edns0-subnet</code> OPT extra record with the specified IP prefix to every query by default.<br/>If value is an IP address instead of prefix, <code>/32</code> or <code>/128</code> will be appended automatically.');

const callActiveNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_active_node',
	params: [ 'tag', 'passive' ],
	expect: { '': {} }
});

const callSelectNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_select_node',
	params: [ 'tag', 'name' ],
	expect: { '': {} }
});

const callGroupTest = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_group_test',
	params: [ 'tag' ],
	expect: { '': {} }
});

const callAclRead = rpc.declare({
	object: 'luci.limcore',
	method: 'acllist_read',
	params: [ 'type' ],
	expect: { '': {} }
});

const callAclWrite = rpc.declare({
	object: 'luci.limcore',
	method: 'acllist_write',
	params: [ 'type', 'content' ],
	expect: { '': {} }
});

/* A failed call reads as an empty reply. */
const ask = (call, ...args) => L.resolveDefault(call(...args), {}).then((reply) => reply || {});

/* ---- Small helpers ---- */

const expecting = (what) => _('Expecting: %s').format(what);

const stored = (section, option) => uci.get(CONFIG, section, option);

const storedMode = () => stored('config', 'routing_mode');

const labelOf = (section) => section.label || section['.name'];

const enabledSections = (type) => uci.sections(CONFIG, type).filter((s) => s.enabled === '1');

const toList = (value) => value == null ? [] : (Array.isArray(value) ? value : [ value ]);

function parseUrl(text) {
	try {
		return new URL(text);
	}
	catch (err) {
		return null;
	}
}

/* Applies one of LuCI's datatypes (validation.types) to a value outside a form field. */
function accepts(type, value, ...args) {
	const context = {
		factory: validation,
		value: String(value),
		assert: (condition) => !!condition,
		apply(name, other, params) {
			const check = typeof name == 'function' ? name : validation.types[name];

			if (typeof check != 'function')
				return false;

			if (other != null)
				this.value = other;

			return check.apply(this, params || []);
		}
	};

	return context.apply(type, null, args) === true;
}

/* The value an option has in the open form, else the stored one. */
function configFormValue(map, option) {
	const found = map.lookupOption(option, 'config', CONFIG);
	const value = found ? found[0].formvalue(found[1]) : null;

	return value != null ? value : stored('config', option);
}

function rowFormValue(section, sid, option) {
	const other = section.getOption(option);
	const value = other ? other.formvalue(sid) : null;

	return value != null ? value : stored(sid, option);
}

/* ---- Choice lists ---- */

function nodeLabel(node) {
	if (node.label)
		return node.label;

	const direct = node.type == 'direct';
	let address = (direct ? node.override_address : node.address) || '';
	const port = (direct ? node.override_port : node.port) || '';

	if (address.includes(':'))
		address = '[' + address + ']';

	return address + ':' + port;
}

/* The last delays the node checks measured (limcore.loadNodeDelays), shown after the names. */
let nodeDelays = {};

/* Servers inside a provider's auto-select group (member_of) are not offered. In the order of
 * the overview's groups; `plain` leaves out the delays, `grouped` puts the group's name in
 * front (for the multi-choice lists, which cannot show group headings). */
function nodeChoices(how) {
	const out = [];
	for (const g of limcore.nodeGroups())
		for (const sid of g.nodes) {
			const label = nodeLabel(uci.get(CONFIG, sid) || {});
			if (how === 'plain') out.push([ sid, label ]);
			else out.push([ sid, (how === 'grouped' ? g.title + ' › ' : '') + label + limcore.delaySuffix(nodeDelays, sid) ]);
		}
	return out;
}

/* A node dropdown shows the nodes under their groups' headings. */
function groupNodes(option) {
	const render = option.renderWidget;
	option.renderWidget = function(...args) {
		return limcore.groupNodeSelect(render.apply(this, args));
	};
}

const dnsServerChoices = () => enabledSections('dns_server').map((s) => [ s['.name'], labelOf(s) ]);

const routingNodeChoices = () => enabledSections('routing_node').map((s) => [ s['.name'], labelOf(s) ]);

function resolverChoices(prefix) {
	const mode = storedMode();
	const list = prefix ? [ prefix ] : [];

	list.push([ 'default-dns', _('Default DNS (issued by WAN)') ], [ 'system-dns', _('System DNS') ]);

	if (mode == 'proxy_banned_ru')
		list.push([ 'russia-dns', _('Russia DNS server') ], [ 'secure-dns', _('Secure DNS server') ]);

	return list.concat(dnsServerChoices());
}

function setChoices(option, entries) {
	option.keylist = [];
	option.vallist = [];

	for (const [ key, label ] of entries)
		option.value(key, label);
}

/* Lists that follow the stored config are filled again each time the option loads.
   Overrides use `this`: LuCI copies options into the edit dialog. */
function rebuildOnLoad(option, entries) {
	const load = option.load;

	option.load = function(sid) {
		setChoices(this, entries.call(this, sid));
		return load.call(this, sid);
	};
}

/* A row may not pick itself. Filtered at render time, as one option serves all rows of a grid. */
function withoutOwnSection(option) {
	const render = option.renderWidget;

	option.renderWidget = function(sid, ...rest) {
		const keys = this.keylist || [], labels = this.vallist || [];
		const at = keys.indexOf(sid);

		if (at < 0)
			return render.call(this, sid, ...rest);

		this.keylist = keys.filter((key, i) => i != at);
		this.vallist = labels.filter((label, i) => i != at);

		try {
			return render.call(this, sid, ...rest);
		}
		finally {
			this.keylist = keys;
			this.vallist = labels;
		}
	};
}

function addStrategies(option) {
	for (const key in limcore.dns_strategy)
		option.value(key, limcore.dns_strategy[key]);
}

function dependsSelective(option, extra) {
	// Keep hidden options when LuCI saves another routing mode.
	option.retain = true;
	for (const mode of SELECTIVE_MODES)
		option.depends(Object.assign({ routing_mode: mode }, extra));
}

/* Russia is the only country preset (China and Iran went in 2.5.3: nobody among LimCore's users needed them). */
function defaultRoutingMode() {
	return 'proxy_banned_ru';
}

/* ---- Checks ---- */

const SCHEME = /^[A-Za-z][A-Za-z0-9+.-]*:\/\//;

/* Check A of the DNS tab: wan, a host or an address, optionally with a scheme. */
function checkResolver(value, allowV6) {
	if (value == 'wan')
		return true;

	if (!value)
		return expecting(_('non-empty value'));

	const url = parseUrl(value.replace(SCHEME, 'http://'));

	if (url) {
		const host = url.hostname;
		const inner = /^\[(.+)\]$/.exec(host);

		if (accepts('hostname', host) || accepts('ip4addr', host) || (allowV6 && inner && accepts('ip6addr', inner[1])))
			return true;
	}
	else if ((allowV6 && accepts('ipaddr', value)) || accepts('ip4addr', value)) {
		return true;
	}

	return expecting(_('valid DNS server address'));
}

const PLAIN_SCHEMES = [ 'https', 'tls', 'quic', 'h3', 'udp', 'tcp' ];

/* Check B: the Russia resolver. */
function checkRussiaResolver(value) {
	if (!value || value == 'wan')
		return true;

	const scheme = /^([^:/]+):\/\/(.*)$/.exec(value);
	const valid = (scheme && PLAIN_SCHEMES.includes(scheme[1]))
		? scheme[2].split('/')[0] != ''
		: accepts('ipaddr', value, true);

	return valid ? true : expecting(_('valid DNS server address'));
}

/* Check C: the secure resolver. */
function checkSecureResolver(value) {
	if (!value)
		return true;

	const url = parseUrl(value.replace(SCHEME, 'http://'));
	const host = url ? url.hostname : '';
	const inner = (/^\[(.+)\]$/.exec(host) || [ null, host ])[1];

	if (url && (accepts('hostname', host) || accepts('ipaddr', inner)))
		return true;

	return expecting(_('valid DNS server address'));
}

function checkRoutingPorts(value) {
	if (!value || value == 'common' || value == 'common_media')
		return true;

	const seen = [];

	for (const item of value.split(',')) {
		if (!accepts('port', item) && !accepts('portrange', item))
			return expecting(_('valid port value'));

		if (seen.includes(item))
			return _('Port %s alrealy exists!').format(item);

		seen.push(item);
	}

	return true;
}

function checkUrl(value) {
	const url = parseUrl(value);

	return (url && url.host) ? true : expecting(_('valid URL'));
}

/* ---- 4.1: live URLTest controls ---- */

function liveControls(nodes) {
	const names = new Map(nodes);
	const view = { text: null, row: null, select: null, message: null, output: null, shown: null, pending: false };

	const nameOf = (tag) => {
		if (tag == URLTEST_TAG)
			return _('Automatic (URLTest picks)');

		const own = /^cfg-(.+)-out$/.exec(tag || '');

		return (own && names.has(own[1])) ? names.get(own[1]) : tag;
	};

	const say = (node, text, color) => {
		dom.content(node, text);
		node.style.color = color || '';
	};

	function showActive(reply) {
		if (!view.text)
			return;

		if (reply.node && !reply.error) {
			let text = nameOf(reply.node);
			const band = limcore.delayBand(reply.delay);

			if (reply.type)
				text += ' (' + reply.type + ')';

			if (band == 'dead')
				text += ' — ' + _('No answer');
			else if (band != 'none')
				text += ' — ' + reply.delay + ' ms';

			say(view.text, limcore.renderNodeLabel(text), limcore.delayColor(reply.delay));
		}
		else {
			say(view.text, _('No active node'), 'gray');
		}

		const options = Array.isArray(reply.options) ? reply.options : [];

		if (!reply.selector || !options.length) {
			view.row.style.display = 'none';
			return;
		}

		view.row.style.display = '';

		if (!view.shown || view.shown.join('\n') != options.join('\n')) {
			dom.content(view.select, options.map((tag) => E('option', { 'value': tag }, [ nameOf(tag) ])));
			view.shown = options.slice();
		}

		if (!view.pending && document.activeElement !== view.select &&
		    reply.selected && view.select.value != reply.selected)
			view.select.value = reply.selected;
	}

	function choose(name) {
		view.pending = true;
		say(view.message, _('Switching…'));

		return ask(callSelectNode, POOL_TAG, name).then((reply) => {
			if (reply.result === true)
				say(view.message, name == URLTEST_TAG ? _('The pool chooses again.') : _('Traffic is held on this node.'));
			else
				say(view.message, reply.error || _('Could not switch'), 'var(--lc-negative)');
		}).finally(() => {
			view.pending = false;
		});
	}

	function showTest(reply) {
		if (reply.result !== true)
			return say(view.output, reply.error || _('Test failed'), 'var(--lc-negative)');

		const results = Array.isArray(reply.results) ? reply.results : [];

		if (!results.length)
			return say(view.output, _('The running configuration has no pool — save and apply the settings, then test again.'), 'var(--lc-warning)');

		say(view.output, E('table', { 'class': 'table' }, results.map((item) => {
			const label = limcore.renderNodeLabel((item.section && stored(item.section, 'label')) || item.outbound);
			const delay = item.delay == null || limcore.delayBand(item.delay) === 'dead'
				? E('span', { 'style': 'color:var(--lc-negative)' }, [ _('No answer') ])
				: E('span', { 'style': 'color:' + limcore.delayColor(item.delay) }, [ item.delay + ' ms' ]);

			return E('tr', { 'class': 'tr' }, [
				E('td', { 'class': 'td' }, [ item.selected ? E('strong', {}, [ label ]) : label ]),
				E('td', { 'class': 'td' }, [ delay ]),
				E('td', { 'class': 'td' }, [ item.selected ? _('in use') : '' ])
			]);
		})));
	}

	return {
		nameOf,

		renderActive() {
			view.text = E('div', { 'style': 'color:gray' }, [ '…' ]);
			view.select = E('select', { 'class': 'cbi-input-select', 'change': (ev) => choose(ev.target.value) });
			view.message = E('span', { 'style': 'margin-left:.5em' });
			view.row = E('div', { 'style': 'display:none;margin-top:.4em' }, [ view.select, view.message ]);
			view.shown = null;

			return E('div', {}, [ view.text, view.row ]);
		},

		renderRecheck() {
			view.output = E('div', { 'style': 'margin-top:.4em' });

			return E('div', {}, [
				E('button', {
					'class': 'btn cbi-button cbi-button-action',
					'click': ui.createHandlerFn(this, 'retest')
				}, [ _('Test now') ]),
				view.output
			]);
		},

		/* Always by main-out: without a tag the API may follow GLOBAL to the pool, where no pin lives. */
		refresh: () => ask(callActiveNode, POOL_TAG, true).then(showActive),

		retest() {
			say(view.output, _('Testing…'));
			return ask(callGroupTest, POOL_TAG).then(showTest);
		},

		choose,
		view
	};
}

/* ---- Tab routing ---- */

/* Native selects show only one line. Keep the actual select as LuCI's first
 * child and hit target, but size it to its wrapping caption. Themes that
 * supply their own .outline-select already render a caption. */
const RuleChoice = form.ListValue.extend({
	__name__: 'CBI.ListValue',
	renderWidget(...args) {
		const frame = form.ListValue.prototype.renderWidget.apply(this, args);
		const select = frame.querySelector('select');
		if (!select) return frame;
		const caption = E('span', { 'class': 'lc-choice-text', 'aria-hidden': 'true' });
		const sync = () => {
			caption.textContent = select.selectedOptions[0]?.text || '';
			const themed = frame.querySelector('.outline-select-value');
			if (themed) themed.textContent = caption.textContent;
		};
		select.setAttribute('aria-label', this.title);
		select.addEventListener('change', sync);
		// LuCI also restores other rows' drafts after a modal save, without a change event.
		const widget = dom.findClassInstance(frame);
		const setValue = widget.setValue;
		widget.setValue = function(value) {
			setValue.call(this, value);
			sync();
		};
		frame.classList.add('lc-rule-choice');
		frame.appendChild(caption);
		sync();
		return frame;
	}
});

function buildRoutingTab(s, features, live) {
	const nodes = nodeChoices();
	const nodeList = nodeChoices('grouped');
	const pool = { main_node: 'urltest' };
	let o;

	o = s.taboption('routing', form.HiddenValue, 'main_node', _('Main node'));
	o.default = 'nil';
	o.rmempty = false;
	o.depends({ routing_mode: 'custom', '!reverse': true, '!contains': true });
	/* Chosen on the overview page; here only so that the depends on it resolve. */
	o.render = function(...args) {
		return form.HiddenValue.prototype.render.apply(this, args).then((node) => {
			node.style.display = 'none';
			return node;
		});
	};

	o = s.taboption('routing', form.DummyValue, '_active_urltest_node', _('Active URLTest node'),
		_('Automatic: the pool picks by latency itself.<br>Choose a node to hold traffic on it — useful when the fastest node by ping is not the best one to use.<br>Applies at once, without a restart, and survives one.'));
	o.depends(pool);
	o.renderWidget = () => live.renderActive();

	o = s.taboption('routing', form.Flag, 'pin_auto_return', _('Return to automatic by itself'),
		_('Watches the node picked by hand and hands the choice back to URLTest when it stops answering or falls too far behind the best node in the pool.<br>Without this a hand-picked node stays, whatever happens to it.'));
	o.default = '0';
	o.rmempty = false;
	o.depends(pool);

	o = s.taboption('routing', form.Value, 'pin_auto_return_margin', _('Return threshold'),
		_('How far (ms) the pinned node may fall behind the best node in the pool before the choice goes back to URLTest. Checked on the test interval below.<br>A node that stops answering is always given back; 0 means only that counts and any latency is tolerated.'));
	o.value('0', _('0 — only when the node stops answering'));
	o.value('100', _('100 ms — react early'));
	o.value('150', _('150 ms — balanced'));
	o.value('250', _('250 ms — tolerate a slow node'));
	o.default = '150';
	o.datatype = 'uinteger';
	o.rmempty = false;
	o.depends({ main_node: 'urltest', pin_auto_return: '1' });

	o = s.taboption('routing', form.DummyValue, '_urltest_recheck', _('Re-test the pool'),
		_('Measures every node in the pool one after another and lets URLTest pick again on the fresh numbers.'));
	o.depends(pool);
	o.renderWidget = () => live.renderRecheck();

	o = s.taboption('routing', limcore.CBIStaticList, 'main_urltest_nodes', _('URLTest nodes'),
		_('Automatic selection compares latency, not download speed. Select the nodes to test.'));
	setChoices(o, nodeList);
	o.rmempty = false;
	o.depends(pool);

	o = s.taboption('routing', form.Value, 'main_urltest_interval', _('Test interval'),
		_('How often each node is tested (seconds). Lower = faster failover, higher = less overhead.'));
	o.placeholder = '180';
	o.datatype = 'uinteger';
	o.depends(pool);

	o = s.taboption('routing', form.Value, 'main_urltest_tolerance', _('Test tolerance'),
		_('How much faster (ms) a node must be before traffic moves to it.<br>It is a head start for the node in use: at 150 ms a 90 ms node does not take over from a 200 ms one.<br>Empty — switch on any improvement. Raise it only if the pool flaps between equally good nodes.'));
	o.placeholder = '1';
	o.datatype = 'uinteger';
	o.depends(pool);

	o = s.taboption('routing', RuleChoice, 'main_udp_node', _('Main UDP node'));
	setChoices(o, [ [ 'nil', _('Disable') ], [ 'same', _('Same as main node') ], [ 'urltest', _('URLTest') ] ].concat(nodes));
	groupNodes(o);
	o.default = 'nil';
	o.rmempty = false;
	o.depends({ routing_mode: NO_CUSTOM_NO_RU, proxy_mode: NOT_REDIRECT });

	o = s.taboption('routing', limcore.CBIStaticList, 'main_udp_urltest_nodes', _('URLTest nodes'), _('List of nodes to test.'));
	setChoices(o, nodeList);
	o.rmempty = false;
	o.depends('main_udp_node', 'urltest');

	o = s.taboption('routing', form.Value, 'main_udp_urltest_interval', _('Test interval'), _('The test interval in seconds.'));
	o.placeholder = '180';
	o.datatype = 'uinteger';
	o.depends('main_udp_node', 'urltest');

	o = s.taboption('routing', form.Value, 'main_udp_urltest_tolerance', _('Test tolerance'), _('The test tolerance in milliseconds.'));
	o.placeholder = '150';
	o.datatype = 'uinteger';
	o.depends('main_udp_node', 'urltest');

	o = s.taboption('routing', form.Flag, 'no_proxy_torrents', _('Do not proxify torrents'),
		_('Torrent websites follow normal routing rules. Detected BitTorrent, common peer ports and known tracker connections go direct. Peers and trackers see your ISP address. Intercepted DHT packets are dropped. Encrypted peers on random ports may be missed.'));
	o.default = '1';
	o.rmempty = false;
	o.retain = true;
	o.depends({ routing_mode: NO_CUSTOM });

	o = s.taboption('routing', form.Flag, 'show_advanced_rules', _('Advanced custom rules'),
		_('Show Routing Nodes and Routing Rules tabs for additional custom rules.'));
	o.default = '0';
	o.rmempty = false;
	dependsSelective(o);

	o = s.taboption('routing', RuleChoice, 'routing_mode', _('Routing mode'),
		_('Russia: everything goes Direct except the services on the Proxy Rules tab. Without a rule nothing goes through the proxy.') + '<br>' +
		_('Only traffic to the addresses of the enabled rules goes into the VPN, on any port: their sites get addresses from 198.18.0.0/15 (FakeIP) in the DNS answers, their IP lists go into the firewall. Everything else, games and calls among it, never reaches the VPN. Devices have to ask the router for names: their DNS queries are redirected to it.'));
	o.value('proxy_banned_ru', _('Russia (Proxy Banned)'));
	o.value('global', _('Global'));
	o.value('custom', _('Custom routing'));
	o.value('custom_json', _('Custom JSON'));
	o.default = defaultRoutingMode();
	o.rmempty = false;
	/* Lists built from the stored mode are rebuilt when the map loads again. */
	o.onchange = function(ev, sid, value) {
		if (value == 'custom' || value == 'custom_json')
			return this.map.save(null, true);
	};
	o.write = function(sid, value) {
		const written = form.ListValue.prototype.write.call(this, sid, value);

		if (value != 'proxy_banned_ru' || uci.sections(CONFIG, 'proxy_ru_rule').length)
			return written;

		/* The Russia mode proxies nothing without a rule. The rule is added once the form has
		   been parsed: the Proxy Rules grid is parsed after this option, and it would strip a
		   section it has no rendered row for. */
		return Promise.resolve(written).then(() => {
			const rule = uci.add(CONFIG, 'proxy_ru_rule');

			uci.set(CONFIG, rule, 'enabled', '1');
			uci.set(CONFIG, rule, 'source', 'russia-inside');
			uci.set(CONFIG, rule, 'node', 'main-out');
		});
	};

	o = s.taboption('routing', form.Flag, 'rules_wide_ips', _('Wide IP lists'),
		_('Some IP lists cover other people\'s services as well: the addresses of Re:filter, AWS, Cloudflare, CloudFront, DigitalOcean, Hetzner, OVH. By default they stay out of the VPN as addresses: their services work by name (through FakeIP), and a program that connects to a bare address of such a network goes direct. Turn this on to send these whole networks through the proxy too (web ports 80 and 443 only, so torrent peers there stay direct).'));
	o.default = '0';
	o.rmempty = false;
	dependsSelective(o);

	o = s.taboption('routing', form.Flag, 'block_doh', _('Block public DoH resolvers'),
		_('Rejects devices\' DNS over HTTPS and over TLS (ports 443 and 853) to well-known public resolvers (Cloudflare, Google, Quad9, AdGuard, OpenDNS, Yandex, NextDNS, Control D), so that browsers fall back to the router\'s DNS. Without it a device with its own DNS over HTTPS gets real addresses and goes direct.'));
	o.default = '1';
	o.rmempty = false;
	dependsSelective(o);

	o = s.taboption('routing', form.Value, 'routing_port', _('Routing ports'),
		_('Specify target ports to be proxied. Multiple ports must be separated by commas.'));
	o.value('', _('All ports'));
	o.value('common', _('Common ports only (bypass P2P traffic)'));
	o.value('common_media', _('Common ports + media on Cloudflare (2053, 2083, 2087, 2096)'));
	o.validate = (sid, value) => sid ? checkRoutingPorts(value) : true;
	o.depends({ routing_mode: 'global' });
	o.depends({ routing_mode: 'custom' });

	o = s.taboption('routing', RuleChoice, 'proxy_mode', _('Proxy mode'));
	// LuCI otherwise selects the first option when the stored value is missing.
	const savedProxy = stored('config', 'proxy_mode') || 'redirect_tproxy';
	const tproxy = features.lc_has_tproxy, tun = features.lc_has_tun;
	const checked = typeof tproxy === 'boolean' && typeof tun === 'boolean';
	const proxyChoice = (key, label, available) => {
		if (key === savedProxy || (checked && available))
			o.value(key, label);
	};
	proxyChoice('redirect', _('Redirect TCP'), true);
	proxyChoice('redirect_tproxy', _('Redirect TCP + TProxy UDP'), tproxy);
	proxyChoice('redirect_tun', _('Redirect TCP + Tun UDP'), tun);
	proxyChoice('tun', _('Tun TCP/UDP'), tun);
	if (!checked) {
		o.readonly = true;
		o.description = _('LimCore RPC did not report kernel modules. The saved mode is shown. Reload the page to retry.');
	}
	else {
		const hints = [];
		if (!tproxy)
			hints.push(_('TProxy UDP requires kmod-nft-tproxy. LimCore could not detect it.'));
		if (!tun)
			hints.push(_('Only TUN modes require kmod-tun. LimCore could not detect it.'));
		o.description = hints.join(' ');
	}
	o.default = savedProxy;
	o.rmempty = false;
	o.depends({ routing_mode: 'custom_json', '!reverse': true });

	o = s.taboption('routing', form.Flag, 'ipv6_support', _('IPv6 support'));
	o.default = storedMode() == 'proxy_banned_ru' ? '0' : '1';
	o.rmempty = false;
	o.depends({ routing_mode: 'custom_json', '!reverse': true });

	o = s.taboption('routing', form.SectionValue, '_routing', form.NamedSection, 'routing', 'limcore');
	o.depends('routing_mode', 'custom');
	buildCustomRouting(o.subsection, features);
}

/* 4.2: section routing, custom mode. */
function buildCustomRouting(ss, features) {
	const stackTexts = {
		mixed: _('Mixed <code>system</code> TCP stack and <code>gVisor</code> UDP stack.'),
		gvisor: _('Based on google/gvisor.'),
		system: _('Less compatibility and sometimes better performance.')
	};
	let o;

	o = ss.option(form.ListValue, 'tcpip_stack', _('TCP/IP stack'), _('TCP/IP stack.'));
	if (features.with_gvisor) {
		o.value('mixed', _('Mixed'));
		o.value('gvisor', _('gVisor'));
	}
	o.value('system', _('System'));
	o.default = 'system';
	o.rmempty = false;
	o.depends('limcore.config.proxy_mode', 'redirect_tun');
	o.depends('limcore.config.proxy_mode', 'tun');
	o.onchange = function(ev, sid, value) {
		const field = ev && ev.target && ev.target.closest ? ev.target.closest('.cbi-value') : null;
		const text = field ? field.querySelector('.cbi-value-description') : null;

		if (text)
			text.innerHTML = stackTexts[value] || '';
	};

	o = ss.option(form.Flag, 'endpoint_independent_nat', _('Enable endpoint-independent NAT'),
		_('Performance may degrade slightly, so it is not recommended to enable on when it is not needed.'));
	o.default = '1';
	o.rmempty = false;
	o.depends('tcpip_stack', 'mixed');
	o.depends('tcpip_stack', 'gvisor');

	o = ss.option(form.Value, 'udp_timeout', _('UDP NAT expiration time'), _('In seconds.'));
	o.placeholder = '300';
	o.datatype = 'uinteger';
	o.depends('limcore.config.proxy_mode', 'redirect_tproxy');
	o.depends('limcore.config.proxy_mode', 'redirect_tun');
	o.depends('limcore.config.proxy_mode', 'tun');

	o = ss.option(form.ListValue, 'domain_strategy', _('Domain strategy'),
		_('If set, the requested domain name will be resolved to IP before routing.'));
	addStrategies(o);

	o = ss.option(RuleChoice, 'default_outbound', _('Default outbound'),
		_('Default outbound for connections not matched by any routing rules.'));
	rebuildOnLoad(o, () => [
		[ 'nil', _('Disable (the service)') ],
		[ 'direct-out', _('Direct') ],
		[ 'block-out', _('Block') ]
	].concat(routingNodeChoices()));
	o.default = 'nil';
	o.rmempty = false;

	o = ss.option(RuleChoice, 'default_outbound_dns', _('Default outbound DNS'),
		_('Default DNS server for resolving domain name in the server address.'));
	rebuildOnLoad(o, () => resolverChoices());
	o.default = 'default-dns';
	o.rmempty = false;
}

/* ---- Tab dns_main ---- */

function buildResolversTab(s) {
	const wan = [ 'wan', _('WAN DNS (read from interface)') ];
	let o;

	o = s.taboption('dns_main', form.Flag, 'dns_through_vpn', _('DNS through VPN'),
		_('Routes DNS and backup resolvers through VPN nodes. VPN server addresses use separate encrypted DoH bootstrap. Disable to use the original DNS routing.'));
	o.default = '0';
	o.rmempty = false;

	o = s.taboption('dns_main', form.Value, 'dns_server', _('DNS server'),
		_('Support UDP, TCP, DoH, DoQ, DoT. TCP protocol will be used if not specified.'));
	setChoices(o, [
		wan,
		[ '1.1.1.1', _('CloudFlare Public DNS (1.1.1.1)') ],
		[ '208.67.222.222', _('Cisco Public DNS (208.67.222.222)') ],
		[ '8.8.8.8', _('Google Public DNS (8.8.8.8)') ],
		[ '77.88.8.8', _('Yandex DNS (77.88.8.8)') ]
	]);
	o.default = '8.8.8.8';
	o.rmempty = false;
	o.validate = function(sid, value) {
		return sid ? checkResolver(value, configFormValue(this.map, 'ipv6_support') == '1') : true;
	};
	o.depends('routing_mode', 'global');

	o = s.taboption('dns_main', form.Value, 'russia_dns_server', _('Russia DNS server'),
		_('Resolves the domains that go direct, without the proxy.<br><b>Comss</b> (unblocking DNS) also makes services that refuse Russian addresses work — on every device, without the tunnel.<br><b>WAN DNS</b> uses the resolver the ISP gave the router: closest, fastest and right about domestic CDNs, but the ISP sees every direct name.<br>An encrypted address can be typed in too (https:// for DoH, tls:// for DoT).<br>Whichever server you pick sees every direct lookup on your network.'));
	setChoices(o, [
		[ 'wan', _('WAN DNS — the ISP resolver, read from the interface') ],
		[ '77.88.8.8', _('Yandex DNS (77.88.8.8)') ],
		[ '193.58.251.251', _('SkyDNS (193.58.251.251)') ],
		[ 'https://dns.comss.one/dns-query', _('Comss.one (DoH)') ],
		[ '1.1.1.1', _('Cloudflare DNS UDP (1.1.1.1)') ],
		[ '8.8.8.8', _('Google DNS UDP (8.8.8.8)') ]
	]);
	o.default = '77.88.8.8';
	o.rmempty = false;
	o.validate = (sid, value) => sid ? checkRussiaResolver(value) : true;
	dependsSelective(o);

	o = s.taboption('dns_main', form.Value, 'secure_dns_server', _('Secure DNS server'),
		_('Resolves blocked domains via proxy — your ISP cannot see which sites you look up. Uses encrypted DNS (DoH/DoT = DNS over HTTPS/TLS).'));
	setChoices(o, [
		[ 'https://cloudflare-dns.com/dns-query', _('Cloudflare DoH') ],
		[ 'https://dns.quad9.net/dns-query', _('Quad9 DoH') ],
		[ 'https://dns.adguard-dns.com/dns-query', _('AdGuard DoH') ],
		[ 'https://dns.google/dns-query', _('Google DoH') ],
		[ 'tls://cloudflare-dns.com', _('Cloudflare DoT') ],
		[ 'tls://dns.quad9.net', _('Quad9 DoT') ],
		[ 'tls://dns.google', _('Google DoT') ]
	]);
	o.default = 'https://cloudflare-dns.com/dns-query';
	o.rmempty = false;
	o.validate = (sid, value) => sid ? checkSecureResolver(value) : true;
	dependsSelective(o);
}

/* ---- Tab ru_rules ---- */

const RUSSIA_SOURCES = [
	[ 'refilter', _('Re-filter (Russia blocklist: 60000+ banned domains + 25000+ IPs)') ],
	[ 'russia-inside', _('itdoginfo/allow-domains - Russia Inside (1000+ entries)') ]
];

const SERVICE_SOURCES = [
	[ 'youtube', _('YouTube') ],
	[ 'twitter', _('Twitter/X') ],
	[ 'tiktok', _('TikTok') ],
	[ 'telegram', _('Telegram') ],
	[ 'spotify', _('Spotify') ],
	[ 'roblox', _('Roblox') ],
	[ 'porn', _('Adult content') ],
	[ 'ovh', _('OVH (France cloud hosting)') ],
	[ 'news', _('International news sites') ],
	[ 'meta', _('Meta (Facebook, Instagram)') ],
	[ 'hodca', _('HODCA') ],
	[ 'hetzner', _('Hetzner (Germany cloud hosting)') ],
	[ 'hdrezka', _('HDRezka') ],
	[ 'google_ai', _('Google AI services') ],
	[ 'google_play', _('Google Play') ],
	[ 'geoblock', _('GeoBlock services') ],
	[ 'anime', _('Anime streaming') ],
	[ 'ai', _('AI services (ChatGPT, Claude)') ],
	[ 'cloudflare', _('Cloudflare CDN') ],
	[ 'cloudfront', _('CloudFront CDN') ],
	[ 'discord', _('Discord') ],
	[ 'digitalocean', _('DigitalOcean cloud hosting') ],
	[ 'epicgames', _('Epic Games (launcher, store, EOS)') ],
	[ 'steam', _('Steam (store, community, sign-in; game downloads stay direct)') ],
	[ 'anydesk', _('AnyDesk (relay network)') ],
	[ 'github', _('GitHub (site, git, releases)') ],
	[ 'aws', _('AWS (game servers on Amazon: EC2, GameLift)') ]
];

function proxyRulesDescription() {
	return _('Default route is Direct. Added rules are proxied, with automatic priority:<br>1. Smaller lists (YouTube, Discord etc.)<br>2. <b>Russia Inside</b> (1000+ domains, itdoginfo) — the in-Russia must-have set (YouTube, Discord, Telegram, Meta…) routed through the proxy<br>3. <b>Re-filter</b> (60000+ domains + 25000+ IPs) — community blocklist of domains and IPs banned in Russia (Roskomnadzor)');
}

function prepareRuleGrid(grid) {
	grid.addremove = true;
	grid.sortable = true;
	grid.nodescriptions = true;
	limcore.preserveModalEdits(grid);
	grid.renderSectionPlaceholder = () => E('em', {}, _('No entries yet'));
	grid.renderContents = function(...args) {
		const root = form.GridSection.prototype.renderContents.apply(this, args);
		root.classList.add('lc-rules');
		// Keep the original handlers and disabled state, including LuCI's drag handle.
		for (const [selector, label, path] of [
			['.drag-handle', _('Drag to reorder'), 'M5 7h14M5 12h14M5 17h14'],
			['.cbi-button-edit', _('Edit'), 'M14 5l5 5M4 20l5-1L21 7l-4-4L5 15z'],
			['.cbi-button-remove', _('Delete'), 'M3 6h18M9 6V3h6v3m-10 0 1 15h12l1-15m-9 4v7m4-7v7']
		]) {
			for (const button of root.querySelectorAll('.cbi-section-actions ' + selector)) {
				button.title = label;
				button.setAttribute('aria-label', label);
				button.innerHTML = '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" ' +
					'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="' + path + '"/></svg>';
			}
		}
		for (const check of root.querySelectorAll('[data-name="enabled"] input[type=checkbox]'))
			check.setAttribute('aria-label', _('Enable'));
		return root;
	};
}

function buildProxyRulesTab(s) {
	const dev = uci.get(CONFIG, 'config', 'update_channel') === 'dev';
	const nodes = nodeChoices();
	const nodeList = nodeChoices('grouped');
	let o;

	o = s.taboption('ru_rules', form.SectionValue, '_ru_rules', form.GridSection, 'proxy_ru_rule');
	dependsSelective(o);

	const ss = o.subsection;
	prepareRuleGrid(ss);
	ss.anonymous = true;
	ss.description = dev
		? _('Each service can use its own VPN node. An individual AI rule overrides its previous group, even when disabled.<br>Priority goes to AI, then other services, categories and hosting, Russia Inside, and finally Re:filter. Within each group, the first match wins. Other traffic goes direct.')
		: proxyRulesDescription();
	ss.addbtntitle = _('New rule');
	ss.modaltitle = function(sid) {
		const source = stored(sid, 'source');
		const field = this.getOption('source');
		const at = (source && field && field.keylist) ? field.keylist.indexOf(source) : -1;

		return at >= 0 ? _('Rule: %s').format(field.vallist[at]) : _('New rule');
	};

	o = ss.option(form.Flag, 'enabled', _('Enable'));
	o.default = '1';
	o.rmempty = false;
	o.editable = true;

	o = ss.option(RuleChoice, 'source', _('Source'));
	/* The grid can appear before the new mode is saved. Include all sources
	   even when loaded in global mode and keep new rows empty. */
	const choices = dev ? Object.entries({ ...serviceCatalog.names, ...serviceCatalog.previous })
		: RUSSIA_SOURCES.concat(SERVICE_SOURCES);
	setChoices(o, [ [ '', _('— not selected —') ], ...choices ]);
	// A modal has its own map with just one row. Read edits in the original grid too.
	const sourceField = o;
	const selectedSources = () => uci.sections(CONFIG, 'proxy_ru_rule').map((rule, index) => ({
		sid: rule['.name'], number: index + 1,
		source: sourceField.formvalue(rule['.name']) ?? rule.source
	}));
	if (dev) {
		const render = o.renderWidget;
		o.renderWidget = function(...args) {
			return serviceCatalog.arrange(render.apply(this, args), args[0], selectedSources);
		};
	}
	o.rmempty = false;
	o.editable = true;
	o.validate = function(sid, value) {
		if (!sid)
			return true;

		if (!value)
			return _('Pick a service for this rule, or delete the rule');

		/* Against the other rows as they are in the form: two new rows can clash too. */
		const clash = selectedSources().some(other => other.sid !== sid && other.source === value);

		return clash ? _('Duplicate source — only the first rule will take effect') : true;
	};

	o = ss.option(RuleChoice, 'node', _('Node'));
	setChoices(o, [ [ 'main-out', _('Same as main node') ], [ 'urltest', _('Separate URLTest') ] ].concat(nodes));
	groupNodes(o);
	o.rmempty = false;
	o.editable = true;

	o = ss.option(limcore.CBIStaticList, 'urltest_nodes', _('URLTest nodes'), _('List of nodes to test.'));
	setChoices(o, nodeList);
	o.rmempty = false;
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_interval', _('Test interval'), _('The test interval in seconds.'));
	o.placeholder = '180';
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_tolerance', _('Test tolerance'), _('The test tolerance in milliseconds.'));
	o.placeholder = '150';
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('node', 'urltest');
}

/* ---- Grids of the custom mode ---- */

function addGrid(s, tab, type, title, addTitle) {
	const o = s.taboption(tab, form.SectionValue, '_' + tab, form.GridSection, type);
	const ss = o.subsection;

	prepareRuleGrid(ss);
	ss.rowcolors = true;
	ss.sectiontitle = (sid) => limcore.loadDefaultLabel(CONFIG, sid);
	ss.modaltitle = (sid) => limcore.loadModalTitle(title, addTitle, CONFIG, sid);
	ss.renderSectionAdd = (extraClass) => limcore.renderSectionAdd(ss, extraClass);
	ss.addbtntitle = addTitle;

	return o;
}

function addLabelAndEnable(ss, type, tab) {
	let o = tab ? ss.taboption(tab, form.Value, 'label', _('Label')) : ss.option(form.Value, 'label', _('Label'));
	o.load = (sid) => limcore.loadDefaultLabel(CONFIG, sid);
	o.validate = (sid, value) => limcore.validateUniqueValue(CONFIG, type, 'label', sid, value);
	o.modalonly = true;

	o = tab ? ss.taboption(tab, form.Flag, 'enabled', _('Enable')) : ss.option(form.Flag, 'enabled', _('Enable'));
	o.default = '1';
	o.rmempty = false;
	o.editable = true;
}

function buildRoutingNodeTab(s) {
	const nodes = nodeChoices();
	const nodeList = nodeChoices('grouped');
	const grid = addGrid(s, 'routing_node', 'routing_node', _('Routing node'), _('Add a routing node'));
	const ss = grid.subsection;
	let o;

	grid.depends('routing_mode', 'custom');
	dependsSelective(grid, { show_advanced_rules: '1' });

	addLabelAndEnable(ss, 'routing_node');

	o = ss.option(RuleChoice, 'node', _('Node'), _('Outbound node'));
	const mode = storedMode();
	setChoices(o, (mode == 'custom' || mode == 'custom_json' ? [] : [ [ 'main-out', _('Same as main node') ] ])
		.concat([ [ 'urltest', _('URLTest') ] ], nodes));
	groupNodes(o);
	o.validate = (sid, value) => limcore.validateUniqueValue(CONFIG, 'routing_node', 'node', sid, value);
	o.editable = true;

	o = ss.option(form.ListValue, 'domain_resolver', _('Domain resolver'),
		_('For resolving domain name in the server address.'));
	rebuildOnLoad(o, () => resolverChoices([ '', _('Default') ]));
	o.modalonly = true;
	o.depends({ node: 'urltest', '!reverse': true });

	o = ss.option(form.ListValue, 'domain_strategy', _('Domain strategy'),
		_('The domain strategy for resolving the domain name in the address.'));
	addStrategies(o);
	o.modalonly = true;
	o.depends({ node: 'urltest', '!reverse': true });

	o = ss.option(widgets.DeviceSelect, 'bind_interface', _('Bind interface'), _('The network interface to bind to.'));
	o.multiple = false;
	o.noaliases = true;
	o.modalonly = true;
	o.depends({ outbound: '', node: NOT_URLTEST });

	o = ss.option(RuleChoice, 'outbound', _('Outbound'),
		_('The tag of the upstream outbound.<br/>Other dial fields will be ignored when enabled.'));
	rebuildOnLoad(o, () => [ [ '', _('Direct') ] ]
		.concat(SELECTIVE_MODES.includes(storedMode()) ? [ [ 'main-out', _('Same as main node') ] ] : [], routingNodeChoices()));
	withoutOwnSection(o);
	o.validate = function(sid, value) {
		if (!sid || !value)
			return true;

		const node = rowFormValue(this.section, sid, 'node');
		/* One step deep only. */
		const loop = uci.sections(CONFIG, 'routing_node').some((other) =>
			other['.name'] != sid && other['.name'] == value &&
			(other.outbound == sid || (other.node == 'urltest' && toList(other.urltest_nodes).includes(node))));

		return loop ? _('Recursive outbound detected!') : true;
	};
	o.editable = true;
	o.depends({ node: 'urltest', '!reverse': true });

	o = ss.option(limcore.CBIStaticList, 'urltest_nodes', _('URLTest nodes'), _('List of nodes to test.'));
	setChoices(o, nodeList);
	o.validate = function(sid) {
		if (!sid)
			return true;

		return toList(this.formvalue(sid)).length ? true : expecting(_('non-empty value'));
	};
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_url', _('Test URL'), _('The URL to test.'));
	o.placeholder = 'https://www.gstatic.com/generate_204';
	o.validate = (sid, value) => (sid && value) ? checkUrl(value) : true;
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_interval', _('Test interval'), _('The test interval in seconds.'));
	o.placeholder = '180';
	o.datatype = 'uinteger';
	o.validate = function(sid, value) {
		if (!sid || !value)
			return true;

		const idle = Number(rowFormValue(this.section, sid, 'urltest_idle_timeout')) || 1800;

		return Number(value) > idle ? _('Test interval must be less or equal than idle timeout.') : true;
	};
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_tolerance', _('Test tolerance'), _('The test tolerance in milliseconds.'));
	o.placeholder = '50';
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Value, 'urltest_idle_timeout', _('Idle timeout'), _('The idle timeout in seconds.'));
	o.placeholder = '1800';
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('node', 'urltest');

	o = ss.option(form.Flag, 'urltest_interrupt_exist_connections', _('Interrupt existing connections'),
		_('Interrupt existing connections when the selected outbound has changed.'));
	o.modalonly = true;
	o.depends('node', 'urltest');
}

const PROTOCOLS = [
	[ 'bittorrent', _('BitTorrent') ], [ 'dns', _('DNS') ], [ 'dtls', _('DTLS') ], [ 'http', _('HTTP') ],
	[ 'quic', _('QUIC') ], [ 'rdp', _('RDP') ], [ 'ssh', _('SSH') ], [ 'stun', _('STUN') ], [ 'tls', _('TLS') ]
];

function addRuleTabs(ss) {
	ss.tab('field_other', _('Other fields'));
	ss.tab('field_host', _('Host/IP fields'));
	ss.tab('field_port', _('Port fields'));
	ss.tab('fields_process', _('Process fields'));
}

function modeText(dns) {
	if (dns)
		return _('The default rule uses the following matching logic:<br/><code>(domain || domain_suffix || domain_keyword || domain_regex)</code> &&<br/><code>(port || port_range)</code> &&<br/><code>(source_ip_cidr || source_ip_is_private)</code> &&<br/><code>(source_port || source_port_range)</code> &&<br/><code>other fields</code>.<br/>Additionally, included rule sets can be considered merged rather than as a single rule sub-item.');

	return _('The default rule uses the following matching logic:<br/><code>(domain || domain_suffix || domain_keyword || domain_regex || ip_cidr || ip_is_private)</code> &&<br/><code>(port || port_range)</code> &&<br/><code>(source_ip_cidr || source_ip_is_private)</code> &&<br/><code>(source_port || source_port_range)</code> &&<br/><code>other fields</code>.<br/>Additionally, included rule sets can be considered merged rather than as a single rule sub-item.');
}

/* The options both rule grids share at the top of "Other fields". */
function addRuleHead(ss, type, dns) {
	let o;

	addLabelAndEnable(ss, type, 'field_other');

	// Rules currently support a single mode. Keep its saved value and expose
	// the matching logic on demand, without a disabled one-item selector.
	o = ss.taboption('field_other', form.HiddenValue, 'mode');
	o.default = 'default';
	o.rmempty = false;
	o.modalonly = true;
	o.renderWidget = function(...args) {
		const value = form.HiddenValue.prototype.renderWidget.apply(this, args);
		return E('div', {}, [ value, E('details', {}, [
			E('summary', {}, _('How rules are matched')), E('div', {}, modeText(dns))
		]) ]);
	};

	o = dns
		? ss.taboption('field_other', form.ListValue, 'ip_version', _('IP version'))
		: ss.taboption('field_other', form.ListValue, 'ip_version', _('IP version'), _('4 or 6. Not limited if empty.'));
	o.value('4', _('IPv4'));
	o.value('6', _('IPv6'));
	o.value('', _('Both'));
	o.modalonly = true;
}

function addProtocol(ss, dns) {
	const o = ss.taboption('field_other', form.MultiValue, 'protocol', _('Protocol'),
		_('Sniffed protocol, see <a target="_blank" href="https://sing-box.sagernet.org/configuration/route/sniff/">Sniff</a> for details.'));

	setChoices(o, PROTOCOLS.filter(([ key ]) => !dns || key != 'dns'));

	return o;
}

function addNetwork(ss) {
	const o = ss.taboption('field_other', form.ListValue, 'network', _('Network'));

	o.value('tcp', _('TCP'));
	o.value('udp', _('UDP'));
	o.value('', _('Both'));
}

/* user, rule_set, the rule-set flags and invert. */
function addRuleSetFields(ss, dns) {
	let o;

	o = ss.taboption('field_other', form.DynamicList, 'user', _('User'), _('Match user name.'));
	o.modalonly = true;

	o = ss.taboption('field_other', limcore.CBIStaticList, 'rule_set', _('Rule set'), _('Match rule set.'));
	rebuildOnLoad(o, () => enabledSections('ruleset').map((r) => [ r['.name'], labelOf(r) ]));
	o.modalonly = true;

	o = ss.taboption('field_other', form.Flag, 'rule_set_ip_cidr_match_source', _('Rule set IP CIDR as source IP'),
		dns ? _('Make IP CIDR in rule sets match the source IP.') : _('Make IP CIDR in rule set used to match the source IP.'));
	o.modalonly = true;

	if (dns) {
		o = ss.taboption('field_other', form.Flag, 'rule_set_ip_cidr_accept_empty', _('Accept empty query response'),
			_('Make IP CIDR in rule-sets accept empty query response.'));
		o.modalonly = true;
	}

	o = ss.taboption('field_other', form.Flag, 'invert', _('Invert'), _('Invert match result.'));
	o.modalonly = true;
}

/* Host/IP, Port and Process fields of both rule grids. */
function addMatchFields(ss, dns) {
	const fields = [
		[ 'field_host', form.DynamicList, 'domain', _('Domain name'), _('Match full domain.'), 'hostname' ],
		[ 'field_host', form.DynamicList, 'domain_suffix', _('Domain suffix'), _('Match domain suffix.') ],
		[ 'field_host', form.DynamicList, 'domain_keyword', _('Domain keyword'), _('Match domain using keyword.') ],
		[ 'field_host', form.DynamicList, 'domain_regex', _('Domain regex'), _('Match domain using regular expression.') ],
		[ 'field_host', form.DynamicList, 'source_ip_cidr', _('Source IP CIDR'), _('Match source IP CIDR.'), 'or(cidr, ipaddr)' ],
		[ 'field_host', form.Flag, 'source_ip_is_private', _('Match private source IP') ],
		[ 'field_host', form.DynamicList, 'ip_cidr', _('IP CIDR'),
			dns ? _('Match IP CIDR with query response. Current rule will be skipped if not match.') : _('Match IP CIDR.'), 'or(cidr, ipaddr)' ],
		[ 'field_host', form.Flag, 'ip_is_private', _('Match private IP'), dns ? _('Match private IP with query response.') : undefined ],
		[ 'field_port', form.DynamicList, 'source_port', _('Source port'), _('Match source port.'), 'port' ],
		[ 'field_port', form.DynamicList, 'source_port_range', _('Source port range'),
			_('Match source port range. Format as START:/:END/START:END.'), limcore.validatePortRange ],
		[ 'field_port', form.DynamicList, 'port', _('Port'), _('Match port.'), 'port' ],
		[ 'field_port', form.DynamicList, 'port_range', _('Port range'),
			_('Match port range. Format as START:/:END/START:END.'), limcore.validatePortRange ],
		[ 'fields_process', form.DynamicList, 'process_name', _('Process name'), _('Match process name.') ],
		[ 'fields_process', form.DynamicList, 'process_path', _('Process path'), _('Match process path.') ],
		[ 'fields_process', form.DynamicList, 'process_path_regex', _('Process path (regex)'),
			_('Match process path using regular expression.') ]
	];

	for (const [ tab, widget, name, title, description, check ] of fields) {
		const o = description === undefined
			? ss.taboption(tab, widget, name, title)
			: ss.taboption(tab, widget, name, title, description);

		if (typeof check == 'function')
			o.validate = check;
		else if (check)
			o.datatype = check;

		o.modalonly = true;
	}
}

function dependsActions(option, actions) {
	for (const action of actions)
		option.depends('action', action);
}

function buildRoutingRuleTab(s) {
	const grid = addGrid(s, 'routing_rule', 'routing_rule', _('Routing rule'), _('Add a routing rule'));
	const ss = grid.subsection;
	const routeLike = [ 'route', 'route-options' ];
	let o;

	grid.depends('routing_mode', 'custom');
	dependsSelective(grid, { show_advanced_rules: '1' });

	addRuleTabs(ss);
	addRuleHead(ss, 'routing_rule', false);
	addProtocol(ss, false);

	o = ss.taboption('field_other', form.Value, 'client', _('Client'),
		_('Sniffed client type (QUIC client type or SSH client name).'));
	o.value('chromium', _('Chromium / Cronet'));
	o.value('firefox', _('Firefox / uquic firefox'));
	o.value('quic-go', _('quic-go / uquic chrome'));
	o.value('safari', _('Safari / Apple Network API'));
	o.modalonly = true;
	o.depends({ protocol: 'quic', '!contains': true });
	o.depends({ protocol: 'ssh', '!contains': true });

	addNetwork(ss);

	o = ss.taboption('field_other', limcore.CBIStaticList, 'inbound', _('Inbound'), _('Match inbound tag.'));
	rebuildOnLoad(o, () => [
		[ 'dns-in', _('DNS inbound') ],
		[ 'mixed-in', _('Mixed (SOCKS/HTTP) inbound') ],
		[ 'redirect-in', _('Redirect inbound') ],
		[ 'tproxy-in', _('TProxy inbound') ],
		[ 'tun-in', _('TUN inbound') ]
	].concat(enabledSections('server').map((server) => [ 'cfg-' + server['.name'] + '-in', labelOf(server) ])));
	o.modalonly = true;

	addRuleSetFields(ss, false);

	o = ss.taboption('field_other', RuleChoice, 'action', _('Action'));
	o.value('route', _('Route'));
	o.value('route-options', _('Route options'));
	o.value('reject', _('Reject'));
	o.value('resolve', _('Resolve'));
	o.default = 'route';
	o.rmempty = false;
	o.editable = true;

	o = ss.taboption('field_other', RuleChoice, 'outbound', _('Outbound'), _('Tag of the target outbound.'));
	/* main-out also when main_node is stored as nil (kept). */
	rebuildOnLoad(o, () => [ [ 'direct-out', _('Direct') ] ]
		.concat(storedMode() != 'custom' && stored('config', 'main_node') ? [ [ 'main-out', _('Same as main node') ] ] : [],
			routingNodeChoices()));
	o.rmempty = false;
	o.editable = true;
	o.depends('action', 'route');

	o = ss.taboption('field_other', form.Value, 'override_address', _('Override address'),
		_('Override the connection destination address.'));
	o.datatype = 'ipaddr';
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Value, 'override_port', _('Override port'),
		_('Override the connection destination port.'));
	o.datatype = 'port';
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Flag, 'udp_disable_domain_unmapping', _('Disable UDP domain unmapping'),
		_('If enabled, for UDP proxy requests addressed to a domain, the original packet address will be sent in the response instead of the mapped domain.'));
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Flag, 'udp_connect', _('connect UDP connections'),
		_('If enabled, attempts to connect UDP connection to the destination instead of listen.'));
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Value, 'udp_timeout', _('UDP timeout'),
		_('Timeout for UDP connections.<br/>Setting a larger value than the UDP timeout in inbounds will have no effect.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Flag, 'tls_record_fragment', _('TLS record fragment'),
		_('Fragment TLS handshake into multiple TLS records.'));
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Flag, 'tls_fragment', _('TLS fragment'),
		_('Fragment TLS handshakes. Due to poor performance, try <code>%s</code> first.').format(_('TLS record fragment')));
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Value, 'tls_fragment_fallback_delay', _('Fragment fallback delay'),
		_('The fallback value in milliseconds used when TLS segmentation cannot automatically determine the wait time.'));
	o.placeholder = '500';
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('tls_fragment', '1');

	o = ss.taboption('field_other', form.ListValue, 'resolve_server', _('DNS server'),
		_('Specifies DNS server tag to use instead of selecting through DNS routing.'));
	rebuildOnLoad(o, () => [
		[ '', _('Default') ],
		[ 'default-dns', _('Default DNS (issued by WAN)') ],
		[ 'system-dns', _('System DNS') ]
	].concat(dnsServerChoices()));
	o.modalonly = true;
	o.depends('action', 'resolve');

	o = ss.taboption('field_other', form.ListValue, 'reject_method', _('Method'));
	o.value('default', _('Reply with TCP RST / ICMP port unreachable'));
	o.value('drop', _('Drop packets'));
	o.modalonly = true;
	o.depends('action', 'reject');

	o = ss.taboption('field_other', form.Flag, 'reject_no_drop', _('Don\'t drop packets'),
		_('<code>%s</code> will be temporarily overwritten to <code>%s</code> after 50 triggers in 30s if not enabled.')
			.format(_('Method'), _('Drop packets')));
	o.modalonly = true;
	o.depends('reject_method', 'default');

	o = ss.taboption('field_other', form.ListValue, 'resolve_strategy', _('Resolve strategy'),
		_('Domain strategy for resolving the domain names.'));
	addStrategies(o);
	o.modalonly = true;
	o.depends('action', 'resolve');

	o = ss.taboption('field_other', form.Flag, 'resolve_disable_cache', _('Disable DNS cache'),
		_('Disable DNS cache in this query.'));
	o.modalonly = true;
	o.depends('action', 'resolve');

	o = ss.taboption('field_other', form.Value, 'resolve_rewrite_ttl', _('Rewrite TTL'), _('Rewrite TTL in DNS responses.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	o.depends('action', 'resolve');

	o = ss.taboption('field_other', form.Value, 'resolve_client_subnet', _('EDNS Client subnet'), EDNS_SUBNET_TEXT);
	o.datatype = 'or(cidr, ipaddr)';
	o.modalonly = true;
	o.depends('action', 'resolve');

	addMatchFields(ss, false);
}

/* ---- Tabs of the custom DNS ---- */

function buildDnsSettingsTab(s) {
	const o = s.taboption('dns', form.SectionValue, '_dns', form.NamedSection, 'dns', 'limcore');
	const ss = o.subsection;
	let f;

	o.depends('routing_mode', 'custom');

	f = ss.option(form.ListValue, 'default_strategy', _('Default DNS strategy'),
		_('The DNS strategy for resolving the domain name in the address.'));
	addStrategies(f);

	f = ss.option(form.ListValue, 'default_server', _('Default DNS server'));
	rebuildOnLoad(f, () => resolverChoices());
	f.default = 'default-dns';
	f.rmempty = false;

	f = ss.option(form.Flag, 'disable_cache', _('Disable DNS cache'));

	f = ss.option(form.Flag, 'disable_cache_expire', _('Disable cache expire'));
	f.depends('disable_cache', '0');

	f = ss.option(form.Flag, 'independent_cache', _('Independent cache per server'),
		_('Make each DNS server\'s cache independent for special purposes. If enabled, will slightly degrade performance.'));
	f.depends('disable_cache', '0');

	f = ss.option(form.Value, 'client_subnet', _('EDNS Client subnet'), EDNS_SUBNET_TEXT);
	f.datatype = 'or(cidr, ipaddr)';

	f = ss.option(form.Flag, 'cache_file_store_rdrc', _('Store RDRC'),
		_('Store rejected DNS response cache.<br/>The check results of <code>Address filter DNS rule items</code> will be cached until expiration.'));

	f = ss.option(form.Value, 'cache_file_rdrc_timeout', _('RDRC timeout'),
		_('Timeout of rejected DNS response cache in seconds. <code>604800 (7d)</code> is used by default.'));
	f.datatype = 'uinteger';
	f.depends('cache_file_store_rdrc', '1');
}

function buildDnsServerTab(s) {
	const grid = addGrid(s, 'dns_server', 'dns_server', _('DNS server'), _('Add a DNS server'));
	const ss = grid.subsection;
	let o;

	grid.depends('routing_mode', 'custom');

	addLabelAndEnable(ss, 'dns_server');

	o = ss.option(form.ListValue, 'type', _('Type'));
	o.value('udp', _('UDP'));
	o.value('tcp', _('TCP'));
	o.value('tls', _('TLS'));
	o.value('https', _('HTTPS'));
	o.value('h3', _('HTTP/3'));
	o.value('quic', _('QUIC'));
	o.default = 'udp';
	o.rmempty = false;

	o = ss.option(form.Value, 'server', _('Address'), _('The address of the dns server.'));
	o.datatype = 'or(hostname, ipaddr)';
	o.rmempty = false;

	o = ss.option(form.Value, 'server_port', _('Port'), _('The port of the DNS server.'));
	o.placeholder = 'auto';
	o.datatype = 'port';

	o = ss.option(form.Value, 'path', _('Path'), _('The path of the DNS server.'));
	o.placeholder = '/dns-query';
	o.modalonly = true;
	o.depends('type', 'https');
	o.depends('type', 'h3');

	o = ss.option(form.DynamicList, 'headers', _('Headers'), _('Additional headers to be sent to the DNS server.'));
	o.modalonly = true;
	o.depends('type', 'https');
	o.depends('type', 'h3');

	o = ss.option(form.Value, 'tls_sni', _('TLS SNI'), _('Used to verify the hostname on the returned certificates.'));
	o.modalonly = true;
	for (const type of [ 'tls', 'https', 'h3', 'quic' ])
		o.depends('type', type);

	o = ss.option(form.ListValue, 'address_resolver', _('Address resolver'),
		_('Tag of a another server to resolve the domain name in the address. Required if address contains domain.'));
	rebuildOnLoad(o, () => [
		[ '', _('None') ],
		[ 'default-dns', _('Default DNS (issued by WAN)') ],
		[ 'system-dns', _('System DNS') ]
	].concat(dnsServerChoices()));
	withoutOwnSection(o);
	o.validate = (sid, value) => {
		if (!sid || !value)
			return true;

		/* One step deep only. */
		const loop = uci.sections(CONFIG, 'dns_server').some((other) =>
			other['.name'] != sid && other['.name'] == value && other.address_resolver == sid);

		return loop ? _('Recursive resolver detected!') : true;
	};
	o.modalonly = true;

	o = ss.option(form.ListValue, 'address_strategy', _('Address strategy'),
		_('The domain strategy for resolving the domain name in the address.'));
	addStrategies(o);
	o.modalonly = true;
	o.depends({ address_resolver: '', '!reverse': true });

	o = ss.option(RuleChoice, 'outbound', _('Outbound'), _('Tag of an outbound for connecting to the dns server.'));
	rebuildOnLoad(o, () => [ [ 'direct-out', _('Direct') ] ].concat(routingNodeChoices()));
	o.default = 'direct-out';
	o.rmempty = false;
	o.editable = true;
}

function buildDnsRuleTab(s) {
	const grid = addGrid(s, 'dns_rule', 'dns_rule', _('DNS rule'), _('Add a DNS rule'));
	const ss = grid.subsection;
	const routeLike = [ 'route', 'route-options' ];
	let o;

	grid.depends('routing_mode', 'custom');

	addRuleTabs(ss);
	addRuleHead(ss, 'dns_rule', true);

	o = ss.taboption('field_other', form.DynamicList, 'query_type', _('Query type'), _('Match query type.'));
	o.modalonly = true;

	addNetwork(ss);
	addProtocol(ss, true);

	addRuleSetFields(ss, true);

	o = ss.taboption('field_other', RuleChoice, 'action', _('Action'));
	o.value('route', _('Route'));
	o.value('route-options', _('Route options'));
	o.value('reject', _('Reject'));
	o.value('predefined', _('Predefined'));
	o.default = 'route';
	o.rmempty = false;
	o.editable = true;

	o = ss.taboption('field_other', RuleChoice, 'server', _('Server'), _('Tag of the target dns server.'));
	rebuildOnLoad(o, () => resolverChoices());
	o.rmempty = false;
	o.editable = true;
	o.depends('action', 'route');

	o = ss.taboption('field_other', form.ListValue, 'domain_strategy', _('Domain strategy'),
		_('Set domain strategy for this query.'));
	addStrategies(o);
	o.modalonly = true;
	o.depends('action', 'route');

	o = ss.taboption('field_other', form.Flag, 'dns_disable_cache', _('Disable dns cache'),
		_('Disable cache and save cache in this query.'));
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Value, 'rewrite_ttl', _('Rewrite TTL'), _('Rewrite TTL in DNS responses.'));
	o.datatype = 'uinteger';
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.Value, 'client_subnet', _('EDNS Client subnet'), EDNS_SUBNET_TEXT);
	o.datatype = 'or(cidr, ipaddr)';
	o.modalonly = true;
	dependsActions(o, routeLike);

	o = ss.taboption('field_other', form.ListValue, 'reject_method', _('Method'));
	o.value('default', _('Reply with REFUSED'));
	o.value('drop', _('Drop requests'));
	o.default = 'default';
	o.modalonly = true;
	o.depends('action', 'reject');

	o = ss.taboption('field_other', form.Flag, 'reject_no_drop', _('Don\'t drop requests'),
		_('<code>%s</code> will be temporarily overwritten to <code>%s</code> after 50 triggers in 30s if not enabled.')
			.format(_('Method'), _('Drop requests')));
	o.modalonly = true;
	o.depends('reject_method', 'default');

	o = ss.taboption('field_other', form.ListValue, 'predefined_rcode', _('RCode'), _('The response code.'));
	for (const rcode of [ 'NOERROR', 'FORMERR', 'SERVFAIL', 'NXDOMAIN', 'NOTIMP', 'REFUSED' ])
		o.value(rcode);
	o.default = 'NOERROR';
	o.modalonly = true;
	o.depends('action', 'predefined');

	o = ss.taboption('field_other', form.DynamicList, 'predefined_answer', _('Answer'),
		_('List of text DNS record to respond as answers.'));
	o.modalonly = true;
	o.depends('action', 'predefined');

	o = ss.taboption('field_other', form.DynamicList, 'predefined_ns', _('NS'),
		_('List of text DNS record to respond as name servers.'));
	o.modalonly = true;
	o.depends('action', 'predefined');

	o = ss.taboption('field_other', form.DynamicList, 'predefined_extra', _('Extra records'),
		_('List of text DNS record to respond as extra records.'));
	o.modalonly = true;
	o.depends('action', 'predefined');

	addMatchFields(ss, true);
}

function buildRuleSetTab(s) {
	const grid = addGrid(s, 'ruleset', 'ruleset', _('Rule set'), _('Add a rule set'));
	const ss = grid.subsection;
	let o;

	grid.depends('routing_mode', 'custom');

	addLabelAndEnable(ss, 'ruleset');

	o = ss.option(form.ListValue, 'type', _('Type'));
	o.value('local', _('Local'));
	o.value('remote', _('Remote'));
	o.default = 'remote';
	o.rmempty = false;

	o = ss.option(form.ListValue, 'format', _('Format'));
	o.value('binary', _('Binary file'));
	o.value('source', _('Source file'));
	o.default = 'binary';
	o.rmempty = false;

	o = ss.option(form.Value, 'path', _('Path'));
	o.datatype = 'file';
	o.placeholder = '/etc/limcore/ruleset/example.json';
	o.rmempty = false;
	o.modalonly = true;
	o.depends('type', 'local');

	o = ss.option(form.Value, 'url', _('Rule set URL'));
	o.rmempty = false;
	o.validate = (sid, value) => {
		if (!sid)
			return true;

		return value ? checkUrl(value) : expecting(_('non-empty value'));
	};
	o.modalonly = true;
	o.depends('type', 'remote');

	o = ss.option(form.ListValue, 'outbound', _('Outbound'), _('Tag of the outbound to download rule set.'));
	rebuildOnLoad(o, () => [ [ '', _('Default') ], [ 'direct-out', _('Direct') ] ].concat(routingNodeChoices()));
	o.depends('type', 'remote');

	o = ss.option(form.Value, 'update_interval', _('Update interval'), _('Update interval of rule set.'));
	o.placeholder = '1d';
	o.depends('type', 'remote');
}

/* ---- Tab access and tab lists: section control ---- */

function buildAccessTab(s, hosts) {
	const o = s.taboption('access', form.SectionValue, '_access', form.NamedSection, 'control', 'limcore');
	const ss = o.subsection;
	const ipv6 = 'limcore.config.ipv6_support';
	const mode = 'limcore.config.routing_mode';
	let f;

	ss.tab('lan_ip_policy', _('LAN IP Policy'));
	ss.tab('interface', _('Interface Control'));

	f = ss.taboption('lan_ip_policy', form.ListValue, 'lan_proxy_mode', _('Proxy mode for devices'));
	f.value('disabled', _('Disable'));
	f.value('listed_only', _('Proxy listed only'));
	f.value('except_listed', _('Proxy all except listed'));
	f.default = 'disabled';
	f.rmempty = false;

	for (const [ kind, listed ] of [ [ 'direct', 'except_listed' ], [ 'proxy', 'listed_only' ] ]) {
		const title = kind == 'direct'
			? [ _('Direct IPv4 IP-s'), _('Direct IPv6 IP-s'), _('Direct MAC-s') ]
			: [ _('Proxy IPv4 IP-s'), _('Proxy IPv6 IP-s'), _('Proxy MAC-s') ];

		f = fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_' + kind + '_ipv4_ips', title[0], null, 'ipv4', hosts, true);
		f.depends('lan_proxy_mode', listed);

		f = fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_' + kind + '_ipv6_ips', title[1], null, 'ipv6', hosts, true);
		f.depends({ lan_proxy_mode: listed, [ipv6]: '1' });

		f = fwtool.addMACOption(ss, 'lan_ip_policy', 'lan_' + kind + '_mac_addrs', title[2], null, hosts);
		f.depends('lan_proxy_mode', listed);
	}

	fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_gaming_mode_ipv4_ips', _('Gaming mode IPv4 IP-s'),
		_('In gaming mode, only TCP traffic from the selected device is proxied.'), 'ipv4', hosts, true);

	f = fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_gaming_mode_ipv6_ips', _('Gaming mode IPv6 IP-s'), null, 'ipv6', hosts, true);
	f.depends(ipv6, '1');

	fwtool.addMACOption(ss, 'lan_ip_policy', 'lan_gaming_mode_mac_addrs', _('Gaming mode MAC-s'), null, hosts);

	f = fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_global_proxy_ipv4_ips', _('Global proxy IPv4 IP-s'),
		_('In global proxy mode, all traffic from the selected device goes through the proxy.'), 'ipv4', hosts, true);
	f.depends({ [mode]: 'custom', '!reverse': true });

	f = fwtool.addIPOption(ss, 'lan_ip_policy', 'lan_global_proxy_ipv6_ips', _('Global proxy IPv6 IP-s'), null, 'ipv6', hosts, true);
	f.depends({ [mode]: NO_CUSTOM, [ipv6]: '1' });

	f = fwtool.addMACOption(ss, 'lan_ip_policy', 'lan_global_proxy_mac_addrs', _('Global proxy MAC-s'), null, hosts);
	f.depends({ [mode]: 'custom', '!reverse': true });

	f = ss.taboption('interface', widgets.DeviceSelect, 'listen_interfaces', _('Listen interfaces'),
		_('Only process traffic from specific interfaces. Leave empty for all.'));
	f.multiple = true;
	f.noaliases = true;

	f = ss.taboption('interface', widgets.DeviceSelect, 'bind_interface', _('Bind interface'),
		_('Bind outbound traffic to specific interface. Leave empty to auto detect.'));
	f.multiple = false;
	f.noaliases = true;
}

/* A domain list file edited as text. The files are left alone in custom mode, where the
   field is hidden: the mode comes from the form's config section (the control section has
   no such field), else from the stored value. */
function addDomainList(ss, tab, option, type) {
	const o = ss.taboption(tab, form.TextValue, option);

	o.rows = 10;
	o.monospace = true;
	o.depends({ 'limcore.config.routing_mode': 'custom', '!reverse': true });

	o.load = () => ask(callAclRead, type).then((reply) => typeof reply.content == 'string' ? reply.content : '');

	o.validate = (sid, value) => {
		if (!sid)
			return true;

		for (const line of String(value || '').split('\n')) {
			const name = line.trim();

			if (name && !accepts('hostname', name))
				return expecting(_('valid hostname'));
		}

		return true;
	};

	o.write = (sid, value) => ask(callAclWrite, type, value);

	o.remove = function() {
		if (configFormValue(this.map, 'routing_mode') != 'custom')
			return ask(callAclWrite, type, '');
	};
}

function buildListsTab(s) {
	const o = s.taboption('lists', form.SectionValue, '_lists', form.NamedSection, 'control', 'limcore');
	const ss = o.subsection;
	const ipv6 = 'limcore.config.ipv6_support';
	let f;

	ss.tab('wan_ip_policy', _('WAN IP Policy'));
	ss.tab('proxy_domain_list', _('Proxy Domain List'));
	ss.tab('direct_domain_list', _('Direct Domain List'));

	f = ss.taboption('wan_ip_policy', form.DynamicList, 'wan_proxy_ipv4_ips', _('Proxy IPv4 IP-s'));
	f.datatype = 'or(ip4addr, cidr4)';

	f = ss.taboption('wan_ip_policy', form.DynamicList, 'wan_proxy_ipv6_ips', _('Proxy IPv6 IP-s'));
	f.datatype = 'or(ip6addr, cidr6)';
	f.depends(ipv6, '1');

	f = ss.taboption('wan_ip_policy', form.DynamicList, 'wan_direct_ipv4_ips', _('Direct IPv4 IP-s'));
	f.datatype = 'or(ip4addr, cidr4)';

	f = ss.taboption('wan_ip_policy', form.DynamicList, 'wan_direct_ipv6_ips', _('Direct IPv6 IP-s'));
	f.datatype = 'or(ip6addr, cidr6)';
	f.depends(ipv6, '1');

	addDomainList(ss, 'proxy_domain_list', '_proxy_domain_list', 'proxy_list');
	addDomainList(ss, 'direct_domain_list', '_direct_domain_list', 'direct_list');
}

/* ---- The form ---- */

function buildMap(page, features, hosts, live) {
	const m = new form.Map(CONFIG, PAGES[page].title);
	const s = m.section(form.NamedSection, 'config', 'limcore');

	/* Every page builds all eleven tabs and only shows its own (limcore.renderPage hides the
	   rest). LuCI removes from the config, on Save, every option whose depends point at an
	   option it cannot find in the map: leaving another page's tab out would wipe each
	   setting here that depends on one of its fields. */
	s.tab('routing', _('Routing Settings'));
	s.tab('dns_main', _('Resolvers'));
	s.tab('ru_rules', _('Proxy Rules'));
	s.tab('lists', _('Own lists'));
	s.tab('routing_node', _('Routing Nodes'));
	s.tab('routing_rule', _('Routing Rules'));
	s.tab('dns', _('DNS Settings'));
	s.tab('dns_server', _('DNS servers'));
	s.tab('dns_rule', _('DNS Rules'));
	s.tab('ruleset', _('Rule Set'));
	s.tab('access', _('Access Control'));

	buildRoutingTab(s, features, live);
	buildResolversTab(s);
	buildProxyRulesTab(s);
	buildRoutingNodeTab(s);
	buildRoutingRuleTab(s);
	buildDnsSettingsTab(s);
	buildDnsServerTab(s);
	buildDnsRuleTab(s);
	buildRuleSetTab(s);
	buildAccessTab(s, hosts);
	buildListsTab(s);

	return { map: m, section: s };
}

// Routing and DNS are two views of the same LuCI form. Keep one map,
// one set of validation handlers and one polling callback across visits.
function sharedForm(initial, live) {
	const shared = {
		current: PAGES[initial],
		connect(show) {
			limcore.setSharedRoute(key => {
				shared.current = PAGES[key];
				show(shared.current);
				if (key === 'routing') L.resolveDefault(live.refresh(), null);
			});
			limcore.pagePoll(() => document.hidden || shared.current !== PAGES.routing ? Promise.resolve() : live.refresh());
		}
	};
	return shared;
}

return baseclass.extend({
	page(name) {
		if (!PAGES[name])
			throw new Error('unknown page ' + name);

		return limcore.configView({
			load() {
				return Promise.all([
					limcore.getBuiltinFeatures(),
					L.resolveDefault(network.getHostHints(), {}),
					name !== 'access' ? L.resolveDefault(limcore.loadNodeDelays(), {}) : {}
				]);
			},

			render([features, hosts, delays]) {
				nodeDelays = delays || {};
				const live = liveControls(nodeChoices('plain'));
				const { map, section } = buildMap(name, features, hosts, live);

				/* Only the Routing page shows the pool controls. */
				const shared = name === 'access' ? null : sharedForm(name, live);
				if (!shared && name == 'routing')
					limcore.pagePoll(() => document.hidden ? Promise.resolve() : live.refresh());

				this.live = live;
				this.map = map;

				/* The active node at once, not on the poll's first tick five seconds later. */
				return limcore.renderPage(map, section, PAGES[name].tabs, shared).then((node) => {
					if (name == 'routing') window.setTimeout(() => L.resolveDefault(live.refresh(), null), 0);
					return node;
				});
			}
		});
	}
});
