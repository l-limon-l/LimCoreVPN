// SPDX-License-Identifier: GPL-2.0-only
'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const { fixture, launch } = require('./luci.cjs');
let browser;
before(async () => { browser = await launch(); });
after(async () => browser?.close());

for (const layout of ['classic', 'desktop']) {
	test('Promo above servers in ' + layout, async t => {
		let calls = 0;
		const cards = [
			{ url: 'https://example.org/', title: '<b>VPN</b>', subtitle: { en:'Text '.repeat(19), ru:'Текст '.repeat(19) }, icon:'icons/a.jpg' },
			{ url: 'https://example.org/hidden', show:false },
			{ url: 'https://example.org/windows', platforms:['windows'] },
			{ url: 'javascript:void(0)' },
			{ url: 'https://example.org/second', platforms:['openwrt'] }
		];
		const f = await fixture(browser, { promo: () => ++calls === 1 ? {pending:true} : {show:true, cards} });
		t.after(f.close);
		const {page} = f;
		await page.addInitScript(value => localStorage.setItem('lc-ui-layout', value), layout);
		await page.route('https://limcore.cc/updates/promo/icons/a.jpg', route => route.fulfill({
			contentType:'image/png', body:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aPRsAAAAASUVORK5CYII=', 'base64')
		}));
		await f.visit();
		const banner = page.locator('.lc-ov-grid > .lc-promo-strip:first-child .lc-promo');
		await banner.first().waitFor({timeout:5000});
		assert.equal(await banner.count(), 2);
		assert.equal(await banner.first().locator('strong').textContent(), '<b>VPN</b>');
		assert.equal(await banner.first().getAttribute('rel'), 'noopener noreferrer');
		await banner.first().locator('img').waitFor({timeout:3000});
		for (const width of [1280, 360]) {
			await page.setViewportSize({width, height:800});
			await page.waitForFunction(el => el.clientWidth > 0 && el.clientWidth >= el.scrollWidth - 1
				&& el.clientHeight >= el.scrollHeight - 1, await banner.first().elementHandle(), {timeout:3000});
		}
		assert.deepEqual(f.errors, []);
	});
}
test('A disabled feed leaves no visible row', async t => {
	const f = await fixture(browser, { promo: () => ({show:false, cards:[{url:'https://example.org/'}]}) });
	t.after(f.close);
	const response = f.page.waitForResponse(r => r.url().includes('ubus') && r.request().postData()?.includes('"promo"'), {timeout:5000});
	await f.visit();
	await response;
	assert(f.state.calls.some(c => c.method === 'promo'));
	assert.equal(await f.page.locator('.lc-promo-strip:visible').count(), 0);
});
