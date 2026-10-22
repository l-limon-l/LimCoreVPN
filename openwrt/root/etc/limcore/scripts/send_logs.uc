#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-only */
/* ucode send_logs.uc [note]: sends the router's scrubbed LimCore logs to the developer
 * (rpcd telemetry_send_logs) and prints {result, code} or {result: false, error}. */
'use strict';
import { send_logs } from './support.uc';

print(sprintf('%J\n', send_logs(ARGV[0] || '')));
