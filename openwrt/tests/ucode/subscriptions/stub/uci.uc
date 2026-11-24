/* A uci cursor over a list of sections, with libuci's behaviour as NOTES.md gives it. */
'use strict';

import { readfile, writefile } from 'fs';

function copy(v) {
	return type(v) == 'array' ? [ ...v ] : v;
}

export function mock(sections, save) {
	let byName = {};
	for (let s in sections)
		byName[s['.name']] = s;
	let find = (name) => byName[name];
	let at = function(name) {
		for (let i, section in sections)
			if (section['.name'] == name)
				return i;
	};
	let uci;
	uci = {
		commits: 0, moves: 0, failOn: null,
		sections: () => sections,
		load: () => true,
		get: (config, name, option) => option == null ? find(name)?.['.type'] : copy(find(name)?.[option]),
		get_first: (config, kind, option) => filter(sections, (s) => s['.type'] == kind)[0]?.[option],
		get_all: (config, name) => find(name),
		set: function(config, name, option, value) {
			if (uci.failOn == 'set')
				die('set failed S3cr3t');
			let section = find(name);
			if (value == null) {
				if (!section)
					push(sections, byName[name] = { '.name': name, '.type': option });
				return true;
			}
			if (!section)
				die('no section ' + name);
			section[option] = copy(value);
			return true;
		},
		add: () => die('anonymous section'),
		delete: function(config, name, option) {
			let section = find(name);
			if (!section)
				die('delete: no section ' + name);
			if (option == null) {
				splice(sections, at(name), 1);
				delete byName[name];
			}
			else
				delete section[option];
			return true;
		},
		foreach: function(config, kind, callback) {
			for (let i, section in [ ...sections ])
				if (kind == null || section['.type'] == kind) {
					let given = { '.index': i, '.anonymous': false };
					for (let option, value in section)
						given[option] = copy(value);
					if (callback(given) === false)
						break;
				}
			return true;
		},
		reorder: function(config, name, position) {
			uci.moves++;
			let section = find(name);
			splice(sections, at(name), 1);
			splice(sections, position, 0, section);
			return true;
		},
		commit: function() {
			if (uci.failOn == 'commit')
				die('commit failed');
			uci.commits++;
			if (save)
				save(sections);
			return true;
		}
	};
	/* variadic: a three-argument set makes a section, a fourth argument that is null does nothing */
	let setOption = uci.set;
	uci.set = function(...args) {
		if (length(args) == 4 && args[3] == null)
			return null;
		return setOption(...args);
	};
	return uci;
};

export function cursor() {
	let file = getenv('STUB_UCI');
	return mock(json(readfile(file)), (sections) => writefile(file, sprintf('%.J\n', sections)));
};
