/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * rpcd methods of the diagnostics page, and the node in use.
 */
'use strict';
import {
	CORE_CONFIG, activeCore, coreVersion, guarded, hasControls, lines, memoryLimit, named, packageManager,
	packageVersion, readJson, startsWith, whole
} from '/etc/limcore/scripts/core_info.uc';
import { SITES, features, siteAnswers } from '/etc/limcore/scripts/rpc_base.uc';
import { scrub } from '/etc/limcore/scripts/support.uc';

const APP_PACKAGE = 'luci-app-limcore';
const CONFIG_LIMIT = 16777216;
const REPORT_LIMIT = 38000;
const LOOKUP_LIMIT = 5000;
const DIAG_DOMAIN = 'andrevi.ch';
const REGION_MODES = {
	proxy_banned_ru: { tag: 'russia-dns', label: 'Russia', domain: 'mail.ru' }
};
const SECURE_TAG = 'secure-dns';

const API = 'http://127.0.0.1:9090/proxies';
const GROUPS = { URLTest: true, Fallback: true, Selector: true };
const WARM_TTL = 30;

const URL = /[A-Za-z][A-Za-z0-9+.-]{0,30}:\/\/[^ \t\r\n"'<>]+/g;
const SERVER = /^[A-Za-z0-9][A-Za-z0-9:._-]*$/;

/* ---- the core and its config ---- */

function coreCheck(io, limit) {
	let core = activeCore(io), name = core?.proc_name ?? 'sing-box', pid = '', ports = [];
	let found = io.capture([ 'pidof', name ], limit(3000), { quiet: true, limit: 1024 });
	if (found.code == 0)
		pid = trim(found.out);
	for (let line in lines(io.capture([ 'netstat', '-tlnup' ], limit(5000), { quiet: true }).out))
		if (index(line, name) >= 0)
			push(ports, trim(line));
	return {
		singbox_installed: !!core,
		binary: core?.path,
		version: core ? trim(coreVersion(io, core.path, limit(20000))) : '',
		running: length(pid) > 0,
		pid: pid,
		listen_ports: ports
	};
}

function count(v) {
	return type(v) == 'array' ? length(v) : 0;
}

function configCheck(io) {
	let core = activeCore(io), st = io.stat(CORE_CONFIG);
	let out = { valid: false, check_output: '', size_bytes: st?.size ?? 0, stats: {} };
	if (!core || !st) {
		out.check_output = core ? 'config file not found' : 'sing-box binary not found';
		return out;
	}
	let answer = io.capture([ core.path, 'check', '-c', CORE_CONFIG ], 20000, { env: memoryLimit(io), limit: 65536 });
	out.valid = answer.code == 0;
	out.check_output = trim(answer.out);
	let config = readJson(io.read(CORE_CONFIG, CONFIG_LIMIT));
	if (type(config) == 'object')
		out.stats = {
			outbounds: count(config.outbounds),
			rules: count(config.route?.rules),
			inbounds: count(config.inbounds),
			dns_servers: count(config.dns?.servers)
		};
	return out;
}

/* ---- DNS ---- */

/* The host of a DNS server of the config (`server`, or a URL in `address`), or null. */
function serverHost(server) {
	let host = server?.server ?? server?.address;
	if (type(host) != 'string')
		return null;
	let scheme = index(host, '://');
	if (scheme >= 0)
		host = substr(host, scheme + 3);
	host = split(host, '/')[0];
	if (substr(host, 0, 1) == '[')
		host = split(substr(host, 1), ']')[0];
	else if (length(split(host, ':')) == 2)
		host = split(host, ':')[0];
	return whole(host, SERVER) || host == '::1' ? host : null;
}

/* Through the router's own resolver, as devices ask: dnsmasq, then the core, which sends the name to the server
 * its rules pick (an encrypted one cannot be asked by nslookup anyway). */
function lookup(io, domain, limit) {
	let answer = io.capture([ 'nslookup', domain ], limit(LOOKUP_LIMIT), { limit: 16384 });
	let name = index(answer.out, 'Name:');
	return {
		ok: answer.code == 0 && name >= 0 && index(substr(answer.out, name), 'Address') >= 0,
		out: trim(answer.out)
	};
}

function dnsCheck(io, limit) {
	let mode = named(REGION_MODES, io.config('config', 'routing_mode'));
	if (!mode)
		return { skip: true };
	let text = io.read(CORE_CONFIG, CONFIG_LIMIT);
	if (text == null)
		return { error: 'config file not found' };
	let config = readJson(text);
	if (type(config) != 'object')
		return { error: 'the config is unreadable' };

	let servers = {};
	for (let server in (type(config.dns?.servers) == 'array' ? config.dns.servers : []))
		if (type(server?.tag) == 'string' && serverHost(server))
			servers[server.tag] = serverHost(server);
	let region = servers[mode.tag], secure = servers[SECURE_TAG];
	if (!region)
		return { error: 'DNS server ' + mode.tag + ' is not in the config' };

	let regional = lookup(io, mode.domain, limit);
	let safe = lookup(io, DIAG_DOMAIN, limit);
	return {
		region_label: mode.label,
		region_domain: mode.domain,
		region_server: region,
		region_ok: regional.ok,
		region_output: regional.out,
		secure_server: secure,
		bootstrap: region,
		secure_ok: safe.ok,
		secure_output: safe.out
	};
}

/* ---- report ---- */

function lastLines(text, n) {
	let all = split(rtrim(text ?? ''), '\n');
	return join('\n', map(slice(all, max(0, length(all) - n)), (line) => substr(line, 0, 1000)));
}

/* DISTRIB_DESCRIPTION='…' of /etc/openwrt_release */
function release(io, name) {
	for (let line in lines(io.read('/etc/openwrt_release', 4096)))
		if (startsWith(line, name + '='))
			return trim(substr(line, length(name) + 1), "'\" ");
	return 'unknown';
}

function report(io) {
	/* one clock for all the steps: what there is no time for is left out */
	let end = io.clock() + REPORT_LIMIT, parts = [];
	let limit = function(ms) {
		let left = min(ms, end - io.clock());
		if (left < 200)
			die('late');
		return left;
	};
	let section = function(title, fill) {
		let text;
		try {
			text = fill();
		}
		catch (e) {
			text = (io.clock() >= end - 200) ? '(no time left)' : '(failed)';
		}
		push(parts, '== ' + title + ' ==\n' + text + '\n');
	};

	section('System', () => join('\n', [
		'OpenWrt: ' + release(io, 'DISTRIB_DESCRIPTION'),
		'Arch: ' + release(io, 'DISTRIB_ARCH'),
		'Kernel: ' + trim(io.read('/proc/sys/kernel/osrelease', 256) ?? 'unknown')
	]));
	section('LimCore', () => 'Version: ' +
		(packageVersion(io, packageManager(io), APP_PACKAGE, limit(5000)) ?? 'unknown'));
	let core;
	section('Core', function() {
		core = coreCheck(io, limit);
		return 'Binary: ' + (core.binary ?? 'not installed') + '\nProcess: ' +
			(core.running ? 'running, pid ' + core.pid : 'not running') + '\n' + core.version;
	});
	section('Listening ports', () => length(core?.listen_ports) ? join('\n', core.listen_ports) : 'none');
	section('Kernel modules', function() {
		let facts = features(io, limit(5000));
		return join('\n', map([ 'lc_has_tproxy', 'lc_has_tun', 'lc_has_tcp_brutal', 'lc_has_ip_full' ],
			(name) => substr(name, 7) + ': ' + (facts[name] ? 'yes' : 'no')));
	});
	section('DNS', function() {
		let dns = dnsCheck(io, limit);
		if (dns.skip || dns.error)
			return dns.error ?? 'no regional DNS in this mode';
		return join('\n', [
			sprintf('%s (%s at %s): %s', dns.region_label, dns.region_domain, dns.region_server, dns.region_ok ? 'ok' : 'failed'),
			dns.region_output,
			sprintf('Secure (%s at %s): %s', DIAG_DOMAIN, dns.secure_server ?? 'none', dns.secure_ok ? 'ok' : 'failed'),
			dns.secure_output
		]);
	});
	section('Connectivity', function() {
		let out = [];
		for (let site in SITES)
			push(out, site + ': ' + (siteAnswers(io, site, limit(3000)) ? 'ok' : 'failed'));
		return join('\n', out);
	});
	for (let name in [ 'daemon', 'core' ])
		section('Log: ' + name, () => lastLines(io.tail('/var/run/limcore/' + name + '.log', 65536) ?? 'no log', 50));
	return { report: scrub(replace(join('\n', parts), URL, '[REDACTED_URL]')) };
}

/* ---- the node in use ---- */

function usable(tag) {
	return type(tag) == 'string' && length(tag) > 0;
}

/* Whether the proxy is a group with a choice. */
function chosen(proxy) {
	return !!GROUPS[proxy?.type] && usable(proxy.now);
}

function startingTag(proxies, tag) {
	if (tag != null)
		return tag;
	let global = proxies.GLOBAL?.now;
	if (usable(global) && proxies[global] && !(global in [ 'direct-out', 'block-out' ]))
		return global;
	for (let name, proxy in proxies)
		if (name != 'GLOBAL' && chosen(proxy))
			return name;
	return 'main-out';
}

function lastDelay(proxy) {
	let history = proxy.history;
	return (type(history) == 'array' && length(history)) ? history[length(history) - 1]?.delay : null;
}

/* LimCore's own measurement; with `cache_file` its answers are kept there for half a minute. */
function warmDelay(io, helpers, leaf, passive) {
	if (type(helpers.warm_delay) != 'function')
		return null;
	let path = helpers.cache_file, cache = path ? readJson(io.read(path, 65536)) : null;
	if (type(cache) != 'object')
		cache = {};
	let known = cache[leaf], age = io.time() - (int(known?.at) || 0);
	if (known && age >= 0 && age < WARM_TTL)
		return known.delay;
	// Reading a dashboard must not start a network measurement.
	if (passive)
		return null;
	let delay = null;
	try {
		delay = helpers.warm_delay(leaf);
	}
	catch (e) {}
	if (path) {
		for (let name in keys(cache))
			if (!(io.time() - (int(cache[name]?.at) || 0) < WARM_TTL))
				delete cache[name];
		cache[leaf] = { at: io.time(), delay: delay };
		io.write(path, sprintf('%J', cache), 0600);
	}
	return delay;
}

function activeNode(io, helpers, tag, passive) {
	if (tag != null && (type(tag) != 'string' || hasControls(tag) || length(tag) > 1024))
		return { error: 'no active proxy node' };
	let answer = io.capture([ 'wget', '-q', '-O', '-', '--timeout=3', API ], 3000, { quiet: true, limit: CONFIG_LIMIT });
	if (answer.code != 0 || !length(answer.out))
		return { error: 'Clash API not reachable' };
	let proxies = readJson(answer.out)?.proxies;
	if (type(proxies) != 'object')
		return { error: 'invalid JSON from Clash API' };

	let start = startingTag(proxies, length(tag) ? tag : null), leaf = start, seen = {}, selector = null;
	while (GROUPS[proxies[leaf]?.type]) {
		if (seen[leaf])
			return { error: 'no active proxy node' };
		seen[leaf] = true;
		if (!selector && proxies[leaf].type == 'Selector')
			selector = leaf;
		leaf = proxies[leaf].now;
		if (!usable(leaf))
			return { error: 'no active proxy node' };
	}
	if (type(proxies[leaf]) != 'object')
		return { error: 'no active proxy node' };

	let delay = lastDelay(proxies[leaf]), isGroup = leaf != start;
	if (leaf == 'main-out' || seen['main-out'])
		delay = warmDelay(io, helpers, leaf, passive) ?? delay;
	return {
		node: leaf,
		type: proxies[leaf].type,
		delay: delay,
		group: isGroup ? start : null,
		group_type: isGroup ? proxies[start].type : null,
		selector: selector,
		selected: selector ? proxies[selector].now : null,
		options: selector ? proxies[selector].all : null
	};
}

/* ---- the firewall ---- */

const NFT_LIMIT = 5000;
const NFT_OUTPUT = 1048576;
const UCI_WORDS = [ 'proxy_mode', 'redirect_port', 'tproxy_port', 'dns_port', 'bypass', 'firewall', 'intercept' ];
const NO_FIREWALL = { nft_present: false, nft_rules: '', uci_firewall: '', udp_tproxy: '' };

/* The output of a command, or '' when it fails, is missing or the router cannot run it. */
function output(io, argv) {
	try {
		let answer = io.capture(argv, NFT_LIMIT, { quiet: true, limit: NFT_OUTPUT });
		return (answer?.code == 0 && type(answer.out) == 'string') ? answer.out : '';
	}
	catch (e) {
		return '';
	}
}

function holdsAny(line, words) {
	for (let word in words)
		if (index(line, word) >= 0)
			return true;
	return false;
}

function braces(line, brace) {
	return length(split(line, brace)) - 1;
}

/* The chains named limcore_udp…, from their `chain … {` line to the closing brace. */
function udpChains(listing) {
	let out = [], depth = 0;
	for (let line in lines(listing)) {
		let text = trim(line);
		if (depth <= 0) {
			if (!startsWith(text, 'chain limcore_udp') || braces(text, '{') == 0)
				continue;
			depth = 0;
		}
		if (length(text))
			push(out, text);
		depth += braces(text, '{') - braces(text, '}');
	}
	return join('\n', out);
}

function nftCheck(io) {
	let listing = output(io, [ 'nft', 'list', 'table', 'inet', 'fw4' ]), rules = [], settings = [];
	for (let line in lines(listing))
		if (index(line, 'limcore') >= 0)
			push(rules, trim(line));
	for (let line in lines(output(io, [ 'uci', 'show', 'limcore' ])))
		if (holdsAny(line, UCI_WORDS))
			push(settings, trim(line));
	return {
		nft_present: length(rules) > 0,
		nft_rules: join('\n', rules),
		uci_firewall: join('\n', settings),
		udp_tproxy: udpChains(listing)
	};
}

/* ---- the methods ---- */

/* helpers: LimCore's own warm_delay(leaf) and the file its answers may be cached in (cache_file) */
export function diagMethods(io, helpers) {
	let full = (ms) => ms;
	helpers ??= {};
	return {
		diag_core_check: { call: guarded(() => coreCheck(io, full)) },
		diag_config_check: { call: guarded(() => configCheck(io), { valid: false }) },
		diag_dns_ru: { call: guarded(() => dnsCheck(io, full)) },
		diag_service_restart: {
			call: guarded(function() {
				let code = io.run([ '/etc/init.d/limcore', 'restart' ], 60000);
				return { result: code == 0, exit_code: code };
			}, { result: false })
		},
		diag_report: { call: guarded(() => report(io)) },
		diag_nftables: { call: guarded(() => nftCheck(io), NO_FIREWALL) },
		clash_active_node: {
			args: { tag: 'tag', passive: false },
			call: guarded((args) => activeNode(io, helpers, args.tag, args.passive))
		}
	};
};
