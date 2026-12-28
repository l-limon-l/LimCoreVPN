/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
import { open, popen, readfile, writefile, unlink, rmdir, stat } from 'fs';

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
	// Remove URLs first so a query parameter like ?token= only hides its URL.
	text = replace(text, /[A-Za-z][A-Za-z0-9+.-]{0,30}:\/\/[^ \t\r\n"'<>]+/g, '<url>');
	text = replace(text, /(authorization|cookie|set-cookie|password|passwd|secret|access_token|token|(private|secret|public|pre[_-]?shared|header[_-]?protection|api)[_-]?key|psk([_-]?key)?|client_priv_key|server_pub_key|last_config)["' \t]*[:=][^\r\n]*/gi, '<redacted>');
	text = replace(text, /[A-Za-z0-9_.+-]{1,64}@[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)+/g, '<email>');
	text = replace(text, /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g, '<uuid>');
	text = replace(text, /([A-Za-z]:\\Users\\)[^\\\/\r\n"']+/g, (m, prefix) => prefix + '<user>');
	text = replace(text, /(\/home\/|\/Users\/)[^\/ \t\r\n"']+/g, (m, prefix) => prefix + '<user>');
	text = replace(text, /([Hh][Ww][Ii][Dd]["']?[ \t]*[:=][ \t]*["']?)[0-9A-Fa-f]{8,64}/g, (m, prefix) => prefix + '<hwid>');
	text = replace(text, /(^|[^A-Za-z0-9_:.])([0-9A-Fa-f]{0,4}(:[0-9A-Fa-f]{0,4}){2,7})([A-Za-z0-9_:]*)/g, (m, pre, ip, last, tail) =>
		(tail != '' || ip == '::1' || ip == '::' || (index(ip, '::') < 0 && length(split(ip, ':')) < 6)) ? m : pre + '<ip6>');
	// The shared IPv6 pass also covers colon-separated MACs. Catch other forms here.
	text = replace(text, /([a-f0-9]{2}[:-]){5}[a-f0-9]{2}/gi, '<mac>');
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

const ENDPOINT = 'https://stats.limcore.cc';

// Discard partial lines at both ends of a snapshot. A token must never straddle scrub passes.
function emit(out, text) {
	if (out.write(text) != length(text)) die('short write');
}

function appendTail(out, path, limit) {
	const f = open(path, 'r');
	if (!f) return;
	f.seek(0, 2);
	const size = f.tell();
	let left = min(size, limit), drop = size > left, carry = '';
	f.seek(size - left, 0);
	while (left > 0) {
		let buf = f.read(min(left, 4096));
		if (!buf) break;
		left -= length(buf);
		if (drop) {
			let cut = index(buf, '\n');
			if (cut < 0) continue;
			buf = substr(buf, cut + 1);
			drop = false;
		}
		buf = carry + buf;
		let end = rindex(buf, '\n');
		if (end >= 0) emit(out, scrub(substr(buf, 0, end + 1)));
		carry = substr(buf, end + 1);
		if (length(carry) > 4096) { carry = ''; drop = true; }
	}
	f.close();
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
function collect(out) {
	const release = readfile('/etc/openwrt_release') || '';
	const field = (name) => match(release, regexp(name + "='([^']*)'"))?.[1] || '';
	const summary = [
		'LimCore ' + trim(run('uci -q get limcore.config.routing_mode; uci -q get limcore.config.proxy_mode; uci -q get limcore.config.dns_through_vpn') || ''),
		'OpenWrt ' + field('DISTRIB_RELEASE') + ' ' + field('DISTRIB_TARGET'),
		'core ' + trim(readfile('/var/run/limcore/core.info') || ''),
	];
	emit(out, scrub(join('\n', summary)) + '\n');
	for (let name, kib in { core: 64, daemon: 24, health: 16 }) {
		emit(out, '\n== ' + name + '\n');
		let path = '/var/run/limcore/' + name + '.log';
		appendTail(out, path + '.1', kib * 512);
		appendTail(out, path, kib * 1024);
	}
	emit(out, '\n== speedtest\n');
	appendTail(out, '/tmp/limcore-speedtest.result.trace', 4096);
	appendTail(out, '/tmp/limcore-speedtest.log', 8192);
	let lines = run("(logread -e limcore; logread -e sing-box) 2>/dev/null | tail -c 16384");
	let cut = index(lines, '\n');
	emit(out, '\n== logread\n' + (cut < 0 ? '' : scrub(substr(lines, cut + 1))));
	emit(out, '\n== update\n');
	appendTail(out, '/tmp/limcore-update.log', 8192);
}

/* Some Russian networks cut a connection to Cloudflare after 16-20 KB, so the logs go gzipped in
 * pieces of PART bytes (~8 KB of base64), a curl request for each; the worker puts
 * them together when the last one arrives and answers it with the support code. */
const PART = 6000;
const MAX_PARTS = 40;

function post_part(file) {
	for (let attempt = 0; attempt < 3; attempt++) {
		const answer = run('curl -q -fsS --max-time 15 --max-filesize 4096 -H "Content-Type: application/json" --data-binary @' + file + ' ' + ENDPOINT + '/v1/logs/part 2>/dev/null | head -c 4096');
		if (answer) return answer;
	}
	return null;
}

/* Sends the scrubbed logs (and an optional note) to the developer; the answer is a support code. */
function submit(note, dir) {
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
	// The protocol needs total before the first POST. Only the compressed stream is spooled.
	const archive = dir + '/stream.gz', file = dir + '/part.json';
	const out = popen('umask 077; ulimit -f 480; exec gzip -c > ' + archive, 'w');
	if (!out) return { result: false, error: 'cannot start gzip' };
	collect(out);
	if (out.close() != 0) return { result: false, error: 'could not pack logs' };
	const size = stat(archive)?.size ?? 0;
	if (!size || size > PART * MAX_PARTS) return { result: false, error: 'invalid log size' };
	const total = int((size + PART - 1) / PART);
	const upload = replace(trim(readfile('/proc/sys/kernel/random/uuid') || ''), /-/g, '');
	if (!match(upload, /^[0-9a-f]{32}$/)) return { result: false, error: 'no random id' };
	const input = open(archive, 'r');
	let code = null;
	for (let n = 0; n < total; n++) {
		let chunk = input.read(PART);
		if (length(chunk) != min(PART, size - n * PART)) break;
		const body = { ...common, upload, n, total, format: 'gzip', data: b64enc(chunk) };
		if (n == 0 && note) body.note = scrub(substr(note, 0, 2000));
		let payload = sprintf('%J', body);
		if (length(payload) > 16000 || writefile(file, payload) != length(payload)) break;
		const answer = post_part(file);
		if (!answer) break;
		let reply = json(answer);
		if (n == total - 1) code = reply?.code;
		else if (reply?.received != n + 1 || reply?.total != total) break;
	}
	input.close();
	return code && match(code, /^[A-Z0-9]{4}-[A-Z0-9]{4}$/)
		? { result: true, code } : { result: false, error: 'upload not confirmed' };
}

export function send_logs(note) {
	// Importing fs.mkdtemp prevents the entire rpcd object from loading on OpenWrt 24.10.
	const dir = trim(run('umask 077; mktemp -d /tmp/limcore-report.XXXXXX'));
	if (!match(dir, /^\/tmp\/limcore-report\.[a-zA-Z0-9]{6}$/))
		return { result: false, error: 'no temporary directory' };
	let result;
	try { result = submit(note, dir); }
	catch (e) { result = { result: false, error: 'could not prepare or send logs' }; }
	unlink(dir + '/part.json');
	unlink(dir + '/stream.gz');
	rmdir(dir);
	return result;
};
