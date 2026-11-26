/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - ubus for the tests. Copyright (C) 2026 l_limon_l */
'use strict';

export function connect() {
	let dns = getenv('LIMCORE_TEST_WAN_DNS');
	if (dns == 'off')
		return null;
	return {
		call: function(object, method, args) {
			if (dns == 'die')
				die('ubus');
			return (dns && object == 'network.interface' && method == 'status' && args.interface == 'wan') ?
				{ 'dns-server': split(dns, ' ') } : null;
		}
	};
};
