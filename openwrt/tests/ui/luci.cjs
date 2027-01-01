// SPDX-License-Identifier: GPL-2.0-only
// Real LuCI scripts and LimCore resources. Only the server-side page, menu and RPCs are fixtures.
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const openwrt = path.resolve(__dirname, '../..');
const lab = path.resolve(openwrt, '../.build-env/wrt-check');
const resources = path.resolve(process.env.LIMCORE_LUCI_RESOURCES || path.join(lab, 'lab/www/luci-static/resources'));
const origin = 'http://luci.invalid';
const prefix = '/cgi-bin/luci/admin/vpn/limcore';
const read = file => fs.readFileSync(path.join(openwrt, file), 'utf8');
const entries = JSON.parse(read('root/usr/share/luci/menu.d/luci-app-limcore.json'));
const menu = { children: {} };
const translations = { Refreshing: 'Обновляется' };
for (const [, id, value] of read('po/ru/limcore.po').matchAll(/^msgid (".+")\r?\nmsgstr (".+")$/gm))
	translations[JSON.parse(id)] = JSON.parse(value);

for (const [route, entry] of Object.entries(entries)) {
	if (!route.startsWith('admin/vpn/')) continue;
	let node = menu;
	for (const segment of route.split('/'))
		node = (node.children[segment] ??= { satisfied: true, title: ({ admin: 'Admin', vpn: 'VPN' })[segment], children: {} });
	Object.assign(node, entry);
}

function defaults() {
	const config = {};
	let section;
	for (const line of read('root/etc/config/limcore').split(/\r?\n/)) {
		const [, op, name, value] = line.trim().match(/^(config|option|list) (\w+) '(.*)'$/) || [];
		if (op === 'config')
			section = config[value] = { '.type': name, '.name': value, '.anonymous': false, '.index': Object.keys(config).length };
		if (op === 'option') section[name] = value;
		if (op === 'list') (section[name] ??= []).push(value);
	}
	config.config.update_channel = 'dev';
	return config;
}

// Match the width and wrapping of the Russian Bootstrap header in the report.
function friendlyWrtMenu() {
	const tree = structuredClone(menu);
	const items = tree.children.admin.children;
	const labels = { dashboard: 'Информационная панель', status: 'Статус', system: 'Система',
		services: 'Службы', network: 'Сеть', vpn: 'VPN', statistics: 'Статистика', logout: 'Выйти' };
	for (const [order, [name, title]] of Object.entries(labels).entries()) {
		const children = name === 'logout' ? {} : { overview: { title: 'Обзор', satisfied: true, children: {} } };
		items[name] = { children, ...items[name], title, satisfied: true, order: order + 1 };
	}
	return tree;
}

function exampleConfig() {
	const config = defaults();
	const url = 'https://provider.invalid/example';
	const hash = crypto.createHash('md5').update(url).digest('hex');
	Object.assign(config.subscription, {
		subscription_url: [url], subscription_title: [hash + ' VPN'],
		subscription_info: [hash + ' 0 12340000000 53687091200 2000000000']
	});
	const names = ['🇫🇮 Финляндия', '🇩🇪 Германия №1', '🇩🇪 Германия №2', '🇳🇱 Нидерланды', '🇫🇷 Париж • ' + 'long'.repeat(20), '🇸🇪 Швеция'];
	names.forEach((label, i) => {
		const id = 'n' + i;
		config[id] = {
			'.type': 'node', '.name': id, '.index': Object.keys(config).length, '.anonymous': false,
			type: 'vless', label, address: 'demo.invalid', port: '443', tls: '1', uuid: '10000000-0000-4000-8000-000000000001',
			...(i < names.length - 1 ? { grouphash: hash } : {})
		};
	});
	config.config.main_node = 'n0';
	return config;
}

// The reported workload, using only synthetic URLs, device IDs and node data.
function subscriptionConfig() {
	const config = exampleConfig(), template = config.n5;
	const titles = ['❌ VPN', 'Север', 'Запад', '🟢 VPN', 'Узлы для ТВ', 'Путешествия'];
	const sub = config.subscription;
	sub.subscription_url = titles.map((_, i) => 'https://provider.invalid/' + i + '/' + 'x'.repeat(96));
	const hashes = sub.subscription_url.map(url => crypto.createHash('md5').update(url).digest('hex'));
	sub.subscription_title = hashes.map((hash, i) => hash + ' ' + titles[i]);
	sub.subscription_info = hashes.map(hash => hash + ' 0 12340000000 53687091200 2000000000');
	config.config.hwid = 'example-router';
	const index = config.n0['.index'];
	for (let i = 0; i < 128; i++) {
		const sid = 'n' + i;
		config[sid] = { ...template, '.name': sid, '.index': index + i, label: '🇫🇮 Сервер №' + (i + 1),
			...(i < 101 ? { grouphash: hashes[i % hashes.length] } : { folder: i === 101 ? 'Дом' : 'Работа' }) };
	}
	return config;
}

function router(config, promo) {
	const calls = [];
	const service = { enabled: false, running: false };
	let selected = 'cfg-n0-out';
	const last = { n0: 35, n1: 54, n2: 50, n3: 55, n4: 61, n5: 39 };
	let results = [];

	function call([, object, method, args = {}]) {
		calls.push({ object, method, args });
		switch (object + '.' + method) {
		case 'session.access': return { access: true };
		case 'uci.get': return { values: args.config === 'limcore' ? (args.section ? config[args.section] : config) : {} };
		case 'uci.changes': return { changes: args.config ? [] : {} };
		case 'luci.limcore.config.maintenance_info':
			return config.config ? {
				channel: config.config.update_channel || 'release', custom_core_path: config.config.custom_core_path || '',
				log_level: config.config.log_level || 'debug', ping_type: config.config.ping_type || 'get', installed: '2.5.23'
			} : { error: 'missing' };
		case 'luci.limcore.config.page': {
			const buf = Buffer.from(JSON.stringify(config));
			let end = Math.min(buf.length, args.offset + 384 * 1024);
			while (end < buf.length && (buf[end] & 0xc0) === 0x80) end--;
			return { data: buf.toString('utf8', args.offset, end), next: end, total: buf.length,
				revision: crypto.createHash('sha256').update(buf).digest('hex') };
		}
		case 'uci.add': {
			if (args.config !== 'limcore') return {};
			const index = Math.max(...Object.values(config).map(row => row['.index'] || 0)) + 1;
			const section = args.name || 'cfg' + index;
			config[section] = { '.name': section, '.type': args.type, '.index': index,
				'.anonymous': !args.name, ...args.values };
			return { section };
		}
		case 'uci.set':
			if (args.config === 'limcore' && config[args.section]) Object.assign(config[args.section], args.values);
			return {};
		case 'rc.list': return { limcore: service };
		case 'service.list': return service.running
			? { limcore: { instances: { limcore: { running: true, pid: 123 } } } } : {};
		case 'luci.limcore.overview_info': return { installed: service.installed !== false, enabled: service.enabled, last,
			lc_has_tun: true, lc_has_tproxy: true };
		case 'rc.init':
			if (args.action === 'enable' || args.action === 'disable') service.enabled = args.action === 'enable';
			if (args.action === 'start' || args.action === 'stop') service.running = args.action === 'start';
			return { result: true };
		case 'luci.limcore.singbox_get_features': return { core_type: 'singbox', lc_has_tproxy: true, lc_has_tun: true };
		case 'luci.limcore.clash_active_node':
			return { node: config.config.main_node === 'urltest' ? selected : 'main-out', delay: 35 };
		case 'luci.limcore.clash_select_node':
			selected = args.name;
			return { result: true };
		case 'luci.limcore.overview_stats': return { running: service.running, down: 50000, up: 3000, uptime: 140 };
		case 'luci.limcore.nodes_probe_start':
			results = args.targets.split(' ').map(section => ({ section, delay: ++last[section] }));
			return { result: true, total: results.length };
		case 'luci.limcore.nodes_probe_status': return { running: false, last, results };
		case 'luci.limcore.devices': return { devices: [
			{ mac: '02:00:00:00:00:11', display: 'Living room TV', ip: '192.0.2.15', online: true, vpn_mode: 'direct' },
			{ mac: '02:00:00:00:00:12', display: 'Телефон', ip: '192.0.2.16', online: false }
		] };
		case 'luci.limcore.diag_report': return { report: 'Synthetic diagnostics report' };
		case 'luci.limcore.promo': return promo?.() || {};
		case 'luci.limcore.app_check_update': return { installed: '2.5.23', latest: '2.5.24' };
		case 'luci.limcore.check_all_updates': return { components: [{ name: 'LimCore App', installed: '2.5.23', latest: '2.5.23' }] };
		default: return {};
		}
	}
	const rpc = q => ({ jsonrpc: '2.0', id: q.id, result: [0, call(q.params || [])] });
	return { config, service, calls, rpc };
}

function html(pathname, locale, dark, { bootstrap, rpcTimeout, friendlyWrt }) {
	const route = pathname.slice('/cgi-bin/luci/'.length);
	const action = entries[route]?.action;
	if (action?.type !== 'view') throw new Error('Unmapped LuCI page ' + pathname);
	const env = {
		scriptname: '/cgi-bin/luci', documentroot: '/www', ubuspath: '/ubus', sessionid: '0'.repeat(32),
		resource: '/luci-static/resources', media: bootstrap ? '/luci-static/bootstrap' : '/luci-static/limcore', requestpath: route.split('/'),
		dispatchpath: route.split('/'), pollinterval: 15, rpctimeout: rpcTimeout, nodespec: { satisfied: true }, apply_rollback: 90, token: 'demo'
	};
	const dict = JSON.stringify(locale === 'ru' ? translations : {}).replace(/</g, '\\u003c');
	return `<!doctype html><html lang="${locale}" data-darkmode="${dark}"><head>
		<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
		<link rel="stylesheet" href="${bootstrap ? '/luci-static/bootstrap/cascade.css' : '/luci-static/limcore/main.css'}">
		<script src="/luci-static/resources/cbi.js"></script><script src="/luci-static/resources/luci.js?v=fixture"></script>
	</head><body data-page="${route.split('/').join('-')}">
		${bootstrap ? `
		<header><a href="/" class="brand">${friendlyWrt ? 'FriendlyWrt' : 'TestRouter'}</a><ul class="nav" id="topmenu" style="display:none"></ul>
			<div id="indicators" class="pull-right"></div></header>
		<div id="maincontent" class="container">
			<div id="tabmenu" style="display:none"></div><div id="view"></div>
		</div>` : `
		<header><div class="header-content">
			<a href="/" class="brand"><img class="brand-logo" src="/luci-static/limcore/images/logo.png" width="24" height="24">
				<span class="brand-text">TestRouter</span></a>
			<div class="header-spacer"></div><button id="theme-toggle" class="theme-toggle">◐</button><div id="indicators"></div>
		</div><div class="header-row-2">
			<div id="mobile-menu-btn" class="mobile-menu-toggle-row2">☰</div>
			<div class="header-breadcrumb"><span>VPN</span><span class="breadcrumb-current">LimCore</span></div>
		</div></header>
		<div id="mobile-menu-overlay" class="mobile-menu-overlay">
			<div id="mobile-nav-close" class="mobile-nav-close">×</div>
			<nav class="mobile-nav"><ul id="mobile-nav-list" class="mobile-nav-list"></ul></nav>
		</div>
		<div id="maincontent">
			<aside class="docs-sidebar" id="sidebar"></aside>
			<div class="docs-content"><div id="tabmenu" style="display:none"></div><div id="view"></div></div>
			<div class="docs-toc" id="toc-container"></div>
		</div>`}
		<footer><ul id="modemenu" style="display:none"></ul></footer>
		<script>
			const dict = ${dict};
			window._ = s => dict[s] || s;
			window.L = new LuCI(${JSON.stringify(env)});
			document.addEventListener('luci-loaded', () => {
				L.require('${bootstrap ? 'menu-bootstrap' : 'menu-limcore'}');
				L.require('view.${action.path.replaceAll('/', '.')}');
			});
		</script>
	</body></html>`;
}

async function fixture(browser, options = {}) {
	const { locale = 'ru', dark = true, width = 1440, height = 900, reducedMotion = 'no-preference', empty = false } = options;
	const context = await browser.newContext({ viewport: { width, height }, serviceWorkers: 'block', reducedMotion, colorScheme: dark ? 'dark' : 'light' });
	const page = await context.newPage(), state = router(empty ? defaults() : options.subscriptions ? subscriptionConfig() : exampleConfig(), options.promo), errors = [];
	const navigation = options.friendlyWrt ? friendlyWrtMenu() : menu;
	page.setDefaultTimeout(4500);
	page.on('pageerror', e => errors.push(e.message));
	await context.route('**/*', route => {
		const request = route.request(), url = new URL(request.url()), p = url.pathname;
		if (url.origin === origin) {
			if (p === '/cgi-bin/luci/admin/menu') return route.fulfill({ json: navigation });
			if (request.isNavigationRequest() && p === '/cgi-bin/luci/admin/status/overview')
				return route.fulfill({ contentType: 'text/html', body: '<title>LuCI</title>' });
			if (p === '/ubus') {
				const body = request.postDataJSON();
				return route.fulfill({ json: Array.isArray(body) ? body.map(state.rpc) : state.rpc(body) });
			}
			if (p === '/cgi-bin/cgi-download') return route.fulfill({ body: '' });
			if (p === '/cgi-bin/cgi-exec') {
				const command = new URLSearchParams(request.postData()).get('command');
				if (command === '/usr/share/limcore/scripts/core_mgmt.uc info')
					return route.fulfill({ json: {
						pkg_manager: 'apk', arch: 'x86_64', variant: 'full', lite_arch: 'amd64', tmp_free_kb: 131072, overlay_free_kb: 65536,
						singbox: { installed: true, version: '1.0', variant: 'full' }
					} });
				return route.fulfill({ body: '' });
			}
			if (request.isNavigationRequest() && p.startsWith(prefix))
				return route.fulfill({ contentType: 'text/html', body: html(p, locale, dark, options) });
			if (p.startsWith('/luci-static/')) {
				const assets = [path.join(openwrt, 'htdocs', p), path.join(openwrt, 'theme/htdocs', p)];
				if (p.startsWith('/luci-static/resources/')) assets.push(path.join(resources, p.slice('/luci-static/resources/'.length)));
				if (p.startsWith('/luci-static/bootstrap/')) assets.push(path.join(resources, '..', p.slice('/luci-static/'.length)));
				const file = assets.find(f => fs.statSync(f, { throwIfNoEntry: false })?.isFile());
				if (file) return route.fulfill({ path: file });
			}
		}
		errors.push('Unexpected request ' + url.origin + p);
		return route.abort();
	});
	const ready = async () => {
		await page.locator('#view :is(h2,.lc-home,.lc-dev-table,.lc-ov-power):visible').first().waitFor();
		await page.locator(options.bootstrap ? '#topmenu a' : '#sidebar .sidebar-nav').first().waitFor({ state: 'attached' });
		await page.evaluate(() => document.fonts.ready);
	};
	async function visit(route = '') {
		await page.goto(origin + prefix + (route && !route.startsWith('?') ? '/' : '') + route);
		await ready();
	}
	return { context, page, state, errors, ready, visit, close: () => context.close() };
}

async function launch() {
	if (!fs.existsSync(path.join(resources, 'luci.js')))
		throw new Error('Set LIMCORE_LUCI_RESOURCES to the extracted LuCI resources directory (see README.md).');
	const driver = process.env.LIMCORE_PLAYWRIGHT_CORE
		? path.resolve(process.env.LIMCORE_PLAYWRIGHT_CORE)
		: require.resolve('playwright-core', { paths: [__dirname, lab] });
	const { chromium } = require(driver);
	return chromium.launch({ channel: 'chrome', headless: true, args: ['--disable-gpu'] });
}

module.exports = { fixture, launch, lab };
