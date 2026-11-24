#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Headless import of proxy share-link(s) (vless://, vmess://, trojan://, ss://,
 * hysteria://, hysteria2://, tuic://, …) into limcore `node` sections. This is
 * the SSH/agent-callable equivalent of the browser-only "Import share links"
 * button of the LuCI node page; all of them use the parser in link.uc.
 *
 * Usage:  ucode import_link.uc <path-to-file-with-one-link-per-line | single-link> [label]
 * Output: one JSON line, e.g.
 *   { "result": true, "imported": [ { "section": "…", "label": "…", "type": "vless" } ], "failed": 0 }
 *   or { "error": "…" } with a non-zero exit code.
 *
 * Imported nodes carry NO grouphash, so they are treated as user-created and are
 * never removed by a subsequent subscription update.
 */
'use strict';

import { readfile } from 'fs';
import { cursor } from 'uci';
import { connect } from 'ubus';
import { parseLink } from 'link';
import { importFeatures, validate } from 'link_env';

const uciconfig = 'limcore';
const env = {
	validate,
	features: importFeatures(connect()?.call('luci.limcore', 'singbox_get_features', {}))
};

function emit(o) { printf('%s\n', o); }

/* Dependency-free stable hash (FNV-1a, 32-bit) — md5/digest is absent on the
 * OpenWrt 23.05 legacy build, so keep section naming pure-ucode like import_conf.uc. */
function strhash(s) {
	let h = 2166136261;
	const n = length(s);
	for (let i = 0; i < n; i++) {
		h = (h ^ ord(s, i)) & 0xFFFFFFFF;
		h = (h * 16777619) & 0xFFFFFFFF;
	}
	return sprintf('%08x', h);
}

function import_config_key(config) {
	let fields = {};
	for (let k in sort(keys(config))) {
		if (substr(k, 0, 1) === '.' || k in ['grouphash', 'folder', 'bind_interface']) continue;
		if (config[k] == null || config[k] === '') continue;
		fields[k] = (type(config[k]) === 'array') ? config[k] : '' + config[k];
	}
	return strhash(sprintf('%J', fields));
}

const arg = ARGV[0];
const want_label = ARGV[1];

if (!arg) {
	emit({ error: 'usage: import_link.uc <file-with-links|link> [label]' });
	exit(1);
}

/* arg is either a readable file (one link per line) or the link itself. */
let text = readfile(arg);
if (!text)
	text = arg;

const lines = split(trim(text), '\n');
const uci = cursor();

let imported = [];
let failed = 0;

for (let line in lines) {
	line = trim(line);
	if (!length(line))
		continue;

	const config = parseLink(line, env).node;
	if (type(config) !== 'object' || !config.type) {
		failed++;
		continue;
	}

	const label = (want_label && length(lines) === 1)
		? want_label
		: (config.label || (config.type + '-' + (config.address || 'node')));
	config.label = label;

	const identity = import_config_key(config);
	let known = null;
	uci.foreach(uciconfig, 'node', (node) => {
		if (!node.grouphash && import_config_key(node) === identity) known = node['.name'];
	});
	let name = known || identity, attempt = 0;
	while (uci.get(uciconfig, name)) {
		const node = uci.get_all(uciconfig, name);
		if (!node.grouphash && import_config_key(node) === identity) break;
		name = strhash(identity + '|' + (++attempt));
	}
	uci.set(uciconfig, name, 'node');
	for (let k in config)
		if (config[k] !== null && config[k] !== '')
			uci.set(uciconfig, name, k, config[k]);

	push(imported, { section: name, label: label, type: config.type });
}

if (length(imported))
	uci.commit(uciconfig);

emit({ result: length(imported) > 0, imported: imported, failed: failed });
