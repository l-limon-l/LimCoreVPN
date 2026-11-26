// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 l_limon_l
//
// uci over the JSON file $UCI_STATE:
// { data: { <section>: { ".type", <option>: <value> } }, log: [ <call> ], fail: [ <call that throws> ] }

import { readfile, writefile } from 'fs';

export function cursor() {
	const path = getenv('UCI_STATE');
	const state = json(readfile(path));
	const data = state.data;

	function save(call) {
		push(state.log, call);
		writefile(path, sprintf('%J', state));
		if (call in state.fail)
			die(`mock failure: ${call}`);
	}

	return {
		load: (conf) => (conf == 'limcore' && data) ? true : null,
		get: (conf, section, option) => option == null ? data[section]?.['.type'] : data[section]?.[option],
		foreach: (conf, type, cb) => {
			let i = 0;
			for (let name, s in data)
				if (type == null || s['.type'] == type)
					cb({ '.name': name, '.anonymous': false, '.index': i++, ...s });
			return true;
		},
		set: (conf, section, option, value) => {
			save(value == null ? `set ${section}` : `set ${section}.${option}`);
			if (value == null)
				data[section] = { '.type': option };
			else if (data[section])
				data[section][option] = value;
			else
				return null;
			return true;
		},
		delete: (conf, section, option) => {
			save(`delete ${section}.${option}`);
			delete data[section][option];
			return true;
		},
		commit: (conf) => {
			save(`commit ${conf}`);
			state.committed = data;
			writefile(path, sprintf('%J', state));
			return true;
		}
	};
};
