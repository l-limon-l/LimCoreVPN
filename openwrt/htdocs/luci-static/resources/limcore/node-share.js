/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require baseclass';
'require uci';
'require ui';
'require limcore.qrcode as qrcode';

function base64(text) {
	return btoa(Array.from(new TextEncoder().encode(text), byte => String.fromCharCode(byte)).join(''));
}

function usesConf(node) {
	return node.type === 'amneziawg' || (node.type === 'wireguard' && node.wireguard_extra_peers?.length);
}

function wireGuardConf(node) {
	const lines = ['[Interface]'];
	const add = (key, value) => {
		if (value == null || value === '') return;
		value = Array.isArray(value) ? value.join(', ') : String(value);
		if (/[\r\n]/.test(value)) throw new Error(_('Invalid multiline connection value.'));
		lines.push(key + ' = ' + value);
	};
	add('PrivateKey', node.wireguard_private_key); add('Address', node.wireguard_local_address); add('MTU', node.wireguard_mtu);
	const fields = { Jc: 'jc', Jmin: 'jmin', Jmax: 'jmax', S1: 's1', S2: 's2', S3: 's3', S4: 's4',
		H1: 'h1', H2: 'h2', H3: 'h3', H4: 'h4', I1: 'i1', I2: 'i2', I3: 'i3', I4: 'i4', I5: 'i5',
		HeaderProtectionKey: 'header_protection_key', ContentPaddingAddition: 'content_padding_addition',
		RekeyAfterTime: 'rekey_after_time', RekeyTimeout: 'rekey_timeout', RejectAfterTime: 'reject_after_time',
		KeepaliveTimeout: 'keepalive_timeout', MaxHandshakeAttempts: 'max_handshake_attempts' };
	if (node.type === 'amneziawg') {
		Object.keys(fields).forEach(key => add(key, node['amnezia_' + fields[key]]));
		if (node.amnezia_random_trailers === '1') add('RandomTrailers', 'on');
		if (node.amnezia_disable_cookies === '1') add('DisableCookies', 'on');
	}
	const addPeer = peer => {
		if (typeof peer?.address !== 'string' || !peer.address || !peer.port || !peer.wireguard_peer_public_key)
			throw new Error(_('This node has no exportable connection.'));
		lines.push('', '[Peer]');
		add('PublicKey', peer.wireguard_peer_public_key); add('PresharedKey', peer.wireguard_pre_shared_key);
		add('AllowedIPs', peer.wireguard_allowed_ips?.length ? peer.wireguard_allowed_ips : '0.0.0.0/0, ::/0');
		const host = peer.address.replace(/^\[|\]$/g, '');
		add('Endpoint', (host.includes(':') ? '[' + host + ']' : host) + ':' + peer.port);
		add('PersistentKeepalive', peer.wireguard_persistent_keepalive_interval);
		add('Reserved', peer.wireguard_reserved);
	};
	addPeer(node);
	for (const text of [].concat(node.wireguard_extra_peers || [])) {
		let peer;
		try { peer = JSON.parse(text); }
		catch (err) { throw new Error(_('This node has no exportable connection.')); }
		addPeer(peer);
	}
	return lines.join('\n') + '\n';
}

function encodeNode(node) {
	if (!node || !node.address || !node.port) throw new Error(_('This node has no exportable connection.'));
	if (['vless', 'vmess', 'tuic'].includes(node.type) && !node.uuid)
		throw new Error(_('The node has no authentication data.'));
	if (['trojan', 'anytls', 'hysteria2', 'tuic'].includes(node.type) && !node.password)
		throw new Error(_('The node has no authentication data.'));
	if (['wireguard', 'amneziawg'].includes(node.type) && (!node.wireguard_private_key || !node.wireguard_peer_public_key))
		throw new Error(_('The node has no authentication data.'));
	if (usesConf(node)) return wireGuardConf(node);
	const host = node.address.replace(/^\[|\]$/g, '');
	const endpoint = (host.includes(':') ? '[' + host + ']' : host) + ':' + node.port;
	const label = '#' + encodeURIComponent(node.label || node.address);
	const params = new URLSearchParams();
	const set = (key, value) => { if (value != null && value !== '') params.set(key, Array.isArray(value) ? value.join(',') : String(value)); };
	const tls = () => {
		set('sni', node.tls_sni); set('alpn', node.tls_alpn); set('fp', node.tls_utls);
		if (node.tls_insecure === '1') set('allowInsecure', 'true');
		if (node.tls_fragment === '1') set('fragment', '1');
	};
	const transport = () => {
		set('type', node.transport || 'tcp');
		if (node.transport === 'ws') { set('host', node.ws_host); set('path', node.ws_path); }
		else if (node.transport === 'grpc') set('serviceName', node.grpc_servicename);
		else if (node.transport === 'httpupgrade') { set('host', node.httpupgrade_host); set('path', node.http_path); }
		else { set('host', node.http_host); set('path', node.http_path); }
		if (node.transport === 'xhttp') {
			set('mode', node.xhttp_mode);
			const extra = node.xhttp_extra ? JSON.parse(node.xhttp_extra) : {};
			if (node.xhttp_headers) extra.headers = JSON.parse(node.xhttp_headers);
			if (node.xhttp_download_server) {
				const dl = extra.downloadSettings = { address: node.xhttp_download_server,
					port: Number(node.xhttp_download_port || 443), security: node.xhttp_download_security || 'none',
					xhttpSettings: { path: node.xhttp_download_path || '/', host: node.xhttp_download_host || '', mode: node.xhttp_download_mode || 'auto' } };
				if (dl.security === 'reality') dl.realitySettings = { serverName: node.xhttp_download_sni || '',
					fingerprint: node.xhttp_download_fp || '', publicKey: node.xhttp_download_pbk || '', shortId: node.xhttp_download_sid || '' };
				if (dl.security === 'tls') dl.tlsSettings = { serverName: node.xhttp_download_sni || '', alpn: [].concat(node.xhttp_download_alpn || []) };
			}
			if (Object.keys(extra).length) set('extra', JSON.stringify(extra));
			set('xPaddingBytes', node.xhttp_padding_bytes); set('scMaxEachPostBytes', node.xhttp_sc_max_each_post_bytes);
			set('scMinPostsIntervalMs', node.xhttp_sc_min_posts_interval_ms);
		}
	};
	const uri = (scheme, credentials) => scheme + '://' + credentials + '@' + endpoint +
		(params.size ? '?' + params.toString() : '') + label;
	switch (node.type) {
	case 'vless':
		if (!node.uuid) throw new Error(_('The node has no authentication data.'));
		transport(); tls();
		set('security', node.tls_reality === '1' ? 'reality' : node.tls === '1' ? 'tls' : 'none');
		set('encryption', node.vless_encryption || 'none'); set('flow', node.vless_flow);
		set('pbk', node.tls_reality_public_key); set('sid', node.tls_reality_short_id);
		return uri('vless', encodeURIComponent(node.uuid));
	case 'trojan':
		transport(); tls(); set('security', node.tls === '0' ? 'none' : 'tls');
		return uri('trojan', encodeURIComponent(node.password || ''));
	case 'shadowsocks':
		if (node.shadowtls_enabled === '1') throw new Error(_('This transport cannot be represented by a standard share link.'));
		if (node.shadowsocks_plugin) set('plugin', node.shadowsocks_plugin + (node.shadowsocks_plugin_opts ? ';' + node.shadowsocks_plugin_opts : ''));
		return uri('ss', base64((node.shadowsocks_encrypt_method || 'none') + ':' + (node.password || '')).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''));
	case 'vmess': {
		const net = node.transport || 'tcp';
		return 'vmess://' + base64(JSON.stringify({ v: '2', ps: node.label || node.address, add: host, port: String(node.port),
			id: node.uuid, aid: String(node.vmess_alterid || 0), scy: node.vmess_encrypt || 'auto', net,
			type: 'none', host: net === 'ws' ? node.ws_host || '' : node.http_host || '',
			path: net === 'ws' ? node.ws_path || '' : net === 'grpc' ? node.grpc_servicename || '' : node.http_path || '',
			tls: node.tls === '1' ? 'tls' : '', sni: node.tls_sni || '', alpn: [].concat(node.tls_alpn || []).join(','),
			fp: node.tls_utls || '', allowInsecure: node.tls_insecure === '1' }));
	}
	case 'hysteria':
		set('protocol', node.hysteria_protocol || 'udp'); set('auth', node.hysteria_auth_payload);
		set('obfsParam', node.hysteria_obfs_password); set('upmbps', node.hysteria_up_mbps); set('downmbps', node.hysteria_down_mbps);
		set('peer', node.tls_sni); set('alpn', node.tls_alpn); if (node.tls_insecure === '1') set('insecure', '1');
		return 'hysteria://' + endpoint + (params.size ? '?' + params.toString() : '') + label;
	case 'mieru':
		set('protocol', node.mieru_protocol); set('port', node.mieru_port_range); set('multiplexing', node.mieru_multiplexing);
		return uri('mieru', encodeURIComponent(node.username || '') + ':' + encodeURIComponent(node.password || ''));
	case 'hysteria2':
		tls(); if (node.tls_insecure === '1') set('insecure', '1');
		set('obfs', node.hysteria_obfs_type); set('obfs-password', node.hysteria_obfs_password);
		return uri('hysteria2', encodeURIComponent(node.password || ''));
	case 'tuic':
		tls(); if (node.tls_insecure === '1') set('allow_insecure', '1');
		set('congestion_control', node.tuic_congestion_control); set('udp_relay_mode', node.tuic_udp_relay_mode);
		set('heartbeat', node.tuic_heartbeat); set('zero_rtt_handshake', node.tuic_enable_zero_rtt);
		return uri('tuic', encodeURIComponent(node.uuid || '') + ':' + encodeURIComponent(node.password || ''));
	case 'anytls':
		tls(); if (node.tls_insecure === '1') set('insecure', '1');
		return uri('anytls', encodeURIComponent(node.password || ''));
	case 'http': case 'socks': case 'ssh': case 'naive': {
		const credentials = encodeURIComponent(node.username || '') + ':' + encodeURIComponent(node.password || '');
		if (node.type === 'ssh') { set('host_key', node.ssh_host_key); set('pk', node.ssh_priv_key); set('passphrase', node.ssh_priv_key_pp); }
		if (node.type === 'socks') set('version', node.socks_version || '5');
		if (node.type === 'naive') { tls(); return uri('naive+https', credentials); }
		return uri(node.type === 'http' && node.tls === '1' ? 'https' : node.type, credentials);
	}
	case 'wireguard':
		set('publicKey', node.wireguard_peer_public_key); set('presharedKey', node.wireguard_pre_shared_key);
		set('address', node.wireguard_local_address); set('mtu', node.wireguard_mtu); set('reserved', node.wireguard_reserved);
		set('allowedIPs', node.wireguard_allowed_ips); set('persistentKeepalive', node.wireguard_persistent_keepalive_interval);
		return uri('wireguard', encodeURIComponent(node.wireguard_private_key || ''));
	default:
		throw new Error(_('This node type has no supported share-link format.'));
	}
}

function qrSvg(text) {
	const code = qrcode.QrCode.encodeText(text, qrcode.QrCode.Ecc.MEDIUM);
	const border = 4, size = code.size + border * 2;
	const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
	svg.setAttribute('viewBox', '0 0 ' + size + ' ' + size);
	svg.setAttribute('width', '280'); svg.setAttribute('height', '280'); svg.setAttribute('role', 'img');
	svg.setAttribute('aria-label', _('Node QR code'));
	svg.style.cssText = 'display:block;max-width:100%;height:auto;margin:1em auto;background:white';
	let commands = '';
	for (let y = 0; y < code.size; y++) for (let x = 0; x < code.size; x++)
		if (code.getModule(x, y)) commands += 'M' + (x + border) + ',' + (y + border) + 'h1v1h-1z';
	const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
	path.setAttribute('d', commands); path.setAttribute('fill', '#000'); svg.appendChild(path);
	return svg;
}

function showNodeShare(sid) {
	const node = uci.sections('limcore', 'node').find(n => n['.name'] === sid);
	let link;
	try { link = encodeNode(node); }
	catch (e) { return ui.addNotification(null, E('p', e.message)); }
	const conf = usesConf(node);
	const field = E('textarea', { readonly: '', rows: 4, style: 'width:100%;overflow-wrap:anywhere', 'aria-label': conf ? _('Configuration') : _('Share link') }, link);
	let qr;
	try { qr = qrSvg(link); }
	catch (_) { qr = E('p', {}, _('The link is too long for a QR code. Copy or download it instead.')); }
	const copy = () => {
		field.focus(); field.select();
		if (navigator.clipboard && window.isSecureContext)
			return navigator.clipboard.writeText(link).catch(() => document.execCommand('copy'));
		document.execCommand('copy');
	};
	const download = () => {
		const url = URL.createObjectURL(new Blob([link + '\n'], { type: 'text/plain;charset=utf-8' }));
		const a = E('a', { href: url, download: conf ? 'limcore-node.conf' : 'limcore-node.txt' }); a.click(); URL.revokeObjectURL(url);
	};
	ui.showModal(_('Export node'), [
		E('p', {}, node.label || node.address),
		E('p', {}, _('The link and QR code contain the connection credentials. Folder and routing settings are not included.')),
		qr, field,
		E('div', { class: 'right' }, [
			E('button', { class: 'btn', click: copy }, conf ? _('Copy configuration') : _('Copy link')), ' ',
			E('button', { class: 'btn', click: download }, conf ? _('Download configuration') : _('Download link')), ' ',
			E('button', { class: 'btn cbi-button-action', click: ui.hideModal }, _('Close'))
		])
	]);
}

return baseclass.extend({ encode: encodeNode, show: showNodeShare });
