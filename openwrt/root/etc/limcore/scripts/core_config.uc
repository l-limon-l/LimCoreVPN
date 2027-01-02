/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - the core's config from a snapshot of the settings. Copyright (C) 2026 l_limon_l
 *
 * A snapshot is { sections, directList, proxyList, wanDns }: all uci sections in order, the texts of the two
 * lists, the WAN's resolver. An env is { accepts(name, config), exists(path), log(message) }, each optional.
 */
'use strict';

import {
	text, items, strings, first, flag, whole, integer, port, oneOf, strategy, seconds, duration,
	ip, prefix, cidr, host, iface, urlPath, httpUrl, filePath, headers, portRange, goRegex, fields, sameNames, compact
} from 'option_values';
import { nodeTag, groupMembers, nodeEntries } from 'node_outbound';
import { explicitAi, service, serviceRank, serviceTag } from 'routing_lists';
import { serverInbound } from 'server_inbound';
import { protect_dns } from 'dns_policy';
import { device_routes } from 'device_routes';

const HEX_MARK = /^0x[0-9A-Fa-f]{1,8}$/;
const HOST_PORT = /^(.*):([0-9]{1,5})$/;
const LABEL = /^[A-Za-z0-9_*-]{1,63}$/;
const RECORD = /^([A-Za-z0-9_.*-]+)([ \t]+[0-9]{1,9})?([ \t]+IN)?[ \t]+([A-Z]+)[ \t]+([^ \t].*)$/;
/* musl expands bounded repetitions while compiling the module. Check the TXT byte limit separately. */
const RECORD_TEXT = /^("[^"\\]*"|[A-Za-z0-9_=:.+\/-]+)$/;
const SCHEME = /^([a-z0-9]+):\/\//;

const MODES = [ 'proxy_banned_ru', 'global', 'custom' ];
const LOG_LEVELS = [ 'trace', 'debug', 'info', 'warn', 'error', 'fatal', 'panic' ];
const RUN = '/var/run/limcore';
const DIAGNOSTIC_DOMAIN = 'andrevi.ch';
const SECURE_DNS = 'https://cloudflare-dns.com/dns-query';
/* Epic Online Services: lobbies and peer-to-peer of many games. Direct in Russia mode; the firewall lets its
 * addresses past as well. */
const GAME_DOMAINS = [ 'epicgames.dev' ];
const FAKEIP_V4 = '198.18.0.0/15';
const FAKEIP_V6 = 'fc00::/18';
/* Browsers' own DNS over HTTPS would give devices real addresses past the FakeIP: with block_doh their resolvers' names
 * get NXDOMAIN, so browsers fall back to the router (the firewall rejects the same resolvers by address). Most of them
 * are not at the resolvers' well-known addresses: cloudflare-dns.com and its chrome./mozilla. names are elsewhere.
 * use-application-dns.net answering NXDOMAIN tells Firefox to keep its DNS over HTTPS off. */
const DOH_DOMAINS = [
	'use-application-dns.net', 'cloudflare-dns.com', 'one.one.one.one', 'dns.google', 'dns.quad9.net', 'dns9.quad9.net',
	'dns10.quad9.net', 'dns11.quad9.net', 'adguard-dns.com', 'dns.adguard.com', 'doh.opendns.com', 'dns.nextdns.io',
	'dns.yandex.net', 'dns.controld.com', 'freedns.controld.com'
];
const ADDRESS_QUERIES = [ 1, 28 ];
const HINT_QUERIES = [ 64, 65 ];

// HTTPS announces and DHT bootstrap requests do not send a peer handshake. Match
// DNS labels, never arbitrary "tracker" substrings or shared CDN addresses.
// Public announce hosts: https://github.com/ngosang/trackerslist
const TORRENT_DOMAINS = [
	'router.bittorrent.com', 'router.utorrent.com', 'dht.transmissionbt.com', 'dht.libtorrent.org',
	'004430.xyz', '1337.abcvg.info', 'anime-tracker.aruku.kro.kr', 'announce.opensharing.org',
	'announce.opensharing.ru', 'archive.torrentonline.cc', 'bittorrent-tracker.e-n-c-r-y-p-t.net',
	'bt.inteleca.ru', 'bt2.new-team.info', 'exodus.desync.com', 'explodie.org', 'ht.therarbg.to',
	'ipv4announce.sktorrent.eu', 'open.demonii.com', 'open.ftorrent.com', 'open.stealth.si',
	'open.tracker.cl', 'opentracker.lain.moscow', 'retracker.local', 'retracker01-msk-virt.corbina.net',
	't.213891.xyz', 't.overflow.biz', 't1.hloli.org', 't1.itrus.su', 't2.itrus.su', 'tr.highstar.shop',
	'tr.nyacat.pw', 'tr4ck3r.duckdns.org', 'track3r.site', 'tracker-udp.gbitt.info', 'tracker.004430.xyz',
	'tracker.23794.top', 'tracker.2550505.my', 'tracker.7471.top', 'tracker.aburaya.live',
	'tracker.bitsearch.to', 'tracker.bittor.pw', 'tracker.bluefrog.pw', 'tracker.bunk.im',
	'tracker.cn.nyaa.net', 'tracker.corpscorp.online', 'tracker.dhitechnical.com', 'tracker.dler.com',
	'tracker.dler.org', 'tracker.ducks.party', 'tracker.edkj.club', 'tracker.evergarden.uk',
	'tracker.farted.net', 'tracker.filemail.com', 'tracker.foreverpirates.co', 'tracker.gbitt.info',
	'tracker.gcrenwp.top', 'tracker.gmi.gd', 'tracker.grepler.com', 'tracker.ilibr.org',
	'tracker.ixuexi.click', 'tracker.k.vu', 'tracker.kagami.blog', 'tracker.leechers-paradise.org',
	'tracker.moeking.me', 'tracker.mywaifu.best', 'tracker.nekomi.cn', 'tracker.nyaa.net', 'tracker.nyaa.vc',
	'tracker.okade.pro', 'tracker.openbittorrent.com', 'tracker.opentrackr.com', 'tracker.opentrackr.org',
	'tracker.peerfect.org', 'tracker.playground.ru', 'tracker.pmman.tech', 'tracker.publicbt.com',
	'tracker.qu.ax', 'tracker.renfei.net', 'tracker.skynetcloud.site', 'tracker.startwork.cv',
	'tracker.t-rb.org', 'tracker.tamersunion.org', 'tracker.theoks.net', 'tracker.torrent.eu.org',
	'tracker.torrents.observer', 'tracker.torrenttracker.nl', 'tracker.tryhackx.org', 'tracker.wildkat.net',
	'tracker.zhuqiy.com', 'tracker.zhuqiy.dgj055.icu', 'tracker2.dler.org', 'whybother.torrentonline.cc',
	'bt.rutor.info', 'bt.rutor.is', 'bt.rutor.org', 'bt.t-ru.org'
];
// A site and its announce service can share a parent domain. Leave the
// website (including www, forum and CDN hosts) to the normal proxy rules.
const TORRENT_HOSTS = {
	domain_suffix: TORRENT_DOMAINS,
	domain_regex: [
		'^(bt|tr|tracker|announce)[0-9]*[.](t-ru[.]org|rutor[.](info|is|org)|rutracker[.](org|net|cc))$',
		'^(bt|tr|tracker|announce)[0-9]*[.](nnmclub[.]to|nnm-club[.]me|kinozal[.](tv|me)|nyaa[.]si)$'
	]
};

/* ---- the snapshot ---- */

function selfMark(infra, proxyMode) {
	if (index(proxyMode, 'redirect') < 0)
		return null;
	let s = whole(infra.self_mark, HEX_MARK), n = s ? hex(s) : integer(1)(infra.self_mark);
	return (n > 0 && n <= 4294967295) ? n : 100;
}

/* The state of one build; `env` inside it is that of the node module. */
function open(snapshot, env) {
	let said = {}, log = function(message) {
		if (type(env?.log) == 'function' && !said[message])
			env.log(message);
		said[message] = true;
	};
	let c = { byName: {}, byType: {}, log: log, hooks: env ?? {}, snapshot: snapshot ?? {} };
	for (let section in (type(snapshot?.sections) == 'array') ? snapshot.sections : []) {
		if (type(section) != 'object' || text(section['.name']) == null || text(section['.type']) == null)
			continue;
		c.byName[section['.name']] = section;
		push(c.byType[section['.type']] ??= [], section);
	}
	for (let name in [ 'config', 'routing', 'dns', 'infra', 'control' ])
		c[name] = c.byName[name] ?? {};

	c.mode = oneOf(MODES)(c.config.routing_mode) ?? 'proxy_banned_ru';
	c.russia = c.mode == 'proxy_banned_ru';
	c.selective = c.russia;
	c.custom = c.mode == 'custom';
	c.advanced = c.selective && flag(c.config.show_advanced_rules);
	c.ipv6 = flag(c.config.ipv6_support);
	c.proxyMode = text(c.config.proxy_mode) ?? 'redirect_tproxy';
	c.mark = selfMark(c.infra, c.proxyMode);
	c.udpTimeout = duration((c.custom ? c.routing : c.infra).udp_timeout);

	let node = function(name) {
		let section = c.byName[text(name) ?? ''];
		return section?.['.type'] == 'node' ? section : null;
	};
	c.env = {
		/* a name is one section */
		nodes: filter(c.byType.node ?? [], (section) => c.byName[section['.name']] === section), node: node, accepts: env?.accepts, exists: env?.exists, selfMark: c.mark,
		probeUrl: httpUrl(c.config.ping_url), pingMode: text(c.config.ping_mode), log: log
	};
	return c;
}

/* The env of the node module, for the probe and the speed test. */
export function nodeEnv(snapshot, env) {
	return open(snapshot, env).env;
};

/* What the speed test measures: the main node when it is not told (`nil` is told: direct). */
export function speedtestTarget(snapshot, name) {
	let config = open(snapshot, null).config;
	return { target: length(name) ? name : text(config.main_node), pool: items(config.main_urltest_nodes) };
};

function sections(c, kind) {
	return c.byType[kind] ?? [];
}

function enabled(c, kind) {
	return filter(sections(c, kind), (section) => flag(section.enabled));
}

/* ---- ways out ---- */

/* A node that is there; a group without members leads nowhere. */
function living(c, name) {
	let node = c.env.node(name);
	return (node && (node.type != 'urltest' || length(groupMembers(node, c.env)))) ? node : null;
}

function poolMembers(c, names, owner) {
	let out = [];
	for (let name in uniq(items(names))) {
		if (living(c, name))
			push(out, name);
		else
			c.log(`${owner}: no node ${name}`);
	}
	return out;
}

function addOutbound(c, entry) {
	if (!c.seen[entry.tag]) {
		c.seen[entry.tag] = true;
		push(c.outbounds, entry);
	}
	return entry.tag;
}

function dialThrough(entry, dial) {
	if (entry.type in [ 'block', 'urltest' ])
		return;
	for (let name, v in dial)
		if (v != null && !(name == 'detour' && entry.type == 'direct'))
			entry[name] = v;
}

/* Writes a node under a tag, its own by default, once. A group goes after its members, which bring their own
 * endpoints (the `endpoints` of nodeEntries are the same). `dial` are dial fields. */
function addNode(c, name, tag, dial) {
	tag ??= nodeTag(name);
	if (c.seen[tag])
		return tag;
	c.seen[tag] = true;
	let node = c.env.node(name);
	for (let member in node.type == 'urltest' ? groupMembers(node, c.env) : [])
		addNode(c, member['.name']);

	let made = nodeEntries(node, c.env), entry = made.endpoint ?? pop(made.outbounds);
	entry.tag = tag;
	/* a helper follows the name of the entry: another tag of the node may dial differently */
	for (let helper in made.outbounds) {
		let own = substr(tag, 0, length(tag) - 4) + substr(helper.tag, length(made.tag) - 4);
		if (entry.detour == helper.tag)
			entry.detour = own;
		helper.tag = own;
		addOutbound(c, helper);
	}
	dialThrough(made.outbounds[0] ?? entry, dial ?? {});
	push(made.endpoint ? c.endpoints : c.outbounds, entry);
	return tag;
}

/* A measured interval the core takes: it refuses one longer than its idle timeout (1800 s by default). */
function poolTiming(interval, idle) {
	let every = seconds(interval), twice = every * 2 > 1800;
	if (!(every > 0 && every < 1e9))
		return { idle_timeout: seconds(idle) >= 180 ? duration(idle) : null };
	return {
		interval: duration(interval),
		idle_timeout: seconds(idle) >= every ? duration(idle) : (twice ? sprintf('%ds', every * 2 + 0.999) : null)
	};
}

function addPool(c, tag, members, options) {
	let tags = map(members, (name) => addNode(c, name));
	return addOutbound(c, compact({
		type: 'urltest', tag: tag, outbounds: tags,
		url: httpUrl(options.url) ?? c.env.probeUrl,
		...poolTiming(options.interval, options.idle),
		/* zero would mean the core's 50 ms, and the fastest node would never win */
		tolerance: integer(1, 65535)(options.tolerance) ?? 1,
		interrupt_exist_connections: flag(options.interrupt)
	}));
}

/* What an option names: { node }, { pool }, or null for what is gone. */
function target(c, name, pool, owner) {
	if (name == 'urltest') {
		let members = poolMembers(c, pool, owner);
		return length(members) ? { pool: members } : null;
	}
	return living(c, name) ? { node: name } : null;
}

function sameTarget(a, b) {
	return a.node == b.node && join('\n', a.pool ?? []) == join('\n', b.pool ?? []);
}

function pickMain(c) {
	let name = text(c.config.main_node);
	if (name == null) {
		c.log('no main node');
		return null;
	}
	let main = target(c, name, c.config.main_urltest_nodes, 'main pool');
	if (!main) {
		let first_ = filter(sections(c, 'node'), (node) => living(c, node['.name']))[0];
		c.log(first_ ? `the main node is gone, ${first_['.name']} is taken` : 'the main node is gone and there is no other');
		main = first_ ? { node: first_['.name'] } : null;
	}
	return main;
}

/* main-out, and main-udp-out when UDP has a way of its own (c.ownUdp). */
function addMain(c, main) {
	let config = c.config;
	if (main.node)
		addNode(c, main.node, 'main-out');
	else {
		addPool(c, 'main-urltest-out', main.pool, {
			interval: config.main_urltest_interval, tolerance: config.main_urltest_tolerance
		});
		let tags = [ 'main-urltest-out', ...map(main.pool, (name) => nodeTag(name)) ];
		addOutbound(c, {
			type: 'selector', tag: 'main-out', outbounds: tags, 'default': tags[0], interrupt_exist_connections: true
		});
	}

	let name = text(config.main_udp_node);
	if (name == null || name == 'same')
		return;
	let udp = target(c, name, config.main_udp_urltest_nodes, 'UDP pool');
	if (!udp)
		c.log('the UDP node is gone, UDP goes the main way');
	if (!udp || sameTarget(udp, main))
		return;
	c.ownUdp = true;
	if (udp.node)
		addNode(c, udp.node, 'main-udp-out');
	else
		addPool(c, 'main-udp-out', udp.pool, {
			interval: config.main_udp_urltest_interval, tolerance: config.main_udp_urltest_tolerance
		});
}

/* ---- references of custom mode ---- */

/* Outbound tag by the name an option holds; null when absent or gone. */
function outboundRef(c, name, owner) {
	name = text(name);
	if (name == null)
		return null;
	if (name in [ 'byedpi-out', 'zapret-out' ])
		name = 'direct-out';
	let tag = (name in [ 'direct-out', 'block-out', 'main-out' ]) ? (c.seen[name] ? name : null) : c.routes[name];
	if (tag == null)
		c.log(`${owner}: no outbound ${name}`);
	return tag;
}

/* For dialing. One through direct-out matters only for its mark; a lost one must not become a direct one. */
function detourRef(c, name, owner) {
	let tag = outboundRef(c, name, owner) ?? (text(name) == null ? null : 'block-out');
	return (tag == 'direct-out' && c.mark == null) ? null : tag;
}

function resolverRef(c, name, owner) {
	name = text(name);
	if (name == null)
		return null;
	for (let tag in [ name, `cfg-${name}-dns` ])
		if (c.resolvers[tag])
			return tag;
	c.log(`${owner}: no DNS server ${name}`);
	return null;
}

/* The dial options of a routing node of a node; a group does not dial. */
function dialOf(c, section, node) {
	let owner = `routing node ${section['.name']}`, detour = detourRef(c, section.outbound, owner);
	let resolver = c.custom ? resolverRef(c, section.domain_resolver, owner) : null;
	if (c.env.node(node).type == 'urltest')
		return detour == 'block-out' ? { detour: detour } : {};
	return compact({
		bind_interface: iface(section.bind_interface), detour: detour,
		domain_resolver: resolver ? compact({ server: resolver, strategy: strategy(section.domain_strategy) }) : null
	});
}

function addRoutingNodes(c) {
	let nodes = [], pools = [];
	c.routes = {};
	if (!c.custom && !c.advanced)
		return;
	for (let section in enabled(c, 'routing_node')) {
		let name = section['.name'], found = target(c, text(section.node), section.urltest_nodes, `routing node ${name}`);
		if (!found) {
			c.log(`routing node ${name}: no node`);
			continue;
		}
		c.routes[name] = nodeTag(found.pool ? name : found.node);
		push(found.pool ? pools : nodes, [ section, found ]);
	}
	/* Which tag each has depends on the detours of the others, so it is settled in rounds:
	 * - a node written with other dial options (none, where the main way has written it) is written again, for this
	 *   routing node alone;
	 * - a lost detour must not become a direct way: such a node is a block under its tag, or, where the node is
	 *   written for something else too, its routing node alone leads to block-out. */
	let lost = [], claimed = {}, more = true;
	for (let item in pools)
		claimed[nodeTag(item[0]['.name'])] = true;
	for (let node in c.env.nodes)
		claimed[nodeTag(node['.name'])] = true;
	while (more) {
		let kept = [], written = {};
		more = false;
		for (let tag in c.seen)
			written[tag] = '{ }';
		for (let item in nodes) {
			item[2] = dialOf(c, item[0], item[1].node);
			more = more || item[2].detour == 'block-out';
			push(item[2].detour == 'block-out' ? lost : kept, item);
		}
		nodes = kept;
		for (let item in nodes) {
			let name = item[0]['.name'], own = nodeTag(name), dial = sprintf('%J', item[2]);
			if (item[3] || dial == (written[nodeTag(item[1].node)] ??= dial) || !length(item[2]))
				continue;
			if (claimed[own]) {
				c.log(`routing node ${name}: ${own} is another's, its ${join(', ', keys(item[2]))} left out`);
				continue;
			}
			claimed[own] = more = true;
			c.routes[name] = item[3] = own;
		}
		for (let item in lost)
			if (item[3] || written[nodeTag(item[1].node)])
				c.routes[item[0]['.name']] = 'block-out';
	}
	/* nodes first: they may be members too, and only here they have dial options */
	for (let item in nodes)
		addNode(c, item[1].node, item[3], item[2]);
	for (let item in lost)
		addOutbound(c, { type: 'block', tag: nodeTag(item[1].node) });
	for (let item in pools) {
		let section = item[0];
		addPool(c, c.routes[section['.name']], item[1].pool, {
			url: section.urltest_url, interval: section.urltest_interval, tolerance: section.urltest_tolerance,
			idle: section.urltest_idle_timeout, interrupt: section.urltest_interrupt_exist_connections
		});
	}
}

/* The core refuses a circle of detours: the node that closes one is a block under its tag. */
function breakCircles(c) {
	let next = {}, closing = {};
	for (let entry in c.outbounds)
		next[entry.tag] = entry.outbounds ?? [];
	for (let entry in [ ...c.outbounds, ...c.endpoints ]) {
		if (!entry.detour)
			continue;
		let queue = [ entry.detour ], seen = { [entry.detour]: true };
		for (let i = 0; i < length(queue); i++)
			for (let tag in next[queue[i]] ?? [])
				if (!seen[tag]) {
					seen[tag] = true;
					push(queue, tag);
				}
		if (seen[entry.tag]) {
			c.log(`${entry.tag}: its detour ${entry.detour} comes back to it, it is blocked`);
			closing[entry.tag] = entry.detour;
		}
		else
			next[entry.tag] = [ entry.detour ];
	}
	/* a helper is of no use without its node */
	let dropped = {};
	for (let tag, detour in closing)
		if (detour == substr(tag, 0, length(tag) - 4) + '-shadowtls-out')
			dropped[detour] = true;
	c.outbounds = [
		...map(filter(c.outbounds, (entry) => !dropped[entry.tag]), (entry) => (closing[entry.tag] ? { type: 'block', tag: entry.tag } : entry)),
		...map(filter(c.endpoints, (entry) => closing[entry.tag]), (entry) => ({ type: 'block', tag: entry.tag }))
	];
	c.endpoints = filter(c.endpoints, (entry) => !closing[entry.tag]);
}

/* ---- rule-sets ---- */

function addSet(c, entry) {
	if (!c.sets[entry.tag])
		push(c.ruleSets, entry);
	c.sets[entry.tag] = true;
	return entry.tag;
}

/* One of the user's lists, a keyword a line. */
function addKeywords(c, tag, list) {
	let words = [];
	for (let line in split(type(list) == 'string' ? list : '', '\n')) {
		let word = text(lc(trim(line)));
		if (word != null && substr(word, 0, 1) != '#')
			push(words, word);
	}
	if (length(words))
		addSet(c, { type: 'inline', tag: tag, rules: [ { domain_keyword: uniq(words) } ] });
}

const FORMATS = oneOf([ 'binary', 'source' ]);

function formatOf(section, name) {
	return FORMATS(section.format) ?? (substr(name, -5) == '.json' ? 'source' : 'binary');
}

/* The tag of a `ruleset` section, writing it the first time; null when there is none or it cannot be read. */
function customSet(c, name) {
	let tag = `cfg-${name}-rule`, section = c.byName[name];
	if (c.sets[tag])
		return tag;
	if (section?.['.type'] != 'ruleset' || !flag(section.enabled))
		return null;
	let file = filePath(section.path), url = httpUrl(section.url);
	if (section.type == 'local' && file && (type(c.hooks.exists) != 'function' || c.hooks.exists(file)))
		return addSet(c, { type: 'local', tag: tag, format: formatOf(section, file), path: file });
	if (section.type == 'remote' && url) {
		let gone = text(section.outbound) != null ? 'direct-out' : null;
		return addSet(c, compact({
			type: 'remote', tag: tag, format: formatOf(section, url), url: url,
			download_detour: outboundRef(c, section.outbound, `rule-set ${name}`) ?? gone,
			update_interval: seconds(section.update_interval) > 0 ? duration(section.update_interval) : null
		}));
	}
	c.log(`rule-set ${name}: it has no ${section.type == 'local' ? 'file' : 'address'} or an unknown type`);
	return null;
}

/* ---- the user's rules ---- */

const PROTOCOLS = oneOf([ 'tls', 'http', 'quic', 'dns', 'stun', 'bittorrent', 'dtls', 'ssh', 'rdp', 'ntp' ]);
const VERSIONS = oneOf([ '4', '6' ]);
const ANY_PORT = integer(0, 65535);

const MATCHERS = {
	inbound: text, ip_version: (v) => (VERSIONS(v) ? int(v) : null), protocol: PROTOCOLS,
	network: oneOf([ 'tcp', 'udp', 'icmp' ]),
	domain: text, domain_suffix: text, domain_keyword: text, domain_regex: goRegex,
	source_ip_cidr: cidr, source_ip_is_private: flag, ip_cidr: cidr, ip_is_private: flag,
	source_port: ANY_PORT, source_port_range: portRange, port: ANY_PORT, port_range: portRange,
	process_name: text, process_path: text, process_path_regex: goRegex, user: text
};

const SINGLE = [ 'ip_version', 'source_ip_is_private', 'ip_is_private' ];
const FLAGS = [ 'source_ip_is_private', 'ip_is_private' ];

const QUERY_TYPES = [
	'A', 'NS', 'CNAME', 'SOA', 'PTR', 'HINFO', 'MX', 'TXT', 'RP', 'AAAA', 'LOC', 'SRV', 'NAPTR', 'CERT', 'DNAME', 'OPT', 'DS',
	'SSHFP', 'RRSIG', 'NSEC', 'DNSKEY', 'NSEC3', 'TLSA', 'SVCB', 'HTTPS', 'SPF', 'TKEY', 'TSIG', 'IXFR', 'AXFR', 'ANY', 'URI', 'CAA'
];

const DNS_MATCHERS = {
	...MATCHERS,
	query_type: (v) => ((text(v) in QUERY_TYPES) ? v : ANY_PORT(v))
};

/* The conditions of a rule. One that would match more than it says is none: null. */
function conditions(c, section, matchers, owner) {
	let out = {}, invert = flag(section.invert);
	let keep = function(name, given, good) {
		if (length(good) < length(given))
			c.log(`${owner}: ${length(good) ? 'a part of ' : ''}${name} is not valid`);
		if (!length(good) || (invert && length(good) < length(given)))
			return false;
		out[name] = (name in SINGLE) ? good[0] : good;
		return true;
	};
	for (let name, reader in matchers) {
		let given = filter(items(section[name]), (v) => !(name in FLAGS && v == '0'));
		if (length(given) && !keep(name, given, filter(map(given, (v) => reader(v)), (v) => v != null)))
			return null;
	}
	let sets = items(section.rule_set);
	if (length(sets) && !keep('rule_set', sets, filter(map(sets, (name) => customSet(c, name)), (v) => v != null)))
		return null;
	if (!length(out)) {
		c.log(`${owner}: it has no conditions`);
		return null;
	}
	if (out.rule_set && flag(section.rule_set_ip_cidr_match_source))
		out.rule_set_ip_cidr_match_source = true;
	if (invert)
		out.invert = true;
	return out;
}

const OVERRIDES = sameNames({ override_address: host, override_port: port });
const UDP_OPTIONS = sameNames({ udp_disable_domain_unmapping: flag, udp_connect: flag, udp_timeout: duration });
const ROUTE_ACTIONS = oneOf([ 'route', 'route-options', 'reject', 'hijack-dns', 'sniff', 'resolve' ]);

function routingRule(c, section) {
	let owner = `rule ${section['.name']}`;
	let action = text(section.action) == null ? 'route' : ROUTE_ACTIONS(section.action);
	if (action == null) {
		c.log(`${owner}: its action is not known`);
		return null;
	}
	let out = { action: action };
	if (action == 'route') {
		if (text(section.outbound) == null)
			c.log(`${owner}: it has no outbound`);
		out.outbound = outboundRef(c, section.outbound, owner);
		if (out.outbound == null)
			return null;
	}
	if (action in [ 'route', 'route-options' ])
		out = { ...out, ...fields(section, OVERRIDES), ...fields(section, c.custom ? UDP_OPTIONS : {}) };
	if (action == 'route-options' && length(out) == 1) {
		c.log(`${owner}: it has no options`);
		return null;
	}
	let match_ = conditions(c, section, MATCHERS, owner);
	return match_ ? { ...match_, ...out } : null;
}

function routingRules(c) {
	return filter(map(enabled(c, 'routing_rule'), (section) => routingRule(c, section)), (rule) => rule != null);
}

const RCODES = [ 'NOERROR', 'FORMERR', 'SERVFAIL', 'NXDOMAIN', 'NOTIMP', 'REFUSED' ];

function fullName(v) {
	let labels = split(rtrim(v, '.'), '.');
	for (let label in labels)
		if (!match(label, LABEL))
			return null;
	return length(v) <= 253 ? join('.', labels) + '.' : null;
}

/* A DNS record the core surely parses: of a common type, with full names. */
function record(v) {
	let m = match(whole(v, RECORD, 1024) ?? '', RECORD);
	if (!m)
		return null;
	let owner = fullName(m[1]), kind = m[4], data = trim(m[5]), good = false;
	if (kind in [ 'A', 'AAAA' ])
		good = length(iptoarr(data)) == (kind == 'A' ? 4 : 16);
	else if (kind in [ 'CNAME', 'NS', 'PTR' ])
		good = (data = fullName(data)) != null;
	else if (kind == 'TXT')
		good = length(data) <= (substr(data, 0, 1) == '"' ? 257 : 255) && match(data, RECORD_TEXT);
	return (owner && good) ? `${owner}${m[2] ? ' ' + trim(m[2]) : ''} IN ${kind} ${data}` : null;
}

function records(c, v, owner) {
	let given = items(v), good = filter(map(given, (s) => record(s)), (s) => s != null);
	if (length(good) < length(given))
		c.log(`${owner}: a DNS record is not valid or of an unknown type`);
	return length(good) ? good : null;
}

const DNS_OPTIONS = {
	strategy: [ 'domain_strategy', strategy ],
	disable_cache: [ 'dns_disable_cache', flag ],
	rewrite_ttl: [ 'rewrite_ttl', integer(0) ],
	client_subnet: [ 'client_subnet', cidr ]
};

const DNS_ACTIONS = oneOf([ 'route', 'route-options', 'reject', 'predefined' ]);

function dnsRule(c, section) {
	let owner = `DNS rule ${section['.name']}`;
	let action = text(section.action) == null ? 'route' : DNS_ACTIONS(section.action), out = { action: action };
	/* matches lookups of the outbounds' own names, which the default resolver answers before any rule;
	 * the core ends at start on a rule that asks for it */
	if (action == null || length(items(section.outbound))) {
		c.log(`${owner}: ${action == null ? 'its action is not known' : 'a rule by outbound never works'}`);
		return null;
	}
	if (action == 'route') {
		out.server = resolverRef(c, section.server, owner);
		if (out.server == null) {
			if (text(section.server) == null)
				c.log(`${owner}: it has no server`);
			return null;
		}
	}
	if (action in [ 'route', 'route-options' ])
		out = { ...out, ...fields(section, DNS_OPTIONS) };
	else if (action == 'reject') {
		out.method = oneOf([ 'default', 'drop' ])(section.reject_method);
		out.no_drop = out.method == 'drop' ? null : flag(section.reject_no_drop);
	}
	else if (action == 'predefined') {
		out.rcode = oneOf(RCODES)(section.predefined_rcode);
		for (let name in [ 'answer', 'ns', 'extra' ])
			out[name] = records(c, section['predefined_' + name], owner);
	}
	let match_ = conditions(c, section, DNS_MATCHERS, owner);
	if (match_?.rule_set && flag(section.rule_set_ip_cidr_accept_empty))
		match_.rule_set_ip_cidr_accept_empty = true;
	return match_ ? { ...match_, ...compact(out) } : null;
}

/* A rule by the type of the query switches the core's DNS rules to a way of working where a strategy, or a
 * condition on the answer's addresses, is an error at start. */
function dnsRules(c) {
	let rules = filter(map(enabled(c, 'dns_rule'), (section) => dnsRule(c, section)), (rule) => rule != null);
	let byQuery = length(filter(rules, (rule) => rule.query_type || rule.ip_version)) > 0;
	return filter(rules, function(rule) {
		if (byQuery) {
			if (rule.strategy || rule.rule_set_ip_cidr_accept_empty)
				c.log('DNS rules: a strategy does not go together with a rule by query type or IP version, it is left out');
			delete rule.strategy;
			delete rule.rule_set_ip_cidr_accept_empty;
			if (rule.ip_cidr || rule.ip_is_private) {
				c.log('DNS rules: a rule by addresses does not go together with one by query type or IP version, it is left out');
				return false;
			}
		}
		if (rule.action != 'route-options')
			return true;
		for (let name in DNS_OPTIONS)
			if (rule[name] != null)
				return true;
		c.log('DNS rules: a rule has no options');
		return false;
	});
}

/* ---- DNS servers ---- */

const DNS_TYPES = [ 'udp', 'tcp', 'tls', 'https', 'h3', 'quic' ];

/* "address" or type://host[:port][/path] as fields of a server, or null. */
function serverOption(v, plainType) {
	let s = text(v), m = match(s ?? '', SCHEME), kind = m ? m[1] : plainType;
	if (s == null || index(s, '\n') >= 0 || !(kind in DNS_TYPES))
		return null;
	let rest = m ? substr(s, length(m[0])) : s, slash = m ? index(rest, '/') : -1;
	let where = slash < 0 ? rest : substr(rest, 0, slash), path = slash < 0 ? null : urlPath(substr(rest, slash));
	let number = null;
	if (!ip(where)) {
		let parts = match(where, HOST_PORT);
		number = parts ? port(parts[2]) : null;
		if (parts && number == null)
			return null;
		where = host(parts ? parts[1] : where);
	}
	return where == null ? null : {
		type: kind, server: where, server_port: number,
		path: (kind in [ 'https', 'h3' ] && path != '/') ? path : null
	};
}

/* A DNS server by an option, or by the default when the option is absent or cannot be understood. */
function dnsServer(c, tag, option, fallback, detour, resolver) {
	let plain = detour == 'direct-out' || detour == null ? 'udp' : 'tcp', given = text(c.config[option]);
	if (given == 'wan')
		given = null;
	let server = serverOption(given, plain);
	if (!server && given != null)
		c.log(`${option} cannot be understood, ${fallback} is taken`);
	server ??= serverOption(fallback, plain);
	return compact({
		type: server.type, tag: tag, server: server.server, server_port: server.server_port, path: server.path,
		domain_resolver: ip(server.server) ? null : compact({ server: resolver, strategy: c.ipv6 ? null : 'ipv4_only' }),
		detour: detour
	});
}

function wanDns(c) {
	return ip(c.snapshot.wanDns) ?? '8.8.8.8';
}

/* The two servers of every mode. "Direct" needs saying only where the core marks its own packets. */
function baseServers(c) {
	let direct = c.mark == null ? null : 'direct-out';
	return [
		compact({ type: 'udp', tag: 'default-dns', server: wanDns(c), detour: direct }),
		compact({ type: 'local', tag: 'system-dns', detour: direct })
	];
}

function byList(tag, server, extra) {
	return { rule_set: type(tag) == 'array' ? [ ...tag ] : [ tag ], action: 'route', server: server, ...(extra ?? {}) };
}

function russiaDns(c, services) {
	let direct = c.mark == null ? null : 'direct-out';
	let given = text(c.config.russia_dns_server), rules = [], secure = null;
	let servers = [
		...baseServers(c),
		dnsServer(c, 'russia-dns', 'russia_dns_server', given == 'wan' ? wanDns(c) : '77.88.8.8', direct, 'default-dns'),
		dnsServer(c, 'secure-dns', 'secure_dns_server', SECURE_DNS, 'main-out', 'russia-dns')
	];
	if (text(c.config.block_doh) != '0')
		push(rules, { domain_suffix: DOH_DOMAINS, action: 'predefined', rcode: 'NXDOMAIN' });
	/* Direct names keep real addresses; the rest that goes through the proxy comes back as FakeIP (section 7a) */
	if (c.sets['direct-domain'])
		push(rules, byList('direct-domain', 'russia-dns'));
	push(rules, { domain_suffix: GAME_DOMAINS, action: 'route', server: 'russia-dns' });
	let proxied = c.sets['proxy-domain'] ? [ 'proxy-domain' ] : [];
	for (let item in services)
		push(proxied, ...item.domains);
	push(servers, compact({ type: 'fakeip', tag: 'fakeip-dns', inet4_range: FAKEIP_V4, inet6_range: c.ipv6 ? FAKEIP_V6 : null }));
	for (let match_ in [ { domain_suffix: [ DIAGNOSTIC_DOMAIN ] }, length(proxied) ? { rule_set: proxied } : null ])
		if (match_)
			push(rules,
				{ ...match_, query_type: ADDRESS_QUERIES, action: 'route', server: 'fakeip-dns' },
				{ ...match_, query_type: HINT_QUERIES, action: 'reject' });
	// Keep FakeIP for intercepted names so even UDP retains its domain.
	// Other queries use the direct resolver unless DNS protection wraps it.
	if (flag(c.config.no_proxy_torrents))
		push(rules, { ...TORRENT_HOSTS, action: 'route', server: 'russia-dns' });
	push(rules, { domain_suffix: [ DIAGNOSTIC_DOMAIN ], action: 'route', server: 'secure-dns' });
	if (c.sets['proxy-domain'])
		push(rules, byList('proxy-domain', 'secure-dns'));
	/* in the order of the routing rules, so that a name in two lists is asked where it is connected */
	for (let item in services) {
		if (item.way == 'main-out') {
			if (secure)
				push(secure.rule_set, ...item.domains);
			else
				push(rules, secure = byList(item.domains, 'secure-dns'));
			continue;
		}
		let tag = `lc-ru-${item.source}-dns`;
		push(servers, dnsServer(c, tag, 'secure_dns_server', SECURE_DNS, item.way, 'russia-dns'));
		push(rules, byList(item.domains, tag));
		secure = null;
	}
	return { servers: servers, rules: rules, final: 'russia-dns' };
}

function globalDns(c) {
	let rules = [];
	let servers = [
		...baseServers(c),
		dnsServer(c, 'main-dns', 'dns_server', wanDns(c), 'main-out', 'default-dns')
	];
	if (flag(c.config.no_proxy_torrents))
		push(rules, { ...TORRENT_HOSTS, action: 'route', server: 'default-dns' });
	if (c.sets['direct-domain'])
		push(rules, byList('direct-domain', 'default-dns'));
	if (c.sets['proxy-domain'])
		push(rules, { rule_set: [ 'proxy-domain' ], query_type: [ 64, 65 ], action: 'reject' });
	return { servers: servers, rules: rules, final: 'main-dns' };
}

const CUSTOM_DNS_TYPES = [ ...DNS_TYPES, 'local', 'dhcp' ];

/* Server sections that can be written, their tags known before anything refers to them. */
function customResolvers(c) {
	let out = [];
	c.resolvers = { 'default-dns': true, 'system-dns': true };
	for (let section in enabled(c, 'dns_server')) {
		let name = section['.name'], kind = section.type;
		if (!(kind in CUSTOM_DNS_TYPES) || (kind in DNS_TYPES && !host(section.server))) {
			c.log(`DNS server ${name}: ${kind in CUSTOM_DNS_TYPES ? 'no server' : 'its type is not known'}`);
			continue;
		}
		c.resolvers[`cfg-${name}-dns`] = true;
		push(out, section);
	}
	return out;
}

function customServer(c, section) {
	let name = section['.name'], owner = `DNS server ${name}`, kind = section.type;
	let out = { type: kind, tag: `cfg-${name}-dns`, detour: detourRef(c, section.outbound, owner) };
	if (!(kind in DNS_TYPES))
		return compact(out);
	let sni = text(section.tls_sni);
	out.server = host(section.server);
	out.server_port = port(section.server_port);
	if (kind in [ 'https', 'h3' ]) {
		out.path = urlPath(section.path);
		out.headers = headers(section.headers);
	}
	if (!(kind in [ 'udp', 'tcp' ]) && sni != null)
		out.tls = { enabled: true, server_name: sni };
	if (!ip(out.server)) {
		let resolver = resolverRef(c, section.address_resolver, owner) ?? resolverRef(c, c.dns.default_server, owner);
		out.domain_resolver = compact({
			server: (resolver == null || resolver == out.tag) ? 'default-dns' : resolver,
			strategy: strategy(section.address_strategy)
		});
	}
	return compact(out);
}

const DNS_SETTINGS = {
	strategy: [ 'default_strategy', strategy ],
	disable_cache: [ 'disable_cache', flag ],
	disable_expire: [ 'disable_cache_expire', flag ],
	independent_cache: [ 'independent_cache', flag ],
	client_subnet: [ 'client_subnet', cidr ]
};

function customDns(c, resolvers) {
	let servers = [ ...baseServers(c), ...map(resolvers, (section) => customServer(c, section)) ], byTag = {};
	for (let server in servers)
		byTag[server.tag] = server;
	/* the core refuses a circle; default-dns is an address */
	for (let server in servers) {
		let visited = {}, tag = server.domain_resolver?.server;
		while (tag && !visited[tag]) {
			visited[tag] = true;
			tag = byTag[tag]?.domain_resolver?.server;
		}
		if (visited[server.tag]) {
			c.log(`${server.tag}: its resolver needs it itself, default-dns is taken`);
			server.domain_resolver.server = 'default-dns';
		}
	}
	return compact({
		servers: servers, rules: dnsRules(c), final: resolverRef(c, c.dns.default_server, 'DNS'),
		...fields(c.dns, DNS_SETTINGS)
	});
}

/* ---- service rules ---- */

/* [ { source, domains, sets, way } ] in the order of the rules; the ways and the rule-sets are written here. */
function addServices(c) {
	let found = [ [], [], [], [], [] ], seen = {}, out = [], channel = c.config.update_channel;
	let explicit = explicitAi(sections(c, 'proxy_ru_rule'), channel);
	for (let section in enabled(c, 'proxy_ru_rule')) {
		let item = service(first(section.source), channel, explicit), owner = `service rule ${section['.name']}`;
		if (!item) {
			c.log(`${owner}: no such source`);
			continue;
		}
		if (!length(item.sets) || seen[item.source])
			continue;
		seen[item.source] = true;
		push(found[serviceRank(item.source, channel, explicit)], { ...item, section: section, owner: owner });
	}
	for (let item in [ ...found[0], ...found[1], ...found[2], ...found[3], ...found[4] ]) {
		let section = item.section, name = text(section.node), tag = `lc-ru-${item.source}-out`, way = null;
		if (length(filter(item.sets, (entry) => c.sets[entry.tag]))) {
			c.log(`${item.owner}: its lists have the names of another's`);
			continue;
		}
		if (name != null && name != 'main-out') {
			way = target(c, name, section.urltest_nodes, item.owner);
			if (!way)
				c.log(`${item.owner}: its node is gone, it goes the main way`);
		}
		item.way = 'main-out';
		if (way?.node)
			item.way = addNode(c, way.node, tag);
		else if (way?.pool)
			item.way = addPool(c, tag, way.pool, {
				interval: seconds(section.urltest_interval) > 0 ? section.urltest_interval : '180', idle: '1800'
			});
		for (let entry in item.sets)
			addSet(c, entry);
		push(out, item);
	}
	return out;
}

/* ---- routing ---- */

function to(tag, match_) {
	return { ...match_, action: 'route', outbound: tag };
}

function resolveAction(c) {
	return compact({ action: 'resolve', strategy: c.ipv6 ? null : 'ipv4_only' });
}

const TORRENT_MATCHES = [
	{ protocol: [ 'bittorrent' ] },
	{ port_range: [ '6881:6889', '51413:51413' ] },
	TORRENT_HOSTS
];

function denyMatch(rule) {
	let out = {};
	for (let key, value in rule)
		if (MATCHERS[key] || key in [ 'invert', 'rule_set', 'rule_set_ip_cidr_match_source' ])
			out[key] = value;
	return out;
}

function routeRules(c, services, advanced) {
	let rules = [ { inbound: [ 'dns-in' ], action: 'hijack-dns' } ];
	let resolved = false, start = [ to('main-out', { inbound: [ 'delay-in' ] }) ];
	let bypass = flag(c.config.no_proxy_torrents);
	// Some uTP SYNs also parse as empty DNS messages. Test uTP first,
	// then keep the default sniffers (including UDP tracker detection).
	if (bypass)
		push(start, { network: [ 'udp' ], action: 'sniff', sniffer: [ 'bittorrent' ] });
	push(start, { action: 'sniff' });
	if (bypass) {
		// A per-device exit is itself a terminal route. Sniff and apply the
		// exceptions before it, including in Global with a separate UDP exit.
		let blocked = filter(advanced, (r) => r.action == 'reject' || r.outbound == 'block-out');
		// Check explicit denials only for traffic we would send direct.
		// Moving all denials up would break allow-then-deny lists.
		if (length(blocked)) {
			push(start, resolveAction(c), { type: 'logical', mode: 'and', rules: [
				{ type: 'logical', mode: 'or', rules: TORRENT_MATCHES },
				{ type: 'logical', mode: 'or', rules: map(blocked, denyMatch) }
			], action: 'reject' });
			resolved = true;
		}
		c.beforeDevices = [ ...start, ...map(TORRENT_MATCHES, (match_) => to('direct-out', match_)) ];
	}
	else
		push(rules, ...start);
	if (c.sets['direct-domain'])
		push(rules, to('direct-out', { rule_set: [ 'direct-domain' ] }));
	if (!c.selective) {
		if (c.ownUdp)
			push(rules, to('main-udp-out', { network: [ 'udp' ] }));
		return rules;
	}

	if (!resolved)
		push(rules, resolveAction(c));
	push(rules, ...advanced);
	/* Spotify's QUIC breaks in tproxy, its TCP works */
	let spotifyIp = serviceTag('spotify', c.config.update_channel) + '-ip';
	if (c.sets[spotifyIp])
		push(rules, { network: [ 'udp' ], rule_set: [ spotifyIp ], action: 'reject' });
	if (c.russia)
		push(rules, to('direct-out', { domain_suffix: GAME_DOMAINS }));
	push(rules, to('main-out', { domain_suffix: [ DIAGNOSTIC_DOMAIN ] }));
	if (c.sets['proxy-domain'])
		push(rules, to('main-out', { rule_set: [ 'proxy-domain' ] }));
	for (let item in services)
		push(rules, to(item.way, { rule_set: map(item.sets, (entry) => entry.tag) }));
	return rules;
}

/* ---- inbounds and the rest ---- */

/* An option of `infra`; an invalid one is replaced by the default. */
function setting(c, option, reader, fallback) {
	let given = c.infra[option], v = reader(given);
	if (v == null && text(given) != null)
		c.log(`${option} is not valid, ${fallback} is taken`);
	return v ?? fallback;
}

/* An address with a network; the core's system stack needs a second address in it. */
function tunAddress(size, longest) {
	return function(v) {
		let s = prefix(v), parts = split(s ?? '', '/');
		return (s != null && length(iptoarr(parts[0])) == size && int(parts[1]) <= longest) ? s : null;
	};
}

function tunInbound(c) {
	return compact({
		type: 'tun', tag: 'tun-in', interface_name: setting(c, 'tun_name', iface, 'singtun0'),
		address: [
			setting(c, 'tun_addr4', tunAddress(4, 30), '172.19.0.1/30'),
			...(c.ipv6 ? [ setting(c, 'tun_addr6', tunAddress(16, 126), 'fdfe:dcba:9876::1/126') ] : [])
		],
		mtu: setting(c, 'tun_mtu', integer(576, 65535), 9000), auto_route: false,
		endpoint_independent_nat: c.custom ? flag(c.routing.endpoint_independent_nat) : null,
		udp_timeout: c.udpTimeout,
		stack: (c.custom ? oneOf([ 'system', 'gvisor', 'mixed' ])(c.routing.tcpip_stack) : null) ?? 'system'
	});
}

function listener(c, kind, name, fallback, extra) {
	return {
		type: kind, tag: `${name}-in`, listen: '::', listen_port: setting(c, `${name}_port`, port, fallback), ...compact(extra ?? {})
	};
}

function inbounds(c) {
	let has = (kind) => index(c.proxyMode, kind) >= 0, udp = { udp_timeout: c.udpTimeout };
	let list = [
		listener(c, 'direct', 'dns', 5333),
		listener(c, 'mixed', 'mixed', 5330, udp),
		c.custom ? null : { type: 'mixed', tag: 'delay-in', listen: '127.0.0.1', listen_port: 9094 },
		has('redirect') ? listener(c, 'redirect', 'redirect', 5331) : null,
		has('tproxy') ? listener(c, 'tproxy', 'tproxy', 5332, { network: 'udp', ...udp }) : null,
		has('tun') ? tunInbound(c) : null,
		...map(enabled(c, 'server'), (section) => serverInbound(section, c.env))
	];
	return filter(list, (entry) => entry != null);
}

function ntp(c) {
	let given = c.infra.ntp_server;
	if (given == 'nil')
		return null;
	return {
		enabled: true, server: host(given) ?? 'time.apple.com', detour: 'direct-out', domain_resolver: 'default-dns'
	};
}

function cacheFile(c, main) {
	if (c.mode == 'global' && !main.pool)
		return null;
	let file = { enabled: true, path: RUN + '/cache.db', store_fakeip: c.russia ? true : null };
	return !c.custom ? compact(file) : compact({
		...file,
		store_rdrc: flag(c.dns.cache_file_store_rdrc),
		rdrc_timeout: duration(c.dns.cache_file_rdrc_timeout)
	});
}

function customRoute(c) {
	let preferred = strategy(c.routing.domain_strategy);
	let rules = [ { inbound: [ 'dns-in' ], action: 'hijack-dns' }, { action: 'sniff' } ];
	if (preferred != null)
		push(rules, { action: 'resolve', strategy: preferred });
	if (text(c.routing.default_outbound) == null)
		c.log('no default outbound');
	return {
		rules: [ ...rules, ...routingRules(c) ],
		final: outboundRef(c, c.routing.default_outbound, 'default outbound') ?? 'block-out',
		default_domain_resolver: {
			action: 'resolve', server: resolverRef(c, c.routing.default_outbound_dns, 'default outbound DNS') ?? 'default-dns'
		}
	};
}

function ownRoute(c, services, advanced) {
	let resolver = c.russia ? 'russia-dns' : 'default-dns';
	return {
		rules: routeRules(c, services, advanced),
		final: c.russia ? 'direct-out' : 'main-out',
		default_domain_resolver: compact({ server: resolver, strategy: c.ipv6 ? null : 'prefer_ipv4' })
	};
}

/* The config, or null when there is no way out (the log says so). */
export function coreConfig(snapshot, env) {
	let c = open(snapshot, env), main = {}, services = [], advanced = [], resolvers = [], dns, route;
	if (text(c.config.routing_mode) == 'custom_json') {
		c.log('custom JSON is not made here');
		return null;
	}
	if (text(c.config.routing_mode) != null && c.mode != c.config.routing_mode)
		c.log(`the routing mode is not known, ${c.mode} is taken`);
	c.outbounds = [];
	c.endpoints = [];
	c.seen = {};
	c.ruleSets = [];
	c.sets = {};
	addOutbound(c, { type: 'direct', tag: 'direct-out' });
	addOutbound(c, { type: 'block', tag: 'block-out' });

	if (c.custom)
		resolvers = customResolvers(c);
	else {
		main = pickMain(c);
		if (!main)
			return null;
		addMain(c, main);
		addKeywords(c, 'direct-domain', c.snapshot.directList);
		addKeywords(c, 'proxy-domain', c.snapshot.proxyList);
	}
	addRoutingNodes(c);

	if (c.custom) {
		for (let section in enabled(c, 'ruleset'))
			customSet(c, section['.name']);
		dns = customDns(c, resolvers);
		route = customRoute(c);
	}
	else {
		if (c.advanced)
			advanced = routingRules(c);
		if (c.selective)
			services = addServices(c);
		dns = c.russia ? russiaDns(c, services) : globalDns(c);
		if (!c.ipv6)
			dns.strategy = 'ipv4_only';
		if (!length(dns.rules))
			delete dns.rules;
		route = ownRoute(c, services, advanced);
	}
	breakCircles(c);

	let iface_ = iface(c.control.bind_interface);
	let config = compact({
		log: {
			level: oneOf(LOG_LEVELS)(c.config.log_level) ?? 'debug', output: RUN + '/core.log', timestamp: true
		},
		ntp: ntp(c),
		dns: dns,
		inbounds: inbounds(c),
		outbounds: c.outbounds,
		route: compact({
			...route, rule_set: c.ruleSets, default_mark: c.mark,
			default_interface: iface_, auto_detect_interface: iface_ ? null : true
		}),
		experimental: compact({
			clash_api: { external_controller: '127.0.0.1:9090' },
			cache_file: cacheFile(c, main)
		})
	});
	/* the same array: devices may add to it below */
	config.endpoints = c.endpoints;

	protect_dns(config, flag(c.config.dns_through_vpn), c.custom ? config.route.final : 'main-out');
	device_routes(config, filter(sections(c, 'device'), (device) => text(device.vpn_node) != null),
		(name) => (living(c, name) ? addNode(c, name) : null), c.beforeDevices);
	if (!length(config.endpoints))
		delete config.endpoints;
	return config;
};
