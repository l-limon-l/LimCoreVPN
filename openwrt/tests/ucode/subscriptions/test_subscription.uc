#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/* Tests of subscription.uc with uci and the system mocked: ucode test_subscription.uc */
'use strict';

import { popen, readfile } from 'fs';
import {
	curlCommand, deviceModel, groupUrl, md5, mergeEqual, pairNodes, plainMd5, readHeaders, shellQuote, snapshot,
	subscriptions, trafficInfo, update, validator, wgetCommand, xrayServers
} from 'subscription';
import { whole } from 'outbound';
import { check, finish } from 'stub.check';
import { mock } from 'stub.uci';

const ID = '11111111-2222-4333-8444-555555555555';
const URL_A = 'https://a.example.com/sub/S3cr3t-A', URL_B = 'https://b.example.com/S3cr3t-B';
const A = md5(URL_A), B = md5(URL_B);
const XRAY_AGENT = 'v2rayNG/1.9.0', AGENT = 'Wget/1.21 (LimCore, like v2rayN)';

/* ---- the mocked system ---- */

/* A command's words, as sh would see them. */
function words(command) {
	let out = [], word = null, quoted = false, n = length(command);
	for (let i = 0; i < n; i++) {
		let c = substr(command, i, 1);
		if (quoted) {
			if (c == "'")
				quoted = false;
			else
				word += c;
		}
		else if (c == "'") {
			quoted = true;
			word ??= '';
		}
		else if (c == '\\')
			word = (word ?? '') + substr(command, ++i, 1);
		else if (c == ' ' || c == '\n') {
			if (word != null)
				push(out, word);
			word = null;
		}
		else
			word = (word ?? '') + c;
	}
	if (word != null)
		push(out, word);
	return out;
}

/*
 * answers: URL, or "agent URL", to a body, a function of the state, or null for a failure; about: URL to curl's output.
 * state: running (the service runs), dead (the proxy answers nothing while the core runs).
 */
function system_(options) {
	let s;
	s = {
		answers: {}, about: null, running: true, probe: 0, features: { with_quic: true, with_utls: true },
		files: {}, made: 0, calls: [], requests: [], logged: [], forks: 0, failRead: false, failRun: null, ...(options ?? {})
	};
	s.io = {
		run: function(command) {
			s.forks++;
			let w = words(command);
			if (w[0] == '/etc/init.d/limcore') {
				if (w[1] == 'running')
					return s.running ? 0 : 1;
				push(s.calls, w[1]);
				if (w[1] == 'stop')
					s.running = false;
				else if (w[1] == 'start')
					s.running = true;
				return 0;
			}
			if (w[0] == '/sbin/validate_data')
				return 1;
			if (index(command, 'generate_204') >= 0)
				return s.probe;
			let at = index(w, '-qO'), url = w[length(w) - 4], agent = null;
			if (index(w, '--proxy') >= 0) {
				at = index(w, '-o');
				url = w[at - 1];
				agent = w[index(w, '-A') + 1];
			}
			for (let word in w)
				if (index(word, '--user-agent=') == 0)
					agent = substr(word, 13);
			push(s.requests, { url: url, agent: agent, words: w });
			if (s.failRun)
				die(s.failRun);
			let key = agent + ' ' + url, body = (key in s.answers) ? s.answers[key] : s.answers[url];
			if (type(body) == 'function')
				body = body(s);
			if (body == null)
				return 4;
			s.files[w[at + 1]] = body;
			return 0;
		},
		capture: function(command) {
			let w = words(command);
			push(s.requests, { curl: true, words: w });
			return s.about?.[w[length(w) - 2]] ?? '';
		},
		temp: function() {
			let path = '/tmp/t' + ++s.made;
			s.files[path] = '';
			return path;
		},
		read: function(path) {
			if (s.failRead)
				die('read S3cr3t');
			return s.files[path];
		},
		remove: function(path) {
			delete s.files[path];
		},
		exists: (path) => path != '/usr/bin/curl' || s.about != null,
		features: () => s.features,
		model: () => 'Model "X"',
		log: function(line) {
			push(s.logged, line);
		}
	};
	return s;
}

function section(name, kind, options) {
	return { '.name': name, '.type': kind, ...(options ?? {}) };
}

function base(settings, config, urls) {
	return [
		section('infra', 'limcore', { a: '1' }),
		section('config', 'limcore', { routing_mode: 'global', main_node: 'nil', ...(config ?? {}) }),
		section('subscription', 'limcore', { subscription_url: urls ?? [ URL_A ], device_os: 'OpenWrt', ...(settings ?? {}) })
	];
}

/* name: the fragment; host tells servers apart */
function link(name, host, more) {
	return 'trojan://pw@' + host + '.example.com:443' + (more ?? '') + '#' + name;
}

function body(...links) {
	return join('\n', links);
}

function labels(uci) {
	return map(filter(uci.sections(), (s) => s['.type'] == 'node'), (s) => s.label);
}

function named(uci, label) {
	return filter(uci.sections(), (s) => s.label == label)[0];
}

function config(uci, option) {
	return filter(uci.sections(), (s) => s['.name'] == 'config')[0][option];
}

function run(uci, s, only) {
	s.calls = [];
	s.logged = [];
	s.requests = [];
	return update(uci, s.io, only);
}

/* A configuration that already has what the subscription answers. */
function started(answers, sections) {
	let uci = mock(sections ?? base()), s = system_({ answers: answers });
	update(uci, s.io);
	uci.commits = 0;
	uci.moves = 0;
	return { uci: uci, s: s };
}

/* ---- sources ---- */

/* The flags of every regex literal of a source. */
function regexFlags(source) {
	let out = [], previous = '(', n = length(source);
	for (let i = 0; i < n; i++) {
		let c = substr(source, i, 1), two = substr(source, i, 2);
		if (two == '/*' || two == '//') {
			let end = index(substr(source, i + 2), two == '/*' ? '*/' : '\n');
			i += end + (two == '/*' ? 3 : 2);
			continue;
		}
		if (c in [ "'", '"', '`' ]) {
			for (i = i + 1; i < n && substr(source, i, 1) != c; i++)
				if (substr(source, i, 1) == '\\')
					i++;
		}
		else if (c == '/' && index('(,=:[!&|?{};', previous) >= 0) {
			for (i = i + 1; i < n && substr(source, i, 1) != '/'; i++)
				if (substr(source, i, 1) == '\\')
					i++;
			let flags = '';
			while (i + 1 < n && index('abcdefghijklmnopqrstuvwxyz', substr(source, i + 1, 1)) >= 0)
				flags += substr(source, ++i, 1);
			push(out, flags);
		}
		if (c != ' ' && c != '\t' && c != '\n')
			previous = c;
	}
	return out;
}

check('the scanner', regexFlags("a(/x\\/s/gi, '/y/s'); /* z(/q/s) */ b = c / d / e; let f = /[^\\/]/s; // (/w/s)\n!/v/"), [ 'gi', 's', '' ]);
for (let name in [ 'link', 'outbound', 'subscription', 'update_subscriptions' ]) {
	let flags = regexFlags(readfile(sourcepath(0, true) + '/' + name + '.uc'));
	check('no s flag in ' + name, length(filter(flags, (f) => index(f, 's') >= 0)), 0);
	check('literals found in ' + name, length(flags) >= { link: 5, outbound: 6, subscription: 7, update_subscriptions: 0 }[name], true);
}
check('whole', map([ 'a', 'a\nb', 'a\n', '\na', 'b' ], (s) => whole(s, /^a$/)), [ true, false, false, false, false ]);

/* ---- pure parts ---- */

for (let t in [ '', 'a', 'abc', 'message digest', 'привет 🇫🇮', 'a\x00b',
	'1234567890123456789012345678901234567890123456789012345', '12345678901234567890123456789012345678901234567890123456',
	'1234567890123456789012345678901234567890123456789012345678901234', sprintf('%200s', 'x') ]) {
	let p = popen('printf %s ' + shellQuote(t) + ' | md5sum', 'r'), want = substr(p.read('all'), 0, 32);
	p.close();
	check('plain md5 of ' + length(t) + ' bytes', plainMd5(t), index(t, '\x00') >= 0 ? md5(t) : want);
	check('md5 agrees', md5(t), plainMd5(t));
}

const NASTY = [ 'x', "a'b", "''", '"', '$(id)', '`id`', 'a\nb', '\\', "\\'", '; rm -rf x', '--post-file=/etc/shadow', '', ' ', '*', '&&', 'é' ];
for (let t in NASTY) {
	let p = popen('printf "%s|" ' + shellQuote(t) + ' end', 'r'), got = p.read('all');
	p.close();
	check(sprintf('quote %J', t), got, t + '|end|');
}
check('quote drops NUL', shellQuote('a\x00b'), "'ab'");

/* the real shell runs the real commands, with the program replaced by one that prints its arguments */
function argumentsOf(command, program) {
	command = replace(replace(command, program, 'sh -c \'printf "%s|" "$@" >&3\' sh'), '( ulimit -f 16384;', '(');
	let p = popen('{ ' + command + '; } 3>&1', 'r'), out = p.read('all');
	p.close();
	return out;
}
for (let t in NASTY) {
	check(sprintf('wget %J', t), argumentsOf(wgetCommand('http://x/' + t, t, [ 'x-hwid: ' + t ], '/tmp/' + t), 'exec /usr/bin/wget'),
		'-qO|/tmp/' + t + '|--header=x-hwid: ' + t + '|--user-agent=' + t + '|--timeout=10|http://x/' + t + '|');
	check(sprintf('curl %J', t), argumentsOf(curlCommand('http://x/' + t, t, [ 'x-hwid: ' + t ]), '/usr/bin/curl'),
		'-s|-g|-L|-D|-|-o|/dev/null|-H|x-hwid: ' + t + '|-A|' + t + '|--max-time|10|http://x/' + t + '|');
}

for (let t in [
	[ [ 'ASUSRT-AX53U' ], 'ASUS RT-AX53U' ], [ [ 'ASUSTUF-AX3000' ], 'ASUS TUF-AX3000' ], [ [ 'ASUS RT-AX53U' ], 'ASUS RT-AX53U' ],
	[ [ null, '', "\n", 'Second\x00' ], 'Second' ], [ [ 'a "b"\nc' ], 'a bc' ], [ [ null, [], '""' ], 'OpenWrt' ], [ [ 'SMART-X' ], 'SMART-X' ],
	[ [ 'ASUSROG-X' ], 'ASUS ROG-X' ], [ [ 'ASUSGT-X' ], 'ASUS GT-X' ]
])
	check(sprintf('model %J', t[0]), deviceModel(t[0]), t[1]);

for (let t in [
	[ null, '' ], [ 'upload=1; download=2; total=3; expire=4', '1 2 3 4' ], [ 'download=5', '0 5 0 0' ], [ 'total=1.5; expire=', '0 0 1 0' ], [ 'x\nupload=1;total=1\n2', '0 0 0 0' ], [ 'rubbish', '0 0 0 0' ],
	[ 'TOTAL = 7 ;expire=', '0 0 7 0' ]
])
	check(sprintf('traffic %J', t[0]), trafficInfo(t[1] === '' ? null : t[0]), t[1]);

for (let t in [
	[ 'HTTP/1.1 200 OK\r\nProfile-Title: My\r\nsubscription-userinfo: total=9\r\n\r\n', { title: 'My', info: '0 0 9 0' } ],
	[ 'HTTP/2 200 \r\nprofile-title: base64:' + b64enc('Имя\n') + '\r\n', { title: 'Имя', info: '' } ],
	[ 'HTTP/1.1 200 OK\r\nprofile-title: base64:!!!\r\n', { title: '', info: '' } ],
	[ 'HTTP/1.1 301 M\r\nprofile-title: Old\r\n\r\nHTTP/1.1 200 OK\r\nx: y\r\n', { title: '', info: '' } ],
	[ 'HTTP/1.1 404 N\r\nprofile-title: T\r\n', null ], [ '', null ], [ null, null ], [ 'rubbish\x00\n:::', null ]
])
	check(sprintf('headers %J', t[0]), readHeaders(t[0]), t[1]);

check('group URL', [ groupUrl('https://x/y#frag#2'), groupUrl('https://x/y'), groupUrl('') ], [ 'https://x/y', 'https://x/y', '' ]);

let subs = subscriptions(mock(base({ hwid: 'H', subscription_hwid: [ B + ' own', 'broken' ] }, { hwid: 'C' },
	[ URL_A + '#one', URL_A + '#two', URL_B, 'https://u:p@c.example.com/x' ])));
check('subscriptions', map(subs, (x) => [ x.url, x.hash, x.name, x.hwid ]), [
	[ URL_A, A, 'a.example.com', 'H' ], [ URL_B, B, 'b.example.com', 'own' ],
	[ 'https://u:p@c.example.com/x', md5('https://u:p@c.example.com/x'), 'c.example.com', 'H' ] ]);
check('automatic hwid is stable and has the mobile format', subscriptions(mock(base(null, { hwid: 'router-id' })))[0].hwid, 'e0949735991617dc');
check('one URL as a string', length(subscriptions(mock(base(null, null, URL_A)))), 1);

let forks = 0;
let valid = validator({ run: function() { forks++; return 1; } });
for (let t in [ [ 's.example.com', true ], [ 'x_y.example.com', true ], [ '192.0.2.1', true ], [ '2001:db8::1', true ], [ '::', true ],
	[ '1:2', false ], [ '999.1.1.1', false ], [ 'a b', false ], [ "a'$(id)", false ], [ 'пример.example.com', false ], [ 'a\x00b', false ], [ 'a\nb c', false ], [ 'a.b\n', false ] ])
	check('host ' + t[0], valid('host', t[0]), t[1]);
check('no forks for those', forks, 0);
valid('host', 'a..b');
valid('host', 'a..b');
check('a doubtful host is asked about once', forks, 1);
check('ports', map([ '0', '1', '65535', '65536', '', 'x', '-1', '1 ', '443\nx' ], (p) => valid('port', p)),
	[ true, true, true, false, false, false, false, false, false ]);

/* ---- Xray configs ---- */

function outbound(tag, host) {
	return { tag: tag, protocol: 'trojan', settings: { servers: [ { address: host + '.example.com', port: 443, password: 'pw' } ] } };
}

function single(name, host) {
	return { remarks: name, outbounds: [ outbound('proxy', host), { tag: 'direct', protocol: 'freedom' } ] };
}

function pool(name, ...hosts) {
	return {
		remarks: name, outbounds: map(hosts, (host) => outbound('p-' + host, host)),
		routing: { rules: [ { balancerTag: 'b' } ], balancers: [ { tag: 'b', selector: [ 'p-' ] } ] }
	};
}

/* two members that are the same server */
const twice = pool('T', 'a', 'b');
twice.outbounds[1].settings = twice.outbounds[0].settings;

const ENV = { features: {}, log: () => null };
let x = xrayServers([ single('One', 'a'), single('One', 'a'), single('One', 'b'), single('One', 'c'), pool('Pool', 'a', 'b'), pool('Pool', 'c', 'd'),
	5, null, { remarks: 'none', outbounds: [] } ], ENV);
check('xray servers', map(x.nodes, (n) => [ n.label, n.type, n.member_of ?? n.group_members ]), [
	[ 'One', 'trojan', null ], [ 'One · 2', 'trojan', null ], [ 'One · 3', 'trojan', null ],
	[ 'Pool', 'urltest', [ 'Pool · p-a', 'Pool · p-b' ] ], [ 'Pool · p-a', 'trojan', 'Pool' ], [ 'Pool · p-b', 'trojan', 'Pool' ],
	[ 'Pool · 2', 'urltest', [ 'Pool · 2 · p-c', 'Pool · 2 · p-d' ] ],
	[ 'Pool · 2 · p-c', 'trojan', 'Pool · 2' ], [ 'Pool · 2 · p-d', 'trojan', 'Pool · 2' ] ]);
x = xrayServers([ { remarks: 'Limit reached', outbounds: [ { tag: 'proxy', protocol: 'vless', settings: { vnext: [
	{ address: '0.0.0.0', port: 1, users: [ { id: '00000000-0000-0000-0000-000000000000' } ] } ] } } ] } ], ENV);
check('xray message', x, { nodes: [], messages: [ 'Limit reached' ] });
check('xray pool without a name', map(xrayServers([ pool(null, 'a', 'b') ], ENV).nodes, (n) => n.label),
	[ 'a.example.com:443', 'a.example.com:443 · a.example.com:443', 'a.example.com:443 · b.example.com:443' ]);

check('equal nodes merge', map(mergeEqual([ { type: 'trojan', label: 'x', address: 'a' }, { type: 'trojan', label: 'y', address: 'a' },
	{ type: 'trojan', label: 'z', address: 'b' } ]), (n) => n.label), [ 'x', 'z' ]);

/* ---- pairing ---- */

function node(label, host, more) {
	return { type: 'trojan', label: label, address: host, port: '443', ...(more ?? {}) };
}

function have(name, label, host, more) {
	return { '.name': name, ...node(label, host, more) };
}

const N1 = md5('1'), N2 = md5('2'), N3 = md5('3');
for (let t in [
	[ 'same', [ have(N1, '1', 'a'), have(N2, '2', 'b') ], [ node('1', 'a'), node('2', 'b') ], [ N1, N2 ], [] ],
	[ 'rename keeps the section', [ have(N1, '1', 'a') ], [ node('2', 'a') ], [ N1 ], [] ],
	[ 'names swapped', [ have(N1, '1', 'a'), have(N2, '2', 'b') ], [ node('1', 'b'), node('2', 'a') ], [ N2, N1 ], [] ],
	[ 'server changed under the name', [ have(N1, '1', 'a') ], [ node('1', 'z') ], [ N1 ], [] ],
	[ 'added and removed', [ have(N1, '1', 'a'), have(N2, '2', 'b') ], [ node('2', 'b'), node('3', 'c') ], [ N2, N3 ], [ N1 ] ],
	[ 'a renamed server goes before a new one of its name', [ have(N1, '1', 'a') ], [ node('1', 'z'), node('2', 'a') ],
		[ md5(sprintf('%J', { address: 'z', label: '1', port: '443', type: 'trojan' })), N1 ], [] ],
	[ 'older versions\' names', [ have('old', '1', 'a') ], [ node('1', 'a') ], [ 'old' ], [] ],
	[ 'absent and empty are equal', [ have('old', '9', 'a', { tls_sni: '', transport: null }) ], [ node('1', 'a') ], [ 'old' ], [] ],
	[ 'a member is not the same server', [ have('old', '9', 'a', { member_of: 'P' }) ], [ node('1', 'a') ], [ N1 ], [ 'old' ] ],
	[ 'of two on one server, the one with the label', [ have('k', '2', 'a') ], [ node('1', 'a', { ws_path: '/1' }), node('2', 'a', { ws_path: '/2' }) ],
		[ N1, 'k' ], [] ],
	[ 'the same label twice', [], [ node('1', 'a'), node('1', 'b') ],
		[ N1, md5(sprintf('%J', { address: 'b', label: '1', port: '443', type: 'trojan' })) ], [] ],
	[ 'nothing before', [], [ node('1', 'a') ], [ N1 ], [] ],
	[ 'pools: the one with the same members', [ have('p', 'P', null, { type: 'urltest', group_members: [ 'm' ] }), have('m', 'm', 'a', { member_of: 'P' }) ],
		[ { type: 'urltest', label: 'X', group_members: [ 'n' ] }, node('n', 'b', { member_of: 'X' }),
		  { type: 'urltest', label: 'Q', group_members: [ 'q' ] }, node('q', 'a', { member_of: 'Q' }) ],
		[ md5('X'), md5('n'), 'p', 'm' ], [] ]
]) {
	let plan = pairNodes(t[1], t[2], {});
	check('pair: ' + t[0], [ plan.names, plan.remove ], [ t[3], t[4] ]);
}
let taken = { [N1]: true };
let content = md5(sprintf('%J', { address: 'a', label: '1', port: '443', type: 'trojan' }));
check('taken name: md5 of the contents', pairNodes([], [ node('1', 'a') ], taken).names, [ content ]);
check('then a counter', pairNodes([], [ node('1', 'a') ], { ...taken, [content]: true }).names, [ content + '_2' ]);

/* ---- updates ---- */

let w = started({ [URL_A]: b64enc(body(link('One', 'a'), link('Two', 'b', '?insecure=1'), 'vless://' + ID + '@c.example.com?security=tls#V')) });
check('first update', labels(w.uci), [ 'One', 'Two', 'V' ]);
check('it reloads', [ w.s.calls, w.s.logged ], [ [ 'reload' ], [ 'a.example.com: 3 nodes, 3 new, 0 removed' ] ]);
check('no files stay', w.s.files, {});
check('order of requests', map(w.s.requests, (r) => [ r.agent, r.url ]), [ [ XRAY_AGENT, URL_A ], [ AGENT, URL_A ] ]);
check('section names', map([ 'One', 'Two' ], (l) => named(w.uci, l)['.name']), [ md5('One'), md5('Two') ]);
check('node options', [ named(w.uci, 'V').packet_encoding, named(w.uci, 'V').grouphash, named(w.uci, 'V').tls_insecure ], [ 'xudp', A, null ]);
check('headers', filter(w.s.requests[0].words, (word) => index(word, '--header') == 0),
	[ '--header=x-device-os: OpenWrt', '--header=x-device-model: Model X' ]);
check('main node stays nil', config(w.uci, 'main_node'), 'nil');

check('unchanged update', [ run(w.uci, w.s), w.s.calls, w.uci.commits, w.uci.moves ], [ true, [], 0, 0 ]);

let one = named(w.uci, 'One');
one.folder = 'f';
one.bind_interface = 'wan2';
one.stale = 'x';
w.s.answers[URL_A] = body(link('Renamed', 'a'), link('Two', 'b', '?insecure=1'), 'vless://' + ID + '@c.example.com?security=tls#V');
run(w.uci, w.s);
check('rename keeps the section and the user\'s options',
	[ named(w.uci, 'Renamed')['.name'], one.folder, one.bind_interface, one.stale ], [ md5('One'), 'f', 'wan2', null ]);
check('the dropped option reloads', w.s.calls, [ 'reload' ]);
w.s.answers[URL_A] = replace(w.s.answers[URL_A], 'Renamed', 'Again');
check('a rename alone does not reload', [ run(w.uci, w.s), w.s.calls, w.uci.commits ], [ true, [], 2 ]);

w.s.answers[URL_A] = body('vless://' + ID + '@c.example.com?security=tls#V', link('Again', 'a'), link('Two', 'b', '?insecure=1'));
run(w.uci, w.s);
check('reorder', [ labels(w.uci), w.s.calls ], [ [ 'V', 'Again', 'Two' ], [] ]);

w.s.answers[URL_A] = body(link('Two', 'b', '?insecure=1'), link('New', 'n'));
run(w.uci, w.s);
check('add and remove', [ labels(w.uci), w.s.calls ], [ [ 'Two', 'New' ], [ 'reload' ] ]);

for (let t in [ null, '', '<html>S3cr3t</html>', 'rubbish', '{}', '[]', 'trojan://@x', '\x00\x01' ]) {
	w.s.answers[URL_A] = t;
	check(sprintf('failed group keeps its nodes: %J', t), [ run(w.uci, w.s), labels(w.uci), w.s.calls ], [ false, [ 'Two', 'New' ], [] ]);
}
w.s.answers[URL_A] = body('vless://00000000-0000-0000-0000-000000000000@0.0.0.0:0#Device%20limit');
check('a message keeps the nodes and is logged', [ run(w.uci, w.s), labels(w.uci), w.s.logged[0] ],
	[ false, [ 'Two', 'New' ], 'a.example.com: the provider says: Device limit' ]);

for (let t in [ [ '', [ URL_A, URL_A, URL_A + '/raw' ] ], [ '<html>', [ URL_A, URL_A, URL_A + '/raw' ] ], [ 'rubbish', [ URL_A, URL_A ] ] ]) {
	w.s.answers = { [URL_A]: t[0], [URL_A + '/raw']: link('Raw', 'r') };
	run(w.uci, w.s);
	check(sprintf('raw after %J', t[0]), map(w.s.requests, (r) => r.url), t[1]);
}
check('raw gave the nodes', labels(w.uci), [ 'Raw' ]);

/* Settings */
w = started({ [URL_A]: body(link('T', 'a'), 'vless://' + ID + '@c.example.com#Plain') },
	base({ allow_insecure: '1', packet_encoding: 'none', user_agent: "My'$(id)\n", hwid: "h'w\r\nx: y" }));
check('allow_insecure only with TLS', [ named(w.uci, 'T').tls_insecure, named(w.uci, 'Plain').tls_insecure ], [ '1', null ]);
check('packet encoding', [ named(w.uci, 'T').packet_encoding, named(w.uci, 'Plain').packet_encoding ], [ null, 'none' ]);
check('user agent and hwid', [ w.s.requests[1].agent, filter(w.s.requests[1].words, (word) => index(word, 'hwid') > 0) ],
	[ "My'$(id)", [ "--header=x-hwid: h'wx: y" ] ]);

w = started({ [URL_A]: link('Mobile', 'a') }, base({ device_os: '' }, { hwid: 'router-id' }));
check('default device profile uses the Android agent and reads the response once',
	[ labels(w.uci), map(w.s.requests, (request) => request.agent) ], [ [ 'Mobile' ], [ XRAY_AGENT ] ]);
check('default device headers', filter(w.s.requests[0].words, (word) => index(word, '--header') == 0), [
	'--header=x-hwid: e0949735991617dc', '--header=x-device-os: Android',
	'--header=x-device-model: Android', '--header=x-ver-os: 15'
]);

let mobile = mock(base({ device_os: 'android', device_model: 'Pixel 8', device_os_version: '16',
	user_agent: 'Mobile test', hwid: 'common', subscription_hwid: [ A + ' per-subscription' ], update_via_proxy: '1' }));
let mobileIo = system_({ about: {}, answers: { [URL_A]: link('Mobile', 'a') } });
check('mobile profile works via proxy', update(mobile, mobileIo.io), true);
for (let request in mobileIo.requests) {
	let headers = [];
	for (let i = 1; i < length(request.words); i++)
		if (request.words[i - 1] == '-H')
			push(headers, request.words[i]);
	check('same custom device on metadata and body requests', [ request.words[index(request.words, '-A') + 1], headers ],
		[ 'Mobile test', [ 'x-hwid: per-subscription', 'x-device-os: Android', 'x-device-model: Pixel 8', 'x-ver-os: 16' ] ]);
}

for (let url in [ '--post-file=/etc/shadow', 'file:///etc/shadow', 'ftp://x/', "http://x/\nfoo", 'http://x/ y' ]) {
	let uci = mock(base(null, null, [ url ])), s = system_();
	check(sprintf('refused URL %J', url), [ update(uci, s.io), s.requests ], [ false, [] ]);
}

/* Two groups */
let sections = [ ...base(null, { main_node: 'own2' }, [ URL_A, URL_B ]),
	section('own1', 'node', { type: 'socks', label: 'Own1', address: 'x', port: '1' }), section('rule1', 'rule', { a: 'b' }),
	section('gone1', 'node', { type: 'socks', label: 'Gone', grouphash: 'ffff', address: 'x', port: '1' }),
	section('own2', 'node', { type: 'socks', label: 'Own2', address: 'x', port: '1' }), section('rule2', 'rule', {}) ];
w = started({ [URL_A]: body(link('A1', 'a'), link('Same', 'b')), [URL_B]: body(link('Same', 'b'), link('B1', 'c')) }, sections);
check('order of groups', labels(w.uci), [ 'Own1', 'Own2', 'A1', 'Same', 'Same', 'B1', 'Gone' ]);
check('other sections keep their places among themselves', map(filter(w.uci.sections(), (s) => s['.type'] != 'node'), (s) => s['.name']),
	[ 'infra', 'config', 'subscription', 'rule1', 'rule2' ]);
check('other sections do not move', [ w.uci.sections()[4]['.name'], w.uci.sections()[7]['.name'] ], [ 'rule1', 'rule2' ]);
check('own nodes are untouched', filter(w.uci.sections(), (s) => s['.name'] == 'own1')[0],
	section('own1', 'node', { type: 'socks', label: 'Own1', address: 'x', port: '1' }));
check('main node untouched', config(w.uci, 'main_node'), 'own2');
let sames = map(filter(w.uci.sections(), (s) => s.label == 'Same'), (s) => s['.name']);
check('one label in two groups', [ sames[0], sames[1] != sames[0] ], [ md5('Same'), true ]);
w.s.answers[URL_A] = null;
w.s.answers[URL_B] = body(link('B1', 'c'), link('Same', 'b'));
check('one group failed', [ run(w.uci, w.s), labels(w.uci), w.s.calls ],
	[ true, [ 'Own1', 'Own2', 'A1', 'Same', 'B1', 'Same', 'Gone' ], [] ]);
check('section names last', sort(map(filter(w.uci.sections(), (s) => s.label == 'Same'), (s) => s['.name'])), sort(sames));
check('only one subscription', [ run(w.uci, w.s, B), uniq(map(w.s.requests, (r) => r.url)) ], [ true, [ URL_B ] ]);
check('unknown subscription', [ run(w.uci, w.s, 'ffff'), length(w.s.requests) ], [ false, 0 ]);
w = started({}, base(null, null, []));
check('no subscriptions', run(w.uci, w.s), false);

/* Titles */
w = started({ [URL_A]: link('A1', 'a'), [URL_B]: link('B1', 'b') }, base({ subscription_title: [ B + ' Old title', 'ffff gone' ] }, null, [ URL_A, URL_B ]));
w.s.about = { [URL_A]: 'HTTP/1.1 200 OK\nprofile-title: My VPN\nsubscription-userinfo: upload=1; total=5\n' };
run(w.uci, w.s);
let about = w.uci.sections()[2];
check('titles', [ about.subscription_title, about.subscription_info, w.s.calls ], [ [ A + ' My VPN', B + ' Old title' ], [ A + ' 1 0 5 0' ], [] ]);
w.s.about = {};
run(w.uci, w.s);
check('a failed fetch keeps them', [ about.subscription_title, about.subscription_info ], [ [ A + ' My VPN', B + ' Old title' ], [ A + ' 1 0 5 0' ] ]);
w.s.about = { [URL_A]: 'HTTP/1.1 200 OK\n\n' };
run(w.uci, w.s);
check('an answer without them drops them', [ about.subscription_title, about.subscription_info ], [ [ B + ' Old title' ], null ]);

/* A subscription refresh replaces an old loopback destination under the same label. */
let rerouted = pool('Geo', 'east', 'west');
push(rerouted.outbounds, outbound('spare', 'backup'), { tag: 'loop', protocol: 'loopback', settings: { inboundTag: 'retry' } });
rerouted.routing.balancers[0].fallbackTag = 'loop';
push(rerouted.routing.balancers, { tag: 'backup', selector: [ 'spare' ] });
unshift(rerouted.routing.rules, { inboundTag: [ 'retry' ], balancerTag: 'backup' });
w = started({ [XRAY_AGENT + ' ' + URL_A]: sprintf('%J', [ single('Geo', 'backup') ]) });
let geoName = md5('Geo');
w.s.answers[XRAY_AGENT + ' ' + URL_A] = sprintf('%J', [ rerouted ]);
check('route the refreshed subscription through its ordinary pool', [ run(w.uci, w.s), labels(w.uci), w.uci.get('limcore', geoName, 'type') ],
	[ true, [ 'Geo', 'Geo · p-east', 'Geo · p-west' ], 'urltest' ]);

/* Pools of Xray */
w = started({ [XRAY_AGENT + ' ' + URL_A]: sprintf('%J', [ pool('P', 'a', 'b'), pool('Q', 'b', 'a'), single('S', 'a') ]), [URL_A]: link('never', 'z') });
check('two balancers over one server', labels(w.uci), [ 'P', 'P · p-a', 'P · p-b', 'Q', 'Q · p-b', 'Q · p-a', 'S' ]);
check('one request was enough', length(w.s.requests), 1);
let before = map(filter(w.uci.sections(), (s) => s['.type'] == 'node'), (s) => s['.name']);
check('unchanged pools do not reload', [ run(w.uci, w.s), w.s.calls, w.uci.commits ], [ true, [], 0 ]);
w.s.answers[XRAY_AGENT + ' ' + URL_A] = sprintf('%J', [ pool('P new', 'a', 'b'), pool('Q', 'b', 'a'), single('S', 'a') ]);
run(w.uci, w.s);
check('renamed pool keeps its sections', map(filter(w.uci.sections(), (s) => s['.type'] == 'node'), (s) => s['.name']), before);
check('and does not reload', [ labels(w.uci)[1], w.s.calls ], [ 'P new · p-a', [] ]);

/* Names of Xray servers stay as listed, links with one server do not */
w = started({ [XRAY_AGENT + ' ' + URL_A]: sprintf('%J', [ single('S1', 'a'), single('S2', 'a'), single('S2', 'a'), single('S2', 'b'), twice ]) });
check('two names of one server', labels(w.uci), [ 'S1', 'S2', 'S2 · 2', 'T', 'T · p-a', 'T · p-b' ]);
check('a pool keeps both members', named(w.uci, 'T').group_members, [ 'T · p-a', 'T · p-b' ]);
check('unchanged, no reload', [ run(w.uci, w.s), w.s.calls, w.uci.commits ], [ true, [], 0 ]);
w.s.answers[XRAY_AGENT + ' ' + URL_A] = sprintf('%J', [ twice, single('S2', 'b'), single('S2', 'a'), single('S1', 'a') ]);
before = named(w.uci, 'S1')['.name'];
check('each name keeps its section', [ run(w.uci, w.s), named(w.uci, 'S1')['.name'] ], [ true, before ]);
w = started({ [URL_A]: body(link('S1', 'a'), link('S2', 'a')) });
check('links of one server are one', labels(w.uci), [ 'S1' ]);

/* References */
let pools = (option, list) => ({ main_node: 'urltest', main_urltest_nodes: list, ...option });
for (let t in [
	[ 'main gone', { main_node: 'gone', main_udp_node: 'gone' }, { main_node: md5('One'), main_udp_node: md5('One') } ],
	[ 'udp same', { main_node: 'gone', main_udp_node: 'same' }, { main_node: md5('One'), main_udp_node: 'same' } ],
	[ 'nil', { main_node: 'nil', main_udp_node: 'nil' }, { main_node: 'nil', main_udp_node: 'nil' } ],
	[ 'there', { main_node: md5('Two') }, { main_node: md5('Two') } ],
	[ 'pool loses a member', pools({}, [ 'gone', md5('Two') ]), pools({}, [ md5('Two') ]) ],
	[ 'emptied pool', pools({}, [ 'gone' ]), pools({}, [ md5('One'), md5('Two') ]) ],
	[ 'udp pool', { main_node: 'nil', main_udp_node: 'urltest', main_udp_urltest_nodes: [ 'gone' ] },
		{ main_node: 'nil', main_udp_node: 'urltest', main_udp_urltest_nodes: [ md5('One'), md5('Two') ] } ],
	[ 'pool not selected', { main_node: md5('One'), main_urltest_nodes: [ 'gone' ] }, { main_node: md5('One'), main_urltest_nodes: [ 'gone' ] } ],
	[ 'custom', { routing_mode: 'custom', main_node: 'gone', main_udp_node: 'gone' }, { routing_mode: 'custom', main_node: 'gone', main_udp_node: 'gone' } ]
]) {
	w = started({ [URL_A]: body(link('One', 'a'), link('Two', 'b')) }, base(null, t[1]));
	let got = {};
	for (let option in t[2])
		got[option] = config(w.uci, option);
	check('references: ' + t[0], got, t[2]);
}
w = started({ [XRAY_AGENT + ' ' + URL_A]: sprintf('%J', [ pool('P', 'a', 'b'), single('S', 'c') ]) }, base(null, pools({}, [ 'gone' ])));
check('an emptied pool gets no members of groups', config(w.uci, 'main_urltest_nodes'), [ md5('P'), md5('S') ]);

/* ---- the snapshot ---- */

let S = (more) => [ section('n1', 'node', { label: 'L', grouphash: A, type: 'trojan', ...(more ?? {}) }),
	section('p', 'node', { label: 'P', grouphash: A, type: 'urltest', group_members: [ more?.label ?? 'L' ] }), section('subscription', 'limcore', {}) ];
check('snapshot: label', snapshot(S()) == snapshot(S({ label: 'M' })), true);
check('snapshot: option', snapshot(S()) == snapshot(S({ port: '1' })), false);
check('snapshot: order', snapshot(S()) == snapshot(reverse(S())), true);
check('snapshot: title', snapshot(S()) == snapshot([ ...slice(S(), 0, 2), section('subscription', 'limcore', { subscription_title: [ 'x' ] }) ]), true);

/* ---- the core ---- */

/* dead: nothing comes while the core runs */
const BEHIND = (s) => s.running ? null : link('One', 'a');
for (let t in [
	[ 'failed download never stops the VPN', {}, {}, BEHIND, [], false ],
	[ 'still nothing', {}, {}, () => null, [], false ],
	[ 'update_via_proxy', { update_via_proxy: '1' }, {}, BEHIND, [], false ],
	[ 'the core does not run', {}, { running: false }, () => null, [], false ],
	[ 'the proxy answers', {}, { probe: 0 }, BEHIND, [], false ]
]) {
	let uci = mock(base(t[1])), s = system_({ probe: 4, answers: { [URL_A]: t[3] }, ...t[2] });
	check('core: ' + t[0], [ update(uci, s.io), s.calls, s.files ], [ t[5], t[4], {} ]);
}
{
	let uci = mock(base({ update_via_proxy: '1' })), s = system_({ about: {}, answers: { [URL_A]: link('One', 'a') } });
	check('proxy download succeeds', update(uci, s.io), true);
	check('metadata and all bodies use SOCKS with remote DNS', length(s.requests) >= 3 && length(filter(s.requests, (r) => index(r.words, 'socks5h://127.0.0.1:9094') < 0)) == 0, true);
}
for (let t in [ 'set', 'commit' ]) {
	let uci = mock(base()), s = system_({ probe: 4, answers: { [URL_A]: BEHIND } });
	uci.failOn = t;
	check('core: unchanged after an error in ' + t, [ update(uci, s.io), s.calls, s.files, uci.commits ], [ false, [], {}, 0 ]);
	check('the error is logged without its text', index(join('\n', s.logged), 'S3cr3t'), -1);
	uci = mock(base());
	s = system_({ answers: { [URL_A]: link('One', 'a') } });
	uci.failOn = t;
	check('core: no reload after an error in ' + t, [ update(uci, s.io), s.calls ], [ false, [] ]);
}
for (let t in [ 'features', 'model', 'log', 'remove' ]) {
	let uci = mock(base()), s = system_({ probe: 4, answers: { [URL_A]: () => null } }), old = s.io[t];
	s.io[t] = function(...args) {
		die('S3cr3t');
		return old(...args);
	};
	check('core: unchanged when ' + t + ' throws', [ update(uci, s.io), s.calls ], [ false, [] ]);
}
for (let t in [ { failRead: true }, { failRun: 'S3cr3t' } ]) {
	let s = system_({ answers: { [URL_A]: link('One', 'a') }, ...t });
	check(sprintf('files go when reading throws %J', t), [ update(mock(base()), s.io), s.files, s.made > 0 ], [ false, {}, true ]);
	check('and nothing secret is logged', index(join('\n', s.logged), 'S3cr3t'), -1);
}
let s0 = system_({ answers: { [URL_A]: 'hysteria2://pw@h.example.com#H' }, features: null }), u0 = mock(base());
check('unknown features lose no nodes', [ update(u0, s0.io), labels(u0) ], [ true, [ 'H' ] ]);
/* rpcd's answer while the core is being replaced or gave no version: no tags, no version */
for (let f in [ { core_type: null, version: null, available_cores: [] }, { core_type: 'singbox', version: null } ]) {
	let s = system_({ answers: { [URL_A]: 'hysteria2://pw@h.example.com#H' }, features: f }), u = mock(base());
	check(sprintf('a core without a version loses no nodes %J', f), [ update(u, s.io), labels(u) ], [ true, [ 'H' ] ]);
}
let sq = system_({ answers: { [URL_A]: 'hysteria2://pw@h.example.com#H' }, features: { core_type: 'singbox', version: '1.14.3' } }), uq = mock(base());
update(uq, sq.io);
check('a known core without QUIC still skips them', labels(uq), []);

/* ---- secrets and hostile answers ---- */

let hostile = [];
for (let i = 0; i < 300; i++)
	push(hostile, 'nosuch://S3cr3t@' + i, 'vless://S3cr3t' + i + '@bad host:1#S');
let hs = system_({ about: { [URL_A]: 'HTTP/1.1 200 OK\nprofile-title: T\x1b[31m\n' }, answers: { [URL_A]: body(...hostile, link('Ok', 'a')) } });
let hu = mock(base({ hwid: 'S3cr3t-HW' }));
check('hostile body', [ update(hu, hs.io), labels(hu) ], [ true, [ 'Ok' ] ]);
check('the log is short and holds no secret', [ length(hs.logged) < 25, index(join('\n', hs.logged), 'S3cr3t') ], [ true, -1 ]);

let label = "x\n' ; $(id) \\ \" ](#";
let lu = mock(base()), ls = system_({ answers: { [URL_A]: sprintf('%J', { outbounds: [
	{ type: 'trojan', tag: label, server: 's.example.com', server_port: 443, password: "p'\n$(id)" } ] }) } });
check('hostile label', [ update(lu, ls.io), labels(lu), whole(join('', map(lu.sections(), (s) => s['.name'])), /^[a-z0-9_]+$/) ],
	[ true, [ replace(label, "\n", '') ], true ]);

/* ---- size ---- */

function many(n, prefix) {
	let out = [];
	for (let i = 0; i < n; i++)
		push(out, 'vless://' + ID + '@h' + i + '.example.com:443?security=reality&pbk=K&sid=ab&sni=s.example.com&type=ws&path=%2Fp#' + prefix + i);
	return body(...out);
}
let big = system_({ answers: { [URL_A]: b64enc(many(2000, 'Node%20')) } }), bu = mock(base());
let t0 = clock();
update(bu, big.io);
let t1 = clock();
check('2000 nodes', [ length(labels(bu)), big.forks < 10 ], [ 2000, true ]);
big.forks = 0;
check('2000 nodes again', [ run(bu, big), big.calls, big.forks < 10 ], [ true, [], true ]);
big.answers[URL_A] = many(2000, 'Renamed%20');
check('2000 renamed', [ run(bu, big), big.calls, length(labels(bu)) ], [ true, [], 2000 ]);
let t2 = clock();
let first = (t1[0] - t0[0]) + (t1[1] - t0[1]) / 1e9, rest = (t2[0] - t1[0]) + (t2[1] - t1[1]) / 1e9;
printf('2000 nodes: first %.2f s, unchanged and renamed %.2f s\n', first, rest);
check('in good time', first < 20 && rest < 30, true);

let xs = [];
for (let i = 0; i < 2000; i++)
	push(xs, single('Same name', 'h' + i % 1500));
let same = system_({ answers: { [URL_A]: sprintf('%J', xs) } }), su = mock(base());
t0 = clock();
update(su, same.io);
t1 = clock();
check('2000 configs of one name', length(labels(su)), 1500);
check('in good time too', t1[0] - t0[0] < 20, true);

finish('test_subscription');
