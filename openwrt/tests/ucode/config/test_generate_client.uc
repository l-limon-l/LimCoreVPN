#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - end to end test of generate_client.uc with stub uci, ubus and system folders. Copyright (C) 2026 l_limon_l
 *
 * ucode -S -L <folder> test_generate_client.uc <folder>
 */
'use strict';

import { access, chmod, lsdir, mkdir, readfile, unlink, writefile } from 'fs';
import { ok, eq, done, byTag, problemsOf } from 'gen_lib';

const HERE = ARGV[0], ROOT = `${HERE}/test_root`, OUT = `${ROOT}/out.json`, RUN = `${ROOT}/var/run/limcore`;

for (let folder in [ '', '/var', '/var/run', '/var/run/limcore', '/etc', '/etc/limcore', '/etc/limcore/resources', '/usr', '/usr/bin', '/bin dir' ])
	mkdir(ROOT + folder);

for (let name in lsdir(RUN))
	unlink(`${RUN}/${name}`);
for (let path in [ `${ROOT}/usr/bin/sing-box`, OUT, `${OUT}.new`, `${ROOT}/calls`, `${ROOT}/injected` ])
	unlink(path);

/* A core that takes everything but what is named in `refuses`, and writes down what it was asked. */
function core(path, refuses) {
	writefile(path, join('\n', [
		'#!/bin/sh',
		`echo "$0 $1 $2 $(basename "$3")" >> '${ROOT}/calls'`,
		'echo noise; echo noise >&2',
		'[ "$1 $2" = "check -c" ] || exit 2',
		`grep -q '${refuses}' '${ROOT}'"$3" && exit 1`,
		`[ -s '${ROOT}'"$3" ]`, ''
	]));
	chmod(path, 0755);
}

function quote(s) {
	return "'" + replace(s, /'/g, "'\\''") + "'";
}

/* Runs the generator over these sections; { code, out, err, file }. */
function run(sections, args, env) {
	let set = {
		LIMCORE_TEST_ROOT: ROOT, LIMCORE_TEST_UCI: `${ROOT}/uci.json`, LIMCORE_CORE_OUT: OUT, LIMCORE_TEST_WAN_DNS: '9.9.9.9 8.8.4.4', ...(env ?? {})
	};
	writefile(`${ROOT}/uci.json`, sections == null ? '' : sprintf('%J', sections));
	let names = join(' ', map(keys(set), (name) => `${name}=${quote(set[name])}`)), words = join(' ', map(args ?? [], (s) => quote(s)));
	let code = system([ '/bin/sh', '-c', `cd ${quote(HERE)} && env ${names} timeout 20 ucode -S -L ${quote(HERE)} -L ${quote(HERE + '/gen_stub')} ` +
		`generate_client.uc ${words} > ${quote(ROOT + '/stdout')} 2> ${quote(ROOT + '/stderr')}` ]);
	return { code: code, out: readfile(`${ROOT}/stdout`), err: readfile(`${ROOT}/stderr`), file: readfile(OUT) };
}

function calls() {
	let text = trim(readfile(`${ROOT}/calls`) ?? '');
	unlink(`${ROOT}/calls`);
	return length(text) ? split(text, '\n') : [];
}

function trojan(name) {
	return { '.name': name, '.type': 'node', type: 'trojan', label: name, address: `${name}.example.com`, port: '443', password: 'p', tls: '1' };
}

function settings(options, more) {
	return [
		{ '.name': 'config', '.type': 'limcore', main_node: 'a', ...(options ?? {}) },
		{ '.name': 'infra', '.type': 'limcore', redirect_port: '5331', tproxy_port: '5332' },
		trojan('a'), trojan('b'), ...(more ?? [])
	];
}

const REALITY = {
	...trojan('r'), tls_reality: '1', tls_reality_public_key: 'QGg8AFRn6qKfTB7cT3FWH1WGx3np-OKzlNuQUrqIBmI', tls_sni: 'x.y'
};

/* ---- the file ---- */

writefile(`${ROOT}/etc/limcore/resources/direct_list.txt`, 'vk\n');
writefile(`${ROOT}/etc/limcore/resources/proxy_list.txt`, 'tube\r\n');
let got = run(settings());
eq([ got.code, got.out, got.err ], [ 0, '', '' ], 'a config is written without a word');
let config = json(got.file);
eq(problemsOf(config), [], 'and it holds together');
eq(config.dns.servers[0].server, '9.9.9.9', 'the first WAN resolver');
eq(config.route.rule_set[0].rules, [ { domain_keyword: [ 'vk' ] } ], 'the direct list');
eq(config.route.rule_set[1].rules, [ { domain_keyword: [ 'tube' ] } ], 'the proxy list');
eq(got.file, sprintf('%.J\n', config), 'its format');
eq(run(settings()).file, got.file, 'again the same bytes');
eq(access(`${OUT}.new`), null, 'no draft stays');
eq(calls(), [], 'nothing was asked of the core');
for (let dns in [ 'off', 'die', '' ])
	eq(json(run(settings(), [], { LIMCORE_TEST_WAN_DNS: dns }).file).dns.servers[0].server, '8.8.8.8', `no WAN resolver: ${dns}`);
eq(run(settings(), [], { LIMCORE_CORE_OUT: '' }).code, 0, 'the default place');
ok(length(readfile(`${RUN}/core.json`)) > 100, 'the default place has it');

for (let channel, path in { release: 'routing/ai.srs', dev: 'routing-dev/ai/chatgpt.srs' }) {
	const made = run(settings({ update_channel: channel }, [ { '.name': 'ai1', '.type': 'proxy_ru_rule', enabled: '1', source: 'ai' } ]));
	eq(json(made.file).route.rule_set[2].url, 'https://limcore.cc/updates/' + path, 'channel from UCI: ' + channel);
}

/* ---- whole or nothing ---- */

writefile(OUT, 'old');
got = run(settings({ main_node: null }));
eq([ got.code, got.file ], [ 0, 'old' ], 'no main node: exit 0, the old file stays');
ok(index(got.err, 'no main node') >= 0, 'no main node: a warning');
got = run([]);
eq([ got.code, got.file ], [ 0, 'old' ], 'no settings at all');
got = run(null);
eq([ got.code, got.file ], [ 1, 'old' ], 'settings that cannot be read: exit 1');
ok(index(got.err, 'cannot read the settings') >= 0, 'settings that cannot be read: a message');
got = run(settings(), [], { LIMCORE_TEST_NO_RENAME: '1' });
eq([ got.code, got.file, access(`${OUT}.new`) ], [ 1, 'old', null ], 'a failed rename: exit 1, no draft');
got = run(settings(), [], { LIMCORE_CORE_OUT: `${ROOT}/no/such/folder/out.json` });
eq([ got.code, got.file ], [ 1, 'old' ], 'no folder: exit 1');
ok(index(got.err, 'cannot write') >= 0, 'no folder: a message');
got = run(settings(), [ 'nonsense; id' ]);
eq([ got.code, got.file, got.out ], [ 1, 'old', '' ], 'an unknown argument');
got = run(settings({ main_node: 'x\ny\x1b[31m' }));
eq([ got.code, length(split(trim(got.err), '\n')) ], [ 0, 1 ], 'a log line is one line');

/* ---- accepts() ---- */

let asking = settings({ main_node: 'r' }, [ REALITY ]);
let fingerprint = () => json(readfile(OUT)).outbounds[2].tls.utls.fingerprint;
eq([ run(asking).code, fingerprint(), calls() ], [ 0, 'edge', [] ], 'without a core every answer is no');
eq(access(`${RUN}/reality-hybrid`), null, 'and it is not kept');

core(`${ROOT}/var/run/nocore`, 'NOTHING');
/* only the stub has this core, so the command cannot run: no answer, and none is kept */
eq([ run(settings({ main_node: 'r', custom_core_path: '/var/run/nocore' }, [ REALITY ])).code, fingerprint(), access(`${RUN}/reality-hybrid`) ], [ 0, 'edge', null ], 'a core that does not run has not answered');
unlink(`${ROOT}/var/run/nocore`);

const CORE = `${ROOT}/bin dir/core'$(touch injected);x`;
core(CORE, 'NOTHING');
let own = settings({ main_node: 'r', custom_core_path: CORE }, [ REALITY ]);
got = run(own);
eq([ got.code, got.out, got.err, fingerprint() ], [ 0, '', '', 'chrome' ], 'the custom core says yes, in silence');
eq(calls(), [ `${CORE} check -c reality-hybrid.check.json` ], 'it was asked once');
eq([ access(`${HERE}/injected`), access(`${ROOT}/injected`) ], [ null, null ], 'its path is not a command');
eq(access(`${RUN}/reality-hybrid.check.json`), null, 'the sample does not stay');
let kept = readfile(`${RUN}/reality-hybrid`);
ok(index(kept, `${CORE} `) == 0 && match(trim(kept), / [0-9]+ [0-9]+\|1$/), `the answer is kept: ${kept}`);
eq([ run(own).code, fingerprint(), calls() ], [ 0, 'chrome', [] ], 'the same binary is not asked again');

core(CORE, 'support_x25519mlkem768');
eq([ run(own).code, fingerprint(), length(calls()) ], [ 0, 'edge', 1 ], 'another binary is asked again, and refuses');
eq(substr(trim(readfile(`${RUN}/reality-hybrid`)), -2), '|0', 'no is kept too');
eq([ run(own).code, fingerprint(), calls() ], [ 0, 'edge', [] ], 'and not asked again');
for (let junk in [ '', 'x', '|', `${split(kept, '|')[0]}|7`, 'a|b|c' ]) {
	writefile(`${RUN}/reality-hybrid`, junk);
	eq([ run(own).code, length(calls()) ], [ 0, 1 ], `a broken answer: ${junk}`);
}
for (let path in [ 'relative/core', '/no/such', `${ROOT}/bin dir`, [ 'a' ], '', "/x'; touch injected" ])
	eq([ run(settings({ main_node: 'r', custom_core_path: path }, [ REALITY ])).code, fingerprint(), calls() ], [ 0, 'edge', [] ], `no core at ${path}`);

/* ---- probe and speed test ---- */

writefile(OUT, 'old');
got = run(settings({ main_node: null }), [ 'probe' ]);
config = json(got.out);
eq([ got.code, got.err, got.file ], [ 0, '', 'old' ], 'probe: no main node needed, no file');
eq(map(config.outbounds, (entry) => entry.tag), [ 'direct-out', 'cfg-a-out', 'cfg-b-out' ], 'probe: all nodes');
eq([ config.experimental.clash_api.external_controller, config.inbounds ], [ '127.0.0.1:9092', null ], 'probe: defaults');
config = json(run(settings(), [ 'probe', '9999', '8888' ]).out);
eq([ config.experimental.clash_api.external_controller, config.inbounds[0].listen_port, length(config.inbounds[0].users) ],
	[ '127.0.0.1:9999', 8888, 2 ], 'probe: ports');
config = json(run(settings(), [ 'probe', 'x;y', '0' ]).out);
eq([ config.experimental.clash_api.external_controller, config.inbounds ], [ '127.0.0.1:9092', null ], 'probe: ports that are none');
for (let only, want in { 'b': [ 'cfg-b-out' ], ' b  a gone ': [ 'cfg-b-out', 'cfg-a-out' ], 'gone': [], '  ': [ 'cfg-a-out', 'cfg-b-out' ] })
	eq(slice(map(json(run(settings(), [ 'probe' ], { LIMCORE_PROBE_ONLY: only }).out).outbounds, (entry) => entry.tag), 1), want, `probe: only "${only}"`);

for (let target, want in { 'a': 'cfg-a-out', 'direct': 'direct-out', 'nil': 'direct-out', 'gone': 'cfg-a-out', 'urltest': 'cfg-urltest-out' }) {
	config = json(run(settings({ main_urltest_nodes: [ 'a', 'gone', 'b' ] }), [ 'speedtest', '5555', target ]).out);
	eq([ config.route.final, config.inbounds[0].listen_port ], [ want, 5555 ], `speedtest: ${target}`);
}
eq(byTag(config.outbounds, 'cfg-urltest-out').outbounds, [ 'cfg-a-out', 'cfg-b-out' ], 'speedtest: the main pool');
for (let options, want in { 'a': [ 'cfg-a-out' ], 'urltest': [ 'cfg-urltest-out', [ 'cfg-b-out' ] ] }) {
	config = json(run(settings({ main_node: options, main_urltest_nodes: 'b' }), [ 'speedtest', '5555' ]).out);
	eq([ config.route.final, byTag(config.outbounds, config.route.final).outbounds ], [ want[0], want[1] ], `speedtest of the main node: ${options}`);
}
for (let mode in [ 'proxy_banned_ru', 'bypass_cn', 'bypass_ir', 'global', 'custom', 'custom_json', 'nonsense' ]) {
	got = run(settings({ routing_mode: mode, ping_url: 'https://example.com/204' }), [ 'probe', '9999', '8888' ]);
	eq([ got.code, got.err, length(json(got.out).inbounds[0].users) ], [ 0, '', 2 ], `probe in ${mode}`);
	got = run(settings({ routing_mode: mode }), [ 'speedtest' ]);
	eq([ got.code, got.err, json(got.out).route.final ], [ 0, '', 'cfg-a-out' ], `speedtest in ${mode}`);
}
eq([ run(settings({ routing_mode: 'custom_json' })).code, readfile(OUT) ], [ 0, 'old' ], 'custom_json: no file');
config = json(run(settings({ main_node: null }), [ 'speedtest' ]).out);
eq([ config.route.final, config.inbounds[0].listen_port, config.route.default_mark ], [ 'direct-out', 5340, 100 ], 'speedtest: no main node');
eq(json(run(settings({ main_node: 'gone' }), [ 'speedtest' ]).out).outbounds[1].type, 'block', 'speedtest: a main node that is gone is never direct');
eq(run(null, [ 'probe' ]).code, 1, 'probe: settings that cannot be read');
eq(readfile(OUT), 'old', 'and the file was never touched');

done();
