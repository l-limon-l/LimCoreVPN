const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const src = fs.readFileSync(path.join(__dirname, '../htdocs/luci-static/resources/limcore/settings.js'), 'utf8');
const part = (start, end) => src.slice(src.indexOf(start), src.indexOf(end, src.indexOf(start)));
const build = new Function('storedMode', 'uci', `
	const CONFIG = 'limcore', SELECTIVE_MODES = ['proxy_banned_ru'];
	const _ = x => x, form = {}, limcore = {}, groupNodes = () => {}, nodeChoices = () => [];
	${part('function setChoices(', '\n}')} }
	${part('function dependsSelective(', '\n}')} }
	${part('const RUSSIA_SOURCES', '/* ---- Grids')}
	return buildProxyRulesTab;
`);

test('Russia rules remain selectable after loading global mode', () => {
	const rows = ['refilter', 'russia-inside', 'youtube'].map(source => ({ '.name': source, source }));
	for (const mode of ['proxy_banned_ru', 'global', 'proxy_banned_ru']) {
		const fields = {};
		const grid = { depends() {}, subsection: { option(type, name) {
			return fields[name] = {
				depends() {}, formvalue: id => id,
				value(key, label) { this.keylist.push(key); this.vallist.push(label); }
			};
		} } };
		build(() => mode, { sections: () => rows })({ taboption: () => grid });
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
