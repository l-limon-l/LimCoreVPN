/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';
'require baseclass';
'require form';
'require fs';
'require rpc';
'require uci';
'require ui';

/* LuCI gets these functions as plain callbacks, so only the widget class relies on `this`. */

const callGetFeatures = rpc.declare({
	object: 'luci.limcore',
	method: 'singbox_get_features',
	nobatch: true,
	expect: { '': {} }
});

const callCertificateWrite = rpc.declare({
	object: 'luci.limcore',
	method: 'certificate_write',
	params: ['filename'],
	expect: { '': {} }
});

const CORE_INFO = '/var/run/limcore/core.info';
const CERTIFICATE_TMP = '/tmp/limcore_certificate.tmp';

const expecting = (what) => _('Expecting: %s').format(what);

const hex = (bytes) => Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');

/* ---- MD5 (RFC 1321) ---- */

const MD5_SHIFTS = [ [7, 12, 17, 22], [5, 9, 14, 20], [4, 11, 16, 23], [6, 10, 15, 21] ];
const MD5_SINES = Array.from({ length: 64 }, (unused, i) => Math.floor(2 ** 32 * Math.abs(Math.sin(i + 1))));

/* Each half of a surrogate pair becomes three bytes of its own, unlike real UTF-8:
   existing section names were hashed that way. */
function md5Input(text) {
	const bytes = [];

	for (let i = 0; i < text.length; i++) {
		const unit = text.charCodeAt(i);

		if (unit < 0x80)
			bytes.push(unit);
		else if (unit < 0x800)
			bytes.push(0xc0 | unit >> 6, 0x80 | unit & 0x3f);
		else
			bytes.push(0xe0 | unit >> 12, 0x80 | unit >> 6 & 0x3f, 0x80 | unit & 0x3f);
	}

	return bytes;
}

function md5Hex(message) {
	/* The message, 0x80, zeros up to 8 bytes short of a full block, then its length in bits. */
	const padded = new Uint8Array((Math.floor((message.length + 8) / 64) + 1) * 64);
	const view = new DataView(padded.buffer);

	padded.set(message);
	padded[message.length] = 0x80;
	view.setUint32(padded.length - 8, message.length * 8, true);
	view.setUint32(padded.length - 4, Math.floor(message.length / 2 ** 29), true);

	const state = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476];

	for (let block = 0; block < padded.length; block += 64) {
		let [a, b, c, d] = state;

		for (let step = 0; step < 64; step++) {
			const round = step >> 4;
			let mix, word;

			switch (round) {
			case 0: mix = b & c | ~b & d; word = step; break;
			case 1: mix = b & d | c & ~d; word = (5 * step + 1) % 16; break;
			case 2: mix = b ^ c ^ d; word = (3 * step + 5) % 16; break;
			case 3: mix = c ^ (b | ~d); word = 7 * step % 16; break;
			}

			const sum = (a + mix + MD5_SINES[step] + view.getUint32(block + word * 4, true)) | 0;
			const shift = MD5_SHIFTS[round][step % 4];

			[a, b, c, d] = [d, (b + (sum << shift | sum >>> 32 - shift)) | 0, b, c];
		}

		[a, b, c, d].forEach((value, i) => { state[i] = (state[i] + value) | 0; });
	}

	const digest = new DataView(new ArrayBuffer(16));
	state.forEach((value, i) => digest.setInt32(i * 4, value, true));

	return hex(new Uint8Array(digest.buffer));
}

/* ---- Widgets ---- */

const CBIStaticList = form.DynamicList.extend({
	__name__: 'CBI.StaticList',

	renderWidget(...args) {
		const widget = form.DynamicList.prototype.renderWidget.apply(this, args);

		widget.querySelector('[data-value="-"]')?.remove();

		/* With nothing on offer LuCI renders a plain text field instead of a dropdown. */
		if (!widget.querySelector('.cbi-dropdown'))
			widget.querySelector('.add-item')?.style.setProperty('display', 'none');

		return widget;
	}
});

function renderSectionAdd(section, extraClass) {
	const row = form.GridSection.prototype.renderSectionAdd.call(section, extraClass);
	const name = row.querySelector('.cbi-section-create-name');
	const button = row.querySelector('.cbi-section-create > .cbi-button-add');

	if (!name || !button || section.map.readonly)
		return row;

	name.ariaLabel = name.placeholder = section.idPlaceholder || _('UCI identifier');
	name.title = _('Use Latin letters, numbers and underscores.');
	name.addEventListener('validation-failure', () => {
		button.disabled = true;
		if (/\W/.test(name.value)) name.dataset.tooltip = name.title;
	});
	name.autocomplete = 'off';
	button.type = 'button';

	/* Runs after LuCI's own validator of this field and has the last word, so it covers
	   the empty name too. */
	const validate = ui.addValidator(name, 'uciname', true, (value) => {
		const taken = value && uci.get(section.uciconfig || section.map.config, value) != null;

		button.disabled = !value || taken;

		if (!value)
			return expecting(_('non-empty value'));

		return taken ? expecting(_('unique UCI identifier')) : true;
	}, 'blur', 'keyup');

	// A paste from a touch menu doesn't produce a keyup. Use LuCI's validator
	// directly and keep the original action and its uniqueness checks.
	name.oninput = () => {
		if (validate?.() === false) button.disabled = true;
	};
	name.onkeydown = (ev) => {
		if (ev.key !== 'Enter' || ev.isComposing) return;
		ev.preventDefault();
		if (validate?.() !== false && !button.disabled) button.click();
	};

	return row;
}

// A partial save can redraw the whole map. Keep drafts in their widgets until
// the user saves or resets the page, without writing them to UCI.
async function preserveFormEdits(map, save, editedSection) {
	const edits = [];
	for (const node of map.root.querySelectorAll('[data-changed="true"][id^="cbid."]')) {
		const [option, sid] = map.lookupOption(node.id.slice(5)) || [];
		if (!option || sid === editedSection) continue;
		const widget = option.getUIElement(sid);
		if (widget) edits.push({ option, sid, node, value: widget.getValue() });
	}

	const result = await save();
	let restored = false;
	for (const { option, sid, node, value } of edits) {
		const widget = option.getUIElement(sid);
		if (!widget || widget.node === node) continue; // validation failed, no redraw
		widget.setValue(value);
		widget.node.setAttribute('data-changed', 'true');
		widget.triggerValidation();
		restored = true;
	}
	if (restored) map.checkDepends();
	return result;
}

/* GridSection saves just the modal, then reloads and redraws its entire map.
 * Keep other tabs' edits in the browser until the user saves or resets them. */
function preserveModalEdits(grid) {
	const { map, addModalOptions, handleModalSave } = grid;

	grid.addModalOptions = function(section, sid, ev) {
		const result = addModalOptions.call(this, section, sid, ev);
		for (const option of section.children) {
			const inline = this.getOption(option.option);
			if (!inline?.editable || !inline.getUIElement(sid)?.isChanged()) continue;
			// Start at the edited value without replacing the saved cfgvalue
			// that LuCI uses to decide whether to write the field.
			const render = option.renderWidget;
			option.renderWidget = function(id, index) {
				return render.call(this, id, index, inline.formvalue(sid));
			};
		}
		return result;
	};

	grid.handleModalSave = function(modal, ev) {
		return preserveFormEdits(map, () => handleModalSave.call(this, modal, ev), modal.section);
	};
}

async function uploadCertificate(option, type, filename, event) {
	const progress = event.target.firstChild;
	const caption = progress?.data;

	const notify = (text, kind) => ui.addNotification(null, E('p', {}, [ text ]), kind);

	try {
		const { size } = await ui.uploadFile(CERTIFICATE_TMP, progress);
		const reply = await callCertificateWrite(filename);

		if (reply?.result !== true)
			throw new Error(reply?.error || _('unknown error'));

		notify(_('%s uploaded, %d bytes.').format(type, size), 'info');
	}
	catch (err) {
		notify(_('%s was not uploaded: %s').format(type, err?.message ?? err), 'error');
	}
	finally {
		/* LuCI leaves its percentage in the button. */
		if (progress)
			progress.data = caption;
	}
}

/* ---- Data ---- */

function decodeBase64Str(text) {
	if (!text)
		return null;

	const binary = atob(text.replace(/-/g, '+').replace(/_/g, '/'));
	const bytes = Uint8Array.from(binary, (char) => char.charCodeAt(0));

	return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
}

async function getBuiltinFeatures() {
	const features = {};

	try {
		Object.assign(features, await callGetFeatures());
	}
	catch (err) { }

	// A successful reply with core_type=null means no binary exists. The
	// runtime file is a fallback for old or unavailable RPC implementations.
	if (!features.core_type && features.core_type !== null) {
		try {
			const info = JSON.parse(await fs.read_direct(CORE_INFO, 'text'));

			for (const key of ['core_type', 'version'])
				if (info[key])
					features[key] = info[key];
		}
		catch (err) { }
	}

	return features;
}

function generateRand(type, length) {
	const random = (count) => crypto.getRandomValues(new Uint8Array(count));

	switch (type) {
	case 'base64':
		return btoa(Array.from(random(length), (byte) => String.fromCharCode(byte)).join(''));
	case 'hex':
		return hex(random(length));
	case 'uuid': {
		/* crypto.randomUUID() exists on https pages only. */
		const bytes = random(16);

		bytes[6] = bytes[6] & 0x0f | 0x40;
		bytes[8] = bytes[8] & 0x3f | 0x80;

		return hex(bytes).replace(/^(.{8})(.{4})(.{4})(.{4})/, '$1-$2-$3-$4-');
	}
	default:
		return null;
	}
}

function loadDefaultLabel(config, section) {
	const label = uci.get(config, section, 'label');

	if (label)
		return label;

	uci.set(config, section, 'label', section);
	return section;
}

function loadModalTitle(title, addTitle, config, section) {
	const label = uci.get(config, section, 'label');

	/* LuCI inserts a modal title as HTML, and labels come from subscriptions. */
	return label ? title + ' » ' + '%h'.format(label) : addTitle;
}

/* ---- Validators: true or the text of the error ---- */

function validateBase64Key(length, section, value) {
	if (!section || !value)
		return true;

	if (value.length !== Number(length) ||
	    !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{3}=|[A-Za-z0-9+/]{2}==)$/.test(value))
		return expecting(_('valid base64 key with %d characters').format(length));

	return true;
}

function validateCertificatePath(section, value) {
	if (!section || !value)
		return true;

	if (!/^\/etc\/(?:limcore\/certs|acme|ssl)\/[^\x00-\x1f]+$/.test(value) || value.includes('..'))
		return expecting(_('/etc/limcore/certs/..., /etc/acme/..., /etc/ssl/...'));

	return true;
}

function validatePortRange(section, value) {
	if (!section || !value)
		return true;

	const [, from, to] = value.match(/^(\d{0,5}):(\d{0,5})$/) || [];
	const valid = (from || to) && Number(from || 0) < Number(to || 65535) && Number(to || 65535) <= 65535;

	return valid ? true : expecting(_('valid port range (port1:port2)'));
}

function validateUUID(section, value) {
	if (!section)
		return true;

	if (!value)
		return expecting(_('non-empty value'));

	return /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value) ? true : expecting(_('valid uuid'));
}

const SHARED_NODES = ['urltest', 'main-out', 'direct-out', 'block-out'];

/* The nodes of a subscription are one group, own nodes are grouped by folder. */
function nodeGroup(config, section) {
	const hash = uci.get(config, section, 'grouphash');

	return hash ? 'subscription ' + hash : 'folder ' + (uci.get(config, section, 'folder') || '').trim();
}

function validateUniqueValue(config, type, option, section, value) {
	if (!section)
		return true;

	if (!value)
		return expecting(_('non-empty value'));

	if (option === 'node' && SHARED_NODES.includes(value))
		return true;

	const perGroup = type === 'node' && option === 'label';

	const taken = uci.sections(config, type).some((other) =>
		other['.name'] !== section && other[option] === value &&
		(!perGroup || nodeGroup(config, other['.name']) === nodeGroup(config, section)));

	return taken ? expecting(_('unique value')) : true;
}

return baseclass.extend({
	dns_strategy: {
		'': _('Default'),
		'prefer_ipv4': _('Prefer IPv4'),
		'prefer_ipv6': _('Prefer IPv6'),
		'ipv4_only': _('IPv4 only'),
		'ipv6_only': _('IPv6 only')
	},

	shadowsocks_encrypt_methods: [
		'none',
		'aes-128-gcm',
		'aes-192-gcm',
		'aes-256-gcm',
		'chacha20-ietf-poly1305',
		'xchacha20-ietf-poly1305',
		'2022-blake3-aes-128-gcm',
		'2022-blake3-aes-256-gcm',
		'2022-blake3-chacha20-poly1305'
	],

	shadowsocks_encrypt_length: {
		'aes-128-gcm': 0,
		'aes-192-gcm': 0,
		'aes-256-gcm': 0,
		'chacha20-ietf-poly1305': 0,
		'xchacha20-ietf-poly1305': 0,
		'2022-blake3-aes-128-gcm': 16,
		'2022-blake3-aes-256-gcm': 32,
		'2022-blake3-chacha20-poly1305': 32
	},

	tls_versions: ['1.0', '1.1', '1.2', '1.3'],

	tls_cipher_suites: [
		'TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA',
		'TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA',
		'TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA',
		'TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA',
		'TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256',
		'TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384',
		'TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256',
		'TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384',
		'TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256',
		'TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256',
		'TLS_AES_128_GCM_SHA256',
		'TLS_AES_256_GCM_SHA384',
		'TLS_CHACHA20_POLY1305_SHA256'
	],

	CBIStaticList,

	calcStringMD5: (text) => md5Hex(md5Input(text.replace(/\r\n/g, '\n'))),

	decodeBase64Str,
	getBuiltinFeatures,
	generateRand,
	loadDefaultLabel,
	loadModalTitle,
	renderSectionAdd,
	preserveFormEdits,
	preserveModalEdits,
	uploadCertificate,
	validateBase64Key,
	validateCertificatePath,
	validatePortRange,
	validateUUID,
	validateUniqueValue
});
