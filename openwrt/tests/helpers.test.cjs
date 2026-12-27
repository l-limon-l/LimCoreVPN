/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 *
 * Copyright (C) 2026 l_limon_l
 */

'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');

const source = readFileSync(join(__dirname, '../htdocs/luci-static/resources/limcore/helpers.js'), 'utf8');

/* ---- A small fake of LuCI ---- */

String.prototype.format = function(...args) {
	return this.replace(/%([sdh])/g, (match, kind) => {
		const arg = args.shift();

		if (kind === 'd')
			return String(Math.trunc(Number(arg)));

		return kind === 'h' ? String(arg).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`) : String(arg);
	});
};

function el(classes, attrs = {}, children = []) {
	const node = {
		classes: classes.split(' '), attrs, children, parent: null, value: '', disabled: false,
		style: { setProperty(key, value) { this[key] = value; } },
		dataset: {}, listeners: {},
		addEventListener(type, fn) { this.listeners[type] = fn; },
		remove() { this.parent.children.splice(this.parent.children.indexOf(this), 1); },
		matches(selector) {
			const [own, parent] = selector.split(' > ').reverse();
			const attr = own.match(/^\[(.+)="(.*)"\]$/);
			const hit = attr ? this.attrs[attr[1]] === attr[2] : this.classes.includes(own.slice(1));

			return hit && (!parent || !!this.parent?.matches(parent));
		},
		querySelector(selector) {
			for (const child of this.children) {
				const found = child.matches(selector) ? child : child.querySelector(selector);
				if (found)
					return found;
			}
			return null;
		}
	};

	children.forEach((child) => { child.parent = node; });
	return node;
}

function classOf(methods) {
	const cls = function() {};
	cls.prototype = methods;
	cls.extend = (more) => classOf(Object.assign(Object.create(methods), more));
	return cls;
}

const fails = (what) => `Expecting: ${what}`;

/* options: config { name: section }, rpc { method: function }, file / upload functions,
   widget and row for the base classes to render, crypto */
function load(options = {}) {
	const log = { rpc: [], files: [], uploads: [], notifications: [], validators: [], declared: {}, sets: [] };
	const config = options.config || {};

	const fakes = {
		baseclass: { extend: (body) => body },
		rpc: {
			declare(spec) {
				log.declared[spec.method] = spec;
				return (...args) => {
					log.rpc.push([spec.method, ...args]);
					return options.rpc[spec.method](...args);
				};
			}
		},
		fs: { read_direct(path, type) { log.files.push([path, type]); return options.file(); } },
		uci: {
			get(conf, sid, option) {
				assert.equal(conf, 'limcore');
				return option === undefined ? config[sid] : config[sid]?.[option] ?? null;
			},
			set(conf, sid, option, value) {
				log.sets.push([conf, sid, option, value]);
				config[sid][option] = value;
			},
			sections(conf, type) {
				assert.equal(conf, 'limcore');
				return Object.entries(config).filter(([, s]) => s['.type'] === type)
					.map(([name, s]) => ({ '.name': name, ...s }));
			}
		},
		ui: {
			uploadFile(path, progress) {
				log.uploads.push([path, progress]);
				if (progress)
					progress.data = '50%';
				return options.upload();
			},
			addNotification: (title, node, ...classes) => log.notifications.push({ title, node, classes }),
			addValidator(...args) {
				log.validators.push(args);
				const [name, , , validate] = args;
				return () => /^\w*$/.test(name.value) && validate(name.value) === true;
			}
		},
		form: {
			DynamicList: classOf({ renderWidget(...args) { this.args = args; return options.widget; } }),
			GridSection: classOf({ renderSectionAdd(extraClass) { this.extraClass = extraClass; return options.row; } })
		},
		E: (tag, attrs, children) => ({ tag, attrs, children }),
		L: {},
		_: (text) => text,
		crypto: options.crypto || globalThis.crypto
	};

	const helpers = new Function(...Object.keys(fakes), source)(...Object.values(fakes));
	return { helpers, log, config };
}

const { helpers: h } = load();

/* ---- Tables ---- */

test('the header lists what LuCI has to load', () => {
	for (const name of ['baseclass', 'form', 'fs', 'rpc', 'uci', 'ui'])
		assert.match(source, new RegExp(`^'require ${name}';$`, 'm'));
});

test('dns_strategy, translated and in order', () => {
	assert.deepEqual(Object.entries(h.dns_strategy), [
		['', 'Default'], ['prefer_ipv4', 'Prefer IPv4'], ['prefer_ipv6', 'Prefer IPv6'],
		['ipv4_only', 'IPv4 only'], ['ipv6_only', 'IPv6 only']
	]);
	for (const label of Object.values(h.dns_strategy))
		assert.ok(source.includes(`_('${label}')`));
});

test('shadowsocks methods and key lengths', () => {
	assert.deepEqual(h.shadowsocks_encrypt_methods, [
		'none', 'aes-128-gcm', 'aes-192-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
		'2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305'
	]);
	assert.deepEqual(Object.keys(h.shadowsocks_encrypt_length), h.shadowsocks_encrypt_methods.slice(1));
	assert.deepEqual(Object.values(h.shadowsocks_encrypt_length), [0, 0, 0, 0, 0, 16, 32, 32]);
});

test('TLS versions and cipher suites', () => {
	assert.deepEqual(h.tls_versions, ['1.0', '1.1', '1.2', '1.3']);

	const expected = ['TLS_AES_128_GCM_SHA256', 'TLS_AES_256_GCM_SHA384', 'TLS_CHACHA20_POLY1305_SHA256'];
	/* No static RSA: the core refuses it. */
	for (const exchange of ['ECDHE_RSA', 'ECDHE_ECDSA']) {
		for (const cipher of ['AES_128_CBC_SHA', 'AES_256_CBC_SHA', 'AES_128_GCM_SHA256', 'AES_256_GCM_SHA384'])
			expected.push(`TLS_${exchange}_WITH_${cipher}`);
		expected.push(`TLS_${exchange}_WITH_CHACHA20_POLY1305_SHA256`);
	}
	assert.deepEqual([...h.tls_cipher_suites].sort(), expected.sort());
});

/* ---- Widgets ---- */

test('CBIStaticList drops only the free-text entry', () => {
	const list = el('', {}, ['a', '-', 'b'].map((value) => el('', { 'data-value': value })));
	const add = el('add-item', {}, [el('cbi-dropdown', {}, [list])]);
	const widget = el('cbi-dynlist', {}, [add]);
	const { helpers } = load({ widget });
	const option = new helpers.CBIStaticList();

	assert.equal(option.renderWidget('cfg1', 0, ['a']), widget);
	assert.deepEqual(option.args, ['cfg1', 0, ['a']]);
	assert.deepEqual(list.children.map((c) => c.attrs['data-value']), ['a', 'b']);
	assert.equal(add.style.display, undefined);

	option.renderWidget('cfg1', 0, []);
	assert.equal(list.children.length, 2, 'nothing more to remove');
});

test('CBIStaticList with nothing to offer takes no text', () => {
	const add = el('add-item', {}, [el('cbi-input-text')]);
	const { helpers } = load({ widget: el('cbi-dynlist', {}, [add]) });

	new helpers.CBIStaticList().renderWidget('cfg1', 0, null);
	assert.equal(add.style.display, 'none');
});

function addRow(config, section) {
	const name = el('cbi-section-create-name');
	const button = el('cbi-button cbi-button-add');
	const row = el('', {}, [el('cbi-section-create', {}, [el('', {}, [name]), button])]);

	return { name, button, row, section: { map: { config: 'limcore' }, ...section }, ...load({ row, config }) };
}

test('renderSectionAdd refuses existing names', () => {
	const f = addRow({ taken: { '.type': 'node' }, other: { '.type': 'server' } });

	assert.equal(f.helpers.renderSectionAdd(f.section, 'extra'), f.row);
	assert.equal(f.section.extraClass, 'extra');
	assert.equal(f.log.validators.length, 1);

	const [node, datatype, optional, validate, ...events] = f.log.validators[0];
	assert.equal(node, f.name);
	assert.equal(datatype, 'uciname');
	assert.equal(optional, true);
	assert.deepEqual(events, ['blur', 'keyup']);

	for (const [value, result, disabled] of [
		['fresh', true, false],
		['taken', fails('unique UCI identifier'), true],
		['', fails('non-empty value'), true],
		['fresh2', true, false],
		['other', fails('unique UCI identifier'), true],
		['constructor', fails('unique UCI identifier'), true],
		['__proto__', fails('unique UCI identifier'), true]
	]) {
		assert.equal(validate(value), result, value);
		assert.equal(f.button.disabled, disabled, value);
	}
});

test('renderSectionAdd validates a paste immediately and Enter only submits a valid identifier', () => {
	const f = addRow({ taken: {} }, { idPlaceholder: 'Server ID' });
	let clicks = 0;
	f.button.click = () => clicks++;
	f.helpers.renderSectionAdd(f.section);
	assert.equal(f.name.placeholder, 'Server ID');
	f.name.value = 'bad-name';
	f.name.listeners['validation-failure']();
	assert.equal(f.name.dataset.tooltip, 'Use Latin letters, numbers and underscores.');
	const enter = { key: 'Enter', preventDefault() {} };
	for (const value of ['taken', 'bad-name', '']) {
		f.name.value = value;
		f.name.oninput();
		assert.ok(f.button.disabled);
		f.name.onkeydown(enter);
	}
	f.name.value = 'new_node';
	f.name.oninput();
	assert.equal(f.button.disabled, false);
	f.name.onkeydown({ ...enter, isComposing: true });
	assert.equal(clicks, 0);
	f.name.onkeydown(enter);
	assert.equal(clicks, 1);
});

test('preserveFormEdits runs the original save once and passes its result or failure through', async () => {
	const map = { root: { querySelectorAll: () => [] } };
	let calls = 0;
	const result = await h.preserveFormEdits(map, async () => ++calls);
	assert.equal(calls, 1);
	assert.equal(result, 1);
	const error = new Error('test failure');
	await assert.rejects(h.preserveFormEdits(map, async () => { throw error; }), error);
});

test('preserveModalEdits shows inline edits in a modal without changing saved values', () => {
	const inline = { editable: true, getUIElement: () => ({ isChanged: () => true }), formvalue: () => '0' };
	const grid = { getOption: () => inline, addModalOptions() {}, handleModalSave() {} };
	const option = { option: 'enabled', cfgvalue: () => '1', renderWidget: (id, index, value) => value };
	h.preserveModalEdits(grid);
	grid.addModalOptions({ children: [option] }, 'server1');
	assert.equal(option.renderWidget('server1', 0, '1'), '0');
	assert.equal(option.cfgvalue(), '1');
});

test('preserveModalEdits restores only neighbouring drafts after a successful redraw', async () => {
	const { helpers, log } = load();
	const events = [];
	const widget = (sid, value) => ({
		node: { id: 'cbid.limcore.' + sid + '.enabled', setAttribute: (key, val) => events.push([key, val]) },
		getValue: () => value,
		setValue: (val) => events.push([sid, val]),
		triggerValidation: () => events.push('validate')
	});
	const fields = { other: widget('other', '0'), current: widget('current', '0') };
	const option = { getUIElement: (sid) => fields[sid] };
	const grid = {
		map: {
			root: { querySelectorAll: () => Object.values(fields).map((w) => w.node) },
			lookupOption: (name) => [option, name.split('.')[1]],
			checkDepends: () => events.push('dependencies')
		},
		addModalOptions() {},
		async handleModalSave(modal, success) {
			if (!success) return;
			fields.other = widget('other', '1');
			fields.current = widget('current', '1');
		}
	};
	helpers.preserveModalEdits(grid);
	await grid.handleModalSave({ section: 'current' }, false);
	assert.deepEqual(events, [], 'validation failure leaves the existing widgets alone');
	await grid.handleModalSave({ section: 'current' }, true);
	assert.deepEqual(events, [['other', '0'], ['data-changed', 'true'], 'validate', 'dependencies']);
	assert.deepEqual(log.sets, [], 'drafts never enter UCI');
});

test('renderSectionAdd looks into the config of the section itself', () => {
	const f = addRow({ taken: {} }, { uciconfig: 'limcore', map: { config: 'elsewhere' } });

	f.helpers.renderSectionAdd(f.section);
	assert.equal(f.log.validators[0][3]('taken'), fails('unique UCI identifier'));
});

test('renderSectionAdd leaves anonymous sections and read-only maps alone', () => {
	const readonly = addRow({}, { map: { config: 'limcore', readonly: true } });
	assert.equal(readonly.helpers.renderSectionAdd(readonly.section), readonly.row);
	assert.equal(readonly.log.validators.length, 0);

	const row = el('', {}, [el('cbi-section-create', {}, [el('cbi-button-add')])]);
	const { helpers, log } = load({ row });
	assert.equal(helpers.renderSectionAdd({ map: { config: 'limcore' } }), row);
	assert.equal(log.validators.length, 0);
});

/* ---- MD5 ---- */

const md5sum = (data) => createHash('md5').update(data).digest('hex');

test('calcStringMD5: the test suite of RFC 1321', () => {
	for (const [text, digest] of [
		['', 'd41d8cd98f00b204e9800998ecf8427e'],
		['a', '0cc175b9c0f1b6a831c399e269772661'],
		['abc', '900150983cd24fb0d6963f7d28e17f72'],
		['message digest', 'f96b697d7cb7938d525a2f31aaf161d0'],
		['abcdefghijklmnopqrstuvwxyz', 'c3fcd3d76192e4007dfb496cca67e13b'],
		['ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789', 'd174ab98d277d9f5a5611c2c9f419d9f'],
		['1234567890'.repeat(8), '57edf4a22be3c955ac49da2e2107b67a']
	])
		assert.equal(h.calcStringMD5(text), digest);
});

test('calcStringMD5 equals node:crypto for over a thousand strings', () => {
	/* a fixed sequence, so that a failure can be repeated */
	let seed = 12345;
	const rand = (n) => {
		seed = (Math.imul(seed, 1103515245) + 12345) >>> 0;
		return Math.floor(seed / 2 ** 32 * n);
	};
	const alphabets = [
		Array.from({ length: 95 }, (unused, i) => String.fromCharCode(32 + i)),
		[...'абвгдеёжзийклмнопрстуфхцчшщъыьэюяАБВГД ЁЯ'],
		[...'aZ9 \t\n\0\x7f\x80éяЖ€漢字߿ࠀ￿']
	];
	const texts = [];
	const add = (chars, length) => texts.push(Array.from({ length }, () => chars[rand(chars.length)]).join(''));

	for (const chars of alphabets) {
		for (let length = 0; length < 300; length++)
			add(chars, length);
		for (const [from, to] of [[55, 65], [119, 129]])
			for (let length = from; length <= to; length++)
				for (let i = 0; i < 5; i++)
					add(chars, length);
	}
	for (const char of ['x', 'я'])
		for (let length = 0; length <= 200; length++)
			texts.push(char.repeat(length));
	texts.push('x'.repeat(1000000));

	assert.ok(texts.length > 1000);
	for (const text of texts)
		assert.equal(h.calcStringMD5(text), md5sum(text), JSON.stringify(text.slice(0, 200)));
});

test('calcStringMD5: CR LF counts as LF, a lone CR does not', () => {
	assert.equal(h.calcStringMD5('a\r\nb\r\n'), md5sum('a\nb\n'));
	assert.equal(h.calcStringMD5('a\r\r\nb'), md5sum('a\r\nb'));
	assert.equal(h.calcStringMD5('a\rb\n\r'), md5sum('a\rb\n\r'));
});

test('calcStringMD5: each surrogate half is three bytes', () => {
	/* U+1F600 = D83D DE00 */
	assert.equal(h.calcStringMD5('\u{1F600}'), md5sum(Buffer.from('eda0bdedb880', 'hex')));
	assert.notEqual(h.calcStringMD5('\u{1F600}'), md5sum('\u{1F600}'));
	/* the flag of Finland, the way node names start */
	assert.equal(h.calcStringMD5('\u{1F1EB}\u{1F1EE} FI'), md5sum(Buffer.from('eda0bcedb7abeda0bcedb7ae204649', 'hex')));
	assert.equal(h.calcStringMD5('\ud83d'), md5sum(Buffer.from('eda0bd', 'hex')));
});

test('calcStringMD5 throws for what is not a string', () => {
	for (const value of [null, undefined, 42, {}])
		assert.throws(() => h.calcStringMD5(value));
});

/* ---- Base64, random, features ---- */

test('decodeBase64Str', () => {
	for (const empty of ['', null, undefined])
		assert.equal(h.decodeBase64Str(empty), null);

	for (const text of ['a', 'ab', 'abc', 'Привет, мир', '\u{1F600}\u{1F1EB}', '>>>???~~~ÿÿ', '\0\x7f', '<script>']) {
		const standard = Buffer.from(text).toString('base64');
		const urlSafe = Buffer.from(text).toString('base64url');

		for (const encoded of [standard, standard.replace(/=+$/, ''), urlSafe, urlSafe.padEnd(standard.length, '=')])
			assert.equal(h.decodeBase64Str(encoded), text, encoded);
	}

	/* the last three are not UTF-8: FF, a surrogate, an overlong NUL */
	for (const bad of ['a', 'abcde', '!!!!', 'YQ=', 'YQ==YQ==', '=', 'привет', 'YW%3D', 'vless://u@h:1', '/w==', '7aC9', 'wIA='])
		assert.throws(() => h.decodeBase64Str(bad), undefined, bad);
});

test('generateRand', () => {
	for (const length of [0, 1, 2, 3, 16, 32, 1000, 65536]) {
		const base64 = h.generateRand('base64', length);
		assert.equal(Buffer.from(base64, 'base64').length, length);
		assert.equal(Buffer.from(base64, 'base64').toString('base64'), base64);

		const hex = h.generateRand('hex', length);
		assert.equal(hex.length, length * 2);
		assert.match(hex, /^[0-9a-f]*$/);
	}

	const seen = new Set();
	for (let i = 0; i < 500; i++) {
		const uuid = h.generateRand('uuid');
		assert.match(uuid, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
		assert.equal(h.validateUUID('s', uuid), true);
		seen.add(uuid);
	}
	assert.equal(seen.size, 500);

	for (const type of ['', 'UUID', 'base32', '__proto__', 'constructor', null, undefined])
		assert.equal(h.generateRand(type, 16), null);
	assert.throws(() => h.generateRand('hex', -1));
});

test('generateRand needs only crypto.getRandomValues (http pages)', () => {
	const fill = (byte) => ({ getRandomValues: (bytes) => bytes.fill(byte) });
	const ones = load({ crypto: fill(0xff) }).helpers;
	const zeros = load({ crypto: fill(0) }).helpers;

	assert.equal(ones.generateRand('uuid'), 'ffffffff-ffff-4fff-bfff-ffffffffffff');
	assert.equal(zeros.generateRand('uuid'), '00000000-0000-4000-8000-000000000000');
	assert.equal(ones.generateRand('base64', 3), '////');
	assert.equal(zeros.generateRand('hex', 2), '0000');
});

test('getBuiltinFeatures', async () => {
	const run = async (features, file) => {
		const { helpers, log } = load({ rpc: { singbox_get_features: features }, file });
		return { result: await helpers.getBuiltinFeatures(), log };
	};
	const info = async () => '{"core_type":"lite","version":"1.2","other":1,"__proto__":{"x":1}}';

	let { result, log } = await run(async () => ({ core_type: 'full', version: '1.1', with_quic: true }), info);
	assert.deepEqual(result, { core_type: 'full', version: '1.1', with_quic: true });
	assert.deepEqual(log.files, []);
	assert.equal(log.declared.singbox_get_features.object, 'luci.limcore');
	assert.equal(log.declared.singbox_get_features.nobatch, true);

	({ result, log } = await run(async () => ({ core_type: null }), info));
	assert.equal(result.core_type, null);
	assert.deepEqual(log.files, []);

	({ result, log } = await run(async () => ({ with_quic: true }), info));
	assert.deepEqual(result, { with_quic: true, core_type: 'lite', version: '1.2' });
	assert.deepEqual(log.files, [['/var/run/limcore/core.info', 'text']]);

	const fail = async () => { throw new Error('rejected'); };
	const failNow = () => { throw new Error('thrown'); };

	for (const features of [fail, failNow, async () => null, async () => undefined])
		assert.deepEqual((await run(features, info)).result, { core_type: 'lite', version: '1.2' });

	for (const file of [fail, failNow, ...['', 'null', '{', '[]', '"x"', undefined].map((text) => async () => text)]) {
		assert.deepEqual((await run(async () => ({ version: '1.1' }), file)).result, { version: '1.1' });
		assert.deepEqual((await run(fail, file)).result, {});
	}
});

/* ---- Labels ---- */

test('loadDefaultLabel', () => {
	const { helpers, log, config } = load({ config: { named: { label: 'My <node>' }, bare: {}, blank: { label: '' } } });

	assert.equal(helpers.loadDefaultLabel('limcore', 'named'), 'My <node>');
	assert.deepEqual(log.sets, []);
	assert.equal(helpers.loadDefaultLabel('limcore', 'bare'), 'bare');
	assert.equal(helpers.loadDefaultLabel('limcore', 'blank'), 'blank');
	assert.deepEqual(log.sets, [['limcore', 'bare', 'label', 'bare'], ['limcore', 'blank', 'label', 'blank']]);
	assert.equal(config.bare.label, 'bare');
});

test('loadModalTitle', () => {
	const { helpers } = load({ config: {
		a: { label: 'Финляндия \u{1F1EB}' }, b: {}, c: { label: '' },
		evil: { label: '<img src=x onerror="alert(1)">' }, percent: { label: '100%s $1' }
	} });
	const title = (sid) => helpers.loadModalTitle('Node %s', 'Add a node', 'limcore', sid);

	assert.equal(title('a'), 'Node %s » Финляндия \u{1F1EB}');
	assert.equal(title('b'), 'Add a node');
	assert.equal(title('c'), 'Add a node');
	assert.equal(title('missing'), 'Add a node');
	assert.equal(title('percent'), 'Node %s » 100%s $1');
	assert.doesNotMatch(title('evil'), /[<>"]/);
});

/* ---- Upload ---- */

test('uploadCertificate', async () => {
	const run = async (upload, write) => {
		const progress = { data: 'Upload...' };
		const { helpers, log } = load({ upload, rpc: { certificate_write: write } });

		await helpers.uploadCertificate({}, 'certificate', 'server_cert', { target: { firstChild: progress } });

		assert.deepEqual(log.uploads, [['/tmp/limcore_certificate.tmp', progress]]);
		assert.equal(progress.data, 'Upload...', 'caption restored');
		assert.equal(log.notifications.length, 1);
		assert.deepEqual(log.declared.certificate_write, {
			object: 'luci.limcore', method: 'certificate_write', params: ['filename'], expect: { '': {} }
		});

		const { title, node, classes } = log.notifications[0];
		assert.equal(title, null);
		assert.ok(Array.isArray(node.children), 'as text, not as HTML');
		return { text: node.children.join(''), kind: classes[0], rpc: log.rpc };
	};
	const uploaded = async () => ({ size: 1234 });

	assert.deepEqual(await run(uploaded, async () => ({ result: true })), {
		text: 'certificate uploaded, 1234 bytes.', kind: 'info', rpc: [['certificate_write', 'server_cert']]
	});

	for (const [write, error] of [
		[async () => ({ result: false, error: '<b>bad</b> 100%s' }), '<b>bad</b> 100%s'],
		[async () => ({ result: false }), 'unknown error'],
		[async () => ({}), 'unknown error'],
		[async () => null, 'unknown error'],
		[async () => { throw new Error('ubus'); }, 'ubus']
	]) {
		const { text, kind } = await run(uploaded, write);
		assert.equal(text, `certificate was not uploaded: ${error}`);
		assert.equal(kind, 'error');
	}

	const cancelled = await run(async () => { throw new Error('cancelled'); }, async () => ({ result: true }));
	assert.equal(cancelled.text, 'certificate was not uploaded: cancelled');
	assert.deepEqual(cancelled.rpc, []);

	const { helpers, log } = load({ upload: uploaded, rpc: { certificate_write: async () => ({ result: true }) } });
	await helpers.uploadCertificate({}, 'key', 'server_key', { target: { firstChild: null } });
	assert.equal(log.notifications.length, 1);
});

/* ---- Validators ---- */

function checkAll(validate, message, good, bad) {
	for (const value of good)
		assert.equal(validate('s', value), true, JSON.stringify(value));
	for (const value of bad)
		assert.equal(validate('s', value), fails(message), JSON.stringify(value));
	for (const section of [null, undefined, ''])
		for (const value of [...good, ...bad, '', null])
			assert.equal(validate(section, value), true);
}

test('validateBase64Key', () => {
	const key44 = Buffer.alloc(32, 0xfb).toString('base64');
	const key24 = Buffer.alloc(16, 7).toString('base64');

	checkAll((s, v) => h.validateBase64Key(44, s, v), 'valid base64 key with 44 characters', ['', null, undefined, key44], [
		key44.slice(1), 'A' + key44, key44.slice(0, 43), key44 + '\n', key44.slice(0, 43) + '\n', 'A'.repeat(44), key24,
		'-'.repeat(43) + '=', '_' + key44.slice(1), '='.repeat(44), 'A'.repeat(41) + '===', '=' + 'A'.repeat(42) + '=',
		' ' + key44.slice(1), 'я'.repeat(43) + '=', '<'.repeat(43) + '='
	]);
	checkAll((s, v) => h.validateBase64Key(24, s, v), 'valid base64 key with 24 characters', ['', key24], [key44, 'A'.repeat(24)]);
	assert.equal(h.validateBase64Key('44', 's', key44), true);
});

test('validateCertificatePath', () => {
	checkAll(h.validateCertificatePath, '/etc/limcore/certs/..., /etc/acme/..., /etc/ssl/...', [
		'', null, undefined, '/etc/limcore/certs/a.pem', '/etc/acme/example.com_ecc/fullchain.cer',
		'/etc/ssl/certs/ключ 1.crt', '/etc/ssl/.x'
	], [
		'/etc/limcore/certs/../../shadow', '/etc/ssl/..', '/etc/ssl/a/../b', '/etc/acme/../passwd', '/etc/ssl/a..pem',
		'/etc/ssl', '/etc/ssl/', '/etc/acme/', '/etc/limcore/certs/', '/etc/limcore/cache.db', '/etc/sslx/a',
		'/etc/limcore/certsx/a', 'etc/ssl/a', ' /etc/ssl/a', '/tmp/etc/ssl/a', '/etc//ssl/a', '/ETC/SSL/a',
		'/etc/passwd\n/etc/ssl/a', '/etc/ssl/a\nb', '/etc/ssl/a\0', '/etc/ssl/a\n'
	]);
});

test('validatePortRange', () => {
	checkAll(h.validatePortRange, 'valid port range (port1:port2)', [
		'', null, undefined, '0:65535', '1:2', '1000:2000', '9:10', '1000:', ':2000', '0:', ':65535'
	], [
		':', '1', '1000', '2:1', '5:5', '1000:999', '0:65536', '65536:', ':65536', '70000:80000', '-1:5', '1:-5',
		'1:2:3', '::', 'a:b', '1-2', ' 1:2', '1:2 ', '1: 2', '1:2\n', '1.5:2', '1e3:2e3', '0x1:0x2', '+1:2',
		'١:٢', '999999999999999999999:', 'NaN:', '<b>:1'
	]);
});

test('validateUUID', () => {
	checkAll(h.validateUUID, 'valid uuid', [
		'01234567-89ab-cdef-0123-456789abcdef', '01234567-89AB-CDEF-0123-456789ABCDEF', '00000000-0000-0000-0000-000000000000'
	], [
		'0123456789abcdef0123456789abcdef', '01234567-89ab-cdef-0123-456789abcde', '01234567-89ab-cdef-0123-456789abcdef0',
		'0123456-789ab-cdef-0123-456789abcdef', 'g1234567-89ab-cdef-0123-456789abcdef',
		'{01234567-89ab-cdef-0123-456789abcdef}', '01234567-89ab-cdef-0123-456789abcdef\n',
		' 01234567-89ab-cdef-0123-456789abcdef', 'password', '<script>'
	]);
	for (const empty of ['', null, undefined])
		assert.equal(h.validateUUID('s', empty), fails('non-empty value'));
});

test('validateUniqueValue', () => {
	const rule = (node) => ({ '.type': 'routing_node', node });
	const { helpers } = load({ config: {
		r1: rule('n1'), r2: rule('n2'), r3: rule('urltest'), r4: rule('main-out'), r5: rule('direct-out'), r6: rule('block-out'),
		r7: { '.type': 'routing_node' }, x1: { '.type': 'other', node: 'n9' }
	} });
	const check = (section, value) => helpers.validateUniqueValue('limcore', 'routing_node', 'node', section, value);

	for (const section of [null, undefined, ''])
		for (const value of ['n1', '', null])
			assert.equal(check(section, value), true);
	for (const empty of ['', null, undefined])
		assert.equal(check('r1', empty), fails('non-empty value'));

	assert.equal(check('r1', 'n1'), true, 'its own value');
	assert.equal(check('r1', 'n2'), fails('unique value'));
	assert.equal(check('fresh', 'n1'), fails('unique value'), 'a section not in uci yet');
	assert.equal(check('r1', 'n9'), true, 'another type');
	assert.equal(check('r1', 'N2'), true, 'case matters');
	for (const value of ['urltest', 'main-out', 'direct-out', 'block-out'])
		assert.equal(check('r1', value), true, value);
	for (const value of ['__proto__', 'constructor', 'undefined', 'null', '<b>'])
		assert.equal(check('r1', value), true, value);

	const { helpers: other } = load({ config: { a: { '.type': 't', label: 'urltest' }, b: { '.type': 't', label: 'x' } } });
	assert.equal(other.validateUniqueValue('limcore', 't', 'label', 'b', 'urltest'), fails('unique value'),
		'only the option node may repeat them');
});

test('validateUniqueValue: the label of a node, per group', () => {
	const node = (label, more) => ({ '.type': 'node', label, address: label, ...more });
	const { helpers } = load({ config: {
		sub1: node('A', { grouphash: 'h1' }), sub1b: node('B', { grouphash: 'h1' }), sub2: node('C', { grouphash: 'h2' }),
		own: node('D'), ownb: node('E', { folder: '  ' }), home: node('F', { folder: ' Home ' }), homeb: node('G', { folder: 'Home' }),
		odd: node('H', { folder: 'h1' }), named: node('I', { grouphash: 'h2', folder: 'Home' })
	} });
	const check = (section, value, option = 'label') => helpers.validateUniqueValue('limcore', 'node', option, section, value);
	const taken = fails('unique value');

	assert.equal(check('sub1', 'B'), taken);
	assert.equal(check('sub1', 'C'), true, 'another subscription');
	assert.equal(check('sub1', 'D'), true, 'an own node');
	assert.equal(check('own', 'E'), taken, 'a blank folder is no folder');
	assert.equal(check('own', 'A'), true);
	assert.equal(check('own', 'F'), true, 'another folder');
	assert.equal(check('home', 'G'), taken, 'folders are trimmed');
	assert.equal(check('homeb', 'F'), taken);
	assert.equal(check('odd', 'A'), true, 'a folder named like a group hash');
	assert.equal(check('named', 'C'), taken, 'the group hash goes before the folder');
	assert.equal(check('named', 'G'), true);
	assert.equal(check('fresh', 'D'), taken, 'a new node has no folder');
	assert.equal(check('fresh', 'A'), true);
	assert.equal(check('own', 'D'), true, 'its own label');
	assert.equal(check('own', ''), fails('non-empty value'));
	assert.equal(check('sub1', 'C', 'address'), taken, 'other options are unique everywhere');
});

test('functions work without their module as `this`', async () => {
	const { helpers } = load({ rpc: { singbox_get_features: async () => ({ core_type: 'full' }) } });
	const { calcStringMD5, generateRand, validateUUID, getBuiltinFeatures } = helpers;

	assert.equal(calcStringMD5('a'), md5sum('a'));
	assert.equal(generateRand('hex', 1).length, 2);
	assert.equal(validateUUID('s', 'x'), fails('valid uuid'));
	assert.deepEqual(await getBuiltinFeatures(), { core_type: 'full' });
});
