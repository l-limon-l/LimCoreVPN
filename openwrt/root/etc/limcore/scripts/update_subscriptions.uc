#!/usr/bin/ucode
/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Copyright (C) 2026 l_limon_l */
/*
 * LimCore - updates subscriptions. Argument (optional): md5 of one subscription's URL.
 * The last line of output on success is LIMCORE_SUB_OK.
 */
'use strict';

import { mkdir, open, popen, readfile, stat, unlink } from 'fs';
import { connect } from 'ubus';
import { cursor } from 'uci';

import { deviceModel, update } from 'subscription';

const RUN_DIR = '/var/run/limcore';
const ANSWER_LIMIT = 8 * 1024 * 1024;
const OUTPUT_LIMIT = 64 * 1024;

const uci = cursor();

function capture(command) {
	let p = popen(command, 'r'), output = p?.read(OUTPUT_LIMIT);
	p?.close();
	return output ?? '';
}

function boardName() {
	try {
		return json(readfile('/etc/board.json')).model.name;
	}
	catch (e) {
		return null;
	}
}

const io = {
	run: (command) => system(command),
	capture: capture,
	temp: () => trim(capture('mktemp /tmp/limcore-sub.XXXXXX 2>/dev/null')) || null,
	read: (path) => stat(path)?.size < ANSWER_LIMIT ? readfile(path) : null,
	remove: (path) => unlink(path),
	exists: (path) => stat(path) != null,
	features: () => connect()?.call('luci.limcore', 'singbox_get_features', {}),
	model: () => deviceModel([
		readfile('/tmp/sysinfo/model'), readfile('/proc/device-tree/model'), boardName(),
		uci.get_first('system', 'system', 'hostname')
	]),
	log: function(text) {
		let t = localtime(), file = open(RUN_DIR + '/daemon.log', 'a');
		file?.write(sprintf('%04d-%02d-%02d %02d:%02d:%02d [SUBSCRIBE] %s\n',
			t.year, t.mon, t.mday, t.hour, t.min, t.sec, text));
		file?.close();
	}
};

mkdir(RUN_DIR);
if (!update(uci, io, ARGV[0]))
	exit(1);
print('LIMCORE_SUB_OK\n');
