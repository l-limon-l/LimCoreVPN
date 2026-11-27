/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - the services a rule can name and their rule-sets. Copyright (C) 2026 l_limon_l */
'use strict';

import { whole } from 'option_values';

const BASE = 'https://limcore.org/updates/routing/';
const SOURCE = /^[a-z0-9_-]+$/;

const WITH_ADDRESSES = [ 'spotify', 'ai', 'github', 'aws', 'steam' ];
const DOMAINS_ONLY = [ 'epicgames', 'anydesk', 'google_ai' ];

/* Downloaded directly: through the proxy one dead node at startup would stop the core. */
function remote(tag, url) {
	return {
		type: 'remote', tag: tag, format: 'binary', url: url, download_detour: 'direct-out', update_interval: '24h'
	};
}

/* { source, domain, sets }: domain is the tag of the set with names. Null for what cannot be a source. */
export function service(name) {
	let source = whole(name, SOURCE, 64), tag = `lc-ru-${source}`;
	if (source == null)
		return null;
	if (source == 'refilter')
		return {
			source: source, domain: tag + '-domain',
			sets: [
				remote(tag + '-domain', BASE + 'refilter/ruleset-domain-refilter_domains.srs'),
				remote(tag + '-ip', BASE + 'refilter/ruleset-ip-refilter_ipsum.srs')
			]
		};
	let file = (source in WITH_ADDRESSES || source in DOMAINS_ONLY) ? source : 'itdoginfo/' + replace(source, /-/g, '_');
	let sets = [ remote(tag, `${BASE}${file}.srs`) ];
	if (source in WITH_ADDRESSES)
		push(sets, remote(tag + '-ip', `${BASE}${file}_ip.srs`));
	return { source: source, domain: tag, sets: sets };
};

/* The wide lists come after the rest. */
export function serviceRank(source) {
	return source == 'refilter' ? 2 : (source == 'russia-inside' ? 1 : 0);
};

