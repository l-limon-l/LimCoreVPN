/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - uci for the tests: sections from a JSON file. Copyright (C) 2026 l_limon_l */
'use strict';

import { readfile } from 'fs';

export function cursor() {
	let sections = null;
	return {
		load: function(config) {
			let text = config == 'limcore' ? readfile(getenv('LIMCORE_TEST_UCI')) : null;
			sections = text ? json(text) : null;
			return sections ? true : null;
		},
		foreach: function(config, kind, callback) {
			for (let section in sections)
				if (kind == null || section['.type'] == kind)
					if (callback(section) === false)
						break;
			return true;
		},
		get_all: (config, name) => filter(sections, (section) => section['.name'] == name)[0],
		get: (config, name, option) => filter(sections, (section) => section['.name'] == name)[0]?.[option]
	};
};
