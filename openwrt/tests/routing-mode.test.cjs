const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const src = fs.readFileSync(path.join(__dirname, '../htdocs/luci-static/resources/limcore/settings.js'), 'utf8');
const part = (start, end) => src.slice(src.indexOf(start), src.indexOf(end, src.indexOf(start)));
const proxyField = new Function('features', 'saved', `
	const _ = x => x, stored = () => saved;
	const o = { choices: [], value(key) { this.choices.push(key); } };
	${part('const savedProxy =', 'o.rmempty = false;')}
	return o;
`);

test('RPC failure keeps the configured proxy mode without suggesting missing modules', () => {
	for (const features of [{}, { lc_has_tun: false }]) {
		const field = proxyField(features, 'redirect_tproxy');
		assert.deepEqual(field.choices, ['redirect_tproxy']);
		assert.equal(field.readonly, true);
		assert.match(field.description, /RPC/);
		assert.doesNotMatch(field.description, /kmod/);
	}
});

test('TProxy UDP is independent of TUN and a missing module never drops the saved choice', () => {
	for (const tun of [false, true]) for (const tproxy of [false, true]) {
		const features = { lc_has_tun: tun, lc_has_tproxy: tproxy };
		const field = proxyField(features, 'redirect');
		assert.equal(field.choices.includes('redirect_tproxy'), tproxy);
		assert.equal(field.choices.includes('redirect_tun'), tun);
		assert.equal(field.choices.includes('tun'), tun);
		assert.equal(field.description.includes('kmod-nft-tproxy'), !tproxy);
		assert.equal(field.description.includes('kmod-tun'), !tun);
		for (const mode of ['redirect_tproxy', 'redirect_tun', 'tun'])
			assert.ok(proxyField(features, mode).choices.includes(mode));
	}
});
const catalog = new Function('baseclass', '_', fs.readFileSync(
	path.join(__dirname, '../htdocs/luci-static/resources/limcore/service-catalog.js'), 'utf8'
))({ extend: obj => obj }, x => x);
const build = new Function('storedMode', 'uci', 'serviceCatalog', `
	const CONFIG = 'limcore', SELECTIVE_MODES = ['proxy_banned_ru'];
	const _ = x => x, form = {}, RuleChoice = {}, limcore = { preserveModalEdits() {} }, groupNodes = () => {}, nodeChoices = () => [];
	${part('function setChoices(', '\n}')} }
	${part('function dependsSelective(', '\n}')} }
	${part('function prepareRuleGrid', '/* ---- Grids')}
	return buildProxyRulesTab;
`);

test('Russia rules remain selectable after loading global mode', () => {
	const rows = ['refilter', 'russia-inside', 'youtube', 'ai.all', 'ai.microsoft_copilot'].map(source => ({ '.name': source, source }));
	for (const mode of ['proxy_banned_ru', 'global', 'proxy_banned_ru']) {
		const fields = {};
		const grid = { depends() {}, subsection: { option(type, name) {
			return fields[name] = {
				depends() {}, formvalue: id => id,
				value(key, label) { this.keylist.push(key); this.vallist.push(label); }
			};
		} } };
		build(() => mode, { sections: () => rows, get: () => 'release' }, catalog)({ taboption: () => grid });
		assert.equal(grid.retain, true);
		assert.equal(fields.source.keylist[0], '');
		for (const row of rows) {
			assert.ok(fields.source.keylist.includes(row.source));
			assert.equal(fields.source.validate(row['.name'], row.source), true);
		}
		assert.notEqual(fields.source.validate('new', 'refilter'), true);
		assert.notEqual(fields.source.validate('new', ''), true);
	}
});
