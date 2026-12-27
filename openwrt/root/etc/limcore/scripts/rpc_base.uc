/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2026 l_limon_l
 *
 * rpcd methods of the LuCI pages: lists, certificates, logs, generators, the core's features.
 */
'use strict';
import {
	CORE_PATH, absolutePath, activeCore, coreVersion, endsWith, guarded, hasControls, isProgram, lines, named,
	startsWith, versionFacts, whole
} from '/etc/limcore/scripts/core_info.uc';
import { systemIo } from '/etc/limcore/scripts/system_io.uc';
import { parseConf } from '/etc/limcore/scripts/wgconf.uc';

const ACL_DIR = '/etc/limcore/resources';
const ACL_LIMIT = 1048576;
const ACL_FILES = {
	direct_list: ACL_DIR + '/direct_list.txt',
	proxy_list: ACL_DIR + '/proxy_list.txt'
};

const CERT_DIR = '/etc/limcore/certs';
const CERT_UPLOAD = '/tmp/limcore_certificate.tmp';
const CERT_LIMIT = 262144;
/* blocks: what the file is made of; extra: blocks that may come with them */
const CERTS = {
	client_ca: { blocks: [ 'CERTIFICATE' ] },
	server_publickey: { blocks: [ 'CERTIFICATE' ] },
	server_privatekey: {
		blocks: [ 'RSA PRIVATE KEY', 'EC PRIVATE KEY', 'PRIVATE KEY' ], extra: [ 'EC PARAMETERS' ], mode: 0600
	},
	client_ech_conf: { blocks: [ 'ECH CONFIGS' ] }
};

const LOGS = { daemon: '/var/run/limcore/daemon.log', core: '/var/run/limcore/core.log' };

export const SITES = {
	google: 'https://www.google.com',
	yandex: 'https://ya.ru',
	speedtest: 'https://www.speedtest.net',
	youtube: 'https://www.youtube.com'
};

const GENERATE_LIMIT = 10000;
const KEY_PAIRS = [ 'reality-keypair', 'vapid-keypair', 'wg-keypair' ];
const HOST_NAME = /^[A-Za-z0-9_]([A-Za-z0-9_.-]*[A-Za-z0-9])?$/;
const BASE64 = /^[A-Za-z0-9+\/]+={0,2}$/;

function failed(text) {
	return { result: false, error: text };
}

export function siteAnswers(io, site, timeout) {
	return io.run([ 'wget', '-q', '-O', '/dev/null', '--spider', '--timeout=3', SITES[site] ], timeout ?? 3000) == 0;
};

/* ---- certificates ---- */

function between(s, head, end) {
	return (length(s) > length(head) + length(end) && startsWith(s, head) && endsWith(s, end))
		? substr(s, length(head), length(s) - length(head) - length(end)) : null;
}

/* The labels of the PEM blocks of a text, or null when one of them is not whole. */
function pemLabels(text) {
	let labels = [], open = null, body = [];
	for (let line in lines(text)) {
		line = trim(line);
		let begin = between(line, '-----BEGIN ', '-----'), end = between(line, '-----END ', '-----');
		if (begin != null) {
			if (open != null)
				return null;
			open = begin;
			body = [];
		}
		else if (end != null) {
			let data = join('', body);
			if (open == null || end != open || length(data) % 4 || !whole(data, BASE64))
				return null;
			push(labels, open);
			open = null;
		}
		else if (open != null)
			push(body, line);
	}
	return open == null ? labels : null;
}

function certificateError(text, kind) {
	if (!length(trim(text ?? '')))
		return 'empty certificate file';
	if (hasControls(text, '\t\n\f\r'))
		return 'illegal file type: binary';
	let fitting = 0, labels = length(text) <= CERT_LIMIT ? pemLabels(text) : null;
	for (let label in labels ?? []) {
		if (label in kind.blocks)
			fitting++;
		else if (!(label in (kind.extra ?? [])))
			return 'this does not look like a correct PEM file';
	}
	return fitting ? null : 'this does not look like a correct PEM file';
}

function saveCertificate(io, name) {
	let kind = named(CERTS, name);
	if (!kind)
		return failed('illegal certificate filename');
	/* lstat: an upload is an ordinary file, a link could bring any file of the router here */
	let st = io.lstat(CERT_UPLOAD);
	let text = st?.type == 'file' ? io.read(CERT_UPLOAD, CERT_LIMIT + 1) : null;
	let error = (st && st.type != 'file') ? 'illegal file type: binary' : certificateError(text, kind);
	if (error)
		return failed(error);
	text = join('\n', lines(trim(text))) + '\n';
	if (!io.mkdirs(CERT_DIR) || !io.write(CERT_DIR + '/' + name + '.pem', text, kind.mode ?? 0644))
		return failed('cannot write the certificate');
	return { result: true };
}

/* ---- generators ---- */

function pemBlock(out, label) {
	let block = null;
	for (let line in lines(out)) {
		line = trim(line);
		if (line == '-----BEGIN ' + label + '-----')
			block = [];
		if (block)
			push(block, line);
		if (block && line == '-----END ' + label + '-----')
			return join('\n', block);
	}
	return null;
}

function lineValue(out, name) {
	for (let line in lines(out))
		if (startsWith(line, name + ':'))
			return trim(substr(line, length(name) + 1));
	return null;
}

function generate(io, kind, params) {
	let args = [ kind ];
	if (kind == 'ech-keypair') {
		if (!whole(params, HOST_NAME) || length(params) > 253)
			return failed('illegal host name');
		push(args, params);
	}
	else if (type(kind) != 'string' || !(kind == 'uuid' || kind in KEY_PAIRS))
		return failed('illegal type');

	let core = activeCore(io);
	if (!core)
		return failed('the core is not installed');
	let answer = io.capture([ core.path, 'generate', ...args ], GENERATE_LIMIT, { quiet: true, limit: 65536 });
	if (answer.code != 0)
		return failed('the core could not generate it');

	let out = answer.out, result;
	if (kind == 'uuid')
		result = { uuid: trim(out) };
	else if (kind == 'ech-keypair')
		result = { ech_cfg: pemBlock(out, 'ECH CONFIGS'), ech_key: pemBlock(out, 'ECH KEYS') };
	else
		result = { private_key: lineValue(out, 'PrivateKey'), public_key: lineValue(out, 'PublicKey') };
	for (let name, value in result)
		if (value == null || value === '')
			return failed('unexpected answer of the core');
	return { result: result };
}

/* ---- the core ---- */

// Checking kernel support on the overview must not run sing-box version.
function kernelModule(io, name) {
	return io.stat('/sys/module/' + name)?.type == 'directory';
}

export function proxyFeatures(io) {
	return {
		lc_has_tproxy: kernelModule(io, 'nft_tproxy') || !!io.stat('/etc/modules.d/nft-tproxy'),
		lc_has_tun: kernelModule(io, 'tun') || io.stat('/dev/net/tun')?.type == 'char' || !!io.stat('/etc/modules.d/30-tun')
	};
};

export function features(io, timeout) {
	let core = activeCore(io), out = {
		core_type: core?.type,
		core_custom: !!core?.custom,
		version: null
	};
	if (core) {
		let facts = versionFacts(coreVersion(io, core.path, timeout));
		out.version = facts.version;
		for (let tag in facts.tags)
			if (!exists(out, tag))
				out[tag] = true;
	}
	out.lc_has_ip_full = !!io.stat('/usr/libexec/ip-full');
	out.lc_has_tcp_brutal = kernelModule(io, 'brutal');
	return { ...out, ...proxyFeatures(io), available_cores: isProgram(io, CORE_PATH) ? [ 'singbox' ] : [] };
};

function detectCore(io, path) {
	if (!absolutePath(path))
		return failed('the path must be absolute');
	if (!isProgram(io, path))
		return failed('not an executable file');
	let answer = io.capture([ path, 'version' ], 10000, { limit: 32768 });
	let facts = versionFacts(answer.out);
	if (answer.code != 0 || !startsWith(trim(answer.out), 'sing-box version ') || !facts.version)
		return failed('not a sing-box core');
	if (!io.save({ config: { custom_core_path: path } }))
		return failed('cannot save the settings');
	return { result: true, type: 'singbox', version: facts.version };
}

/* ---- lists ---- */

function writeList(io, kind, content) {
	let path = named(ACL_FILES, kind);
	if (!path)
		return failed('illegal type');
	if (type(content) != 'string')
		return failed('illegal content');
	if (length(content) > ACL_LIMIT)
		return failed('the list is larger than 1 MiB');
	let text = trim(join('\n', lines(content)));
	if (!io.mkdirs(ACL_DIR) || !io.write(path, length(text) ? text + '\n' : ''))
		return failed('cannot write the list');
	return { result: true };
}

/* ---- the methods ---- */

const PROMISED = { result: false };

export function baseMethods(io) {
	return {
		acllist_read: {
			args: { type: 'type' },
			call: guarded(function(args) {
				let path = named(ACL_FILES, args.type);
				return path ? { content: io.read(path) } : { content: null, error: 'illegal type' };
			}, { content: null })
		},
		acllist_write: {
			args: { type: 'type', content: 'content' },
			call: guarded((args) => writeList(io, args.type, args.content), PROMISED)
		},
		certificate_write: {
			args: { filename: 'filename' },
			call: function(request) {
				let reply = guarded((args) => saveCertificate(io, args.filename), PROMISED)(request);
				guarded(() => io.unlink(CERT_UPLOAD))();
				return reply;
			}
		},
		connection_check: {
			args: { site: 'site' },
			call: guarded((args) => named(SITES, args.site) ? { result: siteAnswers(io, args.site) } : failed('illegal site'),
				PROMISED)
		},
		log_clean: {
			args: { type: 'type' },
			call: guarded(function(args) {
				let path = named(LOGS, args.type);
				if (!path)
					return failed('illegal type');
				return io.empty(path) ? { result: true } : failed('cannot empty the log');
			}, PROMISED)
		},
		singbox_generator: {
			args: { type: 'type', params: 'params' },
			call: guarded((args) => generate(io, args.type, args.params), PROMISED)
		},
		singbox_get_features: {
			call: guarded(() => features(io))
		},
		detect_custom_core: {
			args: { path: 'path' },
			call: guarded((args) => detectCore(io, args.path), PROMISED)
		},
		conf_parse: {
			args: { text: 'text' },
			call: guarded((args) => parseConf(args.text))
		}
	};
};

export const base = baseMethods(systemIo());
