/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2023 ImmortalWrt.org
 */

import { mkstemp, readfile } from 'fs';
import { urldecode_params } from 'luci.http';

/* Global variables start */
export const LC_DIR = '/etc/limcore';
export const RUN_DIR = '/var/run/limcore';
/* Global variables end */

/* Utilities start */
/* Kanged from luci-app-commands */
export function shellQuote(s) {
	return `'${replace(s, "'", "'\\''")}'`;
};

export function isBinary(str) {
	for (let off = 0, byte = ord(str); off < length(str); byte = ord(str, ++off))
		if (byte <= 8 || (byte >= 14 && byte <= 31))
			return true;

	return false;
};

export function executeCommand(...args) {
	let outfd = mkstemp();
	let errfd = mkstemp();

	const exitcode = system(`${join(' ', args)} >&${outfd.fileno()} 2>&${errfd.fileno()}`);

	outfd.seek(0);
	errfd.seek(0);

	const stdout = outfd.read(1024 * 512) ?? '';
	const stderr = errfd.read(1024 * 512) ?? '';

	outfd.close();
	errfd.close();

	const binary = isBinary(stdout);

	return {
		command: join(' ', args),
		stdout: binary ? null : stdout,
		stderr,
		exitcode,
		binary
	};
};

export function getTime(epoch) {
	const local_time = localtime(epoch);
	return replace(replace(sprintf(
		'%d-%2d-%2d@%2d:%2d:%2d',
		local_time.year,
		local_time.mon,
		local_time.mday,
		local_time.hour,
		local_time.min,
		local_time.sec
	), ' ', '0'), '@', ' ');

};

export function getDeviceModel() {
	let m = trim(readfile('/tmp/sysinfo/model') ?? '');
	if (!m) m = trim(readfile('/proc/device-tree/model') ?? '');
	if (!m) {
		let board_str = readfile('/etc/board.json');
		if (board_str) {
			try {
				let b = json(board_str);
				if (b?.model?.name) m = b.model.name;
			} catch(e) {}
		}
	}
	if (!m) {
		let host_cmd = executeCommand('/sbin/uci -q get system.@system[0].hostname 2>/dev/null');
		m = trim(host_cmd?.stdout ?? '');
	}
	if (!m) m = 'OpenWrt';

	m = replace(m, /\0/g, '');
	m = replace(m, /^ASUS(RT-|GT-|TUF-|ROG-)/i, 'ASUS $1');
	m = replace(m, /^([A-Za-z0-9]+)(RT-|GT-|TUF-|ROG-)/, '$1 $2');
	return trim(m);
};

export function wGET(url, ua, hwid) {
	if (!url || type(url) !== 'string')
		return null;

	if (!ua)
		ua = 'Wget/1.21 (LimCore, like v2rayN)';

	let model = replace(getDeviceModel(), '"', '');
	let hwid_header = hwid ? `--header="x-hwid: ${hwid}" ` : '';
	const output = executeCommand(`/usr/bin/wget -qO- ${hwid_header}--header="x-device-os: OpenWrt" --header="x-device-model: ${model}" --user-agent ${shellQuote(ua)} --timeout=10 ${shellQuote(url)}`) || {};
	return trim(output.stdout);
};
/* VLESS post-quantum `encryption` (ML-KEM). Xray and sing-box spell the same key
 * differently: Xray adds three padding/timing components that sing-box has no equivalent
 * for, and sing-box then reads the wrong component as the key and refuses the config
 * ("invalid encryption key length"). sing-box wants exactly <suite>.<mode>.<rtt>.<key>,
 * so keep the first three components and the key, and drop what it cannot express.
 *
 * Returns null for anything not recognised — emitting an unknown scheme is a decode
 * FATAL that takes the whole service down, which is far worse than skipping the node. */
export function normalizeVlessEncryption(enc) {
	if (!enc || type(enc) !== 'string')
		return null;
	enc = trim(enc);
	if (!length(enc) || enc === 'none')
		return null;
	if (!match(enc, /^mlkem/))
		return null;

	const parts = split(enc, '.');
	if (length(parts) < 4)
		return null;
	return `${parts[0]}.${parts[1]}.${parts[2]}.${parts[length(parts) - 1]}`;
};

/* Xray's newer xhttp options, as carried in `extra` (a link's query string, xhttpSettings
 * in a JSON config), renamed to what sing-box-extended calls them. The padding obfuscation
 * and the uplink placement change what goes on the wire: a server set up for them answers
 * a client without them by closing the connection, so a node that dropped them on import
 * showed as dead while Happ (Xray) reached it fine. xmux only shapes connection reuse, but
 * is carried for the same reason as the rest - the provider tuned it.
 *
 * Returned as JSON text of sing-box transport fields (the node's xhttp_opts), merged into
 * the transport as is by generate_client. Null when extra carries none of them. */
const XHTTP_OPTS = {
	xPaddingObfsMode: 'x_padding_obfs_mode',
	xPaddingKey: 'x_padding_key',
	xPaddingHeader: 'x_padding_header',
	xPaddingPlacement: 'x_padding_placement',
	xPaddingMethod: 'x_padding_method',
	uplinkHTTPMethod: 'uplink_http_method',
	uplinkDataPlacement: 'uplink_data_placement',
	uplinkDataKey: 'uplink_data_key',
	sessionPlacement: 'session_placement',
	sessionKey: 'session_key',
	seqPlacement: 'seq_placement',
	seqKey: 'seq_key',
	noGRPCHeader: 'no_grpc_header',
	noSSEHeader: 'no_sse_header'
};
const XMUX_OPTS = {
	maxConcurrency: 'max_concurrency',
	maxConnections: 'max_connections',
	cMaxReuseTimes: 'c_max_reuse_times',
	hMaxRequestTimes: 'h_max_request_times',
	hMaxReusableSecs: 'h_max_reusable_secs',
	hKeepAlivePeriod: 'h_keep_alive_period'
};

export function xhttpOpts(extra) {
	if (type(extra) !== 'object')
		return null;
	let opts = {};
	for (let k, v in XHTTP_OPTS)
		if (extra[k] != null && extra[k] !== '')
			opts[v] = extra[k];
	if (type(extra.xmux) === 'object') {
		let xmux = {};
		for (let k, v in XMUX_OPTS)
			if (extra.xmux[k] != null && extra.xmux[k] !== '')
				xmux[v] = extra.xmux[k];
		if (length(xmux))
			opts.xmux = xmux;
	}
	return length(opts) ? sprintf('%J', opts) : null;
};

/* The same fields when they come already in sing-box's spelling (a sing-box JSON
 * subscription's transport). */
export function xhttpOptsSingbox(tr) {
	if (type(tr) !== 'object')
		return null;
	let opts = {};
	for (let k, v in XHTTP_OPTS)
		if (tr[v] != null && tr[v] !== '')
			opts[v] = tr[v];
	if (type(tr.xmux) === 'object' && length(tr.xmux))
		opts.xmux = tr.xmux;
	return length(opts) ? sprintf('%J', opts) : null;
};

/* Xray hides Hysteria2's Salamander obfuscation in finalmask.udp rather than in
 * hysteriaSettings. Without it the server drops every packet as noise, so the node
 * looked dead. Returns { type, password } or null. */
export function xrayHysteriaObfs(ss) {
	const hyS = ss?.hysteriaSettings || {};
	if (type(hyS.obfs) === 'object' && hyS.obfs.type)
		return { type: hyS.obfs.type, password: hyS.obfs.password || null };
	for (let m in (ss?.finalmask?.udp || []))
		if (m?.type === 'salamander')
			return { type: 'salamander', password: m.settings?.password || null };
	return null;
};
/* Utilities end */

/* String helper start */
export function isEmpty(res) {
	return !res || res === 'nil' || (type(res) in ['array', 'object'] && length(res) === 0);
};

export function strToBool(str) {
	return (str === '1') || null;
};

export function strToInt(str) {
	return !isEmpty(str) ? (int(str) || null) : null;
};

export function strToTime(str) {
	if (isEmpty(str))
		return null;
	str = '' + str;
	/* A subscription may already deliver a unit-bearing duration (e.g. sing-box
	 * "10s", "1m30s"); only append 's' to a bare number so we never emit "10ss". */
	return match(str, /[a-zA-Z]$/) ? str : (str + 's');
};

export function removeBlankAttrs(res) {
	let content;

	if (type(res) === 'object') {
		content = {};
		map(keys(res), (k) => {
			if (type(res[k]) in ['array', 'object'])
				content[k] = removeBlankAttrs(res[k]);
			else if (res[k] !== null && res[k] !== '')
				content[k] = res[k];
		});
	} else if (type(res) === 'array') {
		content = [];
		map(res, (k, i) => {
			if (type(k) in ['array', 'object'])
				push(content, removeBlankAttrs(k));
			else if (k !== null && k !== '')
				push(content, k);
		});
	} else
		return res;

	return content;
};

export function validateHostname(hostname) {
	return (match(hostname, /^[a-zA-Z0-9_]+$/) != null ||
		(match(hostname, /^[a-zA-Z0-9_][a-zA-Z0-9_%-.]*[a-zA-Z0-9]$/) &&
			match(hostname, /[^0-9.]/)));
};

export function validation(datatype, data) {
	if (!datatype || !data)
		return null;

	const ret = system(`/sbin/validate_data ${shellQuote(datatype)} ${shellQuote(data)} 2>/dev/null`);
	return (ret === 0);
};
/* String helper end */

/* String parser start */
export function decodeBase64Str(str) {
	if (isEmpty(str))
		return null;

	str = trim(str);
	str = replace(str, '_', '/');
	str = replace(str, '-', '+');

	const padding = length(str) % 4;
	if (padding)
		str = str + substr('====', padding);

	return b64dec(str);
};

export function parseURL(url) {
	if (type(url) !== 'string')
		return null;

	const services = {
		http: '80',
		https: '443'
	};

	const objurl = {};

	objurl.href = url;

	url = replace(url, /#(.+)$/, (_, val) => {
		objurl.hash = val;
		return '';
	});

	url = replace(url, /^(\w[A-Za-z0-9\+\-\.]+):/, (_, val) => {
		objurl.protocol = val;
		return '';
	});

	url = replace(url, /\?(.+)/, (_, val) => {
		objurl.search = val;
		objurl.searchParams = urldecode_params(val);
		return '';
	});

	url = replace(url, /^\/\/([^\/]+)/, (_, val) => {
		val = replace(val, /^([^@]+)@/, (_, val) => {
			objurl.userinfo = val;
			return '';
		});

		val = replace(val, /:(\d+)$/, (_, val) => {
			objurl.port = val;
			return '';
		});

		if (validation('ip4addr', val) ||
		    validation('ip6addr', replace(val, /\[|\]/g, '')) ||
		    validation('hostname', val))
			objurl.hostname = val;

		return '';
	});

	objurl.pathname = url || '/';

	if (!objurl.protocol || !objurl.hostname)
		return null;

	if (objurl.userinfo) {
		objurl.userinfo = replace(objurl.userinfo, /:(.+)$/, (_, val) => {
			objurl.password = val;
			return '';
		});

		if (match(objurl.userinfo, /^[A-Za-z0-9\+\-\_\.]+$/)) {
			objurl.username = objurl.userinfo;
			delete objurl.userinfo;
		} else {
			delete objurl.userinfo;
			delete objurl.password;
		}
	};

	if (!objurl.port)
		objurl.port = services[objurl.protocol];

	objurl.host = objurl.hostname + (objurl.port ? `:${objurl.port}` : '');
	objurl.origin = `${objurl.protocol}://${objurl.host}`;

	return objurl;
};
/* String parser end */
