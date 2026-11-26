#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - the core's config: the settings in, the file out. Copyright (C) 2026 l_limon_l
 *
 * generate_client.uc                                  writes the config
 * generate_client.uc probe [apiPort] [socksPort]      prints the config of the availability probe
 * generate_client.uc speedtest [port] [target]        prints the config of the speed test (target: the main node)
 */
'use strict';

import { access, mkdir, readfile, rename, stat, unlink, writefile } from 'fs';
import { cursor } from 'uci';
import { connect } from 'ubus';
import { coreConfig, nodeEnv, speedtestTarget } from 'core_config';
import { probeConfig, speedtestConfig } from 'node_outbound';

const RUN = '/var/run/limcore';
const LISTS = '/etc/limcore/resources/';
const CHECK = 'exec "$0" check -c "$1" >/dev/null 2>&1';
const CHECK_TIMEOUT = 20000;

function log(message) {
	warn(replace(`limcore: ${message}`, /[\x01-\x1f\x7f]/g, ' ') + '\n');
}

function exists(path) {
	return access(path) == true;
}

function json_text(config) {
	return sprintf('%.J\n', config);
}

/* The old file stays until the new one is there in full. */
function write_whole(path, content) {
	let draft = `${path}.new`;
	if (writefile(draft, content) != length(content) || !rename(draft, path)) {
		unlink(draft);
		die(`cannot write ${path}`);
	}
}

function read_settings() {
	let uci = cursor(), sections = [];
	if (!uci.load('limcore'))
		die('cannot read the settings');
	uci.foreach('limcore', null, function(section) {
		push(sections, section);
	});
	return sections;
}

function wan_dns() {
	try {
		let status = connect()?.call('network.interface', 'status', { interface: 'wan' });
		return status?.['dns-server']?.[0];
	}
	catch (e) {
		return null;
	}
}

function core_path(sections) {
	let own = filter(sections, (section) => section['.name'] == 'config')[0]?.custom_core_path;
	for (let path in [ '/usr/bin/sing-box', own ])
		if (type(path) == 'string' && substr(path, 0, 1) == '/' && access(path, 'x'))
			return path;
	return null;
}

/* Does this core take a config: asked once for a binary, the answer is kept. */
function asking(core) {
	let info = core ? stat(core) : null, version = info?.type == 'file' ? `${core} ${info.size} ${info.mtime}` : null;
	return function(name, config) {
		if (version == null || !match(name, /^[a-z0-9-]+$/))
			return false;
		let kept = `${RUN}/${name}`, known = split(trim(readfile(kept) ?? ''), '|');
		if (length(known) == 2 && known[0] == version && known[1] in [ '0', '1' ])
			return known[1] == '1';
		let sample = `${RUN}/${name}.check.json`, code;
		if (!writefile(sample, json_text(config)))
			return false;
		code = system([ '/bin/sh', '-c', CHECK, core, sample ], CHECK_TIMEOUT);
		unlink(sample);
		/* 126 and up: it did not run, or was killed, and has not answered */
		if (code >= 0 && code < 126)
			writefile(kept, `${version}|${code == 0 ? 1 : 0}\n`);
		return code == 0;
	};
}

function main() {
	let sections = read_settings(), command = ARGV[0];
	let env = { accepts: asking(core_path(sections)), exists: exists, log: log };
	let snapshot = { sections: sections };
	mkdir('/var/run');
	mkdir(RUN);

	if (command == 'probe') {
		let only = filter(split(getenv('LIMCORE_PROBE_ONLY') ?? '', ' '), length);
		print(json_text(probeConfig(nodeEnv(snapshot, env), {
			apiPort: ARGV[1], socksPort: ARGV[2], only: length(only) ? only : null
		})));
		return;
	}
	if (command == 'speedtest') {
		print(json_text(speedtestConfig(nodeEnv(snapshot, env), {
			port: ARGV[1], ...speedtestTarget(snapshot, ARGV[2])
		})));
		return;
	}
	if (command != null)
		die(`unknown argument ${command}`);

	snapshot.directList = readfile(LISTS + 'direct_list.txt');
	snapshot.proxyList = readfile(LISTS + 'proxy_list.txt');
	snapshot.wanDns = wan_dns();
	let config = coreConfig(snapshot, env);
	if (config)
		write_whole(getenv('LIMCORE_CORE_OUT') || `${RUN}/core.json`, json_text(config));
}

try {
	main();
}
catch (e) {
	log(e.message);
	exit(1);
}
