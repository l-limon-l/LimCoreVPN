#!/usr/bin/ucode
/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * core_mgmt.uc <action> [arguments]: one JSON object, see core_logic.uc.
 */
'use strict';
import { coreAction } from '/etc/limcore/scripts/core_logic.uc';
import { systemIo } from '/etc/limcore/scripts/system_io.uc';

printf('%J\n', coreAction(systemIo(), ARGV[0], slice(ARGV, 1)));
