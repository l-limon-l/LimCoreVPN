/* SPDX-License-Identifier: GPL-2.0-or-later */
'use strict';
import { configPage } from '/etc/limcore/scripts/config_page.uc';
import { check, finish } from '/etc/limcore/scripts/testing.uc';

let data = { config: { '.type': 'limcore', '.name': 'config', '.index': 0, '.anonymous': false, main_node: 'n1' } };
let opened = [];
function open(dir, delta) {
	push(opened, delta);
	return { get_all: (name) => dir == '/etc/config' && name == 'limcore' ? data : null };
}
const sid = '0123456789abcdef0123456789abcdef';
const page = (offset) => configPage({ offset: offset, ubus_rpc_session: sid }, open);
check('small config', json(page(0).data), data);
check('stage directory', opened, [ '/var/run/rpcd/uci-' + sid ]);
check('invalid stage', configPage({ ubus_rpc_session: '../../bad' }, open).error, 'session');
check('negative offset', page(-1).error, 'offset');
check('wrong offset type', page('10').error, 'offset');
check('invalid requests do not read', length(opened), 1);
check('too far', page(500).error, 'changed');

for (let i = 1; i <= 1974; i++) {
	const name = 'n' + i;
	data[name] = {
		'.type': 'node', '.name': name, '.index': i, '.anonymous': false,
		label: '🇫🇮 Финляндия №' + i, type: 'vless', port: '443', address: 'region-' + i + '.example.invalid',
		transport: 'ws', ws_path: '/demo', tls: '1', tls_alpn: [ 'h2', 'http/1.1' ],
		tls_sni: 'example.invalid', tls_utls: '1', tls_utls_fingerprint: 'chrome',
		grouphash: '12345678123456781234567812345678'
	};
}
// Include a single option larger than one page. Force boundaries inside
// multibyte text, and require every page to be valid on its own over JSON.
let text = 'я😀';
for (let i = 0; i < 17; i++) text += text;
data.n1.notes = text;
let joined = '', chunks = 0, revision;
while (chunks < 10) {
	const part = page(length(joined));
	check('chunk bound', length(part.data) > 0 && length(part.data) <= 384 * 1024, true);
	check('next byte', length(joined) + length(part.data), part.next);
	check('continuation', (ord(part.data, 0) & 0xc0) != 0x80, true);
	if (chunks) check('same revision', part.revision, revision);
	revision = part.revision;
	joined += part.data;
	chunks++;
	if (length(joined) == part.total || !length(part.data)) break;
}
check('many chunks', chunks > 2, true);
check('reassembled bytes', joined == sprintf('%J', data), true);
check('all sections', length(json(joined)), 1975);
check('last section and lists', json(joined).n1974, data.n1974);
check('partial UTF-8 rejected', page(index(joined, '😀') + 1).error, 'changed');
data = null;
check('missing config', page(0).error, 'missing');
finish('config_page');
