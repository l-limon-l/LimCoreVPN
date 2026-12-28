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

/* A separate rule, even a disabled one, takes its service out of a legacy group. */
export function explicitAi(rules, channel) {
	let names = {};
	if (channel === 'dev')
		for (let rule in rules)
			for (let source in items(rule.source))
				if (whole(source, AI_SOURCE, 64))
					names[source] = true;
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
function aiService(source, explicit) {
	let group = source == 'ai' ? LEGACY_AI : (source == 'google_ai' ? GOOGLE_AI : null);
	let slugs = group ? filter(group, (slug) => !explicit?.['ai.' + slug]) : [ substr(source, 3) ];
	let domains = [], sets = [], base = baseUrl('dev') + 'ai/';
	for (let slug in slugs) {
		if (!(slug in AI_SERVICES))
			return null;
		let tag = serviceTag('ai_' + slug, 'dev');
		push(domains, tag);
		push(sets, remote(tag, base + slug + '.srs'));
		if (slug == 'claude')
			push(sets, remote(tag + '-ip', base + 'claude_ip.srs'));
	}
	return { source, domains, sets };
}

/* { source, domains, sets }: domains holds only the tags for names. Null for an invalid source. */
export function service(name, channel, explicit) {
	if (channel === 'dev' && whole(name, AI_SOURCE, 64))
		return aiService(name, explicit);
	let source = whole(name, SOURCE, 64);
	if (source == null || index(source, 'ai_') == 0)
		return null;
	if (channel === 'dev' && source in [ 'ai', 'google_ai' ])
		return aiService(source, explicit);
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

export function serviceRank(source, channel) {
	if (source == 'refilter')
		return 4;
	if (source == 'russia-inside')
		return 3;
	if (channel === 'dev' && (source in [ 'ai', 'google_ai' ] || index(source, 'ai.') == 0))
		return 0;
	return channel === 'dev' && source in WIDE_SERVICES ? 2 : 1;
};

/* Address lists that cover other people's services too (whole hosting and CDN networks): interception by rules leaves
 * them out unless asked, their names still work through FakeIP. */
const WIDE_ADDRESSES = [
	'refilter/ruleset-ip-refilter_ipsum', 'aws_ip', 'itdoginfo/cloudflare', 'itdoginfo/cloudfront', 'itdoginfo/digitalocean',
	'itdoginfo/hetzner', 'itdoginfo/ovh'
];

/* The dev snapshot has text files only for sets containing addresses (tools/routing/scripts/ip_lists.py). */
const DEV_ADDRESSES = [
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
				if (seen[path] || (channel === 'dev' && !(path in DEV_ADDRESSES)))
					continue;
				seen[path] = true;
				push(out, { path, url: `${base}${path}.txt`, file: replace(path, /\//g, '__') + '.txt', wide: path in WIDE_ADDRESSES });
			}
		}
	}
	return out;
};

