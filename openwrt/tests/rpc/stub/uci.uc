/* SPDX-License-Identifier: GPL-2.0-or-later */
/* A uci that keeps its sections in a JSON file (LIMCORE_TEST_UCI), for tests without OpenWrt. */
'use strict';
import { readfile, writefile } from 'fs';

export function cursor() {
	let path = getenv('LIMCORE_TEST_UCI'), data = {};
	return {
		load: function() {
			try { data = json(readfile(path)); } catch (e) { data = {}; }
			return true;
		},
		get: (conf, sid, option) => data[sid]?.[option],
		get_all: (conf, sid) => data[sid],
		set: function(conf, sid, option, value) {
			data[sid] ??= {};
			if (value == null)
				data[sid]['.type'] = option;
			else
				data[sid][option] = value;
			return true;
		},
		commit: () => !!writefile(path, sprintf('%J', data))
	};
};
