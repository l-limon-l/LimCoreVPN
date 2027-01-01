// SPDX-License-Identifier: GPL-2.0-only
'use strict';

const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const { fixture, launch } = require('./luci.cjs');

let browser;
before(async () => { browser = await launch(); });
after(async () => browser?.close());

// Keep LuCI's real XHR timeout and batching logic, reducing just the time limit.
const root = 'http://luci.invalid/cgi-bin/luci/admin/vpn/limcore';
const config = 'luci.limcore.config.page';
function check(name, run, options = {}) {
	test(name, { timeout: 35000 }, async t => {
		const f = await fixture(browser, { rpcTimeout: 0.6, ...options });
		t.after(f.close);
		const requests = [];
		let reject;
		await f.page.route('**/ubus*', route => {
			const body = route.request().postDataJSON();
			const calls = [].concat(body).map(({ method, params }) => method === 'call'
				? params[1] + '.' + params[2] + (params[1] === 'uci' && params[3].config ? '(' + params[3].config + ')' : '')
				: method);
			requests.push(calls);
			const fault = reject?.(calls);
			if (fault === 'timeout') return; // Hold the entire HTTP request until the browser times it out.
			if (fault != null) {
				const reply = q => ({ jsonrpc: '2.0', id: q.id, result: fault });
				return route.fulfill({ json: Array.isArray(body) ? body.map(reply) : reply(body) });
			}
			return route.fallback();
		});
		await run({ ...f, requests, inject: fn => { reject = fn; } });
		assert(!requests.flat().includes('uci.get(limcore)'), 'LuCI must never request the full LimCore package');
		assert.deepEqual(f.errors, []);
		assert.equal(await f.page.locator('#view .spinning').count(), 0);
		assert.doesNotMatch(await f.page.locator('body').innerText(), /XHR request timed out|RPCError/);
		assert(!f.state.calls.some(c => c.method === 'init' || c.method === 'apply' || (!options.save && c.method === 'set')));
	});
}

function largeConfig(state) {
	const from = Object.keys(state.config).length;
	for (let i = 6; i < 1974; i++) {
		state.config['n' + i] = { ...state.config.n0, '.index': from + i - 6, '.name': 'n' + i,
			label: '🇩🇪 Германия №' + i, tls_alpn: ['h2', 'http/1.1'], ws_path: '/' + 's'.repeat(210) };
	}
}

check('maintenance pages avoid node pages and defer manual update checks', async ({ visit, page, state, requests }) => {
	largeConfig(state);
	const screens = ['settings', 'system?panel=logs', 'system/core?panel=logs', 'system', 'system/core', 'system/support'];
	for (const screen of screens) {
		await visit(screen);
		assert.equal(await page.locator('.lc-load-error').count(), 0);
		if (screen === 'settings' || screen.includes('logs')) {
			assert(await page.locator('.lc-nav-settings[aria-current]').isVisible());
			continue;
		}
		assert(await page.locator('.lc-nav-support[aria-current]').isVisible());
		assert.equal(await page.locator('.lc-installed').innerText(), '2.5.23');
		await page.locator('.lc-core-info select option[value=lite]').waitFor({ state: 'attached' });
		assert(await page.locator('.lc-support button').isVisible());
		assert.equal(await page.locator('.lc-ui-log').count(), 0);
	}
	assert.equal(requests.flat().filter(c => c.endsWith('.maintenance_info')).length, screens.length);
	assert(!requests.flat().includes(config));
	assert(!state.calls.some(c => c.method === 'app_check_update'));
	await page.locator('.lc-maintenance button').filter({ hasText: 'Проверить обновления' }).click();
	await page.locator('.lc-maintenance').filter({ hasText: '2.5.24' }).waitFor();
	assert.equal(state.calls.filter(c => c.method === 'app_check_update').length, 1);
	assert(!state.calls.some(c => c.method === 'app_update' || c.method === 'telemetry_send_logs'));
}, { bootstrap: true, rpcTimeout: 2 });

check('maintenance access denial offers retry without exposing an editor', async ({ visit, page, requests, inject }) => {
	inject(batch => batch.includes('luci.limcore.config.maintenance_info') ? [6] : null);
	await visit('system/support');
	await page.locator('.lc-load-error').filter({ hasText: 'права' }).waitFor();
	assert(!requests.flat().includes(config));
	assert.equal(await page.locator('.lc-maintenance, .cbi-button-apply').count(), 0);
});

check('1974 nodes survive initial load and the post-save reload without a single full-size UCI read', async ({ visit, page, state, requests }) => {
	largeConfig(state);
	await visit('system/diagnostics');
	const count = () => requests.filter(calls => calls.includes(config)).length;
	const initial = count();
	assert(initial >= 3);
	const result = await page.evaluate(async () => {
		const uci = await L.require('uci');
		uci.set('limcore', 'config', 'main_node', 'n1973');
		await uci.save();
		return [uci.sections('limcore', 'node').length, uci.get('limcore', 'config', 'main_node'),
			uci.get('limcore', 'n1973', 'label'), uci.get('limcore', 'n1973', 'tls_alpn')];
	});
	assert.deepEqual(result, [1974, 'n1973', '🇩🇪 Германия №1973', ['h2', 'http/1.1']]);
	assert.equal(count(), initial * 2);
	assert.equal(state.calls.filter(c => c.method === 'set').length, 1);
}, { save: true, rpcTimeout: 2 });

check('thousands of manual nodes do not block Subscriptions or the editor of the last node', async ({ visit, page, state }) => {
	largeConfig(state);
	for (const section of Object.values(state.config))
		if (section['.type'] === 'node') delete section.grouphash;
	page.setDefaultTimeout(10500);
	await visit('node?tab=subscription');
	assert(await page.locator('[data-name=subscription_url]').first().isVisible());
	await visit('node?edit=n1973');
	const label = page.locator('#modal_overlay [data-name=label] input').first();
	await label.waitFor();
	assert.equal(await label.inputValue(), '🇩🇪 Германия №1973');
	await label.fill('Edited node');
	await page.locator('#modal_overlay :is(.button-row,.right) .cbi-button-positive').last().click();
	await label.waitFor({ state: 'hidden' });
	assert.equal(state.config.n1973.label, 'Edited node');
	assert.equal(state.config.n1972.label, '🇩🇪 Германия №1972');
}, { bootstrap: true, save: true, rpcTimeout: 3 });

check('if a subscription changes between pages the form sees only the new version', async ({ visit, page, state, inject }) => {
	largeConfig(state);
	let read = 0;
	inject(batch => {
		if (batch.includes(config) && ++read === 2) state.config.n0.label = 'Обновлено';
	});
	await visit('system/diagnostics');
	assert.equal(state.calls.filter(c => c.method === 'page' && c.args.offset === 0).length, 2);
	assert.equal(await page.evaluate(async () => (await L.require('uci')).get('limcore', 'n0', 'label')), 'Обновлено');
});

check('a truncated page never populates the editor', async ({ visit, page, inject }) => {
	inject(batch => batch.includes(config) ? [0, { data: '{', next: 10, total: 25, revision: 'v1' }] : null);
	await visit('node');
	assert(await page.locator('.lc-load-error').isVisible());
	assert.equal(await page.locator('.cbi-map, .cbi-button-apply').count(), 0);
});

check('dashboard visits read cached versions without forcing refresh, init or probes', async ({ visit, page, state, requests }) => {
	state.service.running = true;
	for (let i = 0; i < 5; i++) {
		if (i) {
			await page.locator('.lc-back-router').click();
			await page.waitForURL('**/admin/status/overview');
		}
		await visit('');
		await page.locator('.lc-ov-power[aria-pressed=true]:enabled').waitFor();
		await page.locator('.lc-selected').filter({ hasText: '35' }).waitFor();
		await page.locator('.lc-overview-side .val.ok').waitFor();
		assert.equal(await page.locator('.lc-ov-node').count(), 6);
	}
	assert.equal(requests.filter(batch => batch.includes(config)).length, 5);
	const versions = state.calls.filter(c => c.method === 'check_all_updates');
	assert.equal(versions.length, 5);
	assert(versions.every(c => c.args.refresh === ''));
	const promos = requests.filter(batch => batch.includes('luci.limcore.promo'));
	assert.equal(promos.length, 5);
	for (const batch of promos) assert.deepEqual(batch, ['luci.limcore.promo']);
	for (const batch of requests) {
		if (batch.includes(config)) assert.deepEqual(batch, [config]);
		for (const method of batch)
			if (method.startsWith('luci.limcore.') || method.startsWith('rc.'))
				assert([config, 'luci.limcore.promo', 'luci.limcore.overview_info', 'luci.limcore.overview_stats', 'luci.limcore.devices',
					'luci.limcore.check_all_updates'].includes(method));
	}
}, { bootstrap: true });

check('a dropped UCI read is retried once, without reloading the document', async ({ page, visit, inject }) => {
	let attempts = 0;
	inject(batch => batch.includes(config) && ++attempts === 1 ? 'timeout' : null);
	await visit('');
	await page.locator('.lc-ov-power[aria-pressed=false]:enabled').waitFor();
	assert.equal(attempts, 2);
	assert.equal(await page.evaluate(() => performance.getEntriesByType('navigation')[0].type), 'navigate');
});

check('two dropped reads leave an in-panel retry and working LuCI navigation', async ({ page, visit, inject, requests }) => {
	inject(batch => batch.includes(config) ? 'timeout' : null);
	await visit('routing');
	await page.locator('.lc-load-error').filter({ hasText: 'Роутер не ответил' }).waitFor();
	assert.equal(requests.filter(r => r.includes(config)).length, 2);
	assert.equal(await page.locator('.cbi-map, .lc-ov-power, .cbi-button-apply').count(), 0);
	assert(await page.locator('.lc-back-router').isVisible());
	inject(null);
	await page.locator('.lc-load-error button').click();
	await page.locator('.cbi-map').first().waitFor();
	assert.equal(requests.filter(r => r.includes(config)).length, 3);
});

check('a denied config read explains the permission issue and does not retry', async ({ visit, page, inject, requests }) => {
	inject(batch => batch.includes(config) ? [6] : null);
	await visit('');
	await page.locator('.lc-load-error').filter({ hasText: 'права' }).waitFor();
	assert.equal(requests.filter(r => r.includes(config)).length, 1);
	assert.equal(await page.locator('.lc-ov-power, .cbi-map').count(), 0);
});

check('missing configuration cannot be overwritten by an empty editor', async ({ visit, page, inject }) => {
	inject(batch => batch.includes(config) ? [0, { error: 'missing' }] : null);
	await visit('node');
	await page.locator('.lc-load-error').filter({ hasText: 'конфигурацию' }).waitFor();
	assert.equal(await page.locator('.cbi-map, .cbi-button-apply').count(), 0);
});

check('a delayed procd response leaves the list available and toggles disabled until the next poll', async ({ page, visit, state, inject }) => {
	state.service.running = true;
	let attempts = 0;
	inject(batch => batch.includes('service.list') && ++attempts === 1 ? 'timeout' : null);
	await visit('');
	await page.locator('.lc-ov-title').filter({ hasText: 'неизвестно' }).waitFor();
	assert(await page.locator('.lc-ov-power').isDisabled());
	assert.equal(await page.locator('.lc-ov-node .lc-ov-select:enabled').count(), 0);
	await page.locator('.lc-group-tabs button').first().click();
	await page.locator('.lc-search').fill('Швеция');
	assert.equal(await page.locator('.lc-ov-node:visible').count(), 1);
	await page.locator('.lc-ov-power[aria-pressed=true]:enabled').waitFor({ timeout: 8000 });
	assert.equal(await page.locator('.lc-ov-node:visible').count(), 1);
	assert.equal(await page.locator('.lc-ov-node .lc-ov-select:enabled').count(), 6);
});

check('a denied service list is not mistaken for a stopped VPN', async ({ page, visit, inject }) => {
	inject(batch => batch.includes('service.list') ? [6] : null);
	await visit('');
	await page.locator('.lc-ov-title').filter({ hasText: 'неизвестно' }).waitFor();
	assert(await page.locator('.lc-ov-power').isDisabled());
	assert.equal(await page.locator('.lc-ov-node .lc-ov-select:enabled').count(), 0);
});

check('unavailable optional info does not claim that the core is missing', async ({ visit, page, inject }) => {
	inject(batch => batch.includes('luci.limcore.overview_info') ? [3] : null);
	await visit('');
	await page.locator('.lc-ov-title').filter({ hasText: 'неизвестно' }).waitFor();
	assert(await page.locator('.lc-ov-power').isDisabled());
	assert.equal(await page.locator('.lc-ov-node').count(), 6);
});

check('the active pool is read passively', async ({ page, visit, state }) => {
	state.service.running = true;
	Object.assign(state.config.config, { main_node: 'urltest', main_urltest_nodes: ['n0', 'n1'] });
	await visit('');
	await page.locator('.lc-ov-node.active').waitFor();
	const calls = state.calls.filter(c => c.method === 'clash_active_node');
	assert(calls.length > 0);
	assert(calls.every(c => c.args.passive === true && c.args.tag === 'main-out'));
});

check('Bootstrap has a single LimCore entry and no legacy tabs before the app loads', async ({ page, ready }) => {
	let release;
	const gate = new Promise(resolve => { release = resolve; });
	await page.route('**/view/limcore/overview.js*', async r => { await gate; return r.fallback(); });
	try {
		await page.goto(root, { waitUntil: 'domcontentloaded' });
		await page.locator('#topmenu a[href$="/vpn/limcore"]').waitFor({ state: 'attached' });
		assert.equal(await page.locator('#tabmenu a, .lc-panel').count(), 0);
	} finally { release(); }
	await ready();
	assert.equal(await page.locator('#tabmenu a').count(), 0);
	assert.equal(await page.locator('.lc-nav-overview[aria-current=page]').count(), 1);
	for (const route of ['overview', 'settings', 'devices', 'system']) {
		await page.goto(root + '/' + route);
		await ready();
		assert.equal(await page.locator('#tabmenu a').count(), 0);
		assert(await page.locator('.lc-back-router').isVisible());
	}
}, { bootstrap: true, width: 1280, height: 630 });
