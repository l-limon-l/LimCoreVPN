/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - fs for the tests: the system's folders are under LIMCORE_TEST_ROOT. Copyright (C) 2026 l_limon_l */
'use strict';

/* the real module: this one is found first by its name */
const PATHS = REQUIRE_SEARCH_PATH;
REQUIRE_SEARCH_PATH = filter(PATHS, (path) => substr(path, -3) == '.so');
const real = require('fs');
REQUIRE_SEARCH_PATH = PATHS;

const ROOT = getenv('LIMCORE_TEST_ROOT');

function at(path) {
	for (let start in [ '/var/run', '/etc/limcore', '/usr/bin/sing-box' ])
		if (index(path, start) == 0)
			return ROOT + path;
	return path;
}

export function access(path, mode) { return real.access(at(path), mode ?? 'f'); };
export function mkdir(path) { return real.mkdir(at(path)); };
export function readfile(path) { return real.readfile(at(path)); };
export function rename(from, to) { return getenv('LIMCORE_TEST_NO_RENAME') ? null : real.rename(at(from), at(to)); };
export function stat(path) { return real.stat(at(path)); };
export function unlink(path) { return real.unlink(at(path)); };
export function writefile(path, text) { return real.writefile(at(path), text); };
