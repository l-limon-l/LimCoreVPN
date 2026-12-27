/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require form';
'require rpc';
'require uci';
'require ui';
'require dom';
'require view';
'require limcore';
'require tools.widgets as widgets';

const CONFIG = 'limcore';
const CERT_PATH = '/etc/limcore/certs/server_publickey.pem';
const KEY_PATH = '/etc/limcore/certs/server_privatekey.pem';

/* TLS cannot be switched off for the QUIC based servers. */
const TLS_MANDATORY = ['hysteria', 'hysteria2', 'tuic'];

const callGenerator = rpc.declare({
	object: 'luci.limcore',
	method: 'singbox_generator',
	params: ['type', 'params'],
	expect: { '': {} }
});

/* A failed call is a reply without `result`. */
const generate = (type, params) =>
	Promise.resolve().then(() => callGenerator(type, params)).catch(() => ({})).then((reply) => reply || {});

const expecting = (what) => _('Expecting: %s').format(what);

/* The input of an option of this section in the open modal. A checkbox frame carries the
   id, its input points back at it with data-widget-id. */
function field(sid, option) {
	const id = 'widget.cbid.%s.%s.%s'.format(CONFIG, sid, option);

	return document.getElementById(id) || document.querySelector('[data-widget-id="%s"]'.format(id));
}

function currentValue(sid, option) {
	const node = field(sid, option);

	return node ? node.value : uci.get(CONFIG, sid, option);
}

function setField(sid, option, value) {
	const node = field(sid, option);

	if (node) {
		node.value = (value == null) ? '' : value;
		node.dispatchEvent(new Event('change', { bubbles: true }));
		dom.findClassInstance(node)?.triggerValidation?.();
	}
}

function setDescription(sid, option, text) {
	const row = document.getElementById('cbi-%s-%s-%s'.format(CONFIG, sid, option));
	const node = row ? row.querySelector('.cbi-value-description') : null;

	if (node)
		dom.content(node, text);
}

function notifyFailure(kind, reply) {
	ui.addNotification(null, E('p', {}, [ _('Failed to generate %s, error: %s.').format(kind, reply.error || _('unknown error')) ]), 'error');
}

/* ---- Generate buttons ---- */

function randomPassword(sid) {
	if (currentValue(sid, 'type') === 'shadowsocks') {
		const method = currentValue(sid, 'shadowsocks_encrypt_method');

		if (method === 'none')
			return '';

		const length = limcore.shadowsocks_encrypt_length[method];

		if (length > 0)
			return limcore.generateRand('base64', length);
	}

	return limcore.generateRand('hex', 16);
}

const generators = {
	uuid(sid) {
		setField(sid, 'uuid', limcore.generateRand('uuid'));
	},

	password(sid) {
		setField(sid, 'password', randomPassword(sid));
	},

	hysteria_obfs_password(sid) {
		setField(sid, 'hysteria_obfs_password', randomPassword(sid));
	},

	tls_reality_private_key(sid) {
		const input = field(sid, 'tls_reality_private_key');
		return generate('reality-keypair', '').then((reply) => {
			if (!input?.isConnected) return;
			if (!reply.result)
				return notifyFailure('reality-keypair', reply);

			setField(sid, 'tls_reality_private_key', reply.result.private_key);
			setField(sid, 'tls_reality_public_key', reply.result.public_key);
		});
	}
};

function generateEch(sid, input) {
	return generate('ech-keypair', input.value).then((reply) => {
		if (!input.isConnected) return;
		if (!reply.result)
			return notifyFailure('ech-keypair', reply);

		setField(sid, 'tls_ech_key', reply.result.ech_key);
		setField(sid, 'tls_ech_config', reply.result.ech_cfg);
	});
}

function generateButton(option, sid, handler) {
	return E('button', {
		'type': 'button',
		'class': 'cbi-button cbi-button-add',
		'aria-label': _('Generate') + ' · ' + option.title,
		'disabled': option.map.readonly || null,
		'click': ui.createHandlerFn(option, handler, sid)
	}, [ _('Generate') ]);
}

/* A text field followed by a "Generate" button. */
function withGenerate(option) {
	const handler = generators[option.option];

	option.renderWidget = function(sid, index, value) {
		const widget = form.Value.prototype.renderWidget.call(this, sid, index, value);

		return E('div', { 'class': 'control-group' }, [ widget, generateButton(this, sid, handler) ]);
	};

	return option;
}

/* ---- Validators ---- */

function validatePassword(sid, value) {
	if (!sid)
		return true;

	const type = currentValue(sid, 'type');

	if (type === 'shadowsocks') {
		switch (currentValue(sid, 'shadowsocks_encrypt_method')) {
		case 'none':
			return true;
		case '2022-blake3-aes-128-gcm':
			return limcore.validateBase64Key(24, sid, value);
		case '2022-blake3-aes-256-gcm':
		case '2022-blake3-chacha20-poly1305':
			return limcore.validateBase64Key(44, sid, value);
		}
	}
	else if (!['anytls', 'http', 'mixed', 'naive', 'socks', 'trojan'].includes(type))
		return true;

	return value ? true : expecting(_('non-empty value'));
}

function validateSecret(sid, value) {
	if (!sid || !value)
		return true;

	return /^[0-9a-fA-F]{32}$/.test(value) ? true : expecting(_('32 hex characters'));
}

/* The inner words stay untranslated (S6). */
function validateEmail(sid, value) {
	if (!sid)
		return true;

	if (!value)
		return expecting('non-empty value');

	return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value) ? true : expecting('valid email address');
}

/* "Off" is an unchecked box or an option that is not there at all. */
const OFF = ['0', null];

/* Every combination of `base` with each listed option off. */
function whenOff(base, options) {
	return options.reduce((list, option) =>
		list.flatMap((dep) => OFF.map((off) => Object.assign({}, dep, { [option]: off }))), [ base ]);
}

function dependAll(option, list) {
	list.forEach((dep) => option.depends(dep));
}

return view.extend({
	load() {
		return Promise.all([
			uci.load(CONFIG),
			limcore.getBuiltinFeatures()
		]);
	},

	render(data) {
		const features = data[1] || {};
		let m, s, o;

		m = new form.Map(CONFIG, _('LimCore Server'));
		m.renderContents = function(...args) {
			return form.Map.prototype.renderContents.apply(this, args).then((node) => {
				node.classList.add('lc-server');
				// The named section and the grid both default to "cbi-limcore-server".
				const grid = node.querySelector('.cbi-tblsection');
				if (grid) grid.id = 'lc-server-listeners';
				for (const row of node.querySelectorAll('tr[data-sid]')) {
					const label = row.dataset.title || row.dataset.sid;
					for (const control of row.querySelectorAll('input[type=checkbox], button')) {
						const title = control.title || control.closest('td')?.dataset.title;
						if (title) control.setAttribute('aria-label', title + ' · ' + label);
					}
				}
				return limcore.settingsHeading(node);
			});
		};

		/* ---- Global ---- */

		s = m.section(form.NamedSection, 'server', 'limcore');

		o = s.option(form.Flag, 'enabled', _('Enable server'));
		o.rmempty = false;

		/* ---- Servers ---- */

		s = m.section(form.GridSection, 'server', _('Server settings'));
		s.addremove = true;
		s.anonymous = false;
		s.addbtntitle = _('Add a server');
		s.idPlaceholder = _('Server ID');
		s.placeholder = _('No entries yet');
		s.renderSectionPlaceholder = () => E('em', {}, [ _('No entries yet') ]);
		s.renderContents = function(ids, ...args) {
			this.sortable = ids.length > 1;
			return form.GridSection.prototype.renderContents.call(this, ids, ...args);
		};
		s.rowcolors = true;
		s.nodescriptions = true;
		s.sectiontitle = (sid) => limcore.loadDefaultLabel(CONFIG, sid);
		s.modaltitle = (sid) => limcore.loadModalTitle(_('Server'), _('Add a server'), CONFIG, sid);
		s.renderSectionAdd = function(extraClass) {
			return limcore.renderSectionAdd(this, extraClass);
		};

		limcore.preserveModalEdits(s);

		/* Only these four are grid columns; every other option sets modalonly below. */
		const columns = ['enabled', 'firewall', 'type', 'port'];
		const add = (widget, name, title, description) => {
			const option = s.option(widget, name, title, description);

			if (!columns.includes(name))
				option.modalonly = true;

			return option;
		};

		o = add(form.Value, 'label', _('Label'));
		o.load = (sid) => limcore.loadDefaultLabel(CONFIG, sid);
		o.validate = (sid, value) => limcore.validateUniqueValue(CONFIG, 'server', 'label', sid, value);
		o.rmempty = false;

		o = add(form.Flag, 'enabled', _('Enable'));
		o.default = '1';
		o.rmempty = false;
		o.editable = true;

		o = add(form.Flag, 'firewall', _('Firewall'), _('Allow access from the Internet.'));
		o.default = '0';
		o.editable = true;

		o = add(form.ListValue, 'type', _('Type'));
		o.value('anytls', _('AnyTLS'));
		o.value('http', _('HTTP'));
		if (features.with_quic) {
			o.value('hysteria', _('Hysteria'));
			o.value('hysteria2', _('Hysteria2'));
			o.value('naive', _('NaïveProxy'));
		}
		o.value('mixed', _('Mixed'));
		if (features.core_type === 'singbox')
			o.value('mtproxy', _('MTProxy'));
		o.value('shadowsocks', _('Shadowsocks'));
		o.value('socks', _('Socks'));
		o.value('trojan', _('Trojan'));
		if (features.with_quic)
			o.value('tuic', _('Tuic'));
		o.value('vless', _('VLESS'));
		o.value('vmess', _('VMess'));
		o.rmempty = false;
		o.textvalue = function(sid) {
			const index = this.keylist.indexOf(this.cfgvalue(sid));
			return index >= 0 ? this.vallist[index] : form.ListValue.prototype.textvalue.call(this, sid);
		};

		o = add(form.Value, 'address', _('Listen address'));
		o.placeholder = '::';
		o.datatype = 'ipaddr';

		o = add(form.Value, 'port', _('Port'), _('The port must be unique.'));
		o.datatype = 'port';
		o.validate = (sid, value) => limcore.validateUniqueValue(CONFIG, 'server', 'port', sid, value);

		o = add(form.Value, 'username', _('Username'));
		dependAll(o, ['http', 'mixed', 'naive', 'socks'].map((type) => ({ type })));

		o = withGenerate(add(form.Value, 'password', _('Password')));
		o.password = true;
		dependAll(o, [
			...['anytls', 'hysteria2', 'shadowsocks', 'trojan', 'tuic'].map((type) => ({ type })),
			...['http', 'mixed', 'naive', 'socks'].map((type) => ({ type, username: /.+/ }))
		]);
		o.validate = validatePassword;

		/* AnyTLS */
		o = add(form.DynamicList, 'anytls_padding_scheme', _('Padding scheme'), _('AnyTLS padding scheme in array.'));
		o.depends('type', 'anytls');

		/* MTProxy */
		o = add(form.DynamicList, 'mtproxy_secrets', _('Secrets'),
			_('List of MTProxy secrets. Each secret is a 32-character hex string (16 bytes). One secret per user.'));
		o.depends('type', 'mtproxy');
		o.validate = validateSecret;
		o.rmempty = false;

		o = add(form.Value, 'domain_fronting_host', _('Domain fronting host'),
			_('Target hostname for FakeTLS domain fronting. Clients will see TLS to this domain.'));
		o.depends('type', 'mtproxy');
		o.datatype = 'hostname';

		o = add(form.Value, 'domain_fronting_port', _('Domain fronting port'));
		o.depends({ type: 'mtproxy', domain_fronting_host: /.+/ });
		o.datatype = 'port';
		o.default = '443';

		o = add(form.Value, 'mtproxy_idle_timeout', _('Idle timeout'),
			_('Close idle connections after this duration (e.g. 5m, 30s).'));
		o.depends('type', 'mtproxy');
		o.placeholder = '5m';

		o = add(form.Value, 'mtproxy_handshake_timeout', _('Handshake timeout'),
			_('Maximum time to complete handshake (e.g. 10s).'));
		o.depends('type', 'mtproxy');
		o.placeholder = '10s';

		o = add(form.Value, 'mtproxy_concurrency', _('Concurrency'), _('Worker pool size. Leave empty for default.'));
		o.depends('type', 'mtproxy');
		o.datatype = 'uinteger';

		/* Hysteria (2) */
		o = add(form.ListValue, 'hysteria_protocol', _('Protocol'));
		o.depends('type', 'hysteria');
		o.value('udp');
		o.default = 'udp';
		o.rmempty = false;

		o = add(form.Value, 'hysteria_down_mbps', _('Max download speed'), _('Max download speed in Mbps.'));
		dependAll(o, [{ type: 'hysteria' }, { type: 'hysteria2' }]);
		o.datatype = 'uinteger';

		o = add(form.Value, 'hysteria_up_mbps', _('Max upload speed'), _('Max upload speed in Mbps.'));
		dependAll(o, [{ type: 'hysteria' }, { type: 'hysteria2' }]);
		o.datatype = 'uinteger';

		o = add(form.ListValue, 'hysteria_auth_type', _('Authentication type'));
		o.depends('type', 'hysteria');
		o.value('', _('Disable'));
		o.value('base64', _('Base64'));
		o.value('string', _('String'));

		o = add(form.Value, 'hysteria_auth_payload', _('Authentication payload'));
		o.depends({ type: 'hysteria', hysteria_auth_type: /.+/ });
		o.password = true;
		o.rmempty = false;

		o = add(form.ListValue, 'hysteria_obfs_type', _('Obfuscate type'));
		o.depends('type', 'hysteria2');
		o.value('', _('Disable'));
		o.value('salamander', _('Salamander'));

		o = withGenerate(add(form.Value, 'hysteria_obfs_password', _('Obfuscate password')));
		o.password = true;
		dependAll(o, [{ type: 'hysteria' }, { type: 'hysteria2', hysteria_obfs_type: /.+/ }]);

		o = add(form.Value, 'hysteria_recv_window_conn', _('QUIC stream receive window'),
			_('The QUIC stream-level flow control window for receiving data.'));
		o.depends('type', 'hysteria');
		o.datatype = 'uinteger';
		o.default = '67108864';

		o = add(form.Value, 'hysteria_recv_window_client', _('QUIC connection receive window'),
			_('The QUIC connection-level flow control window for receiving data.'));
		o.depends('type', 'hysteria');
		o.datatype = 'uinteger';
		o.default = '15728640';

		o = add(form.Value, 'hysteria_max_conn_client', _('QUIC maximum concurrent bidirectional streams'),
			_('The maximum number of QUIC concurrent bidirectional streams that a peer is allowed to open.'));
		o.depends('type', 'hysteria');
		o.datatype = 'uinteger';
		o.default = '1024';

		o = add(form.Flag, 'hysteria_disable_mtu_discovery', _('Disable Path MTU discovery'),
			_('Disables Path MTU Discovery (RFC 8899). Packets will then be at most 1252 (IPv4) / 1232 (IPv6) bytes in size.'));
		o.depends('type', 'hysteria');

		o = add(form.Flag, 'hysteria_ignore_client_bandwidth', _('Ignore client bandwidth'),
			_('Tell the client to use the BBR flow control algorithm instead of Hysteria CC.'));
		o.depends({ type: 'hysteria2', hysteria_down_mbps: '', hysteria_up_mbps: '' });

		o = add(form.Value, 'hysteria_masquerade', _('Masquerade'),
			_('HTTP3 server behavior when authentication fails.<br/>A 404 page will be returned if empty.'));
		o.depends('type', 'hysteria2');

		/* Shadowsocks */
		o = add(form.ListValue, 'shadowsocks_encrypt_method', _('Encrypt method'));
		o.depends('type', 'shadowsocks');
		limcore.shadowsocks_encrypt_methods.forEach((method) => o.value(method));
		o.default = 'aes-128-gcm';

		/* TUIC, VLESS, VMess */
		o = withGenerate(add(form.Value, 'uuid', _('UUID')));
		o.password = true;
		dependAll(o, [{ type: 'tuic' }, { type: 'vless' }, { type: 'vmess' }]);
		o.validate = limcore.validateUUID;

		o = add(form.ListValue, 'tuic_congestion_control', _('Congestion control algorithm'),
			_('QUIC congestion control algorithm.'));
		o.depends('type', 'tuic');
		o.value('cubic');
		o.value('new_reno');
		o.value('bbr');
		o.default = 'cubic';

		o = add(form.Value, 'tuic_auth_timeout', _('Auth timeout'),
			_('How long the server should wait for the client to send the authentication command (in seconds).'));
		o.depends('type', 'tuic');
		o.datatype = 'uinteger';
		o.default = '3';

		o = add(form.Flag, 'tuic_enable_zero_rtt', _('Enable 0-RTT handshake'),
			_('Enable 0-RTT QUIC connection handshake on the client side. This is not impacting much on the performance, as the protocol is fully multiplexed.<br/>Disabling this is highly recommended, as it is vulnerable to replay attacks.'));
		o.depends('type', 'tuic');

		o = add(form.Value, 'tuic_heartbeat', _('Heartbeat interval'),
			_('Interval for sending heartbeat packets for keeping the connection alive (in seconds).'));
		o.depends('type', 'tuic');
		o.datatype = 'uinteger';
		o.default = '10';

		o = add(form.ListValue, 'vless_flow', _('Flow'));
		o.depends('type', 'vless');
		o.value('', _('None'));
		o.value('xtls-rprx-vision');

		o = add(form.Value, 'vmess_alterid', _('Alter ID'),
			_('Legacy protocol support (VMess MD5 Authentication) is provided for compatibility purposes only, use of alterId > 1 is not recommended.'));
		o.depends('type', 'vmess');
		o.datatype = 'uinteger';

		/* Transport */
		const transportText = _('No TCP transport, plain HTTP is merged into the HTTP transport.');
		const goawayText = _('Specifies the time (in seconds) until idle clients should be closed with a GOAWAY frame. PING frames are not considered as activity.');

		o = add(form.ListValue, 'transport', _('Transport'), transportText);
		dependAll(o, [{ type: 'trojan' }, { type: 'vless' }, { type: 'vmess' }]);
		o.value('', _('None'));
		o.value('grpc', _('gRPC'));
		o.value('http', _('HTTP'));
		o.value('httpupgrade', _('HTTPUpgrade'));
		o.value('quic', _('QUIC'));
		o.value('ws', _('WebSocket'));
		/* Only on a change, not on the first render (S7). */
		o.onchange = function(ev, sid, value) {
			if (value === 'http')
				setDescription(sid, 'transport', _('TLS is not enforced. If TLS is not configured, plain HTTP 1.1 is used.'));
			else if (value === 'quic')
				setDescription(sid, 'transport', _('No additional encryption support: It\'s basically duplicate encryption.'));
			else
				setDescription(sid, 'transport', transportText);

			if (value === 'http' || (value === 'grpc' && !features.with_grpc))
				setDescription(sid, 'http_idle_timeout', goawayText);
			else if (value === 'grpc')
				setDescription(sid, 'http_idle_timeout',
					_('If the transport doesn\'t see any activity after a duration of this time (in seconds), it pings the client to check if the connection is still active.'));
		};

		o = add(form.Value, 'grpc_servicename', _('gRPC service name'));
		o.depends('transport', 'grpc');

		o = add(form.DynamicList, 'http_host', _('Host'));
		o.depends('transport', 'http');
		o.datatype = 'hostname';

		o = add(form.Value, 'httpupgrade_host', _('Host'));
		o.depends('transport', 'httpupgrade');
		o.datatype = 'hostname';

		o = add(form.Value, 'http_path', _('Path'));
		dependAll(o, [{ transport: 'http' }, { transport: 'httpupgrade' }]);

		o = add(form.Value, 'http_method', _('Method'));
		o.depends('transport', 'http');

		o = add(form.Value, 'http_idle_timeout', _('Idle timeout'), goawayText);
		dependAll(o, [{ transport: 'grpc' }, { transport: 'http', tls: '1' }]);
		o.datatype = 'uinteger';

		if (features.with_grpc) {
			o = add(form.Value, 'http_ping_timeout', _('Ping timeout'),
				_('The timeout (in seconds) that after performing a keepalive check, the client will wait for activity. If no activity is detected, the connection will be closed.'));
			o.depends('transport', 'grpc');
			o.datatype = 'uinteger';
		}

		o = add(form.Value, 'ws_host', _('Host'));
		o.depends('transport', 'ws');

		o = add(form.Value, 'ws_path', _('Path'));
		o.depends('transport', 'ws');

		o = add(form.Value, 'websocket_early_data', _('Early data'), _('Allowed payload size is in the request.'));
		o.depends('transport', 'ws');
		o.value('2048');
		o.datatype = 'uinteger';

		o = add(form.Value, 'websocket_early_data_header', _('Early data header name'),
			_('Early data is sent in path instead of header by default.') + '<br/>' +
			_('To be compatible with Xray-core, set this to <code>Sec-WebSocket-Protocol</code>.'));
		o.depends('transport', 'ws');
		o.value('Sec-WebSocket-Protocol');

		/* Multiplex */
		o = add(form.Flag, 'multiplex', _('Multiplex'));
		dependAll(o, ['shadowsocks', 'trojan', 'vless', 'vmess'].map((type) => ({ type })));

		o = add(form.Flag, 'multiplex_padding', _('Enable padding'));
		o.depends('multiplex', '1');

		if (features.lc_has_tcp_brutal) {
			o = add(form.Flag, 'multiplex_brutal', _('Enable TCP Brutal'), _('Enable TCP Brutal congestion control algorithm'));
			o.depends('multiplex', '1');

			o = add(form.Value, 'multiplex_brutal_down', _('Download bandwidth'), _('Download bandwidth in Mbps.'));
			o.depends('multiplex_brutal', '1');
			o.datatype = 'uinteger';

			o = add(form.Value, 'multiplex_brutal_up', _('Upload bandwidth'), _('Upload bandwidth in Mbps.'));
			o.depends('multiplex_brutal', '1');
			o.datatype = 'uinteger';
		}

		/* TLS */
		o = add(form.Flag, 'tls', _('TLS'));
		dependAll(o, ['anytls', 'http', 'hysteria', 'hysteria2', 'naive', 'trojan', 'tuic', 'vless', 'vmess']
			.map((type) => ({ type })));
		o.rmempty = false;
		/* Runs on every validation, so the box follows a change of the type. */
		o.validate = function(sid, value) {
			const box = field(sid, 'tls');

			if (box) {
				const mandatory = TLS_MANDATORY.includes(currentValue(sid, 'type'));

				if (mandatory)
					box.checked = true;
				box.disabled = mandatory;
			}

			return true;
		};

		o = add(form.Value, 'tls_sni', _('TLS SNI'),
			_('Used to verify the hostname on the returned certificates unless insecure is given.'));
		o.depends('tls', '1');

		o = add(form.DynamicList, 'tls_alpn', _('TLS ALPN'),
			_('List of supported application level protocols, in order of preference.'));
		o.depends('tls', '1');

		o = add(form.ListValue, 'tls_min_version', _('Minimum TLS version'), _('The minimum TLS version that is acceptable.'));
		o.depends('tls', '1');
		o.value('', _('default'));
		limcore.tls_versions.forEach((version) => o.value(version));

		o = add(form.ListValue, 'tls_max_version', _('Maximum TLS version'), _('The maximum TLS version that is acceptable.'));
		o.depends('tls', '1');
		o.value('', _('default'));
		limcore.tls_versions.forEach((version) => o.value(version));

		/* The description speaks of curves; the msgid stays (S4). */
		o = add(limcore.CBIStaticList, 'tls_cipher_suites', _('Cipher suites'),
			_('The elliptic curves that will be used in an ECDHE handshake, in preference order. If empty, the default will be used.'));
		o.depends('tls', '1');
		limcore.tls_cipher_suites.forEach((suite) => o.value(suite));
		o.optional = true;

		if (features.with_acme) {
			o = add(form.Flag, 'tls_acme', _('Enable ACME'), _('Use ACME TLS certificate issuer.'));
			o.depends('tls', '1');

			o = add(form.DynamicList, 'tls_acme_domain', _('Domains'));
			o.depends('tls_acme', '1');
			o.datatype = 'hostname';
			o.rmempty = false;

			o = add(form.Value, 'tls_acme_dsn', _('Default server name'),
				_('Server name to use when choosing a certificate if the ClientHello\'s ServerName field is empty.'));
			o.depends('tls_acme', '1');
			o.rmempty = false;

			o = add(form.Value, 'tls_acme_email', _('Email'),
				_('The email address to use when creating or selecting an existing ACME server account.'));
			o.depends('tls_acme', '1');
			o.validate = validateEmail;

			o = add(form.Value, 'tls_acme_provider', _('CA provider'), _('The ACME CA provider to use.'));
			o.depends('tls_acme', '1');
			o.value('letsencrypt', _('Let\'s Encrypt'));
			o.value('zerossl', _('ZeroSSL'));
			o.rmempty = false;

			o = add(form.Flag, 'tls_dns01_challenge', _('DNS01 challenge'));
			o.depends('tls_acme', '1');

			o = add(form.ListValue, 'tls_dns01_provider', _('DNS provider'));
			o.depends('tls_dns01_challenge', '1');
			o.value('alidns', _('Alibaba Cloud DNS'));
			o.value('cloudflare', _('Cloudflare'));
			o.default = 'cloudflare';
			o.rmempty = false;

			o = add(form.Value, 'tls_dns01_ali_akid', _('Access key ID'));
			o.depends('tls_dns01_provider', 'alidns');
			o.password = true;
			o.rmempty = false;

			o = add(form.Value, 'tls_dns01_ali_aksec', _('Access key secret'));
			o.depends('tls_dns01_provider', 'alidns');
			o.password = true;
			o.rmempty = false;

			o = add(form.Value, 'tls_dns01_ali_rid', _('Region ID'));
			o.depends('tls_dns01_provider', 'alidns');
			o.rmempty = false;

			o = add(form.Value, 'tls_dns01_cf_api_token', _('API token'));
			o.depends('tls_dns01_provider', 'cloudflare');
			o.password = true;
			o.rmempty = false;

			o = add(form.Flag, 'tls_acme_dhc', _('Disable HTTP challenge'));
			o.depends('tls_dns01_challenge', '0');

			o = add(form.Flag, 'tls_acme_dtac', _('Disable TLS ALPN challenge'));
			o.depends('tls_dns01_challenge', '0');

			o = add(form.Value, 'tls_acme_ahp', _('Alternative HTTP port'),
				_('The alternate port to use for the ACME HTTP challenge; if non-empty, this port will be used instead of 80 to spin up a listener for the HTTP challenge.'));
			o.depends('tls_dns01_challenge', '0');
			o.datatype = 'port';

			o = add(form.Value, 'tls_acme_atp', _('Alternative TLS port'),
				_('The alternate port to use for the ACME TLS-ALPN challenge; the system must forward 443 to this port for challenge to succeed.'));
			o.depends('tls_dns01_challenge', '0');
			o.datatype = 'port';

			o = add(form.Flag, 'tls_acme_external_account', _('External Account Binding'),
				_('EAB (External Account Binding) contains information necessary to bind or map an ACME account to some other account known by the CA.<br/>External account bindings are "used to associate an ACME account with an existing account in a non-ACME system, such as a CA customer database.'));
			o.depends('tls_acme', '1');

			o = add(form.Value, 'tls_acme_ea_keyid', _('External account key ID'));
			o.depends('tls_acme_external_account', '1');
			o.password = true;
			o.rmempty = false;

			o = add(form.Value, 'tls_acme_ea_mackey', _('External account MAC key'));
			o.depends('tls_acme_external_account', '1');
			o.password = true;
			o.rmempty = false;
		}

		/* REALITY */
		o = add(form.Flag, 'tls_reality', _('REALITY'));
		dependAll(o, ['anytls', 'vless'].flatMap((type) => whenOff({ tls: '1', type }, ['tls_acme'])));

		o = withGenerate(add(form.Value, 'tls_reality_private_key', _('REALITY private key')));
		o.depends('tls_reality', '1');
		o.password = true;
		o.rmempty = false;

		/* Kept for handing to clients; the core does not read it. */
		o = add(form.Value, 'tls_reality_public_key', _('REALITY public key'));
		o.depends('tls_reality', '1');

		o = add(form.DynamicList, 'tls_reality_short_id', _('REALITY short ID'));
		o.depends('tls_reality', '1');
		o.rmempty = false;

		o = add(form.Value, 'tls_reality_max_time_difference', _('Max time difference'),
			_('The maximum time difference between the server and the client.'));
		o.depends('tls_reality', '1');

		o = add(form.Value, 'tls_reality_server_addr', _('Handshake server address'));
		o.depends('tls_reality', '1');
		o.datatype = 'hostname';
		o.rmempty = false;

		o = add(form.Value, 'tls_reality_server_port', _('Handshake server port'));
		o.depends('tls_reality', '1');
		o.datatype = 'port';
		o.rmempty = false;

		/* Certificate files */
		const ownCertificate = whenOff({ tls: '1' }, ['tls_acme', 'tls_reality']);
		const saveFirst = _('<strong>Save your configuration before uploading files!</strong>');

		o = add(form.Value, 'tls_cert_path', _('Certificate path'), _('The server public key, in PEM format.'));
		dependAll(o, ownCertificate);
		o.value(CERT_PATH);
		o.validate = limcore.validateCertificatePath;
		o.rmempty = false;

		o = add(form.Button, '_upload_cert', _('Upload certificate'), saveFirst);
		o.depends({ tls: '1', tls_cert_path: CERT_PATH });
		o.inputtitle = _('Upload...');
		o.inputstyle = 'action';
		o.onclick = L.bind(limcore.uploadCertificate, this, _('certificate'), 'server_publickey');

		o = add(form.Value, 'tls_key_path', _('Key path'), _('The server private key, in PEM format.'));
		dependAll(o, ownCertificate);
		o.value(KEY_PATH);
		o.validate = limcore.validateCertificatePath;
		o.rmempty = false;

		o = add(form.Button, '_upload_key', _('Upload key'), saveFirst);
		o.depends({ tls: '1', tls_key_path: KEY_PATH });
		o.inputtitle = _('Upload...');
		o.inputstyle = 'action';
		o.onclick = L.bind(limcore.uploadCertificate, this, _('private key'), 'server_privatekey');

		/* ECH */
		o = add(form.TextValue, 'tls_ech_key', _('ECH key'));
		o.depends('tls', '1');
		o.monospace = true;
		o.rows = 3;
		o.cols = 30;
		o.placeholder = '-----BEGIN ECH KEYS-----\nAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n-----END ECH KEYS-----';
		o.renderWidget = function(sid, index, value) {
			const widget = form.TextValue.prototype.renderWidget.call(this, sid, index, value);
			const sni = E('input', {
				'class': 'cbi-input-text',
				'type': 'text',
				'placeholder': 'outer-sni.any.domain',
				'aria-label': 'ECH SNI',
				'disabled': this.map.readonly || null
			});

			return E('div', {}, [
				widget,
				E('div', { 'class': 'control-group', 'style': 'margin-top:4px' }, [
					sni,
					generateButton(this, sid, () => generateEch(sid, sni))
				])
			]);
		};

		/* Kept for handing to clients; the core does not read it. */
		o = add(form.TextValue, 'tls_ech_config', _('ECH config'));
		o.depends('tls', '1');
		o.monospace = true;
		o.rows = 3;
		o.cols = 30;
		o.placeholder = '-----BEGIN ECH CONFIGS-----\nAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n-----END ECH CONFIGS-----';

		/* Listener */
		o = add(form.Flag, 'tcp_fast_open', _('TCP fast open'), _('Enable tcp fast open for listener.'));
		o.depends({ network: 'udp', '!reverse': true });

		o = add(form.Flag, 'tcp_multi_path', _('MultiPath TCP'));
		o.depends({ network: 'udp', '!reverse': true });

		o = add(form.Flag, 'udp_fragment', _('UDP Fragment'), _('Enable UDP fragmentation.'));
		o.depends({ network: 'tcp', '!reverse': true });

		o = add(form.Value, 'udp_timeout', _('UDP NAT expiration time'), _('In seconds.'));
		o.depends({ network: 'tcp', '!reverse': true });
		o.datatype = 'uinteger';
		o.placeholder = '300';

		o = add(form.ListValue, 'network', _('Network'));
		dependAll(o, [{ type: 'naive' }, { type: 'shadowsocks' }]);
		o.value('tcp', _('TCP'));
		o.value('udp', _('UDP'));
		o.value('', _('Both'));

		o = add(widgets.DeviceSelect, 'bind_interface', _('Bind interface'), _('The network interface to bind to.'));
		o.multiple = false;
		o.noaliases = true;

		o = add(form.Flag, 'reuse_addr', _('Reuse address'), _('Reuse listener address.'));

		return m.render();
	}
});
