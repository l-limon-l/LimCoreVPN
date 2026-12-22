/* SPDX-License-Identifier: GPL-2.0-or-later */
'use strict';
import { autoCore } from '/etc/limcore/scripts/core_logic.uc';
import { systemIo } from '/etc/limcore/scripts/system_io.uc';

const reply = autoCore(systemIo(), ARGV[0], ARGV[1]);
print(reply.result ? 'Core updated' : 'Core update failed', '\n');
exit(reply.result ? 0 : 1);
