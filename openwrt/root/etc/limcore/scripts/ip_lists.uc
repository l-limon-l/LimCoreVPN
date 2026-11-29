#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 *
 * Keeps the address lists of the enabled rules for interception by rules (service.md, section 2a): each one beside
 * its rule-set on limcore.org, cached in /etc/limcore/iplists. Prints "changed" when a file was written or removed.
 * With --missing only the lists not cached yet are asked (after a reload: a rule or the wide lists just turned on).
 */
'use strict';

import { readfile, writefile, rename, unlink, mkdir, lsdir, stat } from 'fs';
import { cursor } from 'uci';
import { addressLists } from 'routing_lists';
import { address_list } from 'firewall_rules';

const DIR = getenv('LIMCORE_IPLIST_DIR') || '/etc/limcore/iplists';
const FETCH = getenv('LIMCORE_FETCH') || 'wget';
const MAX_BYTES = 4 * 1024 * 1024;
const MISSING_ONLY = (ARGV ?? [])[0] === '--missing';

function quote(text) {
	return "'" + replace(text, "'", "'\\''") + "'";
}

/* The body, or null when it did not come */
function fetch(url) {
	const tmp = `${DIR}/.download`;
	unlink(tmp);
	const ok = system(`${FETCH} -q -T 20 -O ${quote(tmp)} ${quote(url)} >/dev/null 2>&1`) === 0;
	const size = stat(tmp)?.size;
	const body = (ok && size > 0 && size <= MAX_BYTES) ? readfile(tmp) : null;
	unlink(tmp);
	return body;
}

const uci = cursor();
uci.load('limcore');
const mode = uci.get('limcore', 'config', 'routing_mode') ?? 'proxy_banned_ru';
if (mode !== 'proxy_banned_ru')
	exit(0);
const wide = uci.get('limcore', 'config', 'rules_wide_ips') === '1';

let wanted = {};
uci.foreach('limcore', 'proxy_ru_rule', (rule) => {
	if (rule.enabled !== '1')
		return;
	for (let source in (type(rule.source) === 'array' ? rule.source : [rule.source]))
		for (let list in addressLists(source))
			if (wide || !list.wide)
				wanted[list.file] = list;
});

mkdir(DIR);
let changed = false;
for (let file, list in wanted) {
	if (MISSING_ONLY && stat(`${DIR}/${file}`)?.size > 0)
		continue;
	const body = fetch(list.url);
	if (body == null)
		continue;
	const parsed = address_list(body);
	if (parsed.bad || !parsed.count) {
		warn(`ip_lists: ${list.path}: ${parsed.bad} invalid lines, the cached list stays\n`);
		continue;
	}
	if (readfile(`${DIR}/${file}`) === body)
		continue;
	if (writefile(`${DIR}/.${file}.new`, body) === length(body) && rename(`${DIR}/.${file}.new`, `${DIR}/${file}`))
		changed = true;
	else
		unlink(`${DIR}/.${file}.new`);
}
for (let file in lsdir(DIR) ?? [])
	if (!wanted[file] && match(file, /^[A-Za-z0-9_.-]+\.txt$/) && unlink(`${DIR}/${file}`))
		changed = true;

if (changed)
	print('changed\n');
