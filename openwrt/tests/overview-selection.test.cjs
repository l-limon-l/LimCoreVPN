const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const src = fs.readFileSync(path.join(__dirname, '../htdocs/luci-static/resources/view/limcore/overview.js'), 'utf8');
const choose = src.slice(src.indexOf('let savingNode = false;'), src.indexOf('const mini = (iconName'));

async function click(running, mainNode, sid, pool = ['a', 'b']) {
	const calls = [];
	const uci = {
		set: (...args) => calls.push(args),
		save: async () => calls.push('save')
	};
	const ui = { changes: { apply: () => calls.push('apply') } };
	const tile = { classList: { add() {}, remove() {} } };
	const context = {
		running, mainNode, isPool: mainNode === 'urltest', sid, pool, uci, ui, tile,
		limcore: { hasPendingChanges: async () => false }, AUTO: 'main-urltest-out', nodeLabel: id => id, _: s => s,
		editPool: () => calls.push('edit'),
		L: { resolveDefault: async value => value },
		callSelectNode: (...args) => { calls.push(args); return { result: true }; },
		refreshActive: () => calls.push('refresh')
	};
	await new Function(...Object.keys(context), choose + '\nreturn choose(tile, sid);')(...Object.values(context));
	return calls;
}

test('offline selection persists the main node without contacting the core', async () => {
	for (const sid of ['a', 'outside', null]) {
		assert.deepEqual(await click(false, sid ? 'urltest' : 'a', sid),
			[['limcore', 'config', 'main_node', sid || 'urltest'], 'save', 'apply']);
	}
	assert.deepEqual(await click(false, 'a', 'a'), []);
	assert.deepEqual(await click(false, 'a', null, []), ['edit']);
});

test('running pool still switches live in both directions', async () => {
	assert.deepEqual(await click(true, 'urltest', 'b'), [['main-out', 'cfg-b-out'], 'refresh']);
	assert.deepEqual(await click(true, 'urltest', null), [['main-out', 'main-urltest-out'], 'refresh']);
});

test('unknown service state never changes the saved node', async () => {
	assert.deepEqual(await click(null, 'a', 'b'), []);
});

test('legacy scalar pool and subscription entries render as one item', () => {
	const uci = { get: (_, section) => section === 'config' ? 'a' : 'https://example.org/list#name' };
	const nodes = [{ '.name': 'a' }];
	const limcore = { calcStringMD5: url => url };
	const fields = ['subscriptions', 'nodeIds', 'pool', 'liveHashes']
		.map(name => src.match(new RegExp('const ' + name + ' = [^;]+;'))[0]).join('\n');
	const lists = new Function('uci', 'nodes', 'limcore', 'L', 'statsOnly', fields + '\nreturn [pool, liveHashes];');
	const L = { toArray: value => [].concat(value || []) };
	assert.deepEqual(lists(uci, nodes, limcore, L, false), [['a'], ['https://example.org/list']]);
	assert.deepEqual(lists(uci, nodes, limcore, L, true), [[], []]);
});
