/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/* What the router's ucode does not have or does differently: the regex flag `s`, destructuring. */
'use strict';
import { lsdir, readfile } from 'fs';
import { check, finish } from '/etc/limcore/scripts/testing.uc';

/* Where a value cannot have ended, a slash begins a regex. */
const BEFORE_REGEX = '(,=:[!&|?{};+><~^%*-';

/* Code without comments, strings and regexes, and the flags of every regex. */
function scan(code) {
	let bare = '', flags = [], i = 0, n = length(code), last = ';';
	while (i < n) {
		let c = substr(code, i, 1), two = substr(code, i, 2);
		if (two == '/*' || two == '//') {
			let end = index(substr(code, i), two == '/*' ? '*/' : '\n');
			i = end < 0 ? n : i + end + (two == '/*' ? 2 : 0);
			continue;
		}
		let word = match(bare, /(return|in)[ \t\n]*$/);
		if (c == "'" || c == '"' || c == '`' || (c == '/' && (index(BEFORE_REGEX, last) >= 0 || word))) {
			let inClass = false;
			i++;
			for (; i < n; i++) {
				let d = substr(code, i, 1);
				if (d == '\\')
					i++;
				else if (c == '/' && d == '[')
					inClass = true;
				else if (c == '/' && d == ']')
					inClass = false;
				else if (d == c && !inClass)
					break;
			}
			i++;
			if (c == '/') {
				let start = i;
				while (i < n && match(substr(code, i, 1), /[A-Za-z]/))
					i++;
				push(flags, substr(code, start, i - start));
			}
			bare += '0';
			last = '0';
			continue;
		}
		bare += c;
		if (index(' \t\r\n', c) < 0)
			last = c;
		i++;
	}
	return { bare: bare, flags: flags };
}

const DESTRUCTURING = [
	/(^|[^A-Za-z0-9_])(let|const|var)[ \t\n]*[\[{]/,
	/(^|[^A-Za-z0-9_])(let|const|var)[ \t\n][^;(]*,[ \t\n]*[\[{][^;=]*[\]}][ \t\n]*=[^=]/,
	/function[ \t\n]*[A-Za-z0-9_]*[ \t\n]*\([^)]*[\[{]/,
	/\([^()]*[\]}][ \t\n]*\)[ \t\n]*=>/,
	/(^|[;{}])[ \t\n]*\[[^;]*\][ \t\n]*=[^=>]/,
	/\([ \t\n]*\{[^;()]*\}[ \t\n]*=[^=>]/
];

function problems(code) {
	let found = scan(code), out = [];
	for (let flags in found.flags)
		if (index(flags, 's') >= 0)
			push(out, 'flag s');
	for (let pattern in DESTRUCTURING) {
		let hit = match(found.bare, pattern);
		if (hit)
			push(out, 'destructuring: ' + substr(hit[0], 0, 60));
	}
	return out;
}

/* the guard itself */
for (let code in [
	'match(x, /a/s);', 'let r = /[/]x/gs;', 'return /a/is;', 'let [ a, b ] = c;', 'const { a } = b;', 'for (let { a } in b) x();',
	'let x = 1, [ a ] = y;', 'function f({ a }) {}', 'function f(a, [ b ]) {}', 'map(x, ({ a }) => a);', 'map(x, ([ a, b ]) => a);',
	'x();\n[ a, b ] = [ b, a ];', '({ a } = b);', 'let f = (a, { b }) => b;'
])
	check('finds ' + code, length(problems(code)) > 0, true);
for (let code in [
	'match(x, /a/g);', 'let a = [ 1, 2 ], b = { c: 1 };', 'let a = b / c / s;', "let a = 'let [x] = y';", '/* let { a } = b; */', '// /a/s\n',
	'x[a] = b;', 'for (let a in [ 1 ]) f({ b: 1 });', 'return { ...a, b: [ 1 ] };', 'let f = (a, b) => ({ a: b });', 'if (a == "/") b = c;',
	'let a = {}, b = [];', 'f(function(a) { return [ a ]; });', 'x = { [a]: b };', 'if (x in [ 1 ]) a[0] = 1;'
])
	check('passes ' + code, problems(code), []);

const DIR = getenv('LIMCORE_TEST_DIR');
let files = 0;
for (let dir in [ DIR, DIR + '/stub' ])
	for (let name in sort(lsdir(dir)))
		if (match(name, /[.]uc$/)) {
			files++;
			check(name, problems(readfile(dir + '/' + name)), []);
		}
check('files', files >= 16, true);

finish('guard');
