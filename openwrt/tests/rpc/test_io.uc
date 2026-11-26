/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/* The real io, in the folder of the test. */
'use strict';
import { lsdir, mkdir, readfile, stat, symlink, writefile } from 'fs';
import { systemIo } from '/etc/limcore/scripts/system_io.uc';
import { HOSTILE, check, fakeIo, finish } from '/etc/limcore/scripts/testing.uc';

const DIR = getenv('LIMCORE_TEST_DIR') + '/io';
mkdir(DIR);
let io = systemIo();

check('the fake has the same functions', sort(filter(keys(fakeIo({})), (k) => !(k in [ 'log', 'files', 'settings' ]))), sort(keys(io)));

/* whatever a word holds, the command gets it as it is */
for (let word in filter(HOSTILE, (v) => type(v) == 'string' && index(v, '\x00') < 0))
	check('word ' + substr(word, 0, 20), io.capture([ 'printf', '%s', word ], 5000), { code: 0, out: word });
for (let word in [ null, 7, {}, 'a\x00b' ]) {
	let thrown = false;
	try {
		io.run([ 'echo', word ], 1000);
	}
	catch (e) {
		thrown = true;
	}
	check('refused', thrown, true);
}

check('code', [ io.run([ 'true' ], 1000), io.run([ 'false' ], 1000), io.run([ '/nonexistent' ], 1000) ], [ 0, 1, 127 ]);
check('errors', [ io.capture([ 'ls', '/nonexistent' ], 1000).out != '', io.capture([ 'ls', '/nonexistent' ], 1000, { quiet: true }).out ], [ true, '' ]);
check('limit', io.capture([ 'printf', 'abcdef' ], 1000, { limit: 3 }).out, 'abc');
check('environment', io.capture([ 'sh', '-c', 'echo "$GOMEMLIMIT"' ], 1000, { env: { GOMEMLIMIT: "64MiB'" } }).out, "64MiB'\n");
check('no input', io.run([ 'cat' ], 2000), 0);
let start = io.clock();
check('time limit', io.capture([ 'sleep', '37' ], 400).code < 0, true);
check('in time', io.clock() - start < 3000, true);
check('the command is gone', index(io.capture([ 'ps', 'ax' ], 5000).out, 'sleep 37'), -1);
check('no files left', filter(lsdir('/tmp'), (name) => index(name, '.limcore-io.' + io.readlink('/proc/self') + '.') == 0), []);
check('output file', [ io.run([ 'printf', 'x' ], 1000, { out: DIR + "/o'ut" }), readfile(DIR + "/o'ut") ], [ 0, 'x' ]);

check('write', [ io.write(DIR + '/f', 'one', 0600), readfile(DIR + '/f'), stat(DIR + '/f').mode & 0777 ], [ true, 'one', 0600 ]);
check('write again', [ io.write(DIR + '/f', ''), readfile(DIR + '/f'), stat(DIR + '/f').mode & 0777 ], [ true, '', 0644 ]);
check('write nowhere', io.write(DIR + '/none/f', 'x'), false);
writefile(DIR + '/target', 'target');
symlink(DIR + '/target', DIR + '/link');
check('write over a link', [ io.write(DIR + '/link', 'new'), readfile(DIR + '/target'), io.lstat(DIR + '/link').type ], [ true, 'target', 'file' ]);
let before = stat(DIR + '/target').inode;
check('empty', [ io.empty(DIR + '/target'), stat(DIR + '/target').size, stat(DIR + '/target').inode == before ], [ true, 0, true ]);
check('empty nothing', [ io.empty(DIR + '/none'), io.stat(DIR + '/none') ], [ true, null ]);
check('mkdirs', [ io.mkdirs(DIR + '/a/b/c'), io.mkdirs(DIR + '/a/b/c'), io.mkdirs(DIR + '/f/x') ], [ true, true, false ]);
writefile(DIR + '/log', '0123456789');
check('tail', [ io.tail(DIR + '/log', 3), io.tail(DIR + '/log', 100), io.tail(DIR + '/none', 3) ], [ '789', '0123456789', null ]);
check('read', [ io.read(DIR + '/log', 2), io.read(DIR + '/log'), io.read(DIR + '/none') ], [ '01', '0123456789', null ]);
check('executable', [ io.executable('/bin/sh'), io.executable(DIR + '/log') ], [ true, false ]);
check('unlink, rename', [ io.rename(DIR + '/log', DIR + '/log2'), io.unlink(DIR + '/log2'), io.unlink(DIR + '/log2') ], [ true, true, false ]);

/* ---- lock ---- */

let release = io.lock(DIR + '/lock');
check('lock', [ type(release), io.lock(DIR + '/lock') ], [ 'function', null ]);
release();
release = io.lock(DIR + '/lock');
check('given back', type(release), 'function');
for (let owner in [ '999999 eA==', '1 bm90IGl0' ]) {
	writefile(DIR + '/lock/owner', owner);
	release = io.lock(DIR + '/lock');
	check('left by ' + owner, type(release), 'function');
}
release();
mkdir(DIR + '/lock');
check('being taken', io.lock(DIR + '/lock'), null);

/* ---- settings ---- */

check('save', io.save({ n1: { '.type': 'node', label: "a'b", list: [ 'x', 'y' ] }, config: { core_variant: 'lite' } }), true);
check('config', [ io.config('config', 'core_variant'), io.config('config', 'none'), io.config('none', 'x') ], [ 'lite', null, null ]);
check('section', [ io.section('n1').label, io.section('n1').list, io.section('none') ], [ "a'b", [ 'x', 'y' ], null ]);

finish('system_io');
