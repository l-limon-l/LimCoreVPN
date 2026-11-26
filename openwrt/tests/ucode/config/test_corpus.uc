#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - the corpus holds together (the core itself is the integrator's). Copyright (C) 2026 l_limon_l */
'use strict';

import { popen } from 'fs';
import { ok, eq, done, problemsOf, tagProblems } from 'gen_lib';

for (let kind in [ '', 'lite' ]) {
	let pipe = popen(`ucode -S -L '${ARGV[0]}' '${ARGV[0]}/corpus.uc' ${kind}`, 'r');
	let list = json(pipe.read('all')), types = {};
	eq(pipe.close(), 0, 'the corpus is printed');
	for (let i = 0; i < length(list); i++) {
		for (let entry in list[i].inbounds ?? [])
			types[entry.type] = true;
		eq(tagProblems(list[i]), [], `tags of config ${i}`);
		/* the last three are the probe's and the speed test's */
		if (i < length(list) - 3)
			eq(problemsOf(list[i]), [], `config ${i}`);
	}
	printf('%d configs %s, inbounds: %s\n', length(list), kind, join(' ', sort(keys(types))));
	ok(length(list) > 100, 'enough of them');
}
done();
