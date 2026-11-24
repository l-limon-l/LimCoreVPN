/* Test helpers: deep comparison with sorted keys, a count, an exit code. */
'use strict';

let passed = 0, failed = 0;

export function canon(v) {
	if (type(v) == 'array')
		return map(v, (x) => canon(x));
	if (type(v) != 'object')
		return v;
	let out = {};
	for (let key in sort(keys(v)))
		out[key] = canon(v[key]);
	return out;
};

export function check(name, got, want) {
	let a = sprintf('%J', canon(got)), b = sprintf('%J', canon(want));
	if (a === b)
		passed++;
	else {
		failed++;
		printf('FAIL %s\n  got  %s\n  want %s\n', name, a, b);
	}
};

export function finish(what) {
	printf('%s: %d passed, %d failed\n', what, passed, failed);
	exit(failed ? 1 : 0);
};
