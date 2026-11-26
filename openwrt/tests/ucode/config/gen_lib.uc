/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - helpers of the tests. Copyright (C) 2026 l_limon_l */
'use strict';

let passed = 0, failed = 0;

export function ok(value, name) {
	if (value) {
		passed++;
		return;
	}
	failed++;
	printf('FAIL %s\n', name);
};

export function eq(got, want, name) {
	let a = sprintf('%J', got), b = sprintf('%J', want);
	ok(a == b, a == b ? name : `${name}\n  got  ${a}\n  want ${b}`);
};

export function has(list, item, name) {
	let want = sprintf('%J', item), found = false;
	for (let entry in list ?? [])
		if (sprintf('%J', entry) == want)
			found = true;
	ok(found, found ? name : `${name}\n  no   ${want}\n  in   ${sprintf('%J', list)}`);
};

export function done() {
	printf('%d passed, %d failed\n', passed, failed);
	exit(failed ? 1 : 0);
};

export function byTag(list, tag) {
	return filter(list ?? [], (entry) => entry.tag == tag)[0];
};

/* ---- what the core would refuse in any config ---- */

function references(list, tags, where, problems) {
	for (let tag in list)
		if (!tags[tag])
			push(problems, `${where}: no ${tag}`);
}

function unique(list, where, problems) {
	let tags = {};
	for (let entry in list ?? []) {
		if (type(entry.tag) != 'string' || tags[entry.tag])
			push(problems, `${where}: tag ${entry.tag}`);
		tags[entry.tag] = entry;
	}
	return tags;
}

function circle(tags, edges, where, problems) {
	for (let start in tags) {
		let queue = [ ...edges(tags[start]) ], seen = {};
		for (let i = 0; i < length(queue); i++) {
			if (seen[queue[i]])
				continue;
			seen[queue[i]] = true;
			push(queue, ...edges(tags[queue[i]] ?? {}));
		}
		if (seen[start])
			push(problems, `${where}: ${start} needs itself`);
	}
}

/* Field names to the types they may have anywhere in a config. */
const TYPES = {
	string: [
		'type', 'tag', 'listen', 'final', 'outbound', 'action', 'format', 'url', 'path', 'download_detour', 'detour', 'strategy',
		'interval', 'idle_timeout', 'udp_timeout', 'update_interval', 'bind_interface', 'default_interface', 'level', 'output',
		'interface_name', 'stack', 'external_controller', 'username', 'password', 'override_address', 'client_subnet', 'method',
		'rcode', 'mode', 'default', 'uuid', 'flow', 'private_key', 'certificate_path', 'key_path', 'rdrc_timeout', 'secret',
		'masquerade', 'data_directory', 'x_padding_bytes', 'service_name', 'early_data_header_name', 'congestion_control'
	],
	int: [
		'listen_port', 'server_port', 'mtu', 'tolerance', 'default_mark', 'override_port', 'ip_version', 'rewrite_ttl', 'version',
		'up_mbps', 'down_mbps', 'alterId', 'max_early_data', 'concurrency', 'domain_fronting_port', 'recv_window_conn',
		'recv_window_client', 'max_conn_client', 'alternative_http_port', 'alternative_tls_port'
	],
	bool: [
		'enabled', 'auto_route', 'auto_detect_interface', 'invert', 'timestamp', 'interrupt_exist_connections', 'no_drop', 'disable_cache',
		'disable_expire', 'independent_cache', 'store_rdrc', 'udp_connect', 'udp_disable_domain_unmapping', 'ip_is_private',
		'source_ip_is_private', 'rule_set_ip_cidr_match_source', 'rule_set_ip_cidr_accept_empty', 'endpoint_independent_nat',
		'reuse_addr', 'tcp_fast_open', 'tcp_multi_path', 'udp_fragment', 'ignore_client_bandwidth', 'zero_rtt_handshake', 'padding'
	],
	array: [
		'inbounds', 'outbounds', 'endpoints', 'rules', 'servers', 'rule_set', 'domain', 'domain_suffix', 'domain_keyword', 'domain_regex',
		'source_ip_cidr', 'ip_cidr', 'port', 'source_port', 'port_range', 'source_port_range', 'protocol', 'query_type', 'users',
		'answer', 'ns', 'extra', 'user', 'process_name', 'process_path', 'process_path_regex', 'alpn', 'cipher_suites',
		'padding_scheme', 'inbound'
	],
	object: [ 'log', 'ntp', 'dns', 'route', 'experimental', 'clash_api', 'cache_file', 'tls', 'transport', 'multiplex', 'acme', 'reality', 'ech' ]
};

const TYPE_OF = {};

for (let kind, names in TYPES)
	for (let name in names)
		TYPE_OF[name] = kind;

function walk(v, where, problems) {
	if (type(v) == 'object') {
		for (let name, item in v) {
			if (item === null || item === '' || (type(item) in [ 'array', 'object' ] && !length(item)))
				push(problems, `${where}.${name} is empty`);
			/* a WireGuard peer's, and that of dns_policy */
			let peer = name == 'port' && (index(where, 'peers') >= 0 || item === 53);
			if (TYPE_OF[name] && !peer && type(item) != TYPE_OF[name])
				push(problems, `${where}.${name} is ${type(item)}`);
			walk(item, `${where}.${name}`, problems);
		}
	}
	else if (type(v) == 'array') {
		for (let i = 0; i < length(v); i++) {
			if (type(v[i]) != type(v[0]) && index(where, 'query_type') < 0)
				push(problems, `${where} has items of different types`);
			walk(v[i], `${where}[${i}]`, problems);
		}
	}
	else if (type(v) == 'string' && index(v, '\x00') >= 0)
		push(problems, `${where} has a NUL`);
	return problems;
}

/* Paths the core opens are absolute and do not climb. */
function paths(v, problems) {
	for (let entry in v)
		for (let name in [ 'path', 'certificate_path', 'key_path' ])
			if (entry?.[name] != null && (substr(entry[name], 0, 1) != '/' || index(entry[name], '..') >= 0))
				push(problems, `path ${entry[name]}`);
}

export function inboundProblems(entry) {
	let problems = walk(entry, entry.tag, []);
	paths([ entry.tls ], problems);
	if (!(entry.listen_port >= 1 && entry.listen_port <= 65535) && entry.type != 'tun')
		push(problems, `${entry.tag}: port ${entry.listen_port}`);
	return problems;
};

/* Every outbound tag that anything names is there exactly once. */
export function tagProblems(config) {
	let problems = [], all = [ ...config.outbounds, ...(config.endpoints ?? []) ], ways = unique(all, 'outbounds', problems);
	for (let way in all)
		references([ ...(way.outbounds ?? []), ...(way.detour ? [ way.detour ] : []), ...(way['default'] ? [ way['default'] ] : []) ], ways, way.tag, problems);
	for (let rule in config.route.rules ?? [])
		references(rule.outbound ? [ rule.outbound ] : [], ways, 'rule', problems);
	for (let entry in [ ...(config.dns?.servers ?? []), ...(config.ntp ? [ config.ntp ] : []) ])
		references(entry.detour ? [ entry.detour ] : [], ways, entry.tag ?? 'ntp', problems);
	for (let entry in config.route.rule_set ?? [])
		references(entry.download_detour ? [ entry.download_detour ] : [], ways, entry.tag, problems);
	references([ config.route.final ], ways, 'final', problems);
	return problems;
};

export function problemsOf(config) {
	let problems = walk(config, '', []);
	let ways = unique([ ...config.outbounds, ...(config.endpoints ?? []) ], 'outbounds', problems);
	let servers = unique(config.dns?.servers, 'dns', problems), sets = unique(config.route.rule_set, 'rule-sets', problems);
	unique(config.inbounds, 'inbounds', problems);
	for (let entry in config.inbounds)
		push(problems, ...inboundProblems(entry));
	paths(values(sets), problems);

	let dialed = (way) => [ ...(way.outbounds ?? []), ...(way.detour ? [ way.detour ] : []) ];
	let resolved = (entry) => (entry.domain_resolver ? [ type(entry.domain_resolver) == 'object' ? entry.domain_resolver.server : entry.domain_resolver ] : []);
	for (let tag, way in ways)
		references([ ...dialed(way), ...(way['default'] ? [ way['default'] ] : []) ], ways, tag, problems);
	for (let entry in [ ...values(ways), ...values(servers), ...(config.ntp ? [ config.ntp ] : []) ])
		references(resolved(entry), servers, entry.tag ?? 'ntp', problems);
	for (let entry in [ ...values(servers), ...(config.ntp ? [ config.ntp ] : []) ])
		references(entry.detour ? [ entry.detour ] : [], ways, entry.tag ?? 'ntp', problems);
	for (let entry in values(sets))
		references(entry.download_detour ? [ entry.download_detour ] : [], ways, entry.tag, problems);
	references([ config.route.final ], ways, 'final', problems);
	references([ config.route.default_domain_resolver.server ], servers, 'resolver', problems);
	references(config.dns.final ? [ config.dns.final ] : [], servers, 'dns final', problems);
	circle(ways, dialed, 'outbounds', problems);
	circle(servers, resolved, 'dns', problems);

	let matches;
	matches = function(rule, where) {
		for (let part in rule.rules ?? [])
			matches(part, where);
		references(rule.rule_set ?? [], sets, where, problems);
		let conditions = filter(keys(rule), (name) => !(name in [ 'action', 'outbound', 'server', 'strategy', 'method', 'invert' ]));
		if (!length(conditions) && !(rule.action in [ 'sniff', 'resolve' ]))
			push(problems, `${where} has no conditions`);
	};
	for (let rule in config.route.rules) {
		matches(rule, 'route rule');
		if (rule.action == 'route')
			references([ rule.outbound ], ways, 'route rule', problems);
		else if (rule.outbound != null)
			push(problems, 'route rule: an outbound without its action');
	}
	let byQuery = false, legacy = false;
	for (let rule in config.dns.rules ?? []) {
		matches(rule, 'dns rule');
		if (rule.action == 'route')
			references([ rule.server ], servers, 'dns rule', problems);
		byQuery = byQuery || rule.query_type != null || rule.ip_version != null;
		legacy = legacy || rule.strategy != null || rule.ip_cidr != null || rule.ip_is_private != null ||
			rule.rule_set_ip_cidr_accept_empty != null;
	}
	if (byQuery && legacy)
		push(problems, 'dns rules: the core does not start with both query types and strategies or addresses');
	for (let entry in config.outbounds)
		if (entry.type == 'urltest' && (!length(entry.outbounds) || !entry.tolerance))
			push(problems, `${entry.tag}: a pool without members or tolerance`);
	/* bytes that are no UTF-8 become U+FFFD when printed */
	let printed = sprintf('%J', json(sprintf('%J', config)));
	if (sprintf('%J', json(printed)) != printed)
		push(problems, 'it does not survive JSON');
	return problems;
};

/* ---- values nobody should write ---- */

let long = 'x';

while (length(long) < 5000)
	long += long;

export const HOSTILE = [
	'', 'nil', '0', '1', '-1', '65536', '99999999999999999999999', '1.5', '0x10', 'true', ' ', '"', "a'b;$(reboot)`id`|x", 'a"b\\',
	'a\nb', '1\n', '\x00', 'a\x00b', '\x01\x7f', '../../etc/passwd', '/../../etc/passwd', '/tmp/../x', '%zz', '{"a":1}', '{', '[]', '[[:alpha:]',
	'(', 'a{9999}', '(?=a)', 'ю', '\xff\xfe', 'urltest', 'main-out', 'any-out', 'block-out', 'byedpi-out', 'same', 'direct',
	'::', '1.2.3.4', '1.2.3.4/33', 'https://', 'https://[::1', 'udp://1.1.1.1:99999', 'rcode://success', '10000000000000h', '1ns', '5m', long,
	[], [ '' ], [ 'nil', '' ], [ 'a', 'b' ], [ long, '\x00', 'a\nb' ], [ [ 'a' ] ], [ {} ], {}, true, 7, 1.5, null
];
