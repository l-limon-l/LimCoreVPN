#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * Table tests of migrate_config.uc over a mocked uci: each case runs twice, the second
 * run must not write anything.   ucode tests/test_migrate.uc
 */

'use strict';

import { readfile, writefile, unlink, rmdir, mkdtemp, dirname } from 'fs';

const here = dirname(SCRIPT_NAME);
const dir = mkdtemp('/tmp/limcore-migrate.XXXXXX');
const state = `${dir}/uci.json`;
let failed = 0, passed = 0;

// Modules are looked up next to the script
writefile(`${dir}/migrate.uc`, readfile(`${here}/../../root/etc/limcore/scripts/migrate_config.uc`));
writefile(`${dir}/uci.uc`, readfile(`${here}/mock/uci.uc`));

function run(data, fail) {
	writefile(state, sprintf('%J', { data, log: [], fail: fail ?? [] }));
	let code = system(`UCI_STATE=${state} ucode ${dir}/migrate.uc 2>${dir}/err`);
	let result = json(readfile(state));
	result.code = code;
	result.err = readfile(`${dir}/err`);
	return result;
}

function check(name, got, want) {
	if (sprintf('%J', got) == sprintf('%J', want)) {
		passed++;
		return;
	}
	failed++;
	print(`FAIL ${name}\n  got  ${sprintf('%J', got)}\n  want ${sprintf('%J', want)}\n`);
}

// A config that needs no migration, with the sections of a case over it
function base(extra) {
	let data = {
		config: { '.type': 'limcore', main_node: 'nil', log_level: 'warn' },
		infra: { '.type': 'limcore', mixed_port: '5330' },
		subscription: { '.type': 'limcore', auto_update: '0' },
		server: { '.type': 'limcore', log_level: 'warn' },
		migration: { '.type': 'limcore' }
	};
	for (let name, s in extra) {
		data[name] ??= {};
		for (let option, value in s)
			data[name][option] = value;
	}
	return data;
}

const COMSS = 'https://dns.comss.one/dns-query';

// [ name, sections over the base, what differs after the migration (null: the option is gone) ]
const CASES = [
	[ 'nothing to do', {}, {} ],
	[ 'levels kept', { config: { log_level: 'debug' }, server: { log_level: 'error' } }, {} ],
	[ 'routing_port all', { config: { routing_port: 'all' } }, { config: { routing_port: null } } ],
	[ 'routing_port kept', { config: { routing_port: 'common' } }, {} ],
	[ 'routing_port of another section', { control: { '.type': 'limcore', routing_port: 'all' } }, {} ],
	[ 'subscription filters', { subscription: { filter_nodes: 'blacklist', filter_keywords: [ 'a', 'b' ] } },
		{ subscription: { filter_nodes: null, filter_keywords: null } } ],
	[ 'byedpi', { config: { byedpi_enabled: '1', byedpi_cmd_opts: '-x', byedpi_block_quic: '1', byedpi_udp_over_tcp: '0' }, infra: { byedpi_gid: '5' } },
		{ config: { byedpi_enabled: null, byedpi_cmd_opts: null, byedpi_block_quic: null, byedpi_udp_over_tcp: null }, infra: { byedpi_gid: null } } ],
	[ 'zapret', { config: { zapret_enabled: '1', zapret_cmd_opts: '-x', zapret_qnum: '1', zapret_mark: '2', zapret_voice: '0' } },
		{ config: { zapret_enabled: null, zapret_cmd_opts: null, zapret_qnum: null, zapret_mark: null, zapret_voice: null } } ],
	[ 'app auto update', { config: { app_auto_update: '1', app_auto_update_days: '1', app_auto_update_hour: '3' } },
		{ config: { app_auto_update: null, app_auto_update_days: null, app_auto_update_hour: null } } ],
	[ 'china', { config: { routing_mode: 'bypass_cn', china_dns_server: '223.5.5.5' }, routing: { '.type': 'limcore', bypass_cn_traffic: '0' } },
		{ config: { routing_mode: 'global', china_dns_server: null }, routing: { bypass_cn_traffic: null } } ],
	[ 'iran', { config: { routing_mode: 'bypass_ir', iran_dns_server: 'wan' } }, { config: { routing_mode: 'global', iran_dns_server: null } } ],
	[ 'russia kept', { config: { routing_mode: 'proxy_banned_ru' } }, {} ],
	[ 'same names elsewhere stay', { n: { '.type': 'node', filter_nodes: 'x', byedpi_enabled: '1', byedpi_gid: '1' } }, {} ],
	[ 'dns 1', { config: { russia_dns_server: '83.220.169.155' } }, { config: { russia_dns_server: COMSS } } ],
	[ 'dns 2', { config: { russia_dns_server: '212.109.195.93' } }, { config: { russia_dns_server: COMSS } } ],
	[ 'dns 3', { config: { russia_dns_server: 'https://xbox-dns.ru/dns-query' } }, { config: { russia_dns_server: COMSS } } ],
	[ 'dns kept', { config: { russia_dns_server: '77.88.8.8' } }, {} ],
	[ 'ping', { config: { ping_url: 'https://limcore.org/ping/' } }, { config: { ping_url: 'https://www.gstatic.com/generate_204' } } ],
	[ 'ping kept', { config: { ping_url: 'https://example.org/' } }, {} ],
	[ 'main node, urltest', { config: { main_node: 'byedpi-out', main_urltest_nodes: [ 'n' ] }, n: { '.type': 'node' } }, { config: { main_node: 'urltest' } } ],
	[ 'main node, empty urltest', { config: { main_node: 'byedpi-out', main_urltest_nodes: [] }, n: { '.type': 'node' } }, { config: { main_node: 'n' } } ],
	[ 'main node, first node', { config: { main_node: 'zapret-out' }, r: { '.type': 'routing_node' }, g: { '.type': 'node', member_of: 'wg' }, b: { '.type': 'node' }, a: { '.type': 'node' } },
		{ config: { main_node: 'b' } } ],
	[ 'main node, only group members', { config: { main_node: 'zapret-out' }, g: { '.type': 'node', member_of: 'wg' } }, { config: { main_node: 'nil' } } ],
	[ 'main node, no nodes', { config: { main_node: 'byedpi-out' } }, { config: { main_node: 'nil' } } ],
	[ 'main udp node', { config: { main_udp_node: 'zapret-out' } }, { config: { main_udp_node: 'same' } } ],
	[ 'rule', { r: { '.type': 'proxy_ru_rule', node: 'byedpi-out', other: 'zapret-out' } }, { r: { node: 'main-out', other: 'direct-out' } } ],
	[ 'same options elsewhere', { r: { '.type': 'routing_node', node: 'byedpi-out', main_node: 'zapret-out' } }, { r: { node: 'direct-out', main_node: 'direct-out' } } ],
	[ 'routing', { r: { '.type': 'routing_rule', outbound: 'zapret-out' }, routing: { '.type': 'limcore', default_outbound: 'byedpi-out' } },
		{ r: { outbound: 'direct-out' }, routing: { default_outbound: 'direct-out' } } ],
	[ 'list', { r: { '.type': 'routing_rule', outbound: [ 'a', 'byedpi-out', 'b', 'zapret-out', 'direct-out' ] } }, { r: { outbound: [ 'a', 'direct-out', 'b' ] } } ],
	[ 'list of a rule', { r: { '.type': 'proxy_ru_rule', node: [ 'byedpi-out', 'x', 'main-out' ] } }, { r: { node: [ 'main-out', 'x' ] } } ],
	[ 'other lists stay', { r: { '.type': 'routing_rule', domain: [ 'a', 'a' ] } }, {} ],
	[ 'part of a value stays', { r: { '.type': 'routing_rule', label: 'my byedpi-out' } }, {} ],
	[ 'everything at once', {
		config: { main_node: 'byedpi-out', main_udp_node: 'byedpi-out', routing_port: 'all', zapret_mark: '1', russia_dns_server: '83.220.169.155' },
		a: { '.type': 'node', label: 'A' }, r: { '.type': 'proxy_ru_rule', node: 'zapret-out' }
	}, {
		config: { main_node: 'a', main_udp_node: 'same', routing_port: null, zapret_mark: null, russia_dns_server: COMSS },
		r: { node: 'main-out' }
	} ]
];

for (let c in CASES) {
	let before = base(c[1]), want = base(c[1]);
	for (let name, s in c[2])
		for (let option, value in s) {
			if (value == null)
				delete want[name][option];
			else
				want[name][option] = value;
		}

	let same = sprintf('%J', before) == sprintf('%J', want);
	let first = run(before);
	check(`${c[0]}: errors`, [ first.code, first.err ], [ 0, '' ]);
	check(c[0], first.data, want);
	check(`${c[0]}: commits`, length(filter(first.log, (l) => l == 'commit limcore')), same ? 0 : 1);
	if (!same)
		check(`${c[0]}: committed`, first.committed, want);
	check(`${c[0]}: second run`, run(first.data).log, []);
}

let bare = run({ config: { '.type': 'limcore' }, server: { '.type': 'limcore' } });
check('absent levels and section', bare.data, {
	config: { '.type': 'limcore', log_level: 'debug' },
	server: { '.type': 'limcore', log_level: 'warn' },
	migration: { '.type': 'limcore' }
});
check('absent levels and section: log', bare.log, [ 'set migration', 'set config.log_level', 'set server.log_level', 'commit limcore' ]);
check('other sections are not invented', run({}).data, { migration: { '.type': 'limcore' } });

// One call fails: the rest is done and committed
const OLD = { '.type': 'limcore', routing_port: 'all', byedpi_enabled: '1', main_node: 'byedpi-out', ping_url: 'https://limcore.org/ping/' };
const NEW = { '.type': 'limcore', main_node: 'nil', ping_url: 'https://www.gstatic.com/generate_204', log_level: 'debug' };
const flat = (s) => sort(map(keys(s), (k) => `${k}=${s[k]}`));

for (let call in [ 'set migration', 'set config.log_level', 'delete config.routing_port', 'delete config.byedpi_enabled', 'set config.ping_url', 'set config.main_node' ]) {
	let option = split(call, '.')[1];
	let want = { ...NEW };
	if (option)
		want[option] = OLD[option];
	if (want[option] == null)
		delete want[option];

	let r = run({ config: { ...OLD } }, [ call ]);
	check(`failed ${call}: code`, r.code, 0);
	check(`failed ${call}: the rest`, flat(r.committed?.config ?? {}), flat(want));
	check(`failed ${call}: section`, r.committed?.migration != null, call != 'set migration');
}
check('no config', run(null).log, []);
check('failed commit', run({}, [ 'commit limcore' ]).code, 0);

for (let file in [ 'err', 'uci.json', 'uci.uc', 'migrate.uc' ])
	unlink(`${dir}/${file}`);
rmdir(dir);
print(`test_migrate: ${passed} passed, ${failed} failed\n`);
exit(failed ? 1 : 0);
