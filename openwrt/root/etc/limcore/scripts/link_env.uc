/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * What parseLink (link.uc) is told on the router.
 */
'use strict';

/* No /sbin/validate_data here: it is two processes for every node of a subscription. */
export function validate(kind, value) {
	/* ^ and $ stop at newlines in some releases of ucode */
	if (index(value, '
') >= 0)
		return false;
	if (kind == 'port')
		return match(value, /^[0-9]{1,5}$/) && int(value, 10) >= 1 && int(value, 10) <= 65535;
	if (index(value, ':') >= 0)
		return match(value, /^[0-9A-Fa-f:.]+$/) && length(split(value, ':')) > 2;
	return length(value) <= 253 && match(value, /^[A-Za-z0-9_]([A-Za-z0-9_.-]*[A-Za-z0-9_])?$/);
};

/* Subscriptions and the import script keep nodes the core of the moment cannot run: the
 * generator leaves those out by itself, and another core may take them. */
export function importFeatures(features) {
	return { ...(features ?? {}), with_naive_outbound: true, with_wireguard: true, with_gvisor: true };
};
