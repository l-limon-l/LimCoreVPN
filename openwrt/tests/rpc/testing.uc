/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * A router made of tables, and the checks of the tests.
 */
'use strict';

let passed = 0, failed = 0;

export function check(name, got, want) {
	let a = sprintf('%J', got), b = sprintf('%J', want);
	if (a === b) {
		passed++;
		return true;
	}
	failed++;
	printf('FAIL %s\n  got  %s\n  want %s\n', name, substr(a, 0, 600), substr(b, 0, 600));
	return false;
};

export function finish(name) {
	printf('%s: %d passed, %d failed\n', name, passed, failed);
	exit(failed ? 1 : 0);
};

/* What no argument of a caller may do, whatever it is. */
export const HOSTILE = [
	null, true, 7, 1.5, [], [ 'direct_list' ], {}, { a: 1 }, '', ' ', "'", '"', '`id`', '$(id)', "'; id; '", 'a\nb', 'a\x00b', '..',
	'../../etc/passwd', '/etc/passwd', '/tmp/../etc/passwd', '-rf', '--help', '\xff\xfe', '\n', 'http://x/', 'file:///etc/passwd',
	join('', map(split(sprintf('%2000s', ''), ''), () => 'A1/'))
];

/*
 * files    path to content, or { data, type, size, mtime, mode, exec, inode, link }
 * run      (argv, io) to { code, out } or a number; the default is 127
 * config   { section: { option: value } }
 * Every command, write and removal is in io.log.
 */
export function fakeIo(given) {
	let files = {}, config = given.config ?? {}, io, now = 1000, locks = {};
	for (let path, f in given.files ?? {})
		files[path] = type(f) == 'string' ? { data: f } : { ...f };

	let stat = function(path) {
		let f = files[path];
		return f ? {
			type: f.type ?? 'file', size: f.size ?? length(f.data ?? ''), mtime: f.mtime ?? 1, inode: f.inode, mode: f.mode
		} : null;
	};
	let command = function(argv, timeout, opts) {
		if (type(argv) != 'array' || !length(argv))
			die('not a list of arguments');
		for (let word in argv)
			if (type(word) != 'string' || index(word, '\x00') >= 0)
				die('illegal command argument');
		if (!(type(timeout) in [ 'int', 'double' ]) || timeout <= 0)
			die('no time limit: ' + argv[0]);
		push(io.log, { argv: argv, timeout: timeout, env: opts?.env, line: join(' ', argv) });
		let answer = given.run ? given.run(argv, io) : 127;
		answer = type(answer) == 'object' ? { ...answer } : { code: answer ?? 127, out: '' };
		now += answer.takes ? min(answer.takes, timeout) : 0;
		if (answer.takes > timeout)
			answer.code = -9;
		return answer;
	};
	io = {
		log: [],
		files: files,
		settings: config,
		run: function(argv, timeout, opts) {
			let answer = command(argv, timeout, opts);
			if (opts?.out)
				files[opts.out] = { data: answer.out ?? '', exec: false };
			return answer.code;
		},
		capture: function(argv, timeout, opts) {
			let answer = command(argv, timeout, opts);
			return { code: answer.code, out: substr(answer.out ?? '', 0, opts?.limit ?? 1048576) };
		},
		read: (path, limit) => {
			let data = files[path]?.data;
			return data == null ? null : substr(data, 0, limit ?? length(data));
		},
		tail: (path, bytes) => {
			let data = files[path]?.data;
			return data == null ? null : substr(data, max(0, length(data) - bytes));
		},
		write: function(path, text, mode) {
			push(io.log, { wrote: path, mode: mode, line: 'write ' + path });
			if (given.readonly)
				return false;
			files[path] = { data: text, mode: mode ?? 0644 };
			return true;
		},
		empty: function(path) {
			push(io.log, { line: 'empty ' + path });
			if (files[path])
				files[path].data = '';
			return !given.readonly;
		},
		mkdirs: function(path) {
			push(io.log, { line: 'mkdirs ' + path });
			return true;
		},
		lock: function(path) {
			if (locks[path] || given.locked)
				return null;
			locks[path] = true;
			return () => { delete locks[path]; };
		},
		save: function(sections) {
			push(io.log, { saved: sections, line: 'save ' + join(',', keys(sections)) });
			if (given.readonly)
				return false;
			for (let sid, options in sections)
				config[sid] = { ...(config[sid] ?? {}), ...options };
			return true;
		},
		stat: stat,
		lstat: (path) => {
			let st = stat(path);
			return st && files[path].link ? { ...st, type: 'link' } : st;
		},
		executable: (path) => !!files[path]?.exec,
		list: (path) => {
			let names = {};
			for (let p in keys(files))
				if (substr(p, 0, length(path) + 1) == path + '/')
					names[split(substr(p, length(path) + 1), '/')[0]] = true;
			return keys(names);
		},
		readlink: (path) => files[path]?.target,
		unlink: function(path) {
			push(io.log, { line: 'unlink ' + path });
			return delete files[path];
		},
		rename: function(from, to) {
			push(io.log, { line: 'rename ' + from + ' ' + to });
			files[to] = files[from];
			delete files[from];
			return true;
		},
		chmod: function(path, mode) {
			if (files[path])
				files[path].exec = (mode & 0100) != 0;
			return !!files[path];
		},
		sleep: (ms) => { now += ms; },
		clock: () => now,
		time: () => int(now / 1000),
		config: (section, option) => config[section]?.[option],
		section: (sid) => config[sid]
	};
	return io;
};

/* The command lines of the log that hold a text. */
export function ran(io, text) {
	return filter(map(filter(io.log, (e) => e.argv), (e) => e.line), (line) => index(line, text) >= 0);
};

export function logged(io, line) {
	return length(filter(io.log, (e) => e.line == line)) > 0;
};

/* Paths written, removed, emptied or renamed. */
export function touched(io) {
	let out = {};
	for (let e in io.log)
		if (!e.argv && !e.saved)
			out[e.line] = true;
	return sort(keys(out));
};
