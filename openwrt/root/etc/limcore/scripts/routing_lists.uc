/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - the services a rule can name and their rule-sets. Copyright (C) 2026 l_limon_l */
'use strict';

import { items, whole } from 'option_values';

const SOURCE = /^[a-z0-9_-]+$/;
/* Older routers skip dotted names rather than asking itdoginfo for a nonexistent file on rollback. */
const AI_SOURCE = /^ai\.[a-z0-9_]+$/;

const WITH_ADDRESSES = [ 'spotify', 'ai', 'github', 'aws', 'steam' ];
const DOMAINS_ONLY = [ 'epicgames', 'anydesk', 'google_ai' ];

const LEGACY_AI = [ 'chatgpt', 'claude' ];
export const GOOGLE_AI = [ 'gemini', 'aistudio', 'notebooklm', 'antigravity', 'jules', 'labs', 'flow', 'opal', 'stitch', 'deepmind' ];
export const AI_SERVICES = [
	...LEGACY_AI, ...GOOGLE_AI, 'grok', 'github_copilot', 'microsoft_copilot', 'designer', 'cursor', 'windsurf', 'trae',
	'jetbrains', 'opencode', 'openrouter', 'cerebras', 'groq', 'nvidia', 'camel', 'manus', 'meta', 'dola', 'hume', 'monica',
	'firefly', 'deepseek', 'elevenlabs', 'mistral', 'perplexity', 'reve'
];

/* Individual rules opt out even if disabled. Enabled legacy groups keep their
 * node when an all-services rule is added, independent of row order. */
export function explicitAi(rules, channel) {
	// Stable keeps its combined files and ordering until the user adds a catalog rule.
	let names = { split: channel === 'dev' };
	for (let rule in rules)
		for (let source in items(rule.source)) {
			if (source in [ 'ai', 'google_ai' ]) {
				if (`${rule.enabled}` === '1')
					names[source] = true;
			} else if (source == 'ai.all' || (whole(source, AI_SOURCE, 64) && substr(source, 3) in AI_SERVICES)) {
				names.split = true;
				names[source] = true;
			}
		}
	return names;
};

function baseUrl(channel) {
	return channel === 'dev' ? 'https://limcore.cc/updates/routing-dev/' : 'https://limcore.cc/updates/routing/';
}

/* sing-box caches downloaded sets by tag. Switching channels must not reuse the previous set for a day. */
export function serviceTag(source, channel) {
	return channel === 'dev' ? `lc-dev-ru-${source}` : `lc-ru-${source}`;
};

/* Kept apart so each channel can refresh or remove its own address lists without touching the other cache. */
export function addressDir(channel) {
	return (getenv('LIMCORE_IPLIST_DIR') || '/etc/limcore/iplists') + (channel === 'dev' ? '-dev' : '');
};

/* Downloaded directly: through the proxy one dead node at startup would stop the core. */
function remote(tag, url) {
	return {
		type: 'remote', tag: tag, format: 'binary', url: url, download_detour: 'direct-out', update_interval: '24h'
	};
}

/* Keep one outbound, pool and resolver per original rule, with an independent cache tag for every file. */
function aiService(source, channel, explicit) {
	let group = source == 'ai' ? LEGACY_AI : (source == 'google_ai' ? GOOGLE_AI : null);
	let slugs = [ substr(source, 3) ];
	if (source == 'ai.all')
		slugs = filter(AI_SERVICES, (slug) => !explicit?.['ai.' + slug] &&
			!(explicit?.ai && slug in LEGACY_AI) && !(explicit?.google_ai && slug in GOOGLE_AI));
	else if (group)
		slugs = filter(group, (slug) => !explicit?.['ai.' + slug]);
	let domains = [], sets = [], base = baseUrl(channel) + 'ai/';
	for (let slug in slugs) {
		if (!(slug in AI_SERVICES))
			return null;
		let tag = serviceTag('ai_' + slug, channel);
		push(domains, tag);
		push(sets, remote(tag, base + slug + '.srs'));
		if (slug == 'claude')
			push(sets, remote(tag + '-ip', base + 'claude_ip.srs'));
	}
	return { source, domains, sets };
}

/* { source, domains, sets }: domains holds only the tags for names. Null for an invalid source. */
export function service(name, channel, explicit) {
	if (whole(name, AI_SOURCE, 64))
		return aiService(name, channel, explicit);
	let source = whole(name, SOURCE, 64);
	if (source == null || index(source, 'ai_') == 0)
		return null;
	if (source in [ 'ai', 'google_ai' ] && (channel === 'dev' || explicit?.split))
		return aiService(source, channel, explicit);
	let tag = serviceTag(source, channel), base = baseUrl(channel);
	if (source == 'refilter')
		return {
			source: source, domains: [ tag + '-domain' ],
			sets: [
				remote(tag + '-domain', base + 'refilter/ruleset-domain-refilter_domains.srs'),
				remote(tag + '-ip', base + 'refilter/ruleset-ip-refilter_ipsum.srs')
			]
		};
	let file = (source in WITH_ADDRESSES || source in DOMAINS_ONLY) ? source : 'itdoginfo/' + replace(source, /-/g, '_');
	let sets = [ remote(tag, base + file + '.srs') ];
	if (source in WITH_ADDRESSES)
		push(sets, remote(tag + '-ip', `${base}${file}_ip.srs`));
	return { source, domains: [ tag ], sets };
};

/* Keep the user's order within each group. In dev, specific services also precede hosts and categories. */
const WIDE_SERVICES = [
	'aws', 'cloudflare', 'cloudfront', 'digitalocean', 'hetzner', 'ovh', 'geoblock', 'hodca', 'news', 'anime', 'porn'
];

export function serviceRank(source, channel, explicit) {
	if (source == 'refilter')
		return 4;
	if (source == 'russia-inside')
		return 3;
	if (index(source, 'ai.') == 0 || (explicit?.split && source in [ 'ai', 'google_ai' ]))
		return 0;
	return channel === 'dev' && source in WIDE_SERVICES ? 2 : 1;
};

/* Address lists that cover other people's services too (whole hosting and CDN networks): interception by rules leaves
 * them out unless asked, their names still work through FakeIP. */
const WIDE_ADDRESSES = [
	'refilter/ruleset-ip-refilter_ipsum', 'aws_ip', 'itdoginfo/cloudflare', 'itdoginfo/cloudfront', 'itdoginfo/digitalocean',
	'itdoginfo/hetzner', 'itdoginfo/ovh'
];

/* AI lists in both channels and other dev sets only have text files for actual addresses. */
const ADDRESS_SETS = [
	...WIDE_ADDRESSES, 'ai/claude_ip', 'github_ip', 'spotify_ip', 'steam_ip', 'itdoginfo/discord', 'itdoginfo/google_meet',
	'itdoginfo/meta', 'itdoginfo/roblox', 'itdoginfo/telegram', 'itdoginfo/twitter'
];

/* The downloader and the firewall must agree on which lists are currently active. */
export function addressLists(rules, channel) {
	let explicit = explicitAi(rules, channel), base = baseUrl(channel), seen = {}, out = [];
	for (let rule in rules) {
		if (`${rule.enabled}` !== '1')
			continue;
		for (let source in items(rule.source)) {
			let item = service(source, channel, explicit);
			for (let entry in item?.sets ?? []) {
				let path = substr(entry.url, length(base), length(entry.url) - length(base) - 4);
				if (seen[path] || ((channel === 'dev' || index(path, 'ai/') == 0) && !(path in ADDRESS_SETS)))
					continue;
				seen[path] = true;
				push(out, { path, url: `${base}${path}.txt`, file: replace(path, /\//g, '__') + '.txt', wide: path in WIDE_ADDRESSES });
			}
		}
	}
	return out;
};

