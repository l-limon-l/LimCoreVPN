/* SPDX-License-Identifier: GPL-2.0-or-later */
'use strict';

import { stat } from 'fs';
import { cursor } from 'uci';

// ubus limits an entire message, including all of blobmsg's per-option
// overhead. Bound a single string instead of guessing the size of a node.
// One large list option or one custom JSON section can itself span pages.
const PAGE = 384 * 1024;
let digest;
try { digest = require('digest'); } catch (e) {}

function stamp() {
	// Legacy packages can run without ucode-mod-digest.
	let parts = [];
	for (let file in [ '/etc/config/limcore', '/tmp/.uci/limcore' ]) {
		let s = stat(file);
		push(parts, s ? sprintf('%d.%d.%d', s.ino, s.mtime, s.size) : '-');
	}
	return join(':', parts);
}

// rpcd owns its private staging directories. A session ID is not a directory
// name. Send a stable base and let LuCI request its own changes from uci.
function validSession(args) {
	const id = args?.ubus_rpc_session;
	return id == null || (type(id) == 'string' && length(id) == 32 && match(id, /^[0-9a-f]{32}$/));
}

// Settings, About and Logs need only the main section. Never serialize
// subscriptions, node credentials or unrelated options on these pages.
export function maintenanceInfo(args, openCursor) {
	if (!validSession(args)) return { error: 'session' };
	const c = (openCursor ?? cursor)('/etc/config', '/tmp/.uci');
	const config = c?.get_all('limcore', 'config');
	if (!config?.['.type']) return { error: 'missing' };
	return {
		channel: config.update_channel === 'dev' ? 'dev' : 'release',
		custom_core_path: config.custom_core_path || '',
		log_level: config.log_level || 'debug',
		ping_type: config.ping_type || 'get'
	};
};

export function configPage(args, openCursor) {
	const offset = args?.offset ?? 0;
	if (type(offset) != 'int' || offset < 0)
		return { error: 'offset' };
	if (!validSession(args)) return { error: 'session' };
	const before = digest?.sha256 ? null : stamp();
	const c = (openCursor ?? cursor)('/etc/config', '/tmp/.uci');
	const sections = c?.get_all('limcore');
	if (type(sections) != 'object' || !length(sections))
		return { error: 'missing' };

	const json = sprintf('%J', sections);
	const size = length(json);
	if (offset >= size || (ord(json, offset) & 0xc0) == 0x80)
		return { error: 'changed' };
	let end = min(size, offset + PAGE);
	// ucode strings are byte-indexed. Never cut a multi-byte code point.
	while (end < size && (ord(json, end) & 0xc0) == 0x80)
		end--;
	if (before != null && before != stamp())
		return { error: 'changed' };
	return {
		data: substr(json, offset, end - offset),
		next: end,
		total: size,
		revision: size <= PAGE ? '' : (before ?? digest.sha256(json))
	};
};
