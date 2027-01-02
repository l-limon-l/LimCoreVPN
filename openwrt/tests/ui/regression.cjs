// SPDX-License-Identifier: GPL-2.0-only
'use strict';

const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { fixture, launch, lab } = require('./luci.cjs');

let browser;
before(async () => { browser = await launch(); });
after(async () => browser?.close());

function check(name, run, opts = {}) {
	test(name, { timeout: 120000 }, async t => {
		const f = await fixture(browser, opts);
		t.after(f.close);
		await run(f);
		assert.deepEqual(f.errors, [], 'Browser errors or unexpected network requests');
	});
}

const screens = [
	'', 'settings', 'settings?screen=interface', 'node?tab=node', 'node?tab=subscription', 'node?tab=ping',
	'routing', 'dns', 'devices/control', 'devices/access', 'system/server', 'system/core', 'system/core?panel=logs',
	'system/diagnostics', 'system/support', 'overview?panel=stats', '?panel=stats'
];
const sizes = [[2560, 1270], [1440, 900], [1024, 768], [844, 390], [390, 844], [320, 640]];

// The bundled theme waits for animationend before redispatching a tab click. A
// conflicting stylesheet can swallow the first click and make the second one work.
async function switchTab(page, tab) {
	const target = page.locator('li[data-tab="' + tab + '"] a');
	await settle(page);
	await target.click();
	await settle(page);
	assert(await page.locator('div[data-tab="' + tab + '"][data-tab-active=true]').isVisible(), 'First click did not open ' + tab);
	assert.equal(await page.locator('.tab-content-exit').count(), 0, 'Stuck theme exit animation');
}

async function settle(page) {
	await page.evaluate(async () => {
		await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
		const animations = document.getAnimations().filter(a => a.effect.getTiming().iterations === 1 && a.effect.getTiming().duration < 500);
		await Promise.allSettled(animations.map(a => a.finished));
	});
}

async function auditLayout(page, key) {
	await settle(page);
	const problems = await page.evaluate(() => {
		const issues = [];
		for (const box of document.querySelectorAll('html,.lc-panel,#view,.lc-rail,.lc-ov-main,.lc-ov-grid,.lc-ov-hero,.modal,.cbi-value,.lc-pref,.lc-dev-row,.lc-pages,.lc-rules,.lc-rules table,.lc-choice-text,.lc-folders,.lc-server-links,.lc-group-head')) {
			if (!box.clientWidth) continue;
			if (box.scrollWidth > box.clientWidth + 1)
				issues.push((box.dataset.name || box.id || box.className || box.tagName) + ' width ' + box.clientWidth + '→' + box.scrollWidth);
		}
		const sidebar = document.querySelector('#sidebar');
		if (sidebar) {
			if (innerWidth >= 1024 && (!sidebar.offsetWidth || getComputedStyle(sidebar).display === 'none')) issues.push('router navigation missing');
			if (innerWidth < 1024 && !document.querySelector('#mobile-menu-btn').offsetWidth) issues.push('mobile menu missing');
		} else if (!document.querySelector('#topmenu a')) issues.push('Bootstrap menu missing');
		if (!document.querySelector('header .brand')?.offsetWidth) issues.push('router name missing');
		const current = document.querySelectorAll('.lc-rail [aria-current="page"]');
		if (current.length !== 1 || !current[0].offsetWidth) issues.push('ambiguous current page');
		if (location.search === '?panel=stats' && !current[0]?.classList.contains('lc-nav-stats'))
			issues.push('statistics link does not highlight Statistics');
		if (document.querySelector('.lc-ov-node')) {
			if (document.querySelectorAll('.lc-ov-node.active').length !== 1) issues.push('ambiguous server selection');
			if (!document.querySelector('.lc-selected .lc-node-label')?.offsetWidth) issues.push('selected server label missing');
			if (!document.querySelector('.lc-selected .lc-ov-ping')?.offsetWidth) issues.push('selected server delay missing');
		}
		const seen = new Set();
		for (const item of document.querySelectorAll('#view :is(h1,h2,h3,h4,legend,.lc-fold)')) {
			if (!item.offsetWidth) continue;
			const title = (item.querySelector('.lc-page-name') || item).innerText.trim().replace(/\s+/g, ' ');
			if (seen.has(title)) issues.push('repeated heading ' + title);
			seen.add(title);
		}
		if (!seen.size) issues.push('missing page heading');

		// Scroll only containers a user can actually scroll. scrollIntoView() can
		// also reveal buttons clipped by overflow:hidden and hide that regression.
		if (/\/(?:node|routing|dns|devices\/access|system\/server)$/.test(location.pathname)) {
			const apply = document.querySelectorAll('.cbi-page-actions .cbi-button-apply');
			if (apply.length !== 1) issues.push('expected one Save & Apply');
			else {
				const button = apply[0], scroll = new Map();
				for (let box = button.parentElement; box; box = box.parentElement) {
					if (box !== document.scrollingElement && !/^(auto|scroll)$/.test(getComputedStyle(box).overflowY)) continue;
					scroll.set(box, box.scrollTop);
					box.scrollTo({ top: box.scrollHeight, behavior: 'instant' });
				}
				const rect = button.getBoundingClientRect();
				const hit = document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2);
				if (!rect.width || !rect.height || rect.bottom > innerHeight + 1 || rect.top < -1 || !button.contains(hit))
					issues.push('Save & Apply is hidden or covered at the end of the form ' +
						JSON.stringify({ top: rect.top, bottom: rect.bottom, hit: hit?.className,
							scroll: [...scroll.keys()].map(box => [box.id || box.tagName, box.scrollTop, box.scrollHeight, box.clientHeight]) }));
				for (const [box, top] of scroll) box.scrollTo({ top, behavior: 'instant' });
			}
		}

		const text = document.querySelector('#view').innerText;
		if (!text.trim()) issues.push('empty page');
		for (const el of document.querySelectorAll('#view button[hidden],#view a[hidden]'))
			if (el.offsetWidth) issues.push('hidden action still displayed ' + el.className);
		if (/\[object (?:HTML\w+|Object)\]/.test(text)) issues.push('LuCI rendered an object instead of its contents');
		return issues;
	});
	if (process.env.LIMCORE_UI_SHOTS === '1') {
		const directory = path.join(lab, 'regression');
		fs.mkdirSync(directory, { recursive: true });
		await page.screenshot({ path: path.join(directory, key.replace(/[^\w-]/g, '-') + '.png') });
	}
	return problems.length ? [key + ' — ' + problems.join(', ')] : [];
}

check('LuCI shell and all LimCore views fit the viewport', async ({ visit, page }) => {
	const failures = [];
	for (const [index, screen] of screens.entries()) {
		await visit(screen);
		// Avoid resetting the responsive sidebar to desktop at every navigation.
		const steps = index % 2 ? [...sizes].reverse() : sizes;
		for (const [width, height] of steps) {
			await page.setViewportSize({ width, height });
			failures.push(...await auditLayout(page, width + '-' + (screen || 'home')));
		}
	}
	assert.equal(failures.length, 0, failures.join('\n'));
});

for (const bootstrap of [false, true]) {
	const theme = bootstrap ? 'Bootstrap-FriendlyWrt' : 'LimCore';
	check(theme + ' with six subscriptions, 101 provider nodes and 27 manual nodes', async ({ visit, page, state }) => {
		state.service.running = true;
		const rpc = state.rpc;
		state.rpc = request => {
			const reply = rpc(request);
			if (request.params?.[2] === 'overview_info')
				Object.assign(reply.result[1].last, { n0: null, n6: 65535 });
			return reply;
		};
		state.config.config.show_advanced_rules = '1';
		state.config.rule = { '.type': 'proxy_ru_rule', '.name': 'rule', '.index': 140,
			enabled: '1', source: 'russia-inside', node: 'main-out' };
		await visit('overview');
		assert.deepEqual(await page.locator('.lc-rail a').evaluateAll(a => a.map(i => i.title)),
			['Обзор', 'Маршрутизация', 'DNS', 'Устройства', 'Статистика', 'Настройки', 'О программе']);
		await page.locator('.lc-in-use:visible').waitFor();
		const group = page.locator('.lc-group:has(.lc-in-use:visible)');
		assert.match(await group.locator('.lc-group-title').innerText(), /❌ VPN.*Используется/s);
		assert.equal(await page.locator('.lc-list .lc-ov-node').count(), 128);
		assert.equal(await group.locator('.lc-ov-ping.bad').filter({ hasText: 'Нет ответа' }).count(), 2);
		await page.locator('.lc-ov-hero .lc-ov-meters:visible .lc-meter-total').first().filter({ hasText: /[0-9]/ }).waitFor();
		assert.equal(await page.locator('.lc-ov-main').getByRole('button', { name: /^Лучший узел/ }).count(), 1);
		assert.equal(await page.locator('.lc-group-actions [aria-label="Обновить подписку"]').count(), 6);
		assert.equal(await page.locator('.lc-group-actions [aria-label="Настроить подписки"]').count(), 6);
		assert.equal(await page.locator('.lc-list .lc-ov-node:visible').count(), 17);
		await page.locator('.lc-group-tabs button').first().click();
		assert(await group.getByRole('button', { name: 'Проверить пинг в группе' }).isVisible());
		await page.locator('.lc-server-links').getByRole('button', { name: 'Лучший узел' }).click();
		const picker = page.locator('#modal_overlay .lc-pool-list');
		assert.equal(await picker.locator('.lc-ov-pick input').count(), 128);
		assert.equal(await picker.locator('input:checked').count(), 0);
		await picker.locator('.lc-ov-poolgrp').filter({ hasText: '❌ VPN' }).locator('.lc-pool-toggle').click();
		assert.equal(await picker.locator('input:checked').count(), 17);
		await page.locator('#modal_overlay .right .btn').first().click();
		const failures = [];
		for (const screen of ['overview', 'node?tab=node&focus=folders', 'node?tab=subscription', 'routing?tab=ru_rules']) {
			if (screen !== 'overview') await visit(screen);
			if (screen.includes('folders')) {
				assert.equal(await page.locator('.lc-node-table tr[data-sid]').count(), 27);
				await page.locator('.lc-folder:focus').waitFor();
			} else if (screen.includes('subscription')) {
				assert.equal(await page.locator('[data-name=subscription_url] .item').count(), 6);
				assert.equal(await page.locator('[data-name^=_hwid_] .cbi-value-description').count(), 1);
			} else if (screen.includes('routing')) {
				await page.locator('.lc-rules:visible .cbi-button-edit[aria-label]').first().waitFor();
			}
			for (const [width, height] of [[1920,940], [1440,900], [1024,768], [844,390], [390,844], [320,640]]) {
				await page.setViewportSize({ width, height });
				failures.push(...await auditLayout(page, theme + '-' + width + '-' + screen));
			}
		}
		assert.deepEqual(failures, []);
		assert(!state.calls.some(c => c.method === 'set' || c.method === 'init'));
	}, { bootstrap, friendlyWrt: bootstrap, subscriptions: true, reducedMotion: 'reduce' });
}

for (const bootstrap of [false, true]) {
	check('used sources are locked in the grid and rule dialogs, bootstrap=' + bootstrap, async ({ visit, page, state }) => {
		for (const [index, source] of ['ai.chatgpt', 'ai.claude', 'github'].entries()) {
			const name = 'rule' + index;
			state.config[name] = { '.type': 'proxy_ru_rule', '.name': name, '.index': 140 + index,
				'.anonymous': true, enabled: index === 1 ? '0' : '1', source, node: 'main-out' };
		}
		await visit('routing?tab=ru_rules');
		const grid = page.locator('.lc-rules:visible');
		const fields = grid.locator('[data-name=source] .lc-sources');
		const first = fields.first();
		const select = first.locator('select');
		const option = (field, key) => field.locator('option[value="' + key + '"]');
		assert.equal(await option(first, 'ai.chatgpt').isDisabled(), false);
		assert(await option(first, 'ai.claude').isDisabled());
		assert.match(await option(first, 'github').getAttribute('label'), /№3$/);
		if (!bootstrap) {
			await first.locator('.outline-select-trigger').click();
			const search = first.locator('input[type=search]');
			await search.fill('claude');
			const used = first.locator('.outline-select-option[data-value="ai.claude"]');
			assert.equal(await used.getAttribute('aria-disabled'), 'true');
			assert.match(await used.getAttribute('data-used'), /№2$/);
			await used.click({ force: true });
			assert.equal(await select.inputValue(), 'ai.chatgpt');
			await search.press('Enter');
			assert.equal(await select.inputValue(), 'ai.chatgpt');
			await search.press('Escape');
			await first.locator('.outline-select').press('ArrowDown');
			assert.equal(await select.inputValue(), 'ai.grok');
		} else {
			await select.selectOption('ai.grok');
		}
		assert.equal(await option(fields.nth(1), 'ai.chatgpt').isDisabled(), false);
		assert(await option(fields.nth(1), 'ai.grok').isDisabled());
		const dialog = page.locator('#modal_overlay .lc-sources');
		await grid.locator('.cbi-button-edit').nth(1).click();
		await dialog.waitFor();
		assert.equal(await option(dialog, 'ai.claude').isDisabled(), false);
		assert(await option(dialog, 'ai.grok').isDisabled());
		assert.equal(await option(dialog, 'ai.chatgpt').isDisabled(), false);
		await page.locator('#modal_overlay .btn').filter({ hasText: 'Отмена' }).click();
		await dialog.waitFor({ state: 'hidden' });
		await grid.locator('.cbi-button-add').first().click();
		await dialog.waitFor();
		assert.deepEqual(await dialog.locator('option:disabled').evaluateAll(list => list.map(el => el.value).sort()),
			['ai.claude', 'ai.grok', 'github']);
		assert.equal(await dialog.locator('select').inputValue(), '');
		if (bootstrap) {
			await dialog.locator('select').selectOption('ai.chatgpt');
		} else {
			await dialog.locator('.outline-select-trigger').click();
			await dialog.locator('.outline-select-option[data-value="ai.chatgpt"]').click();
		}
		await page.locator('#modal_overlay .btn').filter({ hasText: 'Сохранить' }).click();
		await dialog.waitFor({ state: 'hidden' });
		await fields.nth(3).waitFor();
		assert.equal(await select.inputValue(), 'ai.grok');
		assert(await option(first, 'ai.chatgpt').isDisabled());
		assert(await option(fields.last(), 'ai.grok').isDisabled());
	}, { bootstrap, reducedMotion: 'reduce' });

	check('deleting Claude survives the staged reload and apply, bootstrap=' + bootstrap, async ({ visit, page, state }) => {
		for (const [index, source] of ['ai.chatgpt', 'ai.claude'].entries()) {
			const name = 'rule' + index;
			state.config[name] = { '.type': 'proxy_ru_rule', '.name': name, '.index': 140 + index,
				'.anonymous': true, enabled: '1', source, node: 'main-out', urltest_nodes: ['n0', 'n1'] };
		}
		// rpcd stores staged edits separately. The paginated base still has both rows until Apply.
		const rpc = state.rpc;
		let removed = false;
		state.rpc = request => {
			const reply = rpc(request);
			const [, object, method, args] = request.params || [];
			if (object !== 'uci') return reply;
			if (method === 'delete' && args.section === 'rule1' && !args.options) removed = true;
			if (method === 'changes') {
				const ops = removed ? [['remove', 'rule1']] : [];
				reply.result[1] = { changes: args?.config ? ops : removed ? { limcore: ops } : {} };
			}
			return reply;
		};
		const applyPath = '/cgi-bin/luci/admin/uci/apply_rollback';
		await page.route('**' + applyPath + '*', async route => {
			if (removed) delete state.config.rule1;
			removed = false;
			await route.fulfill({ json: { token: 'test-apply' } });
		});
		await page.route('**/admin/uci/confirm*', route => route.fulfill({ status: 200, body: '' }));
		const rows = page.locator('.lc-rules:visible [data-name=source] select');
		await visit('routing?tab=ru_rules');
		const claude = rows.first().locator('option[value="ai.claude"]');
		assert(await claude.isDisabled());
		await page.locator('.lc-rules:visible .cbi-button-remove').last().click();
		await rows.nth(1).waitFor({ state: 'detached' });
		assert.equal(await claude.isDisabled(), false);
		assert(removed);
		assert.equal(state.config.rule1.source, 'ai.claude');
		assert.equal(await rows.first().inputValue(), 'ai.chatgpt');
		await visit('routing?tab=ru_rules');
		assert.equal(await rows.count(), 1);
		assert.equal(await claude.isDisabled(), false);
		await Promise.all([
			page.waitForEvent('framenavigated', frame => frame === page.mainFrame()),
			page.waitForResponse(r => new URL(r.url()).pathname === applyPath && r.request().method() === 'POST'),
			page.locator('.cbi-page-actions .cbi-button-apply:visible').first().click()
		]);
		await rows.first().waitFor({ state: 'attached' });
		assert.equal(await rows.count(), 1);
		assert.equal(await rows.first().inputValue(), 'ai.chatgpt');
		assert.equal(state.config.rule1, undefined);
		assert.equal(state.calls.filter(c => c.method === 'delete' && c.args.section === 'rule1').length, 1);
	}, { bootstrap, reducedMotion: 'reduce' });
}

for (const bootstrap of [false, true]) for (const channel of ['release', 'dev']) {
	check('AI services are independent and searchable on ' + channel + ', bootstrap=' + bootstrap, async ({ visit, state, page }) => {
		state.config.config.update_channel = channel;
		for (const [index, source] of ['ai', 'ai.claude', 'google_ai', 'ai.gemini'].entries()) {
			const name = 'rule' + index;
			state.config[name] = { '.type': 'proxy_ru_rule', '.name': name, '.index': 140 + index,
				enabled: '1', source, node: 'main-out' };
		}
		await visit('routing?tab=ru_rules');
		const rows = page.locator('.lc-rules:visible [data-name=source] select');
		await rows.first().waitFor({ state: 'attached' });
		assert.deepEqual(await rows.evaluateAll(rr => rr.map(r => r.value)), ['ai', 'ai.claude', 'google_ai', 'ai.gemini']);
		const source = rows.nth(1);
		assert.equal(await source.locator('option[value=ai], option[value=google_ai]').count(), 0);
		const keys = await source.locator('option[value^="ai."]').evaluateAll(oo => oo.map(o => o.value.slice(3)));
		const services = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../../../tools/routing/dev/ai.json')));
		assert.deepEqual(keys.sort(), ['all', ...Object.keys(services)].sort());
		assert.equal(await source.locator('optgroup').count(), 11);
		await page.setViewportSize({ width: 360, height: 760 });
		assert.deepEqual(await auditLayout(page, 'ai-' + bootstrap), []);
		if (bootstrap) {
			await source.selectOption('ai.chatgpt');
		} else {
			const field = page.locator('.lc-rules:visible [data-name=source] .lc-sources').nth(1);
			await field.locator('.outline-select-trigger').click();
			const filter = field.locator('input[type=search]');
			await filter.fill('google');
			assert(await field.locator('.outline-select-option[data-value="ai.notebooklm"]').isVisible());
			await filter.fill('unmatched service');
			assert(await field.locator('.lc-source-empty').isVisible());
			await filter.fill('ChAtGpT');
			assert.equal(await field.locator('.outline-select-option:visible').count(), 1);
			await field.locator('.outline-select-option:visible').click();
		}
		assert.equal(await source.inputValue(), 'ai.chatgpt');
		assert.equal(await rows.nth(3).inputValue(), 'ai.gemini');
		await Promise.all([
			page.waitForResponse(r => new URL(r.url()).pathname === '/ubus' && state.config.rule1.source === 'ai.chatgpt'),
			page.locator('.cbi-page-actions .cbi-button-save').click()
		]);
		assert.equal(state.config.rule0.source, 'ai');
		assert.equal(state.config.rule2.source, 'google_ai');
		assert.equal(state.config.rule3.source, 'ai.gemini');
	}, { bootstrap, reducedMotion: 'reduce' });
}

check('scrolling services keeps the search and its margins clear of clickable rows', async ({ visit, page, state }) => {
	state.config.rule0 = { '.type': 'proxy_ru_rule', '.name': 'rule0', '.index': 140,
		'.anonymous': true, enabled: '1', source: 'ai.chatgpt', node: 'main-out' };
	await visit('routing?tab=ru_rules');
	const field = page.locator('.lc-rules:visible [data-name=source] .lc-sources').first();
	await field.locator('.outline-select-trigger').click();
	const panel = field.locator('.outline-select-panel');
	const list = panel.locator('.lc-source-list');
	await list.waitFor();
	await settle(page);
	const search = panel.getByRole('searchbox');
	const header = await search.boundingBox();
	await list.evaluate(el => { el.scrollTop = 84; });
	assert(await list.evaluate(el => el.scrollTop > 0));
	assert.deepEqual(await search.boundingBox(), header);
	const box = await list.boundingBox();
	assert(box.y > header.y + header.height);
	const overlap = await panel.evaluate(el => {
		const { top, left, width } = el.getBoundingClientRect();
		const end = el.querySelector('.lc-source-list').getBoundingClientRect().top;
		for (let y = top + 1; y < end; y++)
			if (document.elementFromPoint(left + width / 2, y)?.closest('.outline-select-option,.lc-source-heading')) return true;
		return false;
	});
	assert(!overlap, 'The popup header must not select a service');
	await page.mouse.click(header.x + 20, header.y - 2);
	assert(await panel.isVisible());
	assert.equal(await field.locator('select').inputValue(), 'ai.chatgpt');
	await search.fill('ai');
	assert.equal(await list.evaluate(el => el.scrollTop), 0);
	await search.fill('claude');
	await search.press('Enter');
	assert.equal(await field.locator('select').inputValue(), 'ai.claude');
}, { reducedMotion: 'reduce' });

check('pending edits, additions and reordering use individual UCI reads', async ({ visit, page, state }) => {
	const rule = (name, source, index) => ({ '.type': 'proxy_ru_rule', '.name': name, '.index': index,
		'.anonymous': true, enabled: '1', source, node: 'main-out' });
	state.config.first = rule('first', 'ai.claude', 140);
	state.config.last = rule('last', 'ai.gemini', 141);
	const pending = { first: rule('first', 'ai.chatgpt'), extra: rule('extra', 'ai.grok') };
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		const [, object, method, args] = request.params || [];
		if (object === 'uci' && args?.config === 'limcore') {
			if (method === 'changes') reply.result[1] = { changes: [
				['set', 'first', 'source', 'ai.chatgpt'], ['add', 'extra', 'proxy_ru_rule'],
				['set', 'extra', 'source', 'ai.grok'], ['order', 'extra', 0],
				['set', 'last', 'enabled', '0'], ['remove', 'last']
			] };
			if (method === 'get') reply.result[1] = { values: pending[args.section] };
		}
		return reply;
	};
	await visit('routing?tab=ru_rules');
	const rows = page.locator('.lc-rules:visible [data-name=source] select');
	assert.deepEqual(await rows.evaluateAll(rr => rr.map(r => r.value)), ['ai.grok', 'ai.chatgpt']);
	assert.deepEqual(state.calls.filter(c => c.method === 'get' && c.args.config === 'limcore')
		.map(c => c.args.section).sort(), ['extra', 'first']);
	assert(!state.calls.some(c => c.method === 'set' || c.method === 'delete' || c.method === 'apply'));
});

check('default channel preserves dev choices and offers Microsoft Copilot in new rules', async ({ visit, page, state }) => {
	delete state.config.config.update_channel;
	const sources = ['google_ai', 'ai.all', 'ai.claude'];
	for (const [index, source] of sources.entries()) {
		const name = 'rule' + index;
		state.config[name] = { '.type': 'proxy_ru_rule', '.name': name, '.index': 140 + index,
			enabled: '1', source, node: 'main-out' };
	}
	await visit('routing?tab=ru_rules');
	const grid = page.locator('.lc-rules:visible');
	const rows = grid.locator('[data-name=source] select');
	await rows.first().waitFor({ state: 'attached' });
	assert.deepEqual(await rows.evaluateAll(rr => rr.map(r => r.value)), sources);
	assert(!state.calls.some(c => c.method === 'set'));
	await grid.locator('.cbi-button-add').first().click();
	const dialog = page.locator('#modal_overlay .lc-sources');
	assert(await dialog.locator('option[value="ai.all"]').isDisabled());
	assert.equal(await dialog.locator('option[value="ai.all"]').textContent(), 'Все ИИ-сервисы');
	await dialog.locator('select').selectOption('ai.microsoft_copilot');
	await page.locator('#modal_overlay .btn').filter({ hasText: 'Сохранить' }).click();
	await dialog.waitFor({ state: 'hidden' });
	await rows.nth(3).waitFor({ state: 'attached' });
	const expected = [...sources, 'ai.microsoft_copilot'];
	assert.deepEqual(await rows.evaluateAll(rr => rr.map(r => r.value)), expected);
	await Promise.all([
		page.waitForResponse(r => new URL(r.url()).pathname === '/ubus' &&
			Object.values(state.config).some(rule => rule.source === 'ai.microsoft_copilot')),
		page.locator('.cbi-page-actions .cbi-button-save').click()
	]);
	for (const channel of ['dev', 'release']) {
		state.config.config.update_channel = channel;
		await visit('routing?tab=ru_rules');
		await rows.nth(3).waitFor({ state: 'attached' });
		assert.deepEqual(await rows.evaluateAll(rr => rr.map(r => r.value)), expected);
	}
}, { bootstrap: true, reducedMotion: 'reduce' });

check('proxy shortcut offers supported modes and never applies pending changes', async ({ visit, state, page }) => {
	const rpc = state.rpc;
	let pending = true;
	state.rpc = request => {
		const reply = rpc(request);
		if (request.params?.[2] === 'overview_info') reply.result[1].lc_has_tun = false;
		if (pending && request.params?.[2] === 'changes' && !request.params?.[3]?.config)
			reply.result[1] = { changes: { network: [['set', 'lan', 'example', '1']] } };
		return reply;
	};
	await visit('');
	const mode = page.locator('.lc-mode-select:enabled');
	await mode.waitFor({ state: 'attached' });
	assert.deepEqual(await mode.locator('option').evaluateAll(list => list.map(o => o.value).sort()),
		['redirect', 'redirect_tproxy']);
	await mode.selectOption('redirect');
	assert.equal(await mode.inputValue(), 'redirect_tproxy');
	await page.locator('#lc-confirm button[autofocus]').click();
	assert(!state.calls.some(c => c.method === 'set'));
	await mode.selectOption('redirect');
	await page.locator('#lc-confirm .lc-accept').click();
	await page.getByText(/Сначала примените или отмените/).waitFor();
	assert(!state.calls.some(c => c.method === 'set'));
	pending = false;
	await page.route('**/admin/uci/**', route => route.fulfill({ status: 204 }));
	await Promise.all([
		page.waitForRequest('**/admin/uci/**'), mode.selectOption('redirect').then(() => page.locator('#lc-confirm .lc-accept').click())
	]);
	assert.deepEqual(state.calls.filter(c => c.method === 'set').map(c => c.args),
		[{ config: 'limcore', section: 'config', values: { proxy_mode: 'redirect' } }]);
});

check('context help leaves the toggle alone and respects explicit hint preferences', async ({ visit, page }) => {
	await visit('routing?tab=routing');
	const row = page.locator('[data-name=rules_wide_ips]');
	const help = row.locator('button.lc-info');
	const text = row.locator('.cbi-value-description');
	await help.waitFor();
	assert(await text.isHidden());
	await help.press('Enter');
	assert(await text.isVisible());
	assert.equal(await help.getAttribute('aria-expanded'), 'true');
	await help.click();
	assert(!await row.locator('input').isChecked());
	await row.locator('label.cbi-value-title').click();
	assert(await row.locator('input').isChecked());
	for (const value of ['show', 'hide']) {
		await page.evaluate(v => localStorage.setItem('lc-ui-hints', v), value);
		await visit('node?tab=subscription');
		await settle(page);
		assert.equal(await page.locator('[data-name=subscription_url] .cbi-value-description').isVisible(), value === 'show');
		assert(await page.locator('[data-name=allow_insecure] .cbi-value-description').isVisible());
		assert(await page.locator('[data-name=_update_subscriptions] .cbi-value-description').isVisible());
	}
});

// Read the actual keyboard order, independent of the language, flags and label text.
const serverIds = root => root.locator('.lc-list .lc-ov-node:visible .lc-ov-tools')
	.evaluateAll(tools => tools.map(el => el.id.slice('lc-tools-'.length)));

check('server sorting keeps subscriptions, search, manual order and active node intact', async ({ visit, page, state }) => {
	const { config } = state;
	config.n1.label = '🇨🇦 Север 10';
	config.n2.label = '🇺🇸 север 2';
	config.n2.type = 'trojan';
	config.n3.type = 'hysteria2';
	config.n6 = { ...config.n5, '.name': 'n6', '.index': config.n5['.index'] + 1, label: '🇿🇦 Африка' };
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		if (request.params?.[2] === 'overview_info')
			reply.result[1].last = { n0: 120, n1: 65535, n2: 20, n3: 20, n4: null, n5: 83, n6: 5 };
		return reply;
	};
	await visit();
	const sort = page.getByRole('combobox', { name: 'Сортировка серверов' });
	const original = ['n5', 'n6', 'n0', 'n1', 'n2', 'n3', 'n4'];
	const byPing = ['n6', 'n5', 'n2', 'n3', 'n0', 'n1', 'n4'];
	await page.locator('.lc-group-tabs button').first().click();
	await page.locator('.lc-ov-node.active .lc-ov-ping').filter({ hasText: '120' }).waitFor();
	assert.deepEqual(await serverIds(page), original);
	await sort.press('ArrowDown');
	assert.equal(await sort.inputValue(), 'ping');
	assert.deepEqual(await serverIds(page), byPing);
	const search = page.locator('.lc-search');
	await search.fill('север');
	assert.deepEqual(await serverIds(page), ['n2', 'n1']);
	await sort.selectOption('original');
	assert.deepEqual(await serverIds(page), ['n1', 'n2']);
	await sort.selectOption('name');
	assert.deepEqual(await serverIds(page), ['n2', 'n1']);
	await search.clear();
	assert.deepEqual(await serverIds(page), ['n6', 'n5', 'n3', 'n4', 'n2', 'n1', 'n0']);
	await sort.selectOption('protocol');
	assert.deepEqual(await serverIds(page), ['n5', 'n6', 'n3', 'n2', 'n0', 'n1', 'n4']);
	await sort.selectOption('ping');
	await visit();
	await page.locator('.lc-group-tabs button').first().click();
	await page.locator('.lc-ov-node.active .lc-ov-ping').filter({ hasText: '120' }).waitFor();
	assert.equal(await sort.inputValue(), 'ping');
	assert.deepEqual(await serverIds(page), byPing);
	assert.equal(await page.locator('.lc-ov-node.active #lc-tools-n0').count(), 1);
	await sort.selectOption('original');
	assert.deepEqual(await serverIds(page), original);
	assert(!state.calls.some(c => ['set', 'apply', 'clash_select_node', 'group_order_set', 'nodes_probe_start', 'speedtest_start'].includes(c.method)));
});

check('server sorting uses fresh measurements and leaves missing results last', async ({ visit, page, state }) => {
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		switch (request.params?.[2]) {
		case 'overview_info': reply.result[1].last = {}; break;
		case 'nodes_probe_status':
			reply.result[1] = { running: false, results: [
				{ section: 'n1', delay: 0 }, { section: 'n3', delay: 30 }, { section: 'n0', delay: null },
				{ section: 'n4', delay: 9 }
			] };
			break;
		case 'speedtest_start': reply.result[1] = { result: true }; break;
		case 'speedtest_status':
			reply.result[1] = { running: false, results: [
				{ section: 'n0', state: 'error', download: 9000000 },
				{ section: 'n1', state: 'done', download: 900000, upload: 6000000 },
				{ section: 'n2', state: 'done', download: 2500000, upload: 500000 },
				{ section: 'n3', state: 'done', download: 0 }
			] };
			break;
		}
		return reply;
	};
	await visit();
	const sort = page.locator('.lc-sort-select');
	const measure = page.locator('.lc-sort-check');
	await page.locator('.lc-group-tabs button').first().click();
	await sort.selectOption('ping');
	assert.equal(await measure.innerText(), 'Проверить пинг');
	assert(!state.calls.some(c => c.method === 'nodes_probe_start'));
	await measure.click();
	await page.locator('.lc-ov-node .lc-ov-ping').filter({ hasText: '30' }).waitFor();
	assert.equal(await page.locator('.lc-ov-node .lc-ov-ping.bad').count(), 2);
	assert.deepEqual(await serverIds(page), ['n5', 'n4', 'n3', 'n0', 'n1', 'n2']);
	assert(await measure.isHidden());
	await sort.selectOption('speed');
	assert.equal(await measure.innerText(), 'Проверить скорость');
	assert(!state.calls.some(c => c.method === 'speedtest_start'));
	await measure.click();
	await page.locator('.lc-ov-node .s.mid').waitFor();
	assert.deepEqual(await serverIds(page), ['n5', 'n2', 'n1', 'n3', 'n0', 'n4']);
	assert(await measure.isHidden());
	await sort.selectOption('ping');
	assert.deepEqual(await serverIds(page), ['n5', 'n4', 'n3', 'n0', 'n1', 'n2']);
	assert.deepEqual(await auditLayout(page, 'mobile-server-sort'), []);
}, { bootstrap: true, width: 320, height: 640 });

check('toolbar speed test includes collapsed groups and respects the server search', async ({ visit, page, state }) => {
	const rpc = state.rpc;
	let targets = [];
	state.rpc = request => {
		const reply = rpc(request);
		switch (request.params?.[2]) {
		case 'speedtest_start':
			targets = request.params[3].targets.split(' ');
			reply.result[1] = { result: true };
			break;
		case 'speedtest_status':
			reply.result[1] = { running: false, results: targets.map(section => ({
				section, state: 'done', download: 12500000, upload: 2500000
			})) };
			break;
		}
		return reply;
	};
	await visit();
	const speed = page.locator('.lc-toolbar').getByRole('button', { name: /проверить скорость/i });
	await page.locator('.lc-group-tabs button').first().click();
	const search = page.locator('.lc-search');
	const stop = page.locator('.lc-ov-btn.stop');
	await page.locator('.lc-group').filter({ hasText: 'Финляндия' }).locator('.lc-group-title').click();
	await speed.press('Enter');
	await stop.waitFor();
	assert.deepEqual(targets.slice().sort(), ['n0', 'n1', 'n2', 'n3', 'n4', 'n5']);
	assert(await speed.isDisabled());
	assert(await page.locator('.lc-server-actions').isHidden());
	await stop.waitFor({ state: 'hidden' });
	assert.equal(await page.locator('.lc-list .lc-ov-node .s.good').count(), 6);
	await search.fill('Германия');
	await speed.click();
	await stop.waitFor();
	assert.deepEqual(targets.slice().sort(), ['n1', 'n2']);
	await search.fill('no matches');
	await stop.waitFor({ state: 'hidden' });
	assert(await speed.isDisabled());
	await search.fill('Финляндия');
	assert(await speed.isEnabled());
	assert.match(await page.locator('.lc-list .lc-ov-node:visible .s').innerText(), /100.*20.*Мбит/);
	assert(!state.calls.some(c => ['set', 'apply', 'clash_select_node'].includes(c.method)));
	assert.deepEqual(await auditLayout(page, 'toolbar-speed'), []);
}, { width: 320, height: 640 });

for (const layout of ['classic', 'desktop']) {
	check('folder and subscription checks respect the current search in ' + layout, async ({ page, state, visit }) => {
		await page.addInitScript(value => localStorage.setItem('lc-ui-layout', value), layout);
		state.config.n5.folder = 'SWORKL_TEST';
		state.config.config.main_node = 'n5';
		const rpc = state.rpc;
		let targets = [];
		state.rpc = request => {
			const reply = rpc(request);
			if (request.params?.[2] === 'speedtest_start') {
				targets = request.params[3].targets.split(' ');
				reply.result[1] = { result:true };
			}
			if (request.params?.[2] === 'speedtest_status') reply.result[1] = {
				running:false, results:targets.map(section => ({ section, state:'done', download:12500000, upload:2500000 }))
			};
			return reply;
		};
		await visit('overview');
		const folder = page.locator('.lc-group').filter({ hasText:'SWORKL_TEST' });
		const subscription = page.locator('.lc-group').filter({ hasText:'Финляндия' });
		const toolbar = page.locator('.lc-toolbar');
		const pingAll = toolbar.getByRole('button', { name:/пинг всех/i });
		const speedAll = toolbar.getByRole('button', { name:/скорость всех/i });
		const measure = async (group, ping, expected) => {
			const button = group.getByRole('button', { name:ping ? /пинг в группе/i : /скорость в группе/i });
			await button.click();
			assert(await pingAll.isDisabled() && await speedAll.isDisabled());
			assert(await group.locator('.lc-group-actions button[aria-label$="в группе"]').evaluateAll(
				buttons => buttons.length === 2 && buttons.every(b => b.disabled)));
			await page.locator('.lc-toolbar .lc-ov-btn:enabled').first().waitFor();
			const method = ping ? 'nodes_probe_start' : 'speedtest_start';
			assert.deepEqual(state.calls.filter(c => c.method === method).at(-1).args.targets.split(' ').sort(), expected);
		};
		assert(await pingAll.isVisible() && await speedAll.isVisible());
		await measure(folder, true, ['n5']);
		await measure(folder, false, ['n5']);
		assert.match(await folder.locator('.lc-ov-ping').innerText(), /40/);
		assert.match(await folder.locator('.s.good').innerText(), /100/);
		if (layout === 'classic') await page.locator('.lc-group-tabs button').first().click();
		await subscription.locator('.lc-group-title').click();
		await measure(subscription, true, ['n0', 'n1', 'n2', 'n3', 'n4']);
		assert(await subscription.locator('.lc-list').isHidden());
		await page.locator('.lc-search').fill('Германия');
		await measure(subscription, false, ['n1', 'n2']);
		assert.equal(await subscription.locator('.s.good').count(), 2);
		assert(!state.calls.some(c => ['set', 'apply', 'clash_select_node'].includes(c.method)));
	}, { bootstrap:true });
}

check('server search, group disclosure, keyboard actions and a single-node ping', async ({ visit, page, state }) => {
	await page.addInitScript(() => localStorage.setItem('lc-ui-layout', 'desktop'));
	await visit('');
	await page.locator('.lc-nav-overview[aria-current=page]').waitFor();
	const menu = page.locator('.lc-nav-menu');
	await menu.click();
	assert.equal(await page.locator('.lc-panel a[href$="/admin/status/overview"]:visible').count(), 1);
	await menu.click();
	const search = page.locator('.lc-search');
	const rows = page.locator('.lc-list .lc-ov-node:visible');
	const group = page.locator('.lc-group').filter({ hasText: 'Финляндия' });
	const disclosure = group.locator('.lc-group-title');
	const groupTests = page.locator('.lc-group-head').getByRole('button', { name: /пинг в группе/i });
	assert.equal(await groupTests.count(), 2, 'One-server folders have the same actions as subscriptions');
	assert.equal(await rows.count(), 6);
	const own = page.locator('.lc-group').filter({ hasText: 'Швеция' });
	await search.fill(await own.locator('.lc-group-title .lc-node-label').innerText());
	assert.equal(await rows.count(), 1, 'Search must match the group name shown to users');
	const pingAll = page.locator('.lc-toolbar').getByRole('button', { name: /пинг всех/i, includeHidden: true });
	assert(await pingAll.isVisible() && await pingAll.isEnabled(), 'Ping is still available for one match');
	await search.clear();
	assert(await pingAll.isVisible());
	await disclosure.click();
	assert.equal(await rows.count(), 1);
	await search.fill('геРМАНИЯ');
	assert.equal(await rows.count(), 2);
	assert.equal(await groupTests.count(), 1, 'A matching group keeps its own latency action');
	await search.fill('does-not-exist');
	assert.equal(await rows.count(), 0);
	assert(await pingAll.isDisabled());
	await page.locator('.lc-empty button').click();
	assert(await search.evaluate(el => el.value === '' && document.activeElement === el));
	assert.equal(await rows.count(), 1, 'Clearing search must preserve collapsed groups');
	await disclosure.click();
	const tools = group.locator('.lc-ov-node').filter({ hasText: 'Германия №1' }).locator('.lc-ov-more');
	await tools.press('Enter');
	await group.locator('.lc-ov-tools:visible').waitFor();
	assert.equal(await tools.getAttribute('aria-expanded'), 'true');
	assert.equal(await page.locator('#view button button, #view [role=button] button').count(), 0, 'Nested buttons break keyboard activation');
	await tools.click();
	assert.equal(await tools.getAttribute('aria-expanded'), 'false');
	assert(!state.calls.some(c => c.object === 'uci' && c.method === 'set'));
	await page.locator('.lc-ping').click();
	await page.locator('.lc-ov-node.active .lc-ov-ping').filter({ hasText: '36' }).waitFor();
	await page.locator('.lc-selected .lc-ov-ping').filter({ hasText: '36' }).waitFor();
	assert.equal(state.calls.find(c => c.method === 'nodes_probe_start').args.targets, 'n0');
	await group.locator('.lc-group-head a[href*="tab=subscription"]').click();
	await page.locator('[data-name=subscription_url]:visible').waitFor();
});

check('the only folder and toolbar both offer ping and speed for one server', async ({ visit, page, state }) => {
	for (let i = 0; i < 5; i++) delete state.config['n' + i];
	state.config.subscription.subscription_url = [];
	state.config.config.main_node = 'n5';
	await visit('overview');
	assert.equal(await page.locator('.lc-ov-node').count(), 1);
	assert.equal(await page.locator('.lc-group-actions button:enabled').count(), 2);
	assert.equal(await page.locator('.lc-toolbar .lc-ov-btn:enabled').count(), 2);
	await page.locator('.lc-toolbar').getByRole('button', { name:/пинг всех/i }).click();
	await page.locator('.lc-ov-node .lc-ov-ping.good').filter({ hasText:'40' }).waitFor();
	assert.equal(state.calls.find(c => c.method === 'nodes_probe_start').args.targets, 'n5');
}, { bootstrap:true, width:320, height:640 });

for (const dark of [false,true]) {
	check('green latency badges use white text on a solid green background, dark=' + dark, async ({ visit, page, state }) => {
		const rpc = state.rpc;
		state.rpc = q => {
			const reply = rpc(q);
			if (q.params?.[2] === 'overview_info') reply.result[1].last = { n0:52, n1:96, n2:100, n3:null };
			return reply;
		};
		await visit('overview');
		await page.locator('.lc-selected .lc-ov-ping.good').waitFor();
		const colors = await page.locator('.lc-ov-ping.good').evaluateAll(badges =>
			badges.map(el => [getComputedStyle(el).color, getComputedStyle(el).backgroundColor]));
		assert.equal(colors.length, 3);
		for (const [ink, fill] of colors) {
			assert.equal(ink, 'rgb(255, 255, 255)');
			assert.match(fill, /^rgb\(/);
			const [r,g,b] = fill.match(/\d+/g).map(Number);
			assert(g > r && g > b);
		}
		assert.equal(await page.locator('.lc-ov-ping.mid').count(), 1);
		assert.equal(await page.locator('.lc-ov-ping.bad').count(), 1);
	}, { dark, bootstrap:true });
}

check('choosing a server in the active pool does not restart LimCore', async ({ visit, page, state }) => {
	state.service.running = true;
	Object.assign(state.config.config, { main_node: 'urltest', main_urltest_nodes: ['n0', 'n1'] });
	await visit('overview');
	await page.locator('.lc-ov-node.active').filter({ hasText: 'Финляндия' }).waitFor();
	const target = page.locator('.lc-ov-node').filter({ hasText: 'Германия №1' });
	const original = page.locator('.lc-ov-node').filter({ hasText: 'Финляндия' });
	const inlinePing = row => row.locator('.lc-ov-tools button').filter({ hasText: 'Пинг' });
	await original.locator('.lc-ov-more').click();
	await target.locator('.lc-ov-more').click();
	assert(await inlinePing(original).isHidden());
	assert(await inlinePing(target).isVisible());
	await target.locator('.lc-ov-select').press('Enter');
	await page.locator('.lc-ov-node.active').filter({ hasText: 'Германия №1' }).waitFor();
	assert.equal(await target.locator('.lc-ov-select').getAttribute('aria-pressed'), 'true');
	assert(await inlinePing(original).isVisible());
	assert(await inlinePing(target).isHidden());
	assert(await page.locator('.lc-ping').isEnabled());
	await page.locator('.lc-selected .lc-node-label').filter({ hasText: 'Германия №1' }).waitFor();
	assert.deepEqual(state.calls.filter(c => c.method === 'clash_select_node').map(c => c.args.name), ['cfg-n1-out']);
	assert(!state.calls.some(c => c.method === 'init' || c.method === 'set'));
});

check('router service actions in the isolated mock', async ({ visit, page, state }) => {
	await visit('overview');
	await page.locator('.lc-ov-power[aria-pressed=false]').click();
	await page.locator('.lc-ov-power[aria-pressed=true]:enabled').waitFor();
	assert.equal(state.service.running, true);
	assert.deepEqual(state.calls.filter(c => c.method === 'init').map(c => c.args.action), ['enable', 'start']);
	await page.locator('.lc-selected .lc-node-label').filter({ hasText: 'Финляндия' }).waitFor();
});

check('after stop, an empty uhttpd service list allows server selection and restart', async ({ visit, page, state }) => {
	state.service.enabled = state.service.running = true;
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		const [, object, method] = request.params || [];
		if (object === 'service' && method === 'list' && !state.service.running)
			reply.result = [0]; // uhttpd omits the empty object returned by procd.
		return reply;
	};
	const on = page.locator('.lc-ov-power[aria-pressed=true]:enabled');
	const off = page.locator('.lc-ov-power[aria-pressed=false]:enabled');
	await visit('overview');
	await on.click();
	await page.locator('#lc-confirm').waitFor();
	await page.keyboard.press('Escape');
	await page.locator('#lc-confirm').waitFor({ state:'detached' });
	assert(!state.calls.some(c => c.method === 'init'));
	await on.click();
	await page.locator('#lc-confirm .lc-accept').click();
	await off.waitFor();
	assert.equal(await page.locator('.lc-ov-title').innerText(), 'Не подключено');
	assert.equal(await page.locator('.lc-ov-node .lc-ov-select:enabled').count(), 6);

	await page.route('**/admin/uci/**', route => route.fulfill({ status: 204 }));
	await Promise.all([
		page.waitForRequest('**/admin/uci/**'),
		page.locator('.lc-ov-select').filter({ hasText: 'Германия №1' }).click()
	]);
	assert.equal(state.config.config.main_node, 'n1');
	assert.equal(state.service.running, false);
	await off.click();
	await on.waitFor();
	await page.locator('.lc-selected .lc-node-label').filter({ hasText: 'Германия №1' }).waitFor();
	assert.deepEqual(state.calls.filter(c => c.method === 'init').map(c => c.args.action),
		['disable', 'stop', 'enable', 'start']);
});

check('settings remain reachable from the navigation and browser-local choices persist', async ({ page, visit, ready }) => {
	await visit('');
	await page.locator('.lc-nav-settings').click();
	await ready();
	for (const value of ['compact', 'hide']) {
		await settle(page); // The theme replaces native selects after rendering.
		const choice = page.locator('#view label').filter({ has: page.locator('option[value=' + value + ']') });
		if (await choice.locator('select').isVisible()) await choice.locator('select').selectOption(value);
		else {
			await choice.locator('.outline-select-trigger').click();
			await page.locator('.outline-select-option[data-value=' + value + ']:visible').click();
		}
	}
	await page.locator('body[data-lc-density=compact][data-lc-hints=hide]').waitFor();
	const links = await page.locator('.lc-pref-grid a, .lc-rail a').evaluateAll(nodes => nodes.map(node => node.href));
	assert.equal(links.length, new Set(links).size, 'Repeated destinations in the same navigation');
	await page.locator('button[data-lc-accent=blue]').click();
	await settle(page);
	await page.reload();
	await ready();
	assert.equal(await page.locator('body').getAttribute('data-lc-density'), 'compact');
	assert.equal(await page.locator('body').getAttribute('data-lc-accent'), 'blue');
	assert.equal(await page.locator('body').getAttribute('data-lc-hints'), 'hide');
	await settle(page);
	await visit('settings?screen=colors');
	await page.locator('.lc-swatch[data-lc-accent=blue][aria-pressed=true]').waitFor();
	await page.locator('.lc-page-heading a[href$="/settings"]').click();
	await ready();
	await settle(page);
	await page.locator('.lc-nav-dns').click();
	await page.locator('[data-name=dns_through_vpn]:visible').waitFor();
	assert.equal(await page.locator('#view .cbi-value-description:visible').count(), 0);
	await settle(page);
	await page.locator('.lc-nav-overview').click();
	await page.locator('.lc-ov-power').waitFor();
	await settle(page);
	await page.locator('.lc-panel a[href$="/admin/status/overview"]').click();
	await page.waitForURL('**/admin/status/overview');
}, { locale: 'en', dark: false, width: 1280, height: 720 });

check('subscription depends(), folding and changing server tabs preserve input', async ({ visit, page }) => {
	await visit('node?tab=subscription');
	const auto = page.locator('[data-name=auto_update] .cbi-checkbox');
	const interval = page.locator('[data-name=auto_update_interval]');
	assert(!await interval.isVisible());
	await auto.locator('label').click();
	await interval.waitFor();
	const fold = page.locator('div[data-tab=subscription] .lc-fold:visible').first();
	await fold.click();
	assert(!await auto.isVisible());
	await fold.click();
	await interval.waitFor();
	assert.equal(await page.locator('li[data-tab=ping]:visible').count(), 0);
	await switchTab(page, 'node');
	assert(await page.locator('.lc-nav-overview[aria-current]').isVisible());
	await switchTab(page, 'subscription');
	assert(await auto.locator('input').isChecked());
	assert(await interval.isVisible());
});

check('subscription list saves only HTTP URLs from pasted provider links', async ({ visit, page, state }) => {
	await visit('node?tab=subscription');
	const list = page.locator('[data-name=subscription_url]');
	const input = list.locator('.add-item input');
	const add = list.locator('.cbi-button-add');
	const original = state.config.subscription.subscription_url[0];
	const url = 'https://provider.invalid/a+b?sig=%2F&x=1+2#My%20VPN';
	const other = 'http://[::1]:8080/sub?a=%26#Test';
	for (const bad of ['happ://crypt4/example', 'incy://connect', 'limcore://add/file:///tmp/demo',
		'ftp://provider.invalid/', 'incy://import/happ://add/' + url, 'happ://add/https:///missing-host',
		'incy://add/https://a/%zz', 'incy://import/' + encodeURIComponent(encodeURIComponent(url))]) {
		await input.fill(bad);
		await input.press('Enter');
		await add.click();
		assert.equal(await input.inputValue(), bad);
		assert.equal(await list.locator('.item').count(), 1);
	}
	await input.fill('HAPP://add/' + url);
	await add.click();
	await input.fill('incy://add/' + encodeURIComponent(url));
	await input.press('Enter');
	await input.fill('limcore://add/' + other);
	await add.click();
	await input.fill('https://plain.invalid/sub');
	await add.click();
	await input.fill('incy://import/' + encodeURIComponent(url + '2'));
	await Promise.all([
		page.waitForResponse(r => new URL(r.url()).pathname === '/ubus' && state.config.subscription.subscription_url.length > 1),
		page.locator('.cbi-page-actions .cbi-button-save').click()
	]);
	assert.deepEqual(state.config.subscription.subscription_url, [original, url, other, 'https://plain.invalid/sub', url + '2']);
});

check('ping settings keep native keyboard selection and the inactive fields', async ({ visit, page, state }) => {
	state.config.config.ping_url = 'https://test.invalid/ping';
	await visit('settings');
	await page.locator('a[href*="tab=ping"]').click();
	await page.locator('[data-name=ping_mode] select').waitFor({ state: 'attached' });
	assert.deepEqual(await page.locator('[data-name=ping_mode] select option').evaluateAll(options =>
		options.map(o => [o.value, o.text.trim()])), [['default', 'Новая сессия'], ['double', 'Два соединения'], ['keepalive', 'Одно соединение']]);
	await page.locator('[data-name=ping_type] .cbi-radio label').filter({ hasText: 'TCP' }).click();
	assert(await page.locator('[data-name=ping_type] input[value=tcp]').isChecked());
	assert(!await page.locator('[data-name=ping_url]').isVisible());
	await page.keyboard.press('ArrowDown');
	assert(await page.locator('[data-name=ping_type] input[value=icmp]').isChecked());
	assert(await page.locator('.lc-nav-settings[aria-current]').isVisible());
	await Promise.all([
		page.waitForResponse(r => new URL(r.url()).pathname === '/ubus' && state.config.config.ping_type === 'icmp'),
		page.locator('.cbi-page-actions .cbi-button-save').click()
	]);
	assert.equal(state.config.config.ping_url, 'https://test.invalid/ping');
});

check('custom DNS rules open on the first click even with hidden nested tabs', async ({ visit, page, state }) => {
	state.config.config.routing_mode = 'custom';
	await visit('dns?tab=dns');
	assert(await page.locator('div[data-tab=dns][data-tab-active=true]').isVisible());
	await switchTab(page, 'dns_rule');
	await page.locator('div[data-tab=dns_rule] .cbi-button-add').waitFor();
	assert.deepEqual(await auditLayout(page, '390-custom-dns-rules'), []);
	await switchTab(page, 'dns_server');
	await switchTab(page, 'dns');
}, { width: 390, height: 844 });

check('collapsed routing rows stay in LuCI save payload', async ({ visit, page, state }) => {
	await visit('routing?tab=routing');
	const torrents = page.locator('[data-name=no_proxy_torrents]');
	assert(await torrents.locator('input').isChecked());
	await torrents.locator('label.cbi-value-title').click();
	assert(!await torrents.locator('input').isChecked(), 'Clicking the field title must toggle the checkbox');
	await switchTab(page, 'lists');
	await switchTab(page, 'routing');
	assert(!await torrents.locator('input').isChecked());
	await page.locator('div[data-tab=routing] .lc-fold:visible').first().click();
	assert(!await torrents.isVisible());
	await Promise.all([
		page.waitForResponse(r => new URL(r.url()).pathname === '/ubus' && state.config.config.no_proxy_torrents === '0'),
		page.locator('.cbi-page-actions .cbi-button-save').click()
	]);
	assert(state.calls.some(c => c.method === 'set' && c.args.values?.no_proxy_torrents === '0'));
}, { reducedMotion: 'reduce' });

check('English light theme, empty router and subscription shortcut', async ({ visit, page }) => {
	await visit('overview');
	assert.equal(await page.locator('.lc-ov-node:visible').count(), 0);
	await page.locator('#mobile-menu-btn').click();
	await page.locator('.mobile-menu-open .sidebar-link[href$="/vpn/limcore"]').waitFor();
	await page.keyboard.press('Escape');
	assert.equal(await page.locator('#mobile-menu-btn').getAttribute('aria-expanded'), 'false');
	await page.locator('.lc-empty a[href*="tab=subscription"]').click();
	await page.locator('[data-name=subscription_url]:visible').waitFor();
	assert.deepEqual(await auditLayout(page, '844-en-empty-subscription'), []);
}, { empty: true, dark: false, locale: 'en', width: 844, height: 390 });

check('node creation supports Escape and the subscription shortcut focuses its URL field', async ({ visit, page }) => {
	await visit('node?tab=node');
	const toggle = page.locator('[aria-controls=lc-node-create]');
	await toggle.click();
	const id = page.locator('#lc-node-id');
	assert(await id.evaluate(el => document.activeElement === el));
	await id.fill('demo_node');
	await id.press('Escape');
	assert(!await id.isVisible());
	assert(await toggle.evaluate(el => document.activeElement === el));
	const add = page.locator('.lc-add-config button').filter({ hasText: 'подписку' });
	await add.focus();
	const offset = await page.evaluate(() => window.scrollY);
	await page.keyboard.press('Enter');
	await page.locator('[data-name=subscription_url] .add-item input:focus').waitFor();
	assert.equal(await page.evaluate(() => window.scrollY), offset);
});

check('the desktop mode shortcut scrolls inside the panel without hiding the LuCI return link', async ({ visit, page }) => {
	await page.addInitScript(() => {
		localStorage.setItem('lc-ui-layout', 'desktop');
		localStorage.setItem('lc-ui-hints', 'show');
	});
	await visit('overview');
	await page.locator('.lc-mode').click();
	await page.locator('[data-name=proxy_mode].lc-highlight').waitFor();
	await settle(page);
	const hit = await page.evaluate(() => {
		const visible = el => {
			const box = el.getBoundingClientRect();
			return el.contains(document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2));
		};
		return {
			title: visible(document.querySelector('.lc-back-router')),
			mode: visible(document.querySelector('[data-name=proxy_mode]')),
			scrolled: document.getElementById('view').scrollTop > 0,
			pageOffset: window.scrollY
		};
	});
	assert.deepEqual(hit, { title: true, mode: true, scrolled: true, pageOffset: 0 });
});

check('device dialog filters nodes and Cancel leaves the route unchanged', async ({ visit, page, state }) => {
	await visit('devices/control');
	const button = page.locator('.lc-dev-row [data-action=handleVpnNode]').first();
	await button.click();
	const dialog = page.locator('.lc-dev-dialog');
	await dialog.locator('.lc-dev-mode').filter({ has: page.locator('input[value=node]') }).click();
	await dialog.locator('input[type=search]').fill('Финляндия');
	const result = dialog.locator('.lc-dev-node:visible');
	assert.equal(await result.count(), 1);
	assert(await dialog.locator('button.cbi-button-action').isDisabled());
	await result.click();
	assert(await dialog.locator('button.cbi-button-action').isEnabled());
	assert.deepEqual(await auditLayout(page, '390-device-dialog'), []);
	await dialog.locator('button.cbi-button-neutral').click();
	await dialog.waitFor({ state: 'hidden' });
	assert(!state.calls.some(c => c.method === 'set_device_node'));
}, { width: 390, height: 844 });

check('device VPN cards and actions remain reachable with a long server list', async ({ visit, page, state }) => {
	const rpc = state.rpc;
	state.rpc = q => {
		const reply = rpc(q);
		if (q.params?.[2] === 'set_device_node') reply.result[1] = { success:true, applied:true };
		return reply;
	};
	await visit('devices/control');
	await page.locator('[data-action=handleVpnNode]').first().click();
	const dialog = page.locator('.lc-dev-vpn');
	await dialog.waitFor();
	const cards = dialog.locator('.lc-dev-mode');
	assert.equal(await cards.locator('.lc-dev-help:visible').count(), 4);
	assert(await cards.evaluateAll(items => items.every(e => getComputedStyle(e).borderTopStyle === 'solid')));
	assert.equal(await dialog.locator('.lc-dev-mode:has(:checked)').count(), 1);
	await dialog.locator('input[value=node]').click();
	for (const [width,height] of [[1706,840],[844,390],[320,640]]) {
		await page.setViewportSize({ width, height });
		await settle(page);
		assert(await dialog.evaluate(el => {
			const body = el.querySelector('.lc-dev-body').getBoundingClientRect();
			const footer = el.querySelector('.right').getBoundingClientRect();
			return el.scrollWidth <= el.clientWidth + 1 && body.bottom <= footer.top &&
				footer.bottom <= innerHeight && el.getBoundingClientRect().top >= 0;
		}), 'Device picker overflows at ' + width);
	}
	await dialog.locator('input[type=search]').fill('Сервер №128');
	await dialog.locator('.lc-dev-node').click();
	await dialog.locator('.cbi-button-action').click();
	await dialog.waitFor({state:'hidden'});
	assert.deepEqual(state.calls.filter(c => c.method === 'set_device_node').map(c => c.args),
		[{ mac:'02:00:00:00:00:11', mode:'node', node:'n127' }]);
	await page.locator('[data-action=handleEdit]').first().click();
	await page.locator('.lc-dev-field').first().waitFor();
	assert.equal(await dialog.count(), 0);
}, { bootstrap:true, subscriptions:true, dark:false });

check('diagnostic report actions require a generated result', async ({ visit, page }) => {
	await visit('system/diagnostics');
	const area = page.locator('#diag-report-area');
	const section = page.locator('.diag-section').filter({ has: area });
	const actions = section.locator('.diag-preview button:visible:enabled');
	assert.equal(await actions.count(), 0);
	await section.locator('.cbi-button-action').click();
	await area.waitFor();
	assert.equal(await area.inputValue(), 'Synthetic diagnostics report');
	assert.equal(await actions.count(), 2);
});

check('the routing heading covers the top of the scroller with an expanded rail and a URLTest pool', async ({ visit, page, state }) => {
	Object.assign(state.config.config, {
		main_node: 'urltest', main_urltest_nodes: ['n0', 'n1', 'n2', 'n3', 'n4']
	});
	await page.addInitScript(() => {
		localStorage.setItem('lc-ui-layout', 'desktop');
		localStorage.setItem('lc-rail', '1');
	});
	await visit('routing?tab=routing');
	await page.locator('.lc-desktop.expanded [data-name=main_urltest_nodes] .item').first().waitFor();
	await settle(page);
	const positions = await page.evaluate(async () => {
		const view = document.getElementById('view');
		const heading = view.querySelector('h2.lc-page-heading');
		const result = [];
		for (const y of [0, 23, 64, 125, 230, 320, view.scrollHeight]) {
			view.scrollTop = y;
			await new Promise(requestAnimationFrame);
			const box = view.getBoundingClientRect();
			const top = box.top + view.clientTop;
			const covered = [.09, .33, .67, .91].every(x => [1, 5, 18, 38].every(offset =>
				heading.contains(document.elementFromPoint(box.left + box.width * x, top + offset))));
			result.push({ y: view.scrollTop, covered, gap: heading.getBoundingClientRect().top - top });
		}
		return result;
	});
	assert(positions.at(-1).y > 230, 'The URLTest form must scroll for this check');
	for (const pos of positions) {
		assert(Math.abs(pos.gap) <= 0.5, 'Gap above heading at ' + pos.y + 'px');
		assert(pos.covered, 'A row or tab covers the routing heading at ' + pos.y + 'px');
	}
}, { width: 1440, height: 768 });

check('automatic selection offers a single group action and Cancel leaves the pool untouched', async ({ visit, page, state }) => {
	await visit('');
	await page.locator('.lc-toolbar .lc-ov-mini').click();
	await page.locator('.lc-server-actions .lc-ov-select').click();
	const panel = page.locator('#modal_overlay .modal:has(.lc-pool-list)');
	const toggle = panel.locator('.lc-pool-toggle');
	assert.equal(await toggle.count(), 1, 'A one-node group does not need group actions');
	await toggle.click();
	assert.equal(await panel.locator('input:checked').count(), 5);
	await toggle.click();
	assert.equal(await panel.locator('input:checked').count(), 0);
	await panel.locator('.cbi-button-action').click();
	await panel.locator('.lc-pool-error').waitFor();
	await panel.locator('.lc-ov-pick').first().click();
	assert.equal(await panel.locator('.lc-pool-error').innerText(), '');
	await panel.locator('.right button').first().click();
	await panel.waitFor({ state: 'hidden' });
	assert(!state.calls.some(c => c.object === 'uci' && c.method === 'set'));
}, { width: 390, height: 844 });

check('failed and stopped measurements restore the controls and leave no unfinished results', async ({ visit, page, state }) => {
	const rpc = state.rpc;
	let stopped = false, finish = false;
	state.rpc = request => {
		const reply = rpc(request);
		switch (request.params?.[2]) {
		case 'nodes_probe_start':
			reply.result[1] = { result: false, error: 'Probe unavailable' };
			break;
		case 'speedtest_start':
			stopped = false;
			reply.result[1] = { result: true };
			break;
		case 'speedtest_status':
			reply.result[1] = { running: !stopped && !finish, results: [
				{ section: 'n0', state: finish ? 'done' : 'download', download: 12500000, upload: 2500000 }
			] };
			break;
		case 'speedtest_stop':
			stopped = true;
			reply.result[1] = { result: true };
			break;
		}
		return reply;
	};
	await visit('');
	const row = page.locator('.lc-ov-node.active');
	const ping = page.locator('.lc-ping');
	await row.locator('.lc-ov-ping').filter({ hasText: '35' }).waitFor();
	await ping.click();
	await page.locator('.lc-progress').filter({ hasText: 'Probe unavailable' }).waitFor();
	assert.match(await row.locator('.lc-ov-ping').innerText(), /35/);
	assert.match(await page.locator('.lc-selected .lc-ov-ping').innerText(), /35/);
	await row.locator('.lc-ov-more').click();
	const speed = row.locator('.lc-ov-tools button').last();
	const stop = page.locator('.lc-ov-btn.stop');
	await speed.click();
	await stop.waitFor();
	assert(await ping.isDisabled() && await speed.isDisabled());
	await row.locator('.s').filter({ hasText: '100' }).waitFor();
	await stop.click();
	await stop.waitFor({ state: 'hidden' });
	assert(stopped);
	assert.equal(await row.locator('.s').innerText(), '');
	assert(await ping.isEnabled() && await speed.isEnabled());
	finish = true;
	await speed.click();
	await row.locator('.s.good').waitFor();
	assert.match(await row.locator('.s').innerText(), /100.*20.*Мбит/);
	assert(!await stop.isVisible());
	assert(!state.calls.some(c => c.object === 'uci' && c.method === 'set'));
});

check('classic overview filters subscriptions and shows both versions automatically', async ({ visit, page, state }) => {
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		if (request.params?.[2] === 'speedtest_start') reply.result[1] = { result: true };
		if (request.params?.[2] === 'speedtest_status') reply.result[1] = { running: false, results: [] };
		if (request.params?.[2] === 'check_all_updates') reply.result[1].components.push({
			name: 'sing-box-extended (lite)', installed: '1.14.3-extended-2.7.6-lite', latest: '1.14.3-extended-2.7.6-lite'
		});
		return reply;
	};
	await visit('overview');
	const tabs = page.locator('.lc-group-tabs button');
	const rows = page.locator('.lc-list .lc-ov-node:visible');
	assert.equal(await tabs.count(), 3);
	await tabs.last().click();
	assert.equal(await rows.count(), 5);
	await page.locator('.lc-toolbar').getByRole('button', { name: /проверить скорость/i }).click();
	await page.locator('.lc-ov-btn.stop').waitFor();
	await page.locator('.lc-ov-btn.stop').waitFor({ state: 'hidden' });
	assert.deepEqual(state.calls.find(c => c.method === 'speedtest_start').args.targets.split(' ').sort(),
		['n0', 'n1', 'n2', 'n3', 'n4']);
	await page.locator('.lc-search').fill('Швеция');
	assert.equal(await rows.count(), 0);
	await tabs.first().click();
	assert.equal(await rows.count(), 1);
	assert.equal(state.calls.filter(c => c.method === 'check_all_updates').length, 1);
	assert.equal(await page.locator('.lc-check-updates').count(), 0);
	assert.deepEqual(await page.locator('.lc-overview-side .val.ok').allTextContents(), [
		'2.5.23 · последняя · бета', '2.7.6 · последняя'
	]);
	await page.locator('.lc-overview-side .lc-ov-h a').click();
	await page.locator('.lc-maintenance').waitFor();
	assert(await page.locator('.lc-nav-support[aria-current]').isVisible());
	assert(await page.locator('.lc-maintenance').getByRole('button', { name:'Проверить обновления', exact:true }).isVisible());
	await visit('settings');
	await page.locator('select:has(option[value=desktop])').selectOption('desktop', { force: true });
	await visit('overview');
	assert.equal(await page.locator('.lc-overview-side').count(), 0);
	assert(await page.locator('.lc-nav-menu').isVisible());
});

for (const bootstrap of [true, false]) {
	check('classic server list and proxy rules scroll with the document, bootstrap=' + bootstrap, async ({ page, visit, state }) => {
		for (let i = 0; i < 24; i++)
			state.config['r' + i] = { '.type': 'proxy_ru_rule', '.name': 'r' + i, '.index': 200 + i,
				enabled: '1', source: 'ai', node: 'main-out' };
		for (const route of ['overview', 'routing?tab=ru_rules']) {
			await visit(route);
			if (route === 'overview') await page.locator('.lc-group-tabs button').first().click();
			else await page.locator('.lc-rules:visible').first().waitFor();
			for (const [width, height] of [[1920,855], [844,390], [390,844], [320,640]]) {
				await page.setViewportSize({ width, height });
				await settle(page);
				assert(await page.locator('#view,.lc-ov-main,.lc-ov-grid,.lc-rules:visible').evaluateAll(items =>
					items.every(x => getComputedStyle(x).overflowY === 'visible' && x.scrollWidth <= x.clientWidth + 1)));
				assert(await page.evaluate(() => document.scrollingElement.scrollHeight > innerHeight));
			}
			await page.setViewportSize({ width:1920, height:855 });
			await settle(page);
			await page.evaluate(() => window.scrollTo(0, 0));
			const box = await page.locator('#view').boundingBox();
			await page.mouse.move(box.x + 160, box.y + 300);
			await page.mouse.wheel(0, 480);
			await page.waitForFunction(() => window.scrollY > 0);
			assert.equal(await page.locator('#view').evaluate(view => view.scrollTop), 0);
		}
	}, { bootstrap, friendlyWrt:bootstrap, subscriptions:true });
}

check('routing shortcut fills the card and the entire field opens the selector', async ({ visit, page }) => {
	await visit('overview');
	await page.locator('.lc-mode-select:enabled').waitFor();
	for (const [width,height] of sizes) {
		await page.setViewportSize({ width,height });
		await settle(page);
		const bounds = await page.locator('.lc-overview-side .lc-quick-mode').evaluate(el => {
			const box = el.getBoundingClientRect();
			const rows = el.closest('.lc-ov-block').querySelector('.lc-ov-rows').getBoundingClientRect();
			const select = el.querySelector('select').getBoundingClientRect();
			return [box.left-rows.left, box.right-rows.right, select.left-box.left, select.right-box.right,
				select.top-box.top, select.bottom-box.bottom, el.scrollWidth-el.clientWidth];
		});
		assert(bounds.every(n => Math.abs(n) <= 1), width + 'px: ' + bounds);
	}
});

check('quota labels fit, uncapped subscriptions have no empty meter and DNS values wrap', async ({ page, visit, state }) => {
	const hash = state.config.subscription.subscription_info[0].split(' ')[0];
	for (const [total, fraction] of [[0,null],[10000000,.25],[2000000,1]]) {
		state.config.subscription.subscription_info = [hash + ' 500000 2000000 ' + total + ' 2000000000'];
		await visit('overview');
		const quota = page.locator('.lc-quota');
		await quota.waitFor();
		assert.match(await quota.innerText(), /Использовано/);
		assert.equal(await quota.locator('.lc-usage-bar').count(), fraction == null ? 0 : 1);
		for (const width of [1920, 320]) {
			await page.setViewportSize({ width, height: 855 });
			await settle(page);
			assert(await quota.evaluate(el => el.scrollWidth <= el.clientWidth + 1));
			if (fraction != null) {
				const ratio = await quota.locator('.lc-usage-bar').evaluate(el =>
					parseFloat(getComputedStyle(el, '::before').width) / el.clientWidth);
				assert(Math.abs(ratio - fraction) < .01);
			}
		}
		await quota.locator('..').locator('.lc-group-title').click();
		assert(await quota.isHidden());
	}
	state.config.config.russia_dns_server = 'wan';
	await visit('dns');
	for (const width of [320, 844, 1920]) {
		await page.setViewportSize({ width, height: 855 });
		await settle(page);
		const dropdown = page.locator('[data-name=russia_dns_server] .cbi-dropdown');
		assert(await dropdown.evaluate(el => [el, ...el.querySelectorAll('ul,li')].every(e =>
			!e.clientWidth || (e.scrollWidth <= e.clientWidth + 1 && e.scrollHeight <= e.clientHeight + 1))));
	}
});

check('a running VPN asks locally before changing the main server', async ({ visit, state, page }) => {
	state.service.enabled = state.service.running = true;
	await visit('overview');
	const other = page.locator('.lc-ov-select').filter({ hasText:'Германия №1' });
	await other.click();
	const question = page.locator('#lc-confirm');
	assert.match(await question.innerText(), /Германия №1/);
	await question.getByRole('button', { name:'Отмена' }).click();
	assert.equal(state.config.config.main_node, 'n0');
	assert(!state.calls.some(c => c.method === 'set'));
	await other.click();
	await page.route('**/admin/uci/**', route => route.fulfill({ status:204 }));
	await Promise.all([
		page.waitForRequest('**/admin/uci/**'),
		question.getByRole('button', { name:'Сменить сервер', exact:true }).click()
	]);
	assert.equal(state.config.config.main_node, 'n1');
}, { width:390, height:844 });

check('a cached translation catalogue still offers a localised server confirmation', async ({ page, state, visit }) => {
	state.service.running = true;
	await visit('overview');
	await page.evaluate(() => {
		const translate = window._;
		window._ = text => text === 'Switch server' ? text : translate(text);
	});
	await page.locator('.lc-ov-select').filter({hasText:'Германия №1'}).click();
	await page.locator('#lc-confirm .lc-accept').filter({hasText:'Сохранить и применить'}).waitFor();
	await page.keyboard.press('Escape');
	assert(!state.calls.some(c => ['set', 'apply', 'init'].includes(c.method)));
});

check('main server and pool saves leave unrelated pending LuCI changes alone', async ({ visit, state, page }) => {
	const rpc = state.rpc;
	state.rpc = req => {
		const reply = rpc(req);
		if (req.params?.[2] === 'changes' && !req.params[3]?.config)
			reply.result[1] = { changes: { network: [['set','lan','example','1']] } };
		return reply;
	};
	await visit('overview');
	await page.locator('.lc-ov-select').filter({ hasText:'Германия №1' }).click();
	await page.getByText(/Сначала примените или отмените/).waitFor();
	await page.locator('.lc-best').click();
	const panel = page.locator('.modal:has(.lc-pool-list)');
	await panel.locator('.lc-ov-pick').first().click();
	await panel.locator('.cbi-button-action').click();
	await panel.locator('.lc-pool-error').filter({ hasText:/Сначала примените или отмените/ }).waitFor();
	assert.equal(await panel.locator('input:checked').count(), 1);
	assert(!state.calls.some(c => ['set','apply','commit','init'].includes(c.method)));
});

check('active subscription and server remain reachable after a search without changing the VPN', async ({ page, state, visit }) => {
	state.service.running = true;
	await visit('overview');
	const live = page.locator('.lc-group-tabs .lc-live');
	await live.waitFor();
	const group = page.locator('.lc-group:has(.lc-ov-node.active)');
	await group.locator('.lc-group-title').click();
	const search = page.locator('.lc-search');
	await search.fill('Германия');
	await live.click();
	assert.match(await group.locator('small').first().innerText(), /2 \/ 5/);
	await search.clear();
	assert.equal((await serverIds(page)).length, 5);
	await page.locator('.lc-group-tabs button').nth(1).click();
	await search.fill('Швеция');
	await page.locator('.lc-locate').click();
	await page.locator('.lc-ov-node.active:focus').waitFor();
	assert.equal(await search.inputValue(), '');
	assert(!state.calls.some(c => ['set','apply','init','clash_select_node'].includes(c.method)));
});

check('failed component check can be retried without refreshing the page', async ({ page, state, visit }) => {
	let attempts = 0;
	const rpc = state.rpc;
	state.rpc = req => {
		const reply = rpc(req);
		if (req.params?.[2] === 'check_all_updates' && ++attempts === 1)
			reply.result[1] = { components: [] };
		return reply;
	};
	await visit('overview');
	await page.locator('.lc-check-updates').filter({ hasText:'Повторить' }).click();
	await page.locator('.lc-overview-side .lc-ov-row').filter({ hasText:'LimCore' }).waitFor();
	assert.equal(attempts, 2);
});

check('classic overview opens the configured folder when offline, restores updates and shows device totals', async ({ visit, page, state }) => {
	state.config.n5.folder = 'Travel';
	state.config.config.main_node = 'n5';
	await visit('overview');
	const active = page.locator('.lc-group-tabs [aria-pressed=true]');
	assert.match(await active.innerText(), /Travel/);
	assert.deepEqual(await serverIds(page), ['n5']);
	await page.locator('.lc-overview-side a[href$="devices/control"] .val').filter({ hasText:'1 в сети из 2' }).waitFor();
	await page.evaluate(hash => sessionStorage.setItem('limcore-ov-group', hash), state.config.n0.grouphash);
	await visit('overview');
	assert.match(await active.innerText(), /VPN/);
	await visit('overview');
	assert.match(await active.innerText(), /Travel/);
	assert(!state.calls.some(c => ['set','apply','init','clash_select_node'].includes(c.method)));
}, { bootstrap:true });

check('dragging filters and local folders preserves selection, provider slots and order after reload', async ({ visit, page, state }) => {
	const { config } = state;
	config.n5.folder = 'A';
	config.n6 = { ...config.n5, '.name':'n6', '.index':201, folder:'B', label:'Local' };
	const hash = config.n0.grouphash;
	const rpc = state.rpc;
	state.rpc = q => {
		const result = rpc(q);
		if (q.params?.[2] === 'group_order_set') {
			config.config.group_order = q.params[3].order;
			result.result[1] = { result:true };
		}
		return result;
	};
	await visit('overview');
	const tabs = page.locator('.lc-group-tabs button');
	assert.equal(await tabs.first().getAttribute('draggable'), null);
	await tabs.nth(3).dragTo(tabs.nth(2));
	await page.locator('.lc-group-tabs button:nth-child(3)[aria-pressed=true]').waitFor();
	assert.deepEqual(config.config.group_order, ['folder:A', hash, 'folder:B']);
	assert.deepEqual(await serverIds(page), ['n0','n1','n2','n3','n4']);
	await visit('node?tab=node&focus=folders');
	const folders = page.locator('.lc-folder[draggable=true]');
	await folders.first().dragTo(folders.last());
	await folders.first().filter({hasText:'B'}).waitFor();
	assert.deepEqual(config.config.group_order, ['folder:B', hash, 'folder:A']);
	await visit('overview');
	assert.match(await tabs.nth(1).innerText(), /B/);
	assert.match(await tabs.nth(3).innerText(), /A/);
	assert.equal(await tabs.nth(2).getAttribute('aria-pressed'), 'true');
	assert(!state.calls.some(c => ['set','apply','init','clash_select_node'].includes(c.method)));
});

check('TCP-only measurements are marked and replaced by a successful tunnel check', async ({ page, state, visit }) => {
	const rpc = state.rpc;
	state.rpc = request => {
		const reply = rpc(request);
		if (request.params?.[2] === 'overview_info')
			Object.assign(reply.result[1], {last:{n0:32,n1:null},tcp:{n1:47}});
		return reply;
	};
	await visit('overview');
	const tile = page.locator('.lc-list .lc-ov-node:visible').nth(1);
	const badge = tile.locator('.lc-ov-ping');
	await badge.filter({hasText:'TCP 47'}).waitFor();
	assert.match(await badge.getAttribute('title'), /VPN/);
	assert.match(await badge.getAttribute('class'), /\bbad\b/);
	await tile.hover();
	await tile.getByRole('button', { name:/Проверить задержку этого узла/ }).click();
	await badge.filter({hasText:'55'}).waitFor();
	assert.doesNotMatch(await badge.innerText(), /TCP/);
	assert.equal(await badge.getAttribute('title'), '');
	assert(!state.calls.some(c => ['set','apply','init','clash_select_node'].includes(c.method)));
}, { bootstrap:true, width:1440, height:1000 });

check('actions on a classic server are reachable without moving adjacent cards or switching the server', async ({ page, state, visit }) => {
	state.service.running = true;
	state.config.n0.label = '🇫🇮 Финляндия — длинное имя сервера';
	state.config.n1.label = '🇵🇱 Польша';
	await visit('overview');
	const tile = page.locator('.lc-list .lc-ov-node:visible').nth(1);
	const next = page.locator('.lc-list .lc-ov-node:visible').last();
	await tile.scrollIntoViewIfNeeded();
	const top = () => next.evaluate(el => el.offsetTop);
	const before = await top();
	const first = await page.locator('.lc-list .lc-ov-node:visible').first().boundingBox();
	const box = await tile.boundingBox();
	assert.equal(box.y, first.y);
	assert.equal(box.height, first.height);
	const protocol = await tile.locator('.lc-meta .p').boundingBox();
	await tile.hover();
	const actions = tile.locator('.lc-ov-tools');
	assert.equal(await actions.evaluate(el => getComputedStyle(el).backgroundColor), 'rgba(0, 0, 0, 0)');
	assert.deepEqual(await actions.boundingBox(), protocol);
	const ping = tile.getByRole('button', { name:/Проверить задержку этого узла/ });
	await ping.waitFor();
	const button = await ping.boundingBox();
	assert(button.height >= 40 && box.y + box.height - button.y - button.height >= 4);
	assert.equal(await top(), before);
	await tile.locator('.lc-ov-more').click();
	await page.mouse.move(0,0);
	assert.equal(await top(), before);
	await ping.click();
	await tile.locator('.lc-ov-ping').filter({hasText:'55'}).waitFor();
	assert.equal(state.calls.find(c => c.method === 'nodes_probe_start').args.targets, 'n1');
	assert(!state.calls.some(c => ['set','apply','init','clash_select_node'].includes(c.method)));
	assert.equal(await page.locator('#lc-confirm').count(), 0);
}, { bootstrap:true, width:1440, height:1000 });

check('speed check reports its phase, a failed node and the next result', async ({ page, state, visit }) => {
	const rpc = state.rpc;
	let phase = 0;
	state.rpc = request => {
		const result = rpc(request);
		if (request.params?.[2] === 'speedtest_start') result.result[1] = { result:true };
		if (request.params?.[2] === 'speedtest_status') {
			phase++;
			result.result[1] = phase === 1 ? { running:true, results:[{section:'n0',state:'servers'}] }
				: { running:false, results:[{section:'n0',state:'error'}, {section:'n1',state:'done',download:12500000,upload:2500000}] };
		}
		return result;
	};
	await visit('overview');
	await page.locator('.lc-speed-all').click();
	const first = page.locator('.lc-ov-node:has(#lc-tools-n0) .s');
	await first.filter({hasText:'сервер…'}).waitFor();
	await first.filter({hasText:'Нет ответа'}).waitFor();
	await page.locator('.lc-ov-node:has(#lc-tools-n1) .s.good').filter({hasText:/100.*20/}).waitFor();
	assert(await page.locator('.lc-speed-all').isEnabled());
});

check('device picker distinguishes good, slow and unreachable nodes', async ({ page, state, visit }) => {
	const rpc = state.rpc;
	state.rpc = q => {
		const result = rpc(q);
		if (q.params?.[2] === 'overview_info') result.result[1].last = {n0:36,n1:147,n2:null,n3:65535};
		return result;
	};
	await visit('devices/control');
	await page.locator('[data-action=handleVpnNode]').first().click();
	await page.locator('.lc-dev-mode input[value=node]').click();
	const colors = await page.locator('.lc-dev-delay').evaluateAll(items => items.map(el => getComputedStyle(el).color));
	assert.equal(colors.length, 4);
	assert.equal(new Set(colors).size, 3);
	assert.equal(colors[2], colors[3]);
}, { bootstrap:true });

for (const layout of ['classic','desktop']) {
	check('open DNS server menus fit the Bootstrap panel in ' + layout, async ({ page, visit }) => {
		await page.addInitScript(value => localStorage.setItem('lc-ui-layout',value), layout);
		await visit('dns');
		for (const width of [1440, 390, 320]) {
			await page.setViewportSize({width,height:880});
			for (const option of ['russia_dns_server','secure_dns_server']) {
				const box = page.locator('[data-name=' + option + '] .cbi-dropdown').first();
				await box.click();
				const list = box.locator('ul.dropdown');
				await list.waitFor();
				const bounds = await list.boundingBox();
				const view = await page.locator('#view').boundingBox();
				assert(bounds.x >= view.x - 1 && bounds.x + bounds.width <= view.x + view.width + 1, JSON.stringify({width,option,bounds,view}));
				assert(await page.locator('#view').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
				await list.locator('li').first().press('Escape');
				await list.waitFor({state:'hidden'});
			}
		}
	}, {bootstrap:true});
}

check('failed folder reorder preserves both header and filter order', async ({ page, state, visit }) => {
	await visit('overview');
	await page.locator('.lc-group-tabs button').first().click();
	const heads = page.locator('.lc-group-head');
	const before = await heads.allTextContents();
	const buttons = page.locator('.lc-group-tabs button');
	const labels = await buttons.allTextContents();
	await heads.first().dragTo(heads.last());
	await page.waitForFunction(() => !document.querySelector('.lc-group-head.dragging'));
	await settle(page);
	assert(state.calls.some(c => c.method === 'group_order_set'));
	assert.deepEqual(await heads.allTextContents(), before);
	assert.deepEqual(await buttons.allTextContents(), labels);
}, { height:1200 });

check('provider aliases share tiles and manually grouped nodes retain their order', async ({ page, state, visit }) => {
	const sub = state.config.subscription;
	sub.subscription_url.push(sub.subscription_url[0] + '#alias');
	state.config.n5.folder = 'Work';
	state.config.n6 = { ...state.config.n5, '.name': 'n6', '.index': 220, folder: '', label: 'Home' };
	await visit('overview');
	assert.equal(await page.locator('.lc-group').count(), 3);
	await page.locator('.lc-group-tabs button').first().click();
	assert.deepEqual(await serverIds(page), ['n6', 'n5', 'n0', 'n1', 'n2', 'n3', 'n4']);
	await page.locator('.lc-search').fill('Work');
	assert.deepEqual(await serverIds(page), ['n5']);
});

check('pool save applies the exact selection once with a clean LuCI queue', async ({ page, state, visit }) => {
	await visit('overview');
	await page.route('**/admin/uci/**', route => route.fulfill({ status: 204 }));
	await page.locator('.lc-best').click();
	const panel = page.locator('.modal:has(.lc-pool-list)');
	await panel.locator('.lc-ov-pick').filter({ hasText:'Германия №1' }).click();
	await Promise.all([page.waitForRequest('**/admin/uci/**'), panel.locator('.cbi-button-action').click()]);
	assert.equal(state.config.config.main_node, 'urltest');
	assert.deepEqual(state.config.config.main_urltest_nodes, ['n1']);
	assert.equal(state.calls.filter(c => c.method === 'set').length, 1);
});
for (const bootstrap of [true, false]) {
	check('Routing and DNS share one form and respect the theme, bootstrap=' + bootstrap, async ({ visit, page }) => {
		await visit('routing?tab=routing');
		await settle(page);
		const option = page.locator('[data-name=no_proxy_torrents] input');
		const checked = await option.isChecked();
		await page.locator('[data-name=no_proxy_torrents] label.cbi-value-title').click();
		const form = await page.locator('#view .cbi-map').first().elementHandle();
		const root = await page.evaluate(() => {
			const theme = getComputedStyle(document.documentElement);
			return ['--page-bg', '--header-bg', '--panel-bg'].map(key => theme.getPropertyValue(key).trim());
		});
		if (!bootstrap) assert.deepEqual(root, ['#09090b', '#09090b', '#111']);
		await page.locator('.lc-nav-dns').click();
		await page.locator('[data-name=dns_through_vpn]:visible').waitFor();
		assert(await form.evaluate(el => el.isConnected));
		assert(await page.locator('.lc-nav-dns[aria-current=page]').isVisible());
		await page.goBack();
		await page.locator('div[data-tab=routing][data-tab-active=true]:visible').waitFor();
		await page.goForward();
		await page.locator('[data-name=dns_through_vpn]:visible').waitFor();
		await page.locator('.lc-nav-routing').click();
		await page.locator('div[data-tab=routing][data-tab-active=true]:visible').waitFor();
		assert(await form.evaluate(el => el.isConnected));
		assert.notEqual(await option.isChecked(), checked);
		await switchTab(page, 'lists');
	}, { bootstrap });
}

for (const bootstrap of [false, true]) {
	check('single document navigation and history across all LimCore sections, bootstrap=' + bootstrap, async ({ page, visit }) => {
		await visit('overview');
		const shell = await page.locator('.lc-panel').elementHandle();
		const loaded = async () => {
			await page.locator('#view:not([aria-busy])').waitFor();
			assert(await shell.evaluate(el => el.isConnected), 'replaced the application shell');
			assert.equal(await page.locator('.lc-rail a[aria-current]').count(), 1);
			assert.equal(await page.locator('.lc-load-error').count(), 0);
			assert(await page.locator('#view .cbi-page-actions').count() <= 1);
			assert.equal(await page.locator('#view').evaluate(el => el.scrollWidth > el.clientWidth + 1), false);
		};
		for (const [key, content] of Object.entries({
			routing: '.lc-pages', dns:'[data-name=dns_through_vpn]', devices:'.lc-dev-table',
			stats:'.lc-stats', support:'.lc-maintenance', settings:'.lc-pref-grid', overview:'.lc-home'
		})) {
			await page.locator('.lc-nav-' + key).click();
			await loaded();
			assert(await page.locator('#view ' + content).first().isVisible(), key);
			assert.equal(await page.locator('.lc-nav-' + key).getAttribute('aria-current'), 'page');
		}
		await page.goBack();
		await loaded();
		await page.locator('.lc-pref-grid').waitFor();
		for (const href of await page.locator('.lc-pref-grid a').evaluateAll(list => list.map(a => a.getAttribute('href')))) {
			await page.locator('.lc-pref-grid a[href="' + href + '"]').click();
			await loaded();
			assert.equal(new URL(page.url()).pathname + new URL(page.url()).search, href);
			if (href.includes('panel=logs')) assert(await page.locator('#view details').count());
			await page.locator('.lc-nav-settings').click();
			await loaded();
		}
		await page.evaluate(() => {
			for (const key of ['routing','devices','dns','stats','overview'])
				document.querySelector('.lc-nav-' + key).click();
		});
		await loaded();
		await page.locator('.lc-home').waitFor();
		assert.deepEqual(await page.locator('#view').evaluate(el => {
			el.focus();
			const css = getComputedStyle(el);
			return [css.outlineStyle, css.borderTopWidth];
		}), ['none', '0px']);
	}, { bootstrap });
}
