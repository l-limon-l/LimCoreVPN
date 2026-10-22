#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
import { readfile, writefile } from 'fs';
import { cursor } from 'uci';
import { protect_dns } from './dns_policy.uc';

const uci = cursor();
const path = ARGV[0];
const config = json(readfile(path));
if (!config) die('limcore: invalid custom JSON configuration\n');
if (protect_dns(config, uci.get('limcore', 'config', 'dns_through_vpn') === '1', config.route?.final, false))
	if (!writefile(path, sprintf('%.J\n', config))) die('limcore: unable to write protected DNS configuration\n');
