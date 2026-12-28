/* SPDX-License-Identifier: GPL-2.0-or-later */
/* LimCore - link parser tests. Copyright (C) 2026 l_limon_l */
/* Run: openwrt/tests/ucode.sh links */
'use strict';

import * as m from 'link';

let passed = 0, failed = 0;

/* Text that does not depend on key order. */
function canon(v) {
	if (type(v) == 'object')
		return '{' + join(',', map(sort(keys(v)), (k) => sprintf('%J:', k) + canon(v[k]))) + '}';
	if (type(v) == 'array')
		return '[' + join(',', map(v, (item) => canon(item))) + ']';
	return sprintf('%J', v);
}

function check(name, got, want) {
	if (canon(got) === canon(want)) {
		passed++;
		return;
	}
	failed++;
	printf('FAIL %s\n  got  %s\n  want %s\n', substr(name, 0, 200), canon(got), canon(want));
}

const ALL = { features: {
	with_quic: true, with_utls: true, with_wireguard: true, with_gvisor: true, with_naive_outbound: true
} };
const NONE = {};

function without(feature) {
	let features = { ...ALL.features };
	delete features[feature];
	return { features };
}

/* JSON options are compared as objects. */
function unpack(answer) {
	for (let key in [ 'xhttp_headers', 'xhttp_opts', 'naive_extra_headers' ])
		if (answer.node && answer.node[key] != null) {
			if (type(answer.node[key]) != 'string')
				answer.node[key] = [ 'not text' ];
			else
				answer.node[key] = json(answer.node[key]);
		}
	return answer;
}

/* The whole node: type, address example.com and the label "address:port" unless the fields say otherwise. */
function node(link, kind, port, fields, env) {
	let want = { type: kind, address: 'example.com', port, ...fields };
	want.label = want.label ?? ((index(want.address, ':') < 0 ? want.address : '[' + want.address + ']') + ':' + want.port);
	check(link, unpack(m.parseLink(link, env ?? ALL)), { node: want });
}

function error(link, want, env) {
	check(link, m.parseLink(link, env ?? ALL), want);
}

/* Only the named fields; null = absent. */
function some(link, fields, env) {
	let answer = unpack(m.parseLink(link, env ?? ALL)), got = {};
	for (let key in fields)
		got[key] = answer.node ? answer.node[key] : answer;
	check(link, got, fields);
}

function vmess(data, label) {
	return 'vmess://' + b64enc(sprintf('%J', { v: '2', add: 'example.com', port: 443, id: 'uuid-1', ...data })) + (label ?? '');
}

/* ---- decodeBase64, percentDecode ---- */

for (let c in [
	[ 'aGVsbG8=', 'hello' ], [ 'aGVsbG8', 'hello' ], [ 'aGVs\nbG8 \t\r\n', 'hello' ],
	[ '+/8=', '\xfb\xff' ], [ '-_8', '\xfb\xff' ], [ '+_8=', '\xfb\xff' ], [ 'AGE=', '\x00a' ], [ '', '' ],
	[ 'a', null ], [ 'aGVsb', null ], [ 'aG=sbG8=', null ], [ 'aGV%bG8=', null ], [ 'привет', null ],
	[ 'YWJj\x00', null ], [ null, null ], [ 5, null ], [ {}, null ]
])
	check('decodeBase64 ' + sprintf('%J', c[0]), m.decodeBase64(c[0]), c[1]);

for (let c in [
	[ 'a%20b', 'a b' ], [ '%', '%' ], [ '%4', '%4' ], [ '%zz', '%zz' ], [ '100%', '100%' ], [ '%%41', '%A' ],
	[ '%2541', '%41' ], [ '%D0%9f', 'П' ], [ 'a+b', 'a+b' ], [ '%2B%2f%3A', '+/:' ], [ 'a%00b', 'a\x00b' ],
	[ '%G1%1G', '%G1%1G' ], [ '', '' ], [ null, null ], [ [], null ]
])
	check('percentDecode ' + sprintf('%J', c[0]), m.percentDecode(c[0]), c[1]);

/* ---- readUrl ---- */

function url(link, fields) {
	let u = m.readUrl(link), got = {};
	for (let key in fields)
		got[key] = u ? u[key] : null;
	check('readUrl ' + link, got, fields);
}

url('VLESS://u:p@example.com:443/path/x?a=1&b=2#Label', {
	scheme: 'vless', userinfo: 'u:p', user: 'u', password: 'p', host: 'example.com', port: '443',
	path: '/path/x', query: { a: '1', b: '2' }, fragment: 'Label'
});
url('x://example.com', { user: null, password: null, host: 'example.com', port: null, path: null, query: {}, fragment: null });
url('x-1.a+b://h', { scheme: 'x-1.a+b' });
url('x://[2001:db8::1]:8443/p', { host: '2001:db8::1', port: '8443', path: '/p' });
url('x://u@[2001:db8::1]', { host: '2001:db8::1', port: null });
url('x://u@[2001:db8::1]?a=1', { host: '2001:db8::1', query: { a: '1' } });
url('x://u@example.com:', { host: 'example.com', port: '' });
url('x://a@b@c:p@q@example.com:1', { user: 'a@b@c', password: 'p@q', host: 'example.com', port: '1' });
url('x://a:b:c@example.com', { user: 'a', password: 'b:c', userinfo: 'a:b:c' });
url('x://example.com/x@y', { user: null, host: 'example.com', path: '/x@y' });
url('x://u@example.com?q=a@b', { user: 'u', host: 'example.com', query: { q: 'a@b' } });
url('x://u@example.com#a#b?c=d@e', { fragment: 'a#b?c=d@e', query: {}, host: 'example.com' });
url('x://u@example.com?a=b?c=d', { query: { a: 'b?c=d' } });
url('x://%3A%2F%40:%3A%2F%3F%23%5B%5D%40%25%26@example.com', { user: ':/@', password: ':/?#[]@%&' });
url('x://a+b:c+d@example.com?q=a+b&pbk=a+b&z=%2B#e+f', {
	user: 'a+b', password: 'c+d', query: { q: 'a b', pbk: 'a+b', z: '+' }, fragment: 'e+f'
});
for (let key in [ 'pbk', 'pk', 'hk', 'privateKey', 'publicKey', 'presharedKey', 'password', 'private_key', 'host_key', 'hostKey',
                 'privatekey', 'publickey', 'presharedkey', 'passphrase', 'obfs-password', 'obfsParam', 'auth' ])
	url('x://h?' + key + '=a+/b%2B=', { query: { [key]: 'a+/b+=' } });
url('x://h?a=1&a=2&A=3&b=&b=4&=5&&c', { query: { a: '1', A: '3', b: '', c: '' } });
url('x://h?a=x=y&b=%zz&c=%4&d=100%&e=%2541', { query: { a: 'x=y', b: '%zz', c: '%4', d: '100%', e: '%41' } });
url('x://u%zz:p%@h#l%g', { user: 'u%zz', password: 'p%', fragment: 'l%g' });
url('  x://h#l \n', { host: 'h', fragment: 'l' });
url('x://', { host: '', port: null });
for (let bad in [ '', 'x', 'x:/h', '://h', '1x://h', 'a b://h', 'x://u@[2001:db8::1', 'x://[::1]443', null, 1, [] ])
	check('readUrl bad ' + sprintf('%J', bad), m.readUrl(bad), null);

/* ---- anytls ---- */

node('anytls://pw@example.com', 'anytls', '443', { password: 'pw', tls: '1', tls_insecure: '0' });
node('anytls://p%40w%3A@192.0.2.1:8443/?sni=s.example&insecure=1#A%20b', 'anytls', '8443', {
	address: '192.0.2.1', label: 'A b', password: 'p@w:', tls: '1', tls_sni: 's.example', tls_insecure: '1'
});
some('anytls://a:b%3Ac@example.com', { password: 'a:b:c' });
some('anytls://:b@example.com', { password: ':b' });
some('anytls://pw@example.com?insecure=true', { tls_insecure: '1' });
some('anytls://pw@example.com?insecure=yes', { tls_insecure: '0' });

/* ---- http, https ---- */

node('http://example.com', 'http', '80', { tls: '0' });
node('http://u%C3%A9:p%2Fw@example.com:8080', 'http', '8080', { username: 'ué', password: 'p/w', tls: '0' });
node('https://u:p@example.com', 'http', '443', { username: 'u', password: 'p', tls: '1' });
node('HTTPS://u@[2001:db8::5]:8443', 'http', '8443', {
	address: '2001:db8::5', label: '[2001:db8::5]:8443', username: 'u', tls: '1'
});

/* ---- hysteria ---- */

node('hysteria://example.com:1000', 'hysteria', '1000', { hysteria_protocol: 'udp', tls: '1', tls_insecure: '0' });
node('hysteria://example.com:1000?protocol=udp&auth=a%2Bb&obfsParam=o&downmbps=50&upmbps=10&peer=p.example&alpn=h3,hq&insecure=1#H',
	'hysteria', '1000', {
		label: 'H', hysteria_protocol: 'udp', hysteria_auth_type: 'string', hysteria_auth_payload: 'a+b',
		hysteria_obfs_password: 'o', hysteria_down_mbps: '50', hysteria_up_mbps: '10', tls: '1',
		tls_sni: 'p.example', tls_alpn: [ 'h3', 'hq' ], tls_insecure: '1'
	});
some('hysteria://example.com:1000?insecure=true&auth=', { tls_insecure: '1', hysteria_auth_type: null });

/* ---- hysteria2 ---- */

node('hysteria2://pw@example.com', 'hysteria2', '443', { password: 'pw', tls: '1', tls_insecure: '0' });
node('hy2://u%40:p%3Aw@example.com:8443/?obfs=salamander&obfs-password=op&sni=s.example&insecure=1#x',
	'hysteria2', '8443', {
		label: 'x', password: 'u@:p:w', hysteria_obfs_type: 'salamander', hysteria_obfs_password: 'op',
		tls: '1', tls_sni: 's.example', tls_insecure: '1'
	});
some('hy2://pw@example.com?obfs-password=a+b', { hysteria_obfs_password: 'a+b' });
some('hysteria://example.com:1?auth=a+b&obfsParam=c+d', { hysteria_auth_payload: 'a+b', hysteria_obfs_password: 'c+d' });
some('ssh://u@example.com?passphrase=a+b', { ssh_priv_key_pp: 'a+b' });
some('hy2://pw@example.com?allow_insecure=1', { tls_insecure: '1' });
some('hysteria2://pw@example.com?allow_insecure=true&insecure=0', { tls_insecure: '1' });

/* ---- mieru ---- */

node('mieru://u:p@example.com?port=2000-2010&protocol=TCP&multiplexing=MULTIPLEXING_LOW', 'mieru', '0', {
	username: 'u', password: 'p', mieru_protocol: 'TCP', mieru_port_range: '2000-2010',
	mieru_multiplexing: 'MULTIPLEXING_LOW'
});
node('mieru://u:p@[2001:db8::2]#M', 'mieru', '0', { address: '2001:db8::2', label: 'M', username: 'u', password: 'p' });

/* ---- naive ---- */

node('naive://u:p@example.com', 'naive', '443', { username: 'u', password: 'p', tls: '0', tls_sni: 'example.com' });
node('naive+http://u:p@example.com:80?security=tls&sni=s.example', 'naive', '80', {
	username: 'u', password: 'p', tls: '1', tls_sni: 's.example'
});
node('naive+https://u:p@example.com?uot=1&quic=1&header=X-Key:%20a:b#N', 'naive', '443', {
	label: 'N', username: 'u', password: 'p', tls: '1', tls_sni: 'example.com', naive_udp_over_tcp: '1',
	naive_quic: '1', naive_extra_headers: { 'X-Key': 'a:b' }
});
some('naive+https://u@example.com?uot=0&quic=0&header=nocolon', {
	naive_udp_over_tcp: null, naive_quic: null, naive_extra_headers: null
});

/* ---- socks ---- */

for (let c in [ [ 'socks', '5' ], [ 'socks4', '4' ], [ 'socks4a', '4' ], [ 'socks5', '5' ], [ 'socks5h', '5' ] ]) {
	node(c[0] + '://example.com', 'socks', '1080', { socks_version: c[1] });
	node(c[0] + '://u%20x:p%40@example.com:9050#S', 'socks', '9050', {
		label: 'S', username: 'u x', password: 'p@', socks_version: c[1]
	});
}

/* ---- ss ---- */

const SS = { shadowsocks_encrypt_method: 'aes-128-gcm', password: '???>>>' };
/* 'aes-128-gcm:???>>>' in base64 has both '/' and '+' */
const SS_STD = 'YWVzLTEyOC1nY206Pz8/Pj4+', SS_URL = 'YWVzLTEyOC1nY206Pz8_Pj4-';
const KEY16 = 'MDEyMzQ1Njc4OWFiY2RlZg==';

node('ss://aes-128-gcm:%3F%3F%3F%3E%3E%3E@example.com:8388', 'shadowsocks', '8388', SS);
node('ss://' + SS_STD + '@example.com:8388#S', 'shadowsocks', '8388', { ...SS, label: 'S' });
node('ss://' + SS_URL + '@example.com:8388/?x=1', 'shadowsocks', '8388', SS);
node('ss://' + replace(SS_STD, '/', '%2F') + '@[2001:db8::3]:8388/', 'shadowsocks', '8388', { ...SS, address: '2001:db8::3' });
node('ss://' + b64enc('aes-128-gcm:???>>>@example.com:8388') + '#Old%20form', 'shadowsocks', '8388', { ...SS, label: 'Old form' });
node('ss://' + b64enc('aes-128-gcm:a@b:c%41#d/?e@example.com:8388'), 'shadowsocks', '8388', { ...SS, password: 'a@b:c%41#d/?e' });
node('ss://' + rtrim(b64enc('aes-128-gcm:p@[2001:db8::4]:8388'), '='), 'shadowsocks', '8388', { ...SS, address: '2001:db8::4', password: 'p' });
node('ss://' + rtrim(b64enc('aes-256-gcm:p'), '=') + '@example.com:1', 'shadowsocks', '1', {
	shadowsocks_encrypt_method: 'aes-256-gcm', password: 'p'
});
node('ss://' + b64enc('aes-256-gcm:a:b:c') + '@example.com:1', 'shadowsocks', '1', {
	shadowsocks_encrypt_method: 'aes-256-gcm', password: 'a:b:c'
});
node('ss://2022-blake3-aes-128-gcm:' + KEY16 + ':' + KEY16 + '@example.com:1', 'shadowsocks', '1', {
	shadowsocks_encrypt_method: '2022-blake3-aes-128-gcm', password: KEY16 + ':' + KEY16
});
node('ss://aes-128-gcm%3Ap@example.com:1', 'shadowsocks', '1', { shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p' });
node('ss://none:@example.com:1', 'shadowsocks', '1', { shadowsocks_encrypt_method: 'none' });
node('ss://aes-128-gcm:p@example.com:1/?plugin=simple-obfs%3Bobfs%3Dhttp%3Bobfs-host%3Da.example', 'shadowsocks', '1', {
	shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p', shadowsocks_plugin: 'obfs-local',
	shadowsocks_plugin_opts: 'obfs=http;obfs-host=a.example'
});
some('ss://aes-128-gcm:p@example.com:1?plugin=v2ray-plugin;mode=websocket', {
	shadowsocks_plugin: 'v2ray-plugin', shadowsocks_plugin_opts: 'mode=websocket'
});
some('ss://aes-128-gcm:p@example.com:1?plugin=obfs-local', { shadowsocks_plugin: 'obfs-local', shadowsocks_plugin_opts: null });
for (let method in [ 'none', 'aes-128-gcm', 'aes-192-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
                     '2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305' ])
	some('ss://' + method + ':p@example.com:1', { shadowsocks_encrypt_method: method });
error('ss://rc4-md5:p@example.com:1', { error: 'unsupported', reason: 'method' });
error('ss://' + b64enc('rc4-md5:p@example.com:1'), { error: 'unsupported', reason: 'method' });
error('ss://!!!!@example.com:1', { error: 'malformed' });
error('ss://example.com:1', { error: 'malformed' });
error('ss://aes-128-gcm:@example.com:1', { error: 'malformed' });
error('ss://', { error: 'malformed' });

/* ---- shadowtls ---- */

node('shadowtls://st@example.com:443?password=a+b%2F', 'shadowsocks', '443', {
	shadowsocks_encrypt_method: '2022-blake3-aes-256-gcm', password: 'a+b/', shadowtls_enabled: '1',
	shadowtls_password: 'st', shadowtls_version: '3'
});
node('shadowtls://s%40t@example.com:8443?method=aes-128-gcm&password=p&version=2&sni=s.example&fp=chrome#T', 'shadowsocks', '8443', {
	label: 'T', shadowsocks_encrypt_method: 'aes-128-gcm', password: 'p', shadowtls_enabled: '1',
	shadowtls_password: 's@t', shadowtls_version: '2', tls_sni: 's.example', tls_utls: 'chrome'
});
error('shadowtls://st@example.com:1?method=rc4-md5&password=p', { error: 'unsupported', reason: 'method' });

/* ---- ssh ---- */

node('ssh://u:p@example.com', 'ssh', '22', { username: 'u', password: 'p', ssh_udp_over_tcp: '1' });
node('ssh://u@example.com:2222?pk=a+b%0Ac&passphrase=x%20y&hk=ssh-a+1,,ssh-b&uot=0#K', 'ssh', '2222', {
	label: 'K', username: 'u', ssh_priv_key: 'a+b\nc', ssh_priv_key_pp: 'x y', ssh_host_key: [ 'ssh-a+1', 'ssh-b' ]
});
for (let key in [ 'pk', 'private_key', 'privateKey' ])
	some('ssh://u@example.com?' + key + '=a+b', { ssh_priv_key: 'a+b' });
for (let key in [ 'hk', 'host_key', 'hostKey' ])
	some('ssh://u@example.com?' + key + '=a+b,c', { ssh_host_key: [ 'a+b', 'c' ] });
some('ssh://u@example.com?pk=&private_key=b&hk=,', { ssh_priv_key: 'b', ssh_host_key: null });
some('ssh://u@example.com?uot=1', { ssh_udp_over_tcp: '1' });
some('ssh://u@example.com?udp_over_tcp=0', { ssh_udp_over_tcp: null });
some('ssh://u@example.com?udp_over_tcp=false', { ssh_udp_over_tcp: null });

/* ---- tuic ---- */

node('tuic://id:p%3A@example.com', 'tuic', '443', { uuid: 'id', password: 'p:', tls: '1', tls_insecure: '0' });
node('tuic://id:p@example.com:8443?congestion_control=bbr&udp_relay_mode=native&zero_rtt_handshake=1&heartbeat=10s&sni=s.example&alpn=h3,,h2&insecure=1#T',
	'tuic', '8443', {
		label: 'T', uuid: 'id', password: 'p', tuic_congestion_control: 'bbr', tuic_udp_relay_mode: 'native',
		tuic_enable_zero_rtt: '1', tuic_heartbeat: '10s', tls: '1', tls_sni: 's.example', tls_alpn: [ 'h3', 'h2' ], tls_insecure: '1'
	});
some('tuic://id:p@example.com?allow_insecure=true&zero_rtt_handshake=true', { tls_insecure: '1', tuic_enable_zero_rtt: '1' });
some('tuic://id:p@example.com?zero_rtt_handshake=0', { tuic_enable_zero_rtt: '0' });

/* ---- wireguard ---- */

node('wg://priv%2Bkey%3D@example.com:51820', 'wireguard', '51820', { wireguard_private_key: 'priv+key=' });
node('wireguard://a/b+c=@example.com:51820/?publicKey=p+k/=&presharedKey=s+k=&address=10.0.0.2/32,2001:db8::2/128&mtu=1408&reserved=1,2,3#W',
	'wireguard', '51820', {
		label: 'W', wireguard_private_key: 'a/b+c=', wireguard_peer_public_key: 'p+k/=', wireguard_pre_shared_key: 's+k=',
		wireguard_local_address: [ '10.0.0.2/32', '2001:db8::2/128' ], wireguard_mtu: '1408', wireguard_reserved: [ '1', '2', '3' ]
	});
some('wg://k@example.com:1?publickey=a+b&presharedkey=c+d&ip=10.0.0.3', {
	wireguard_peer_public_key: 'a+b', wireguard_pre_shared_key: 'c+d', wireguard_local_address: [ '10.0.0.3' ]
});
some('wg://example.com:1?privateKey=a+b', { wireguard_private_key: 'a+b' });
some('wg://example.com:1?privatekey=a+b', { wireguard_private_key: 'a+b' });
some('wg://k@example.com:1?privateKey=other', { wireguard_private_key: 'k' });
error('wg://example.com:1', { error: 'malformed' });

const PRIVATE = sprintf('%043d=', 1), PUBLIC = sprintf('%043d=', 2);
for (let scheme in [ 'awg', 'amneziawg', 'wg', 'wireguard' ])
	node(scheme + '://' + PRIVATE + '@example.com:51820?public_key=' + PUBLIC +
		'&ip=10.10.0.2/32&Jc=4&Jmin=35&Jmax=80&s1=9&H4=3000000000-4000000000&i1=%3Cb+0x03%3E' +
		'&header_protection_key=' + PRIVATE + '&RekeyAfterTime=55-90&disable_cookies=on&allowedIPs=10.0.0.0/8,fd00::/8&persistentKeepalive=25',
		'amneziawg', '51820', {
			wireguard_private_key: PRIVATE, wireguard_peer_public_key: PUBLIC, wireguard_local_address: [ '10.10.0.2/32' ],
			wireguard_allowed_ips: [ '10.0.0.0/8', 'fd00::/8' ], wireguard_persistent_keepalive_interval: '25',
			amnezia_jc: '4', amnezia_jmin: '35', amnezia_jmax: '80', amnezia_s1: '9', amnezia_h4: '3000000000-4000000000',
			amnezia_i1: '<b 0x03>', amnezia_header_protection_key: PRIVATE, amnezia_rekey_after_time: '55-90', amnezia_disable_cookies: '1'
		});
some('wg://example.com:1?secretKey=a+b&peer_public_key=c+d&psk=e+f&reserved=AQID',
	{ wireguard_private_key: 'a+b', wireguard_peer_public_key: 'c+d', wireguard_pre_shared_key: 'e+f', wireguard_reserved: [ '1', '2', '3' ] });
error('awg://a@example.com:1?publicKey=b', { error: 'malformed' });
error('amneziawg://a@example.com:1?Jc=2', { error: 'malformed' });
error('wg://a@example.com:1?publicKey=b&Jc=oops', { error: 'malformed' });
error('awg://a@example.com:1?publicKey=b&I1=%3Ct%3E%0A', { error: 'malformed' });

/* ---- vless, trojan ---- */

node('vless://id@example.com', 'vless', '443', { uuid: 'id', tls: '0', tls_reality: '0' });
node('vless://id@[2001:db8::9]:8443?type=tcp&security=reality&sni=s.example&pbk=a+b_c&sid=0a&fp=chrome&flow=xtls-rprx-vision&encryption=none#%F0%9F%87%AB%F0%9F%87%AE%20FI',
	'vless', '8443', {
		address: '2001:db8::9', label: '🇫🇮 FI', uuid: 'id', tls: '1', tls_sni: 's.example', tls_reality: '1',
		tls_reality_public_key: 'a+b_c', tls_reality_short_id: '0a', tls_utls: 'chrome', vless_flow: 'xtls-rprx-vision'
	});
node('trojan://p%40%3A%2Fw@example.com', 'trojan', '443', { password: 'p@:/w', tls: '1', tls_reality: '0' });
node('trojan://p@example.com:8443?security=reality&pbk=k&sid=1&fp=firefox&alpn=h2,http%2F1.1&fragment=1,2,3&flow=f&encryption=mlkem768x25519plus.native.0rtt.K#T',
	'trojan', '8443', {
		label: 'T', password: 'p', tls: '1', tls_reality: '1', tls_reality_public_key: 'k', tls_reality_short_id: '1',
		tls_utls: 'firefox', tls_alpn: [ 'h2', 'http/1.1' ], tls_fragment: '1'
	});
some('trojan://p@example.com?security=none&pbk=k&sid=1', {
	tls: '1', tls_reality: '0', tls_reality_public_key: 'k', tls_reality_short_id: '1'
});
some('trojan://a:b:c%40@example.com', { password: 'a:b:c@' });
some('trojan://:b@example.com', { password: ':b' });
for (let c in [ [ 'tls', '1' ], [ 'xtls', '1' ], [ 'reality', '1' ], [ 'none', '0' ] ])
	some('vless://id@example.com?security=' + c[0], { tls: c[1], tls_reality: c[0] == 'reality' ? '1' : '0' });
for (let c in [ [ 'tls', 'f' ], [ 'reality', 'f' ], [ 'xtls', null ], [ 'none', null ] ])
	some('vless://id@example.com?flow=f&security=' + c[0], { vless_flow: c[1] });
some('vless://id@example.com?security=tls&fp=chrome', { tls_utls: null }, without('with_utls'));
some('vless://id@example.com?security=tls&fp=chrome', { tls_utls: null }, NONE);

/* both schemes, every transport */
for (let s in [ 'vless://id@example.com?', 'trojan://id@example.com?' ]) {
	for (let key in [ 'allowInsecure', 'insecure' ]) {
		some(s + key + '=1', { tls_insecure: '1' });
		some(s + key + '=true', { tls_insecure: '1' });
		some(s + key + '=0', { tls_insecure: null });
	}
	some(s, { transport: null, tls_insecure: null });
	some(s + 'type=tcp&headerType=none', { transport: null });
	some(s + 'type=grpc&serviceName=a%2Fb&path=x', { transport: 'grpc', grpc_servicename: 'a/b' });
	some(s + 'type=http&host=a.example,,b.example&path=%2Fp', { transport: 'http', http_host: [ 'a.example', 'b.example' ], http_path: '/p' });
	some(s + 'type=tcp&headerType=http&host=a.example&path=/p', { transport: 'http', http_host: [ 'a.example' ], http_path: '/p' });
	some(s + 'headerType=http', { transport: 'http', http_host: null });
	some(s + 'type=httpupgrade&host=a.example&path=/p', { transport: 'httpupgrade', httpupgrade_host: 'a.example', http_path: '/p' });
	some(s + 'type=ws&host=a.example&path=/p', {
		transport: 'ws', ws_host: 'a.example', ws_path: '/p', websocket_early_data: null, websocket_early_data_header: null
	});
	some(s + 'type=ws&path=%2Fp%3Fed%3D2048', {
		ws_path: '/p', websocket_early_data: '2048', websocket_early_data_header: 'Sec-WebSocket-Protocol'
	});
	some(s + 'type=ws&path=/p?ed=2048', { ws_path: '/p', websocket_early_data: '2048' });
	some(s + 'type=ws&path=/p%3Fed%3D1x', { ws_path: '/p?ed=1x', websocket_early_data: null });
	some(s + 'type=ws&path=/p%3Fa%3D1%26ed%3D1', { ws_path: '/p?a=1&ed=1', websocket_early_data: null });
	some(s + 'type=RAW', { transport: null });
	some(s + 'type=raw&headerType=http&path=/p', { transport: 'http', http_path: '/p' });
	some(s + 'type=h2&host=a.example', { transport: 'http', http_host: [ 'a.example' ] });
	some(s + 'type=SplitHTTP&path=/p&mode=auto', { transport: 'xhttp', http_path: '/p', xhttp_mode: 'auto' });
	some(s + 'type=WS&path=/p', { transport: 'ws', ws_path: '/p' });
	error(s + 'type=KCP', { error: 'unsupported', reason: 'kcp' });
	some(s + 'type=quic', { transport: 'quic' });
	some(s + 'type=quic&quicSecurity=none', { transport: 'quic' });
	error(s + 'type=quic&quicSecurity=aes-128-gcm', { error: 'unsupported', reason: 'quic-security' });
	error(s + 'type=quic', { error: 'unsupported', feature: 'with_quic' }, without('with_quic'));
	error(s + 'type=kcp', { error: 'unsupported', reason: 'kcp' });
	error(s + 'type=carrier-pigeon', { error: 'unsupported', reason: 'transport' });
	some(s + 'type=xhttp&host=a.example&path=/p&mode=packet-up', {
		transport: 'xhttp', http_host: 'a.example', http_path: '/p', xhttp_mode: 'packet-up', xhttp_opts: null
	});
	for (let names in [ [ 'xPaddingBytes', 'scMaxEachPostBytes', 'scMinPostsIntervalMs' ],
	                    [ 'x_padding_bytes', 'sc_max_each_post_bytes', 'sc_min_posts_interval_ms' ] ]) {
		let want = { xhttp_padding_bytes: '100-200', xhttp_sc_max_each_post_bytes: '1000', xhttp_sc_min_posts_interval_ms: '30' };
		let query = sprintf('%s=100-200&%s=1000&%s=30', ...names);
		some(s + 'type=xhttp&' + query, want);
		/* the query wins over extra */
		some(s + 'type=xhttp&' + query + '&extra=%7B%22xPaddingBytes%22%3A%221%22%7D', want);
	}
}

/* ---- xhttp extra ---- */

function pct(s) {
	return join('', map(split(s, ''), (c) => match(c, /[A-Za-z0-9.]/) ? c : sprintf('%%%02X', ord(c))));
}

function extra(data, fields) {
	some('vless://id@example.com?type=xhttp&extra=' + pct(type(data) == 'string' ? data : sprintf('%J', data)), { transport: 'xhttp', ...fields });
}

const OPTS = {
	xPaddingObfsMode: true, xPaddingKey: 'k', xPaddingHeader: 'H', xPaddingPlacement: 'header', xPaddingMethod: 'repeat-x',
	uplinkHTTPMethod: 'PUT', uplinkDataPlacement: 'body', uplinkDataKey: 'd', sessionPlacement: 'path', sessionKey: 's',
	seqPlacement: 'query', seqKey: 'q', noGRPCHeader: true, noSSEHeader: false,
	xmux: {
		maxConcurrency: '16-32', maxConnections: 0, cMaxReuseTimes: '64', hMaxRequestTimes: '600-900',
		hMaxReusableSecs: '1800-3000', hKeepAlivePeriod: 30
	}
};
const CORE = {
	x_padding_obfs_mode: true, x_padding_key: 'k', x_padding_header: 'H', x_padding_placement: 'header', x_padding_method: 'repeat-x',
	uplink_http_method: 'PUT', uplink_data_placement: 'body', uplink_data_key: 'd', session_placement: 'path', session_key: 's',
	seq_placement: 'query', seq_key: 'q', no_grpc_header: true, no_sse_header: false,
	xmux: {
		max_concurrency: '16-32', max_connections: 0, c_max_reuse_times: '64', h_max_request_times: '600-900',
		h_max_reusable_secs: '1800-3000', h_keep_alive_period: 30
	}
};

check('xhttpOptions', json(m.xhttpOptions(OPTS)), CORE);
check('xhttpOptionsFromCore', m.xhttpOptionsFromCore({ type: 'xhttp', host: 'h', ...CORE }), m.xhttpOptions({ ...OPTS, foo: 1 }));
for (let empty in [ {}, { foo: 1 }, { xmux: {} }, { xmux: { foo: 1 } }, { xmux: 5 }, { seqKey: '' }, { seqKey: null },
                    { seqKey: [ 1 ] }, null, 'x', 1, [] ]) {
	check('xhttpOptions ' + sprintf('%J', empty), m.xhttpOptions(empty), null);
	check('xhttpOptionsFromCore ' + sprintf('%J', empty), m.xhttpOptionsFromCore(empty), null);
}

extra({ headers: { 'X-A': 'b' }, xPaddingBytes: '1-2', scMaxEachPostBytes: 5, scMinPostsIntervalMs: '7', ...OPTS }, {
	xhttp_headers: { 'X-A': 'b' }, xhttp_padding_bytes: '1-2', xhttp_sc_max_each_post_bytes: '5',
	xhttp_sc_min_posts_interval_ms: '7', xhttp_opts: CORE
});
extra({ x_padding_bytes: '1', sc_max_each_post_bytes: '2', sc_min_posts_interval_ms: '3' }, {
	xhttp_padding_bytes: '1', xhttp_sc_max_each_post_bytes: '2', xhttp_sc_min_posts_interval_ms: '3', xhttp_opts: null
});
extra({ headers: {} }, { xhttp_headers: null, xhttp_opts: null });
extra({ downloadSettings: {
	address: '2001:db8::7', port: 8443, network: 'xhttp', security: 'reality',
	realitySettings: { serverName: 'd.example', fingerprint: 'chrome', publicKey: 'pk', shortId: '0b' },
	xhttpSettings: { path: '/d', host: 'dh.example', mode: 'stream-up' }
} }, {
	xhttp_download_server: '2001:db8::7', xhttp_download_port: '8443', xhttp_download_path: '/d',
	xhttp_download_host: 'dh.example', xhttp_download_mode: 'stream-up', xhttp_download_security: 'reality',
	xhttp_download_sni: 'd.example', xhttp_download_fp: 'chrome', xhttp_download_pbk: 'pk', xhttp_download_sid: '0b',
	xhttp_download_alpn: null
});
extra({ downloadSettings: {
	address: '192.0.2.7', port: '443', security: 'tls', tlsSettings: { serverName: 'd.example', alpn: [ 'h2', 'h3' ] },
	realitySettings: { serverName: 'no' }
} }, {
	xhttp_download_server: '192.0.2.7', xhttp_download_port: '443', xhttp_download_security: 'tls',
	xhttp_download_sni: 'd.example', xhttp_download_alpn: [ 'h2', 'h3' ], xhttp_download_path: null, xhttp_download_pbk: null
});
extra({ downloadSettings: { address: '192.0.2.7', xhttpSettings: 5, tlsSettings: [] } }, {
	xhttp_download_server: '192.0.2.7', xhttp_download_security: null, xhttp_download_path: null, xhttp_download_sni: null
});
extra({ downloadSettings: 'x', headers: [ 1 ] }, { xhttp_download_server: null, xhttp_headers: null });
for (let broken in [ '{"headers":', '{"a":1}}', '[1]', '"x"', '5', 'null', '' ])
	extra(broken, { xhttp_headers: null, xhttp_opts: null, uuid: 'id' });
check('applyXhttpExtra keeps the node', m.applyXhttpExtra({ xhttp_padding_bytes: '9', a: 'b' }, { xPaddingBytes: '1', seqKey: 'k' }),
	{ xhttp_padding_bytes: '9', a: 'b', xhttp_opts: '{ "seq_key": "k" }' });
check('applyXhttpExtra null', m.applyXhttpExtra({ a: 'b' }, null), { a: 'b' });

/* ---- VLESS encryption ---- */

for (let c in [
	[ 'mlkem768x25519plus.native.0rtt.KEY', 'mlkem768x25519plus.native.0rtt.KEY' ],
	[ 'mlkem768x25519plus.xorpub.1rtt.100-111-1111.75-0-111.50-0-3333.KEY', 'mlkem768x25519plus.xorpub.1rtt.KEY' ],
	[ 'mlkem768x25519plus.native.0rtt', null ], [ 'mlkem', null ], [ 'mlkem768x25519plus.native.0rtt.', null ],
	[ 'none', null ], [ '', null ], [ 'x25519.native.0rtt.KEY', null ], [ null, null ], [ 4, null ]
]) {
	check('vlessEncryption ' + c[0], m.vlessEncryption(c[0]), c[1]);
	if (type(c[0]) == 'string')
		some('vless://id@example.com?encryption=' + c[0], { vless_encryption: c[1] });
}

/* ---- vmess ---- */

const VM = { uuid: 'uuid-1', vmess_encrypt: 'auto', vmess_global_padding: '1', tls: '0' };

node(vmess({}), 'vmess', '443', VM);
node(vmess({ v: 2, port: '8443', ps: 'П\u0001 я', aid: 0, scy: 'zero', net: 'tcp', type: 'none', tls: 'tls',
	sni: 's.example', host: 'h.example', alpn: 'h2,http/1.1', fp: 'chrome' }), 'vmess', '8443', {
	...VM, label: 'П я', vmess_alterid: '0', vmess_encrypt: 'zero', tls: '1', tls_sni: 's.example',
	tls_alpn: [ 'h2', 'http/1.1' ], tls_utls: 'chrome'
});
node(vmess({ add: '[2001:db8::8]' }), 'vmess', '443', { ...VM, address: '2001:db8::8' });
node(vmess({ add: '2001:db8::8', ps: 'A' }, '#B'), 'vmess', '443', { ...VM, address: '2001:db8::8', label: 'A' });
node(vmess({}, '#B%20C'), 'vmess', '443', { ...VM, label: 'B C' });
node(rtrim(vmess({ ps: 'ab' }), '='), 'vmess', '443', { ...VM, label: 'ab' });
some(vmess({ fp: 'chrome' }), { tls_utls: null }, NONE);
some(vmess({ tls: 'tls', host: 'h.example' }), { tls_sni: 'h.example' });
some(vmess({ net: 'grpc', path: 'svc', type: 'gun' }), { transport: 'grpc', grpc_servicename: 'svc' });
some(vmess({ net: 'h2', host: 'a.example,b.example', path: '/p' }), { transport: 'http', http_host: [ 'a.example', 'b.example' ], http_path: '/p' });
some(vmess({ net: 'http', path: '/p' }), { transport: 'http', http_path: '/p' });
some(vmess({ net: 'tcp', type: 'http', host: 'a.example' }), { transport: 'http', http_host: [ 'a.example' ] });
some(vmess({ net: 'httpupgrade', host: 'a.example', path: '/p' }), { transport: 'httpupgrade', httpupgrade_host: 'a.example', http_path: '/p' });
some(vmess({ net: 'ws', host: 'a.example', path: '/p?ed=2048' }), {
	transport: 'ws', ws_host: 'a.example', ws_path: '/p', websocket_early_data: '2048',
	websocket_early_data_header: 'Sec-WebSocket-Protocol'
});
some(vmess({ net: 'xhttp', host: 'a.example', path: '/p', mode: 'auto', extra: { seqKey: 'k' } }), {
	transport: 'xhttp', http_host: 'a.example', http_path: '/p', xhttp_mode: 'auto', xhttp_opts: { seq_key: 'k' }
});
some(vmess({ net: 'xhttp', extra: '{"xPaddingBytes":"1-9"}' }), { xhttp_padding_bytes: '1-9' });
some(vmess({ net: 'H2', path: '/p' }), { transport: 'http', http_path: '/p' });
some(vmess({ net: 'raw' }), { transport: null });
some(vmess({ net: 'raw', type: 'http' }), { transport: 'http' });
some(vmess({ net: 'splithttp', path: '/p' }), { transport: 'xhttp', http_path: '/p' });
some(vmess({ net: 'quic' }), { transport: 'quic' });
some(vmess({ net: 'quic', type: 'none', path: '' }), { transport: 'quic' });
error(vmess({ net: 'quic', type: 'srtp' }), { error: 'unsupported', reason: 'quic-security' });
error(vmess({ net: 'quic', type: 'none', path: 'k' }), { error: 'unsupported', reason: 'quic-security' });
error(vmess({ net: 'quic' }), { error: 'unsupported', feature: 'with_quic' }, NONE);
error(vmess({ net: 'kcp' }), { error: 'unsupported', reason: 'kcp' });
for (let bad in [
	vmess({ v: '1' }), vmess({ v: null }), vmess({ id: '' }), 'vmess://', 'vmess://id@example.com:443',
	'vmess://' + b64enc('not json'), 'vmess://' + b64enc('[1]'), 'vmess://' + b64enc('{"v":2'), 'vmess://%%%%',
	vmess({}) + '&a=b', 'vmess://' + b64enc('auto:uuid-1@example.com:443') + '?a=1&b=2'
])
	error(bad, { error: 'malformed' });
error(vmess({ add: '' }), { error: 'bad-host' });
error(vmess({ add: {} }), { error: 'bad-host' });
error(vmess({ port: '' }), { error: 'bad-port' });
error(vmess({ port: 0 }), { error: 'bad-port' });

/* ---- errors ---- */

error('vpn://abc', { error: 'malformed' });
for (let s in [ 'foo://u@example.com:1', 'socsk5://example.com:1080', 'constructor://x' ])
	error(s, { error: 'unknown-scheme' });
for (let s in [ '', '   ', 'hello', 'vless:', 'vless:/id@example.com', '://x', 'a b://c', null, 5, true, {}, [], 1.5 ])
	error(s, { error: 'malformed' });
for (let s in [ 'anytls://example.com', 'trojan://example.com', 'trojan://@example.com', 'vless://example.com', 'vless://:p@example.com',
                'tuic://:p@example.com', 'vless://id@[2001:db8::1', 'vless://id@[2001:db8::1]x:443' ])
	error(s, { error: 'malformed' });
for (let s in [ 'vless://id@', 'vless://id@:443', 'http://', 'socks://[]:1080', 'vless://id@a b:443', 'mieru://u:p@' ])
	error(s, { error: 'bad-host' });
for (let s in [ 'vless://id@example.com:0', 'vless://id@example.com:65536', 'vless://id@example.com:99999999999', 'vless://id@example.com:abc',
                'vless://id@example.com:0443', 'vless://id@example.com:-1', 'vless://id@2001:db8::1:443', 'mieru://u:p@example.com:x',
                'hysteria://example.com', 'ss://none:p@example.com', 'shadowtls://p@example.com', 'wg://k@example.com', vmess({ port: null }) ])
	error(s, { error: 'bad-port' });
some('vless://id@example.com:65535', { port: '65535' });
some('vless://id@example.com:', { port: '443' });

for (let c in [
	[ 'hysteria://example.com:1', 'with_quic' ], [ 'hysteria2://p@example.com', 'with_quic' ], [ 'hy2://p@example.com', 'with_quic' ],
	[ 'tuic://id:p@example.com', 'with_quic' ], [ 'naive://u:p@example.com', 'with_naive_outbound' ],
	[ 'wg://k@example.com:1', 'with_wireguard' ], [ 'wireguard://k@example.com:1', 'with_gvisor' ]
])
	error(c[0], { error: 'unsupported', feature: c[1] }, without(c[1]));
error('hysteria2://p@example.com', { error: 'unsupported', feature: 'with_quic' }, {});
check('no env', m.parseLink('hysteria2://p@example.com'), { error: 'unsupported', feature: 'with_quic' });
check('no env, no feature needed', m.parseLink('http://example.com').node?.port, '80');
error('hysteria://example.com:1?protocol=faketcp', { error: 'unsupported', reason: 'protocol' });

/* the caller's validate() */
let asked = [];
let env = { features: {}, validate: (kind, value) => { push(asked, kind + '=' + value); return value != 'bad.example' && value != '7'; } };
check('validate ok', m.parseLink('socks5://example.com', env).node?.address, 'example.com');
check('validate asked', asked, [ 'host=example.com', 'port=1080' ]);
error('socks5://bad.example', { error: 'bad-host' }, env);
error('socks5://example.com:7', { error: 'bad-port' }, env);
error('socks5://example.com', { error: 'malformed' }, { validate: () => die('broken') });

/* ---- labels ---- */

some('socks://example.com:1#', { label: 'example.com:1' });
some('socks://[2001:db8::1]:1', { label: '[2001:db8::1]:1', address: '2001:db8::1' });
some('socks://example.com:1#a+b%2Bc%23d#e', { label: 'a+b+c#d#e' });
some('socks://example.com:1#%00a%0Ab%7F%C2%85c%C2%A9', { label: 'abc©' });
some('socks://example.com:1#%0A%00', { label: 'example.com:1' });
some('socks://example.com:1#100%', { label: '100%' });
some('socks://example.com:1#Пр', { label: 'Пр' });
some('mieru://u:p@example.com', { label: 'example.com:0' });

/* ---- garbage never throws ---- */

function survives(name, s) {
	let answer;
	try {
		answer = m.parseLink(s, ALL);
		m.readUrl(s);
		m.decodeBase64(s);
		m.percentDecode(s);
	}
	catch (e) {
		check(name, 'threw ' + e, null);
		return;
	}
	check(name, type(answer) == 'object' && (type(answer.node) == 'object') != (type(answer.error) == 'string'), true);
}

const ALL_SCHEMES = [
	'anytls', 'http', 'https', 'hysteria', 'hysteria2', 'hy2', 'mieru', 'naive', 'naive+http', 'naive+https', 'socks', 'socks4',
	'socks4a', 'socks5', 'socks5h', 'ss', 'shadowtls', 'ssh', 'trojan', 'tuic', 'vless', 'vmess', 'wg', 'wireguard', 'awg', 'amneziawg', 'vpn'
];
const TAILS = [
	'', '#', '?', '/', '@', ':', '@:', ':@', '[', ']', '[]', '@[', '@]:', '%', '%%%', '?=', '?&&=&', '#%', '@#?', '??##@@', '\x00',
	'\x00@\x00:\x00', '\xff\xfe@\xff', 'a:b@c:d@e:f', 'u@h:1?type[]=ws', 'u@h:1?type=__proto__', 'u@h:1?extra=%7B', '////@////',
	'u@h:1?type=xhttp&extra=%5B%5B%5B%5B%5B%5B%5B%5B', 'bnVsbA==', 'e30=', 'W10=', 'eyJ2IjoyfQ=='
];
for (let scheme in ALL_SCHEMES)
	for (let tail in TAILS)
		survives(scheme + ' garbage ' + sprintf('%J', tail), scheme + '://' + tail);

function repeat(s, n) {
	let parts = [];
	for (let i = 0; i < n; i++)
		push(parts, s);
	return join('', parts);
}

/* 16 Ki pieces each, one of 1 Mi bytes; anything quadratic would show in the time printed below */
let started = clock(true);
for (let piece in [ 'a', '@', '%41', '%', ':', '/', '?', '#', '&a=b', '[', ' ', '+', '\n', '{', ',' ])
	for (let prefix in [ '', 'vless://', 'ss://', 'vmess://', 'vless://id@example.com?type=xhttp&extra=', 'socks://example.com:1#' ])
		survives('long ' + prefix + sprintf('%J', piece), prefix + repeat(piece, 16384));
survives('1 MiB', 'vless://id@example.com?a=' + repeat('0123456789abcdef', 65536));
survives('nested JSON', 'vmess://' + b64enc('{"v":2,"a":' + repeat('[', 50000)));
let took = clock(true);
printf('long inputs: %.1f s\n', (took[0] - started[0]) + (took[1] - started[1]) / 1e9);

printf('%d passed, %d failed\n', passed, failed);
exit(failed ? 1 : 0);
