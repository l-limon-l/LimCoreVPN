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

function stamp(dir) {
	// Legacy packages can run without ucode-mod-digest.
	let parts = [];
	for (let file in [ '/etc/config/limcore', '/tmp/.uci/limcore', dir + '/limcore' ]) {
		let s = stat(file);
		push(parts, s ? sprintf('%d.%d.%d', s.ino, s.mtime, s.size) : '-');
	}
	return join(':', parts);
}

export function configPage(args, openCursor) {
	const offset = args?.offset ?? 0;
	if (type(offset) != 'int' || offset < 0)
		return { error: 'offset' };

	// uhttpd supplies the session. Use the same staged edits as rpcd's uci
	// object, including the read LuCI performs after Save but before Apply.
	const id = args?.ubus_rpc_session;
	if (id != null && (type(id) != 'string' || length(id) != 32 || !match(id, /^[0-9a-f]{32}$/)))
		return { error: 'session' };
	const dir = id == null ? '/tmp/.uci' : '/var/run/rpcd/uci-' + id;
	const before = digest?.sha256 ? null : stamp(dir);
	const c = (openCursor ?? cursor)('/etc/config', dir);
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
	if (before != null && before != stamp(dir))
		return { error: 'changed' };
	return {
		data: substr(json, offset, end - offset),
		next: end,
		total: size,
		revision: size <= PAGE ? '' : (before ?? digest.sha256(json))
	};
};
