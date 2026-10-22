/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
import { open, popen, readfile, writefile, unlink } from 'fs';

/* "Send logs to the developer" on the router: the same scrubbing as the apps (tools/telemetry,
 * scrub.js and scrub-cases.json) in ucode's POSIX regexes, which have no lookbehind; the worker
 * scrubs every upload again with the original rules. */

const KEEP_HOSTS = [ 'github.com', 'githubusercontent.com', 'gstatic.com', 'google.com', 'cloudflare.com', 'workers.dev', 'openwrt.org' ];
const EXTENSIONS = [
	'json', 'dat', 'kt', 'java', 'go', 'cpp', 'h', 'hpp', 'qml', 'js', 'ts', 'txt', 'log', 'so', 'apk', 'exe', 'dll',
	'xml', 'conf', 'yaml', 'yml', 'toml', 'png', 'ico', 'svg', 'db', 'sh', 'py', 'zip', 'gz', 'tar', 'mmdb', 'srs',
	'ipk', 'deb', 'rpm', 'ini', 'cfg', 'pem', 'key', 'crt', 'service', 'socket', 'sock', 'pid', 'lock', 'tmp', 'bak',
	'md', 'html', 'css', 'uc', 'lua', 'jar', 'aar', 'dmp', 'ps1', 'bat', 'cmd', 'mo', 'qm', 'ut', 'lmo'
];
const PACKAGES = [ 'com.limcore', 'com.android', 'android', 'androidx', 'java', 'javax', 'kotlin', 'kotlinx', 'dalvik', 'sun', 'libcore', 'go', 'golang.org' ];

function keep_ipv4(a, b) {
	return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31) ||
		(a == 192 && b == 168) || (a == 198 && (b == 18 || b == 19)) || a == 255;
}

function ends_with(s, tail) {
	return length(s) >= length(tail) && substr(s, length(s) - length(tail)) == tail;
}

function keep_domain(token) {
	if (match(token, /[A-Z]/)) return true;
	const parts = split(token, '.');
	if (index(EXTENSIONS, parts[length(parts) - 1]) >= 0) return true;
	for (let p in PACKAGES)
		if (token == p || substr(token, 0, length(p) + 1) == p + '.') return true;
	for (let h in KEEP_HOSTS)
		if (token == h || ends_with(token, '.' + h)) return true;
	return false;
}

/* ucode's regexes have no lookbehind/lookahead: the character before a token is matched as
 * [pre] and put back, a [tail] that would continue the token makes the match stay as it was. */
export function scrub(text) {
	if (!text) return '';
	text = replace(text, /[A-Za-z][A-Za-z0-9+.-]{0,30}:\/\/[^ \t\r\n"'<>]+/g, '<url>');
	text = replace(text, /[A-Za-z0-9_.+-]{1,64}@[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)+/g, '<email>');
	text = replace(text, /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g, '<uuid>');
	text = replace(text, /([A-Za-z]:\\Users\\)[^\\\/\r\n"']+/g, (m, prefix) => prefix + '<user>');
	text = replace(text, /(\/home\/|\/Users\/)[^\/ \t\r\n"']+/g, (m, prefix) => prefix + '<user>');
	text = replace(text, /([Hh][Ww][Ii][Dd]["']?[ \t]*[:=][ \t]*["']?)[0-9A-Fa-f]{8,64}/g, (m, prefix) => prefix + '<hwid>');
	text = replace(text, /(^|[^A-Za-z0-9_:.])([0-9A-Fa-f]{0,4}(:[0-9A-Fa-f]{0,4}){2,7})([A-Za-z0-9_:]*)/g, (m, pre, ip, last, tail) =>
		(tail != '' || ip == '::1' || ip == '::' || (index(ip, '::') < 0 && length(split(ip, ':')) < 6)) ? m : pre + '<ip6>');
	text = replace(text, /(^|[^A-Za-z0-9_.])([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})([A-Za-z0-9_]*(\.[0-9]+)*)/g, (m, pre, a, b, c, d, tail) => {
		const o = [ +a, +b, +c, +d ];
		if (tail != '') return m;
		for (let n in o)
			if (n > 255) return m;
		return keep_ipv4(o[0], o[1]) ? m : pre + '<ip>';
	});
	text = replace(text, /(^|[^A-Za-z0-9\/+=_-])([A-Za-z0-9+\/_-]{32,}={0,2})([A-Za-z0-9\/+=_-]*)/g, (m, pre, token, tail) =>
		(tail == '' && match(token, /[0-9]/) && match(token, /[A-Za-z]/) && substr(token, 0, 1) != '/') ? pre + '<secret>' : m);
	text = replace(text, /(^|[^A-Za-z0-9_.-])(([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z][A-Za-z0-9-]{1,62})([(A-Za-z0-9_-]|\.[A-Za-z0-9_])?/g,
		(m, pre, host, label, inner, tail) => (tail || keep_domain(host)) ? m : pre + '<host>');
	return text;
};

const ENDPOINT = 'https://stats.limcore.org';

function tail(path, bytes) {
	const f = open(path, 'r');
	if (!f) return '';
	f.seek(0, 2);
	const size = f.tell();
	f.seek(size > bytes ? size - bytes : 0);
	const text = f.read('all') || '';
	f.close();
	return text;
}

function run(cmd) {
	const p = popen(cmd);
	if (!p) return '';
	const out = p.read('all') || '';
	p.close();
	return out;
}

function clean(s) {
	return substr(replace(trim(s || ''), /[^A-Za-z0-9 ._()\/+-]/g, ''), 0, 80);
}

/* LimCore's logs on the router, newest lines kept: the core and daemon logs, the system log's
 * LimCore lines, the last update's output and a summary of the settings that shape them. */
function collect() {
	const release = readfile('/etc/openwrt_release') || '';
	const field = (name) => match(release, regexp(name + "='([^']*)'"))?.[1] || '';
	const summary = [
		'LimCore ' + trim(run('uci -q get limcore.config.routing_mode; uci -q get limcore.config.proxy_mode; uci -q get limcore.config.dns_through_vpn') || ''),
		'OpenWrt ' + field('DISTRIB_RELEASE') + ' ' + field('DISTRIB_TARGET'),
		'core ' + trim(readfile('/var/run/limcore/core.info') || ''),
	];
	return join('\n', summary) +
		'\n== core\n' + tail('/var/run/limcore/core.log', 160 * 1024) +
		'\n== daemon\n' + tail('/var/run/limcore/daemon.log', 96 * 1024) +
		'\n== logread\n' + substr(run("logread -e limcore 2>/dev/null; logread -e sing-box 2>/dev/null"), -96 * 1024) +
		'\n== update\n' + tail('/tmp/limcore-update.log', 16 * 1024);
}

/* Some Russian networks cut a connection to Cloudflare after 16-20 KB, so the logs go gzipped in
 * pieces of PART bytes (~8 KB of base64), a wget (and so a connection) for each; the worker puts
 * them together when the last one arrives and answers it with the support code. */
const PART = 6000;
const MAX_PARTS = 40;

function post_part(file) {
	for (let attempt = 0; attempt < 3; attempt++) {
		const answer = run(`wget -q -T 30 -O - --post-file=${file} ${ENDPOINT}/v1/logs/part 2>/dev/null`);
		if (answer) return answer;
	}
	return null;
}

/* Sends the scrubbed logs (and an optional note) to the developer; the answer is a support code. */
export function send_logs(note) {
	const id = trim(run('/usr/bin/limcore-telemetry id 2>/dev/null'));
	if (!match(id, /^[0-9a-f]{32}$/)) return { result: false, error: 'no install id' };
	const release = readfile('/etc/openwrt_release') || '';
	const field = (name) => match(release, regexp(name + "='([^']*)'"))?.[1] || '';
	const version = trim(run("apk list -I luci-app-limcore 2>/dev/null | sed -n 's/^luci-app-limcore-\\([^ ]*\\).*/\\1/p' | head -1; " +
		"opkg list-installed luci-app-limcore 2>/dev/null | sed -n 's/^luci-app-limcore *- *\\([^ ]*\\).*/\\1/p' | head -1"));
	const common = {
		id, platform: 'openwrt',
		version: clean(split(version, '\n')[0]),
		os: clean('OpenWrt ' + field('DISTRIB_RELEASE') + ' ' + field('DISTRIB_TARGET')),
		arch: clean(field('DISTRIB_ARCH')),
		lang: clean(trim(run('uci -q get luci.main.lang'))),
		device: clean(readfile('/tmp/sysinfo/model')),
		tz: clean(trim(run('uci -q get system.@system[0].zonename'))),
	};
	const raw = '/tmp/limcore-logs.txt';
	writefile(raw, scrub(collect()));
	system(`gzip -c ${raw} > ${raw}.gz`);
	const packed = readfile(`${raw}.gz`) || '';
	unlink(raw);
	unlink(`${raw}.gz`);
	if (!length(packed)) return { result: false, error: 'could not pack the logs' };
	const total = int((length(packed) + PART - 1) / PART);
	if (total > MAX_PARTS) return { result: false, error: 'logs too large' };
	const upload = replace(trim(readfile('/proc/sys/kernel/random/uuid') || ''), /-/g, '');
	if (!match(upload, /^[0-9a-f]{32}$/)) return { result: false, error: 'no random id' };

	const file = '/tmp/limcore-logs.json';
	let answer = null;
	for (let n = 0; n < total; n++) {
		const body = { upload, n, total, format: 'gzip', data: b64enc(substr(packed, n * PART, PART)) };
		for (let k in common) body[k] = common[k];
		if (n == 0 && note) body.note = scrub(substr(note, 0, 2000));
		writefile(file, sprintf('%J', body));
		answer = post_part(file);
		if (!answer) break;
	}
	unlink(file);
	let code = null;
	try { code = json(answer)?.code; } catch (e) { code = null; }
	return code ? { result: true, code } : { result: false, error: answer ? 'bad answer from the server' : 'no answer from the server (or too many logs today)' };
};
