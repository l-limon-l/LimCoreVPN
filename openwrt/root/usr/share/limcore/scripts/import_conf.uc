#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * import_conf.uc <file> [label]: a WireGuard or AmneziaWG .conf into the nodes.
 */
'use strict';
import { importConf } from '/etc/limcore/scripts/import_nodes.uc';
import { systemIo } from '/etc/limcore/scripts/system_io.uc';

let reply;
try {
	reply = importConf(systemIo(), ARGV[0], ARGV[1]);
}
catch (e) {
	reply = { error: 'internal error: ' + (e.message ?? e) };
}
printf('%J\n', reply);
exit(reply.result ? 0 : 1);
