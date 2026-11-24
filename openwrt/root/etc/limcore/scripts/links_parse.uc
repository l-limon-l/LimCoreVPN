#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * Parses pasted share links for the node page. Argument: a file with a JSON object
 * { lines: [], features: {} }; it holds secrets and is removed as soon as it is read.
 * Prints { results: [ { node } | { error } ] }, in order.
 */
'use strict';

import { readfile, unlink } from 'fs';
import { parseLink } from 'link';
import { validate } from 'link_env';

const text = readfile(ARGV[0]);
unlink(ARGV[0]);

let request;
try { request = json(text); } catch (e) {}

const env = { features: request?.features ?? {}, validate };
printf('%J\n', { results: map(request?.lines ?? [], (line) =>
	(type(line) == 'string' && length(line) <= 65536) ? parseLink(line, env) : { error: 'malformed' }) });
