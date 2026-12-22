/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('playwright');
const resourceRoot = path.resolve(__dirname, '../htdocs/luci-static/resources');
let server, browser, address;

before(async () => {
  server = http.createServer((req, res) => {
    if (req.url === '/') {
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      res.end('<!doctype html><html><head><style>body{font:14px Arial;background:#202020;color:#ddd}button{padding:.4em}td,th{padding:.5em;border-bottom:1px solid #555}.cbi-section-table-titles.named::before,.cbi-section-table-row[data-title]::before{content:attr(data-title);display:table-cell}label{font-family:Arial!important}</style></head><body><div id="fixture"></div><div id="modal"></div></body></html>');
      return;
    }
    const filename = path.resolve(resourceRoot, '.' + req.url.split('?')[0]);
    if (!filename.startsWith(resourceRoot + path.sep) || !fs.existsSync(filename)) {
      res.writeHead(404); res.end(); return;
    }
    res.setHeader('Content-Type', filename.endsWith('.svg') ? 'image/svg+xml' : 'application/octet-stream');
    res.end(fs.readFileSync(filename));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  address = `http://127.0.0.1:${server.address().port}`;
  const executablePath = process.env.CHROMIUM_PATH || (fs.existsSync('/usr/bin/chromium') ? '/usr/bin/chromium' : undefined);
  browser = await chromium.launch({ executablePath, headless: true, args: ['--no-sandbox'] });
});
after(async () => {
  if (browser) await browser.close();
  if (server) await new Promise(resolve => {
    server.close(resolve);
    server.closeAllConnections?.();
  });
});

async function fixture(t, readonly = false) {
  const page = await browser.newPage();
  t.after(() => page.close());
  await page.goto(address);
  await page.evaluate(({ common, selection, readonly, helpersSource }) => {
    window._ = s => s;
    String.prototype.format = function(...values) { let i = 0; return this.replace(/%[ds]/g, () => String(values[i++])); };
    window.E = (tag, attrs = {}, children = []) => {
      const el = document.createElement(tag);
      for (const [name, value] of Object.entries(attrs)) {
        if (value == null || value === false) continue;
        if (typeof value === 'function') el.addEventListener(name, value);
        else el.setAttribute(name, value === true ? '' : value);
      }
      const append = child => {
        if (Array.isArray(child)) child.forEach(append);
        else if (child != null) el.append(child instanceof Node ? child : document.createTextNode(String(child)));
      };
      append(children); return el;
    };
    window.L = { resource: name => '/' + name };
    const baseclass = { extend: value => value };
    window.config = {
      config: { '.name': 'config', '.type': 'limcore', main_node: 'a', main_udp_node: 'b', main_urltest_nodes: ['a', 'b', 'c'], main_udp_urltest_nodes: ['b', 'c'] },
      a: { '.name': 'a', '.type': 'node', label: '🇸🇪 Sweden', folder: 'A' },
      b: { '.name': 'b', '.type': 'node', label: '🇫🇮 Finland', folder: 'A' },
      c: { '.name': 'c', '.type': 'node', label: '🇩🇪 Germany', folder: 'B' },
      subscription: { '.name': 'subscription', '.type': 'node', label: '🇳🇱 Provider', grouphash: 'provider' }
    };
    window.calls = { delay: [], speed: [], saves: 0, errors: [] };
    window.uci = {
      get: (_cfg, sid, option) => option ? config[sid]?.[option] : config[sid],
      sections: (_cfg, type) => Object.values(config).filter(s => s['.type'] === type),
      set: (_cfg, sid, option, value) => { config[sid][option] = value; },
      unset: (_cfg, sid, option) => { delete config[sid][option]; },
      remove: (_cfg, sid) => { delete config[sid]; }
    };
    window.ui = {
      showModal: (title, contents) => { document.querySelector('#modal').replaceChildren(E('h2', {}, title), ...contents); },
      hideModal: () => document.querySelector('#modal').replaceChildren(),
      addNotification: (_title, body) => calls.errors.push(body.textContent),
      createHandlerFn: (_ctx, fn) => (...args) => Promise.resolve(fn(...args)).catch(err => calls.errors.push(err.message))
    };
    const rpc = { declare: () => async () => ({}) };
    const helpers = new Function('baseclass', 'uci', 'ui', 'form', 'rpc', 'fs', helpersSource)(baseclass, uci, ui, { DynamicList: baseclass }, rpc, {});
    window.limcore = new Function('baseclass', 'uci', 'ui', 'rpc', 'helpers', common)(baseclass, uci, ui, rpc, helpers);
    const module = new Function('baseclass', 'uci', 'ui', 'limcore', selection)(baseclass, uci, ui, limcore);
    window.folder = 'A';
    const visible = sid => !config[sid]?.grouphash && (folder == null || (config[sid]?.folder || '') === folder);
    const map = { readonly, save: async () => { calls.saves++; draw(); } };
    window.controller = module.create({ map, visible, folder: () => folder, folders: () => ['A', 'B'],
      delay: async (_msg, nodes) => { calls.delay.push(nodes.map(s => s['.name'])); await window.delayPromise; },
      speed: async (_msg, nodes) => calls.speed.push(nodes.map(s => s['.name'])) });
    window.draw = () => {
      const rows = uci.sections('limcore', 'node').filter(s => !s.grouphash).map(s => E('tr', {
        'class': 'tr cbi-section-table-row', 'data-sid': s['.name'], 'data-title': s.label,
        'style': visible(s['.name']) ? '' : 'display:none'
      }, [E('td', { 'data-name': '_delay' }, '–'), E('td', { 'data-name': 'type' }, 'vless'), E('td', {}, 'Edit')]));
      const root = E('div', { id: 'cbi-limcore-node' }, E('table', { 'class': 'table cbi-section-table' }, [
        E('thead', {}, E('tr', { 'class': 'cbi-section-table-titles named', 'data-title': 'Name' }, [E('th', {}, 'Delay'), E('th', {}, 'Type'), E('th', {}, '')])),
        E('tbody', {}, rows)
      ]));
      document.querySelector('#fixture').replaceChildren(root); controller.attach(root);
    };
    window.setFolder = value => {
      window.folder = value;
      document.querySelectorAll('tr[data-sid]').forEach(row => { row.style.display = visible(row.dataset.sid) ? '' : 'none'; });
      controller.refresh();
    };
    draw();
  }, { helpersSource: fs.readFileSync(path.join(resourceRoot, 'limcore/helpers.js'), 'utf8'), common: fs.readFileSync(path.join(resourceRoot, 'limcore.js'), 'utf8'), selection: fs.readFileSync(path.join(resourceRoot, 'limcore/node-selection.js'), 'utf8'), readonly });
  return page;
}

const check = (page, sid) => page.locator(`tr[data-sid="${sid}"] input.lc-node-check`);
const all = page => page.getByRole('checkbox', { name: 'Select all visible nodes', exact: true });

test('one sprite contains every country and resolves unique internal IDs without a font', () => {
  const sprite = fs.readFileSync(path.join(resourceRoot, 'limcore/flags/flags.svg'), 'utf8');
  const ids = [...sprite.matchAll(/\bid="([^"]+)"/g)].map(match => match[1]);
  assert.equal(ids.length, new Set(ids).size);
  const symbols = [...sprite.matchAll(/<symbol id="([^"]+)"/g)].map(match => match[1]);
  const common = fs.readFileSync(path.join(resourceRoot, 'limcore.js'), 'utf8');
  const codes = common.match(/const nodeFlagCodes = new Set\('([^']+)'/)[1].split(' ');
  assert.deepEqual(symbols.sort(), codes.sort());
  for (const match of sprite.matchAll(/url\(#([^)]+)\)/g)) assert.ok(ids.includes(match[1]));
  assert.equal(fs.existsSync(path.join(resourceRoot, 'limcore/TwemojiCountryFlags.woff2')), false);
  assert.deepEqual(fs.readdirSync(path.join(resourceRoot, 'limcore/flags')).filter(name => name.endsWith('.svg')), ['flags.svg']);
});

test('local flags render safely despite theme font overrides, including regional flags', async t => {
  const page = await fixture(t);
  await page.evaluate(() => setFolder(null));
  await page.evaluate(() => document.body.append(limcore.renderNodeLabel('🇸🇪 🇫🇮 🏴\u{e0067}\u{e0062}\u{e0073}\u{e0063}\u{e0074}\u{e007f} 🇿🇿 <img src=x onerror="window.injected=true">')));
  await page.waitForFunction(() => [...document.querySelectorAll('.lc-node-flag use')].every(use => use.getBBox().width > 0));
  const last = page.locator('body > .lc-node-label');
  assert.deepEqual(await last.locator('svg').evaluateAll(flags => flags.map(flag => flag.getAttribute('aria-label'))), ['SE', 'FI', 'GB-SCT']);
  assert.match(await last.textContent(), /🇿🇿 <img src=x onerror=/);
  assert.equal(await page.evaluate(() => window.injected), undefined);
  assert.equal(await page.locator('tr[data-sid="a"]').getAttribute('data-title'), null);
  assert.equal(await page.locator('thead tr').getAttribute('data-title'), null);
  assert.equal(await page.locator('tr[data-sid="a"] td').first().getAttribute('class'), 'td lc-node-select-cell');
  assert.equal(await page.locator('tr[data-sid="a"] td').nth(1).locator('svg').getAttribute('aria-label'), 'SE');
});

test('selection, keyboard input and select-all respect visible folders', async t => {
  const page = await fixture(t);
  await check(page, 'a').focus(); await page.keyboard.press('Space');
  assert.equal(await all(page).evaluate(cb => cb.indeterminate), true);
  assert.equal(await page.getByText('Selected: 1', { exact: true }).count(), 1);
  await all(page).check();
  assert.equal(await check(page, 'a').isChecked(), true);
  assert.equal(await check(page, 'b').isChecked(), true);
  assert.equal(await check(page, 'c').isChecked(), false);
  if (process.env.LIMCORE_TEST_SCREENSHOT) await page.screenshot({ path: process.env.LIMCORE_TEST_SCREENSHOT });
  await page.getByRole('button', { name: 'Check delay', exact: true }).click();
  assert.deepEqual(await page.evaluate(() => calls.delay), [['a', 'b']]);
  await page.evaluate(() => setFolder('B'));
  assert.equal(await page.locator('.lc-node-selection').isVisible(), false);
  await all(page).check();
  await page.getByRole('button', { name: 'Check speed', exact: true }).click();
  assert.deepEqual(await page.evaluate(() => calls.speed), [['c']]);
  await page.evaluate(() => setFolder('A'));
  assert.equal(await all(page).isChecked(), true);
  await all(page).uncheck();
  assert.equal(await check(page, 'c').isChecked(), true);
  await page.evaluate(() => setFolder(null));
  assert.equal(await all(page).evaluate(cb => cb.indeterminate), true);
  await page.getByRole('button', { name: 'Clear selection', exact: true }).click();
  assert.equal(await page.locator('.lc-node-selection').isVisible(), false);
});

test('selection survives rerenders without duplicating controls', async t => {
  const page = await fixture(t);
  await check(page, 'a').check();
  await page.evaluate(() => { draw(); controller.attach(document.querySelector('#cbi-limcore-node')); });
  assert.equal(await check(page, 'a').isChecked(), true);
  assert.equal(await all(page).count(), 1);
  assert.equal(await page.locator('.lc-node-selection').count(), 1);
});

test('bulk move saves only selected visible nodes; empty folder removes grouping', async t => {
  const page = await fixture(t);
  await check(page, 'a').check();
  await page.getByRole('button', { name: 'Move to folder', exact: true }).click();
  await page.locator('#modal input').fill('B');
  await page.getByRole('button', { name: 'Move', exact: true }).click();
  await page.waitForFunction(() => calls.saves === 1 && !document.querySelector('#modal input'));
  assert.deepEqual(await page.evaluate(() => [config.a.folder, config.b.folder, config.c.folder]), ['B', 'A', 'B']);
  await page.evaluate(() => setFolder('B'));
  await check(page, 'a').check();
  await page.getByRole('button', { name: 'Move to folder', exact: true }).click();
  await page.locator('#modal input').fill('');
  await page.getByRole('button', { name: 'Move', exact: true }).click();
  await page.waitForFunction(() => calls.saves === 2);
  assert.equal(await page.evaluate(() => config.a.folder), undefined);
});

test('bulk delete waits for confirmation, preserves other nodes and clears main/pool references', async t => {
  const page = await fixture(t);
  await all(page).check();
  await page.getByRole('button', { name: 'Delete selected', exact: true }).click();
  assert.equal(await page.evaluate(() => !!config.a && !!config.b), true);
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  assert.equal(await page.evaluate(() => calls.saves), 0);
  await page.getByRole('button', { name: 'Delete selected', exact: true }).click();
  await page.getByRole('button', { name: 'Delete', exact: true }).click();
  await page.waitForFunction(() => calls.saves === 1);
  assert.deepEqual(await page.evaluate(() => Object.keys(config)), ['config', 'c', 'subscription']);
  assert.deepEqual(await page.evaluate(() => [config.config.main_node, config.config.main_udp_node, config.config.main_urltest_nodes, config.config.main_udp_urltest_nodes]), ['nil', 'nil', ['c'], ['c']]);
  assert.equal(await page.evaluate(() => calls.errors.length), 0);
});

test('readonly maps do not expose editable bulk controls', async t => {
  const page = await fixture(t, true);
  assert.equal(await all(page).isDisabled(), true);
  assert.equal(await check(page, 'a').isDisabled(), true);
  assert.equal(await page.locator('.lc-node-selection').isVisible(), false);
});

test('clearing selection during a running check keeps bulk buttons disabled', async t => {
  const page = await fixture(t);
  await page.evaluate(() => { window.delayPromise = new Promise(resolve => { window.finishDelay = resolve; }); });
  await check(page, 'a').check();
  await page.getByRole('button', { name: 'Check delay', exact: true }).click();
  await page.getByRole('button', { name: 'Clear selection', exact: true }).click();
  assert.equal(await page.getByRole('button', { name: 'Check delay', exact: true }).isDisabled(), true);
  await page.evaluate(() => finishDelay());
  await page.waitForFunction(() => !document.querySelector('button.spinning'));
  assert.equal(await page.locator('.lc-node-selection').isVisible(), false);
});

test('an empty node table disables select-all and bulk actions', async t => {
  const page = await fixture(t);
  await page.evaluate(() => { delete config.a; delete config.b; delete config.c; draw(); });
  assert.equal(await all(page).isDisabled(), true);
  assert.equal(await page.locator('.lc-node-selection').isVisible(), false);
});
