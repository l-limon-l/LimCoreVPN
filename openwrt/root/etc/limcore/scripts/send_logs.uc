#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-only */
/* ucode send_logs.uc [note]: sends the router's scrubbed LimCore logs to the developer
 * (rpcd telemetry_send_logs) and prints {result, code} or {result: false, error}. */
'use strict';
import { readfile, unlink } from 'fs';
import { send_logs } from './support.uc';

let note = ARGV[0] || '';
if (note == '--stdin-json') {
	note = json(readfile('/proc/self/fd/0') || '""');
	unlink('/var/run/limcore/report/note');
}
print(sprintf('%J\n', send_logs(note)));
