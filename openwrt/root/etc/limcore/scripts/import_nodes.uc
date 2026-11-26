/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * Nodes from .conf files and links into the config; import_conf.uc and import_link.uc are the scripts over it.
 */
'use strict';
import { activeCore, coreVersion, hasControls, lines, versionFacts } from '/etc/limcore/scripts/core_info.uc';
import { parseLink } from '/etc/limcore/scripts/link.uc';
import { importFeatures, validate } from '/etc/limcore/scripts/link_env.uc';
import { parseConf } from '/etc/limcore/scripts/wgconf.uc';

const CONF_LIMIT = 65536;
const LINKS_LIMIT = 4194304;
const NOT_THE_NODE = { grouphash: true, folder: true, bind_interface: true };

/* FNV-1a, 32 bits, as 8 hex digits */
export function fnv(text) {
	let h = 0x811c9dc5, n = length(text);
	for (let i = 0; i < n; i++)
		h = ((h ^ ord(text, i)) * 0x01000193) & 0xffffffff;
	return sprintf('%08x', h);
};

/* Options as the config keeps them: texts and lists of texts. */
function asStored(node) {
	let out = {};
	for (let name, v in node) {
		v = type(v) == 'array' ? map(v, (item) => '' + item) : (v == null ? '' : '' + v);
		if (length(v))
			out[name] = v;
	}
	return out;
}

/* What makes two nodes the same one. */
function identity(node) {
	let stored = asStored(node), out = {};
	for (let name in sort(keys(stored)))
		if (!NOT_THE_NODE[name] && substr(name, 0, 1) != '.')
			out[name] = stored[name];
	return sprintf('%J', out);
}

function clean(node) {
	for (let name, v in node)
		for (let item in (type(v) == 'array' ? v : [ v ]))
			if (hasControls(item))
				return false;
	return true;
}

function labelled(label) {
	return type(label) == 'string' && length(trim(label)) && !hasControls(label) ? substr(trim(label), 0, 256) : null;
}

/* The section of a node: its own when it is there already, else a free name. `pending` goes into the same commit. */
function nodeSection(io, node, pending) {
	let same = identity(node), name = fnv(same);
	for (let n = 0; n < 1000; n++) {
		let sid = n ? name + '_' + n : name, there = pending[sid] ?? io.section(sid);
		if (!there || (there['.type'] == 'node' && identity(there) == same))
			return sid;
	}
	return null;
}

function imported(sid, node) {
	return { section: sid, label: node.label, type: node.type };
}

export function importConf(io, path, label) {
	let text = type(path) == 'string' && io.stat(path)?.type == 'file' ? io.read(path, CONF_LIMIT + 1) : null;
	if (text == null)
		return { error: 'cannot read the file' };
	let parsed = parseConf(text, labelled(label));
	if (parsed.error)
		return parsed;
	let sid = 'awg' + fnv(text), reply = { result: true, ...imported(sid, parsed.node) };
	if (!io.save({ [sid]: { '.type': 'node', ...asStored(parsed.node) } }))
		return { error: 'cannot save the settings' };
	return parsed.warnings ? { ...reply, warnings: parsed.warnings } : reply;
};

/* With no core there is nothing to ask: the links are kept, the generator decides later. */
function coreFeatures(io) {
	let core = activeCore(io), facts = core ? versionFacts(coreVersion(io, core.path)) : null;
	let out = facts?.version ? {} : { with_quic: true, with_utls: true };
	for (let tag in facts?.tags ?? [])
		out[tag] = true;
	return importFeatures(out);
}

export function importLinks(io, source, label) {
	if (type(source) != 'string' || !length(trim(source)))
		return { error: 'no file or link' };
	let text = source;
	if (substr(source, 0, 1) == '/' || io.stat(source)?.type == 'file') {
		text = io.stat(source)?.type == 'file' ? io.read(source, LINKS_LIMIT + 1) : null;
		if (text == null)
			return { error: 'cannot read the file' };
		if (length(text) > LINKS_LIMIT)
			return { error: 'the file is larger than 4 MiB' };
	}
	let links = filter(map(lines(text), (line) => trim(line)), (line) => length(line) && substr(line, 0, 1) != '#');
	let env = { features: coreFeatures(io), validate: validate };
	let sections = {}, done = [], bad = 0;
	label = length(links) == 1 ? labelled(label) : null;

	for (let link in links) {
		let node = parseLink(link, env).node;
		if (node && label)
			node.label = label;
		let sid = node && clean(node) ? nodeSection(io, node, sections) : null;
		if (!sid) {
			bad++;
			continue;
		}
		sections[sid] = { '.type': 'node', ...asStored(node) };
		push(done, imported(sid, node));
	}
	if (length(done) && !io.save(sections))
		return { error: 'cannot save the settings' };
	return { result: length(done) > 0, imported: done, failed: bad };
};
