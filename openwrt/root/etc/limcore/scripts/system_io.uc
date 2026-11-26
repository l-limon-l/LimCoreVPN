/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * The router itself, as the `io` object the rpcd methods and the core management work through.
 */
'use strict';
import {
	access, chmod, lsdir, lstat, mkdir, open, readfile, readlink, rename, rmdir, stat, unlink
} from 'fs';
import { cursor } from 'uci';

const PACKAGE = 'limcore';
const CAPTURE_LIMIT = 1048576;
let counter = 0;

function quote(word) {
	if (type(word) != 'string' || index(word, '\x00') >= 0)
		die('illegal command argument');
	return "'" + join("'\\''", split(word, "'")) + "'";
}

/* `exec`: the time limit kills the command itself, not only a shell around it. */
function commandLine(argv, opts) {
	let words = [];
	for (let name, value in opts?.env ?? {})
		push(words, quote(name + '=' + value));
	if (length(words))
		unshift(words, 'env');
	for (let word in argv)
		push(words, quote(word));
	return 'exec ' + join(' ', words);
}

/* opts: out (a file for the output), merge (the errors too), env */
function run(argv, timeout, opts) {
	let out = opts?.out ? quote(opts.out) : '/dev/null';
	return system(commandLine(argv, opts) + ' </dev/null >' + out + (opts?.merge ? ' 2>&1' : ' 2>/dev/null'), timeout);
}

function ownPid() {
	return readlink('/proc/self');
}

function read(path, limit) {
	if (limit == null)
		return readfile(path);
	let f = open(path, 'r');
	if (!f)
		return null;
	let data = f.read(limit);
	f.close();
	return data;
}

/* Through a file: popen() has no time limit. opts: quiet (without the errors), limit, env */
function capture(argv, timeout, opts) {
	let path = sprintf('/tmp/.limcore-io.%s.%d', ownPid(), ++counter);
	unlink(path);
	let f = open(path, 'wx', 0600);
	if (!f)
		return { code: -1, out: '' };
	f.close();
	let code = run(argv, timeout, { env: opts?.env, out: path, merge: !opts?.quiet });
	let out = read(path, opts?.limit ?? CAPTURE_LIMIT) ?? '';
	unlink(path);
	return { code: code, out: out };
}

function tail(path, bytes) {
	let f = open(path, 'r');
	if (!f)
		return null;
	f.seek(0, 2);
	let size = f.tell();
	f.seek(size > bytes ? size - bytes : 0, 0);
	let data = f.read(bytes);
	f.close();
	return data ?? '';
}

/* Whole or not at all; the mode is there before the content. */
function write(path, text, mode) {
	let fresh = path + '.limcore-new';
	unlink(fresh);
	let f = open(fresh, 'wx', mode ?? 0644);
	if (!f)
		return false;
	let ok = chmod(fresh, mode ?? 0644) && f.write(text) == length(text);
	ok = f.close() && ok;
	if (ok && rename(fresh, path))
		return true;
	unlink(fresh);
	return false;
}

/* The same file: its writer keeps it open. */
function empty(path) {
	if (!stat(path))
		return true;
	let f = open(path, 'w');
	if (f)
		f.close();
	return !!f;
}

function mkdirs(path) {
	let at = '';
	for (let part in split(path, '/')) {
		if (part === '')
			continue;
		at += '/' + part;
		if (!stat(at))
			mkdir(at, 0755);
	}
	return stat(path)?.type == 'directory';
}

/* A folder with the owner's pid and command line. Answers the function that gives it back, or null. */
function lock(path) {
	for (let attempt = 0; attempt < 2; attempt++) {
		if (mkdir(path, 0700)) {
			write(path + '/owner', sprintf('%s %s', ownPid(), b64enc(read('/proc/self/cmdline', 4096) ?? '')), 0600);
			return function() {
				unlink(path + '/owner');
				rmdir(path);
			};
		}
		let owner = split(read(path + '/owner', 8192) ?? '', ' ');
		if (length(owner) == 2) {
			let cmdline = read('/proc/' + owner[0] + '/cmdline', 4096);
			if (cmdline != null && b64enc(cmdline) === owner[1])
				return null;
		}
		/* the owner is between making the folder and writing its name */
		else if (time() - (stat(path)?.mtime ?? 0) < 60)
			return null;
		unlink(path + '/owner');
		rmdir(path);
	}
	return null;
}

function loaded() {
	let c = cursor();
	c.load(PACKAGE);
	return c;
}

/* { section: { '.type'?, option: value } }, one commit. */
function save(sections) {
	let c = loaded();
	for (let sid, options in sections) {
		if (options['.type'])
			c.set(PACKAGE, sid, options['.type']);
		for (let name, value in options)
			if (name != '.type')
				c.set(PACKAGE, sid, name, value);
	}
	return !!c.commit(PACKAGE);
}

/* Every command is a list of arguments with a time limit in milliseconds. */
export function systemIo() {
	return {
		run: run,
		capture: capture,
		read: read,
		tail: tail,
		write: write,
		empty: empty,
		mkdirs: mkdirs,
		lock: lock,
		save: save,
		stat: (path) => stat(path),
		lstat: (path) => lstat(path),
		executable: (path) => !!access(path, 'x'),
		list: (path) => lsdir(path) ?? [],
		readlink: (path) => readlink(path),
		unlink: (path) => !!unlink(path),
		rename: (from, to) => !!rename(from, to),
		chmod: (path, mode) => !!chmod(path, mode),
		sleep: (ms) => sleep(ms),
		clock: function() {
			let now = clock(true);
			return now[0] * 1000 + int(now[1] / 1000000);
		},
		time: () => time(),
		config: (section, option) => loaded().get(PACKAGE, section, option),
		section: (sid) => loaded().get_all(PACKAGE, sid)
	};
};
