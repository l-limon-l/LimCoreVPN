/* uci over a JSON file: { config: { section: { ".type": ..., option: value } } } */
'use strict';

import { readfile } from 'fs';

const data = json(readfile(getenv('LIMCORE_TEST_UCI')));

function find(config, section) {
	const m = match(section, /^@(.+)\[0\]$/);
	if (!m)
		return data[config]?.[section];
	for (let name, s in data[config])
		if (s['.type'] === m[1])
			return s;
}

function cursor() {
	return {
		load: () => true,
		get: (config, section, option) => find(config, section)?.[option],
		foreach: (config, kind, callback) => {
			for (let name, s in (data[config] ?? {}))
				if (s['.type'] === kind)
					callback({ ...s, '.name': name });
		}
	};
}

export { cursor };
