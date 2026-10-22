/* SPDX-License-Identifier: GPL-2.0-only */
/* Run with ucode from the repository root: ucode openwrt/tests/scrub.uc
 * The router's log scrubbing against the cases every client shares (tools/telemetry). */
'use strict';
import { readfile } from 'fs';
import { scrub } from '../root/etc/limcore/scripts/support.uc';

const cases = json(readfile(sourcepath(0, true) + '/../../tools/telemetry/scrub-cases.json'));
let failed = 0;
for (let c in cases) {
	const got = scrub(c.in);
	if (got != c.out) {
		failed++;
		print(sprintf('scrub: %J\n  got  %J\n  want %J\n', c.in, got, c.out));
	}
}
if (failed) die(sprintf('%d of %d scrub cases failed\n', failed, length(cases)));
print(sprintf('scrub: %d cases passed\n', length(cases)));

/* Router log lines: node addresses and MACs go, times and private addresses stay. */
const router = [
	[ '12:34:56 outbound/vless[main-out]: dial tcp 203.0.113.5:443: i/o timeout', '12:34:56 outbound/vless[main-out]: dial tcp <ip>:443: i/o timeout' ],
	[ 'lease 192.168.1.20 aa:bb:cc:dd:ee:ff phone', 'lease 192.168.1.20 <ip6> phone' ],
	[ 'resolve node.example.net via 1.1.1.1', 'resolve <host> via <ip>' ],
];
for (let r in router)
	if (scrub(r[0]) != r[1]) die(sprintf('router scrub: %J\n  got  %J\n  want %J\n', r[0], scrub(r[0]), r[1]));
print('scrub: router lines passed\n');
