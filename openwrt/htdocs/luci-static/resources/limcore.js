/*
 * SPDX-License-Identifier: GPL-2.0-or-later
 * Copyright (C) 2024-2026 l_limon_l
 */

'use strict';
'require baseclass';
'require rpc';
'require uci';
'require ui';
'require view';
'require dom';
'require poll';
'require limcore.helpers as helpers';

const callOverviewInfo = rpc.declare({
	object: 'luci.limcore',
	method: 'overview_info',
	nobatch: true,
	expect: { '': {} }
});

const callGroupOrderSet = rpc.declare({
	object: 'luci.limcore', method: 'group_order_set', params: ['order'], expect: { '': {} }
});

// Headers and tabs use the same keys. A filtered view must keep the slots of
// groups it doesn't display (e.g. subscriptions between two local folders).
function groupReorder(keys, onSaved, fullOrder = keys) {
	let source, saving = false;
	const clear = () => {
		source?.classList.remove('dragging');
		source = null;
		document.querySelectorAll('.lc-group-head.drop,.lc-group-tabs .drop,.lc-folder.drop')
			.forEach(el => el.classList.remove('drop'));
	};
	async function move(from, to) {
		if (saving || from < 0 || to < 0 || to >= keys.length || from === to) return;
		const next = keys.slice();
		next.splice(to, 0, next.splice(from, 1)[0]);
		saving = true;
		try {
			let index = 0;
			const order = fullOrder.map(key => keys.includes(key) ? next[index++] : key);
			const result = await L.resolveDefault(callGroupOrderSet(order), {});
			if (result?.result !== true) {
				ui.addNotification(null, E('p', _('Could not save the order of the groups.')), 'error');
				return;
			}
			keys = next;
			fullOrder = order;
			onSaved(next);
		} finally {
			saving = false;
		}
	}
	return (el, key) => {
		if (keys.length < 2 || !keys.includes(key)) return;
		el.draggable = true;
		el.dataset.groupKey = key;
		el.title = _('Drag to change the order');
		el.addEventListener('dragstart', ev => {
			if (saving) { ev.preventDefault(); return; }
			source = el;
			ev.dataTransfer.effectAllowed = 'move';
			ev.dataTransfer.setData('text/plain', key);
			el.classList.add('dragging');
		});
		el.addEventListener('dragover', ev => {
			if (!source || source.dataset.groupKey === key) return;
			ev.preventDefault();
			el.classList.add('drop');
		});
		el.addEventListener('dragleave', () => el.classList.remove('drop'));
		el.addEventListener('dragend', clear);
		el.addEventListener('drop', ev => {
			if (!source) return;
			ev.preventDefault();
			const from = keys.indexOf(source.dataset.groupKey);
			clear();
			move(from, keys.indexOf(key));
		});
		el.addEventListener('keydown', ev => {
			if (!ev.altKey || !['ArrowLeft', 'ArrowRight'].includes(ev.key)) return;
			ev.preventDefault();
			const from = keys.indexOf(key);
			move(from, from + (ev.key === 'ArrowLeft' ? -1 : 1));
		});
	};
}

// Applying one option in LuCI applies all staged packages. Fail closed if
// the list cannot be read, even when LuCI's own indicator hides the error.
const callPendingChanges = rpc.declare({
	object: 'uci', method: 'changes', reject: true, expect: { changes: {} }
});

/* LuCI's own scripts carry ?v=<time the package database last changed>, so an update fetches
 * them anew. Files LimCore links itself carry the same, or the browser kept the previous
 * ui.css beside the new scripts after an update. */
const resourceQuery = L.env?.resource_version ? '?v=' + encodeURIComponent(L.env.resource_version) : '';

const nodeFlagCodes = new Set('ad ae af ag ai al am ao aq ar as at au aw ax az ba bb bd be bf bg bh bi bj bl bm bn bo bq br bs bt bv bw by bz ca cc cd cf cg ch ci ck cl cm cn co cp cr cu cv cw cx cy cz de dg dj dk dm do dz ec ee eg eh er es et eu fi fj fk fm fo fr ga gb gb-eng gb-sct gb-wls gd ge gf gg gh gi gl gm gn gp gq gr gs gt gu gw gy hk hm hn hr ht hu ic id ie il im in io iq ir is it je jm jo jp ke kg kh ki km kn kp kr kw ky kz la lb lc li lk lr ls lt lu lv ly ma mc md me mf mg mh mk ml mm mn mo mp mq mr ms mt mu mv mw mx my mz na nc ne nf ng ni nl no np nr nu nz om pa pc pe pf pg ph pk pl pm pn pr ps pt pw py qa re ro rs ru rw sa sb sc sd se sg sh si sj sk sl sm sn so sr ss st sv sx sy sz tc td tf tg th tj tk tl tm tn to tr tt tv tw tz ua ug um un us uy uz va vc ve vg vi vn vu wf ws xk xx ye yt za zm zw'.split(' '));

/* LimCore's look (limcore/ui.css) on every LimCore page, over whatever theme LuCI uses.
 * Every LimCore view loads this module, so this is the one place to put it. */
if (!document.getElementById('lc-ui-css')) {
	document.head.appendChild(E('link', { 'id': 'lc-ui-css', 'rel': 'stylesheet', 'href': L.resource('limcore/ui.css') + (resourceQuery || '?v=local') + '-classic8' }));
	document.body.classList.add('lc-ui');
}

const LOGO = '<svg width="32" height="32" viewBox="0 0 32 32" aria-hidden="true"><defs><linearGradient id="lc-ov-lg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#363636"/><stop offset="1" stop-color="#171717"/></linearGradient></defs><rect width="32" height="32" rx="9" fill="url(#lc-ov-lg)"/><path d="M16 6.5l7.5 3v6.2c0 4.6-3.2 8.2-7.5 9.8-4.3-1.6-7.5-5.2-7.5-9.8V9.5z" fill="#e6e6e6"/><path d="M12.3 16.1l2.6 2.6 5-5.2" fill="none" stroke="#171717" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>';

const localOptions = {
	accent: [ 'neutral', 'blue', 'green', 'orange', 'violet', 'rose' ],
	layout: [ 'classic', 'desktop' ],
	density: [ 'standard', 'compact' ],
	hints: [ 'auto', 'show', 'hide' ],
	'server-sort': [ 'original', 'ping', 'speed', 'name', 'protocol' ]
};

function desktopOption(key, value) {
	const choices = localOptions[key];
	let stored;
	try {
		if (choices.includes(value)) localStorage.setItem('lc-ui-' + key, value);
		stored = localStorage.getItem('lc-ui-' + key);
	} catch (e) {}
	const current = choices.includes(value) ? value : choices.includes(stored) ? stored : choices[0];
	document.body.setAttribute('data-lc-' + key, current);
	if (key === 'layout' && value) {
		const overview = document.querySelector('.lc-rail .lc-nav-overview');
		if (overview) {
			const label = current === 'classic' ? _('Overview') : _('Servers');
			overview.title = overview.lastElementChild.textContent = label;
			overview.setAttribute('aria-label', label);
		}
	}
	return current;
}

function pageHeading(title, parent, path) {
	const children = parent ? [
		E('a', { href: L.url('admin/vpn/limcore/' + (path || 'settings')) }, parent),
		E('span', { 'class': 'lc-separator', 'aria-hidden': 'true' }, '›')
	] : [];
	children.push(E('span', { 'class': 'lc-page-name' }, title));
	return E('h2', { 'class': 'lc-page-heading' }, children);
}

// A deep link should scroll the app, leaving the router header and the
// "Back to LuCI" link in place. Narrow layouts use the document scroller.
function revealField(field) {
	const view = field.closest('.lc-desktop > #view');
	if (!view || getComputedStyle(view).overflowY === 'visible') {
		field.scrollIntoView({ block: 'center' });
		return;
	}
	const box = field.getBoundingClientRect();
	view.scrollTop += box.top - view.getBoundingClientRect().top + (box.height - view.clientHeight) / 2;
	const visible = field.getBoundingClientRect();
	if (visible.bottom > window.innerHeight || visible.top < 0)
		field.scrollIntoView({ block: 'nearest' });
}

/* Fold rows in place. LuCI still owns their nodes, validation and dependencies. */
function foldRows(pane, groups) {
	if (pane.querySelector(':scope > .lc-fold')) return;
	const rows = Array.from(pane.children).filter((row) => row.classList.contains('cbi-value'));
	const blocks = [];
	for (const row of rows) {
		const key = row.getAttribute('data-name');
		if (groups[key]) blocks.push({ title: groups[key], fields: [] });
		if (blocks.length) blocks[blocks.length - 1].fields.push(row);
	}
	for (const { title, fields } of blocks) {
		const button = E('button', { type: 'button', 'class': 'lc-fold', 'aria-expanded': 'true' }, title);
		fields[0].before(button);
		const expand = (open) => {
			button.setAttribute('aria-expanded', String(open));
			for (const field of fields) field.classList.toggle('lc-folded', !open);
		};
		button.addEventListener('click', () => expand(button.getAttribute('aria-expanded') !== 'true'));
		const update = () => {
			const visible = fields.filter((field) => !field.classList.contains('hidden') && field.style.display !== 'none');
			button.hidden = !visible.length;
			for (const field of fields) {
				field.classList.toggle('lc-first', visible[0] === field);
				field.classList.toggle('lc-last', visible[visible.length - 1] === field);
			}
			if (fields.some((field) => field.querySelector('.cbi-input-invalid'))) expand(true);
		};
		const observer = new MutationObserver(update);
		for (const field of fields)
			observer.observe(field, { attributes: true, subtree: true, attributeFilter: [ 'class', 'style' ] });
		update();
	}
}

function prepareForm(node, menu, onPage, shared) {
	if (menu.classList.contains('lc-pages')) return;
	menu.classList.add('lc-pages');
	const heading = node.querySelector('h2');
	const home = heading?.textContent;
	const group = menu.nextElementSibling;
	for (const radio of group.querySelectorAll('[data-name="ping_type"] .cbi-radio')) {
		const label = radio.querySelector('label');
		const text = radio.querySelector('span');
		if (label && text) {
			// LuCI's original span forwards a click through two previous siblings.
			// Let the native label handle pointer and keyboard activation instead.
			label.textContent = text.textContent;
			text.remove();
			radio.querySelector('input')?.setAttribute('aria-label', text.textContent);
		}
	}
	const sections = {
		routing: { main_node: _('Best node'), main_udp_node: _('UDP traffic'), no_proxy_torrents: _('General settings'), proxy_mode: _('Tunnel') },
		subscription: { auto_update: _('Update schedule'), subscription_url: _('Sources'), allow_insecure: _('Connection'), _update_subscriptions: _('Actions') },
		dns_main: { dns_through_vpn: _('Resolvers'), secure_dns_server: _('Secure DNS') }
	};
	for (const pane of group.children) {
		const key = pane.getAttribute('data-tab');
		if ((shared || onPage.includes(key)) && sections[key]) foldRows(pane, sections[key]);
	}
	const refresh = () => {
		const count = Array.from(menu.children).filter((li) => onPage.includes(li.dataset.tab) && li.style.display !== 'none').length;
		menu.hidden = count < 2;
		const active = menu.querySelector(':scope > li.cbi-tab');
		if (!active || !heading) return;
		const key = active.getAttribute('data-tab');
		if (!onPage.includes(key)) return;
		for (const tab of menu.querySelectorAll(':scope > li > a')) {
			if (tab.parentElement === active) tab.setAttribute('aria-current', 'page');
			else tab.removeAttribute('aria-current');
		}
		heading.classList.add('lc-page-heading');
		if (heading.dataset.lcTab === key) return;
		heading.dataset.lcTab = key;
		const title = key === 'ping' ? pageHeading(_('Ping settings'), _('Settings')) :
			key === 'access' ? pageHeading(home, _('Devices'), 'devices/control') :
			onPage.includes('node') ? pageHeading(key === 'subscription' ? _('Subscriptions') :
				_('Own nodes and folders'), _('Servers'), 'overview') : pageHeading(shared ? shared.current.title : home);
		heading.replaceChildren(...title.childNodes);
	};
	refresh();
	new MutationObserver(refresh).observe(menu, { subtree: true, attributes: true, attributeFilter: ['class', 'style'] });
}

function settingsHeading(node) {
	const heading = node.querySelector('h2');
	if (heading && !heading.classList.contains('lc-page-heading'))
		heading.replaceWith(pageHeading(heading.textContent, _('Settings')));
	return node;
}

function navSection() {
	const query = new URLSearchParams(location.search);
	const path = location.pathname.split('/').filter(Boolean).pop();
	const current = ({ limcore: 'overview', system: 'core' })[path] || path;
	return ({
		overview: query.get('panel') === 'stats' ? 'stats' : 'overview',
		node: query.get('tab') === 'ping' ? 'settings' : 'overview',
		routing: 'routing', dns: 'dns', devices: 'devices', control: 'devices', access: 'devices',
		support: 'support', core: query.get('panel') === 'logs' ? 'settings' : 'support'
	})[current] || 'settings';
}

// Keep LuCI's view and form footer together, leaving dialogs and notices outside.
function mountDesktop(view) {
	const url = (path) => L.url('admin/vpn/limcore/' + path);
	for (const key of Object.keys(localOptions)) desktopOption(key);
	const section = navSection();
	const icons = {
		menu: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM9 4v16m5-11 3 3-3 3',
		routing: 'M6 20v-3a5 5 0 0 1 5-5h2a5 5 0 0 0 5-5V3m-4 4 4-4 4 4M6 12V3M2 7l4-4 4 4',
		dns: 'M5 3h14a2 2 0 0 1 2 2v5H3V5a2 2 0 0 1 2-2ZM3 14h18v5a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2ZM7 6.5h1M7 17.5h1',
		devices: 'M10 17H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v1M8 17v4M5 21h5M15 9h5a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-5a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2ZM17 18h1',
		overview: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M2 12h20M12 2Q3 12 12 22Q21 12 12 2',
		settings: 'M10 2h4l1 3 2 1 3-.5 2 3.5-2 2v2l2 2-2 3.5-3-.5-2 1-1 3h-4l-1-3-2-1-3 .5L2 15l2-2v-2L2 9l2-3.5 3 .5 2-1ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
		stats: 'M2 12h5l3-9 4 18 3-9h5',
		support: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M12 11v5m0-9v.4'
	};
	const item = (id, label, href) => {
		const icon = E('span', { 'aria-hidden': 'true' });
		icon.innerHTML = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="' + icons[id] + '"/></svg>';
		return E(href ? 'a' : 'button', {
			'class': 'lc-nav-' + id, 'aria-label': label, title: label,
			'aria-current': section === id ? 'page' : null,
			...(href ? { href } : { type: 'button' })
		}, [ icon, E('span', {}, label) ]);
	};
	const toggle = item('menu', _('Navigation'), null);
	const rail = E('nav', { 'class': 'lc-rail', 'aria-label': 'LimCore' }, [
		toggle,
		item('overview', document.body.dataset.lcLayout === 'classic' ? _('Overview') : _('Servers'), url('overview')),
		item('routing', _('Routing'), url('routing') + '?tab=routing'),
		item('dns', _('DNS'), url('dns') + '?tab=dns_main'),
		item('devices', _('Devices'), url('devices/control')),
		item('stats', _('Statistics'), url('overview') + '?panel=stats'),
		item('settings', _('Settings'), url('settings')),
		item('support', _('About'), url('system/support'))
	]);
	const shell = E('div', { 'class': 'lc-desktop' }, [ rail ]);
	// Bootstrap has no surface variables. Sample the original page before
	// wrapping the view, keeping opaque surfaces for sticky rows.
	const ink = getComputedStyle(view).color;
	let bg = '';
	for (let el = view; el; el = el.parentElement) {
		const color = getComputedStyle(el).backgroundColor;
		if (color.startsWith('rgb(')) { bg = color; break; }
	}
	document.body.style.setProperty('--lc-host-ink', ink);
	document.body.style.setProperty('--lc-host-bg', bg || 'Canvas');
	// Other LuCI themes may not expose LimCore's data-darkmode attribute.
	if (!document.documentElement.hasAttribute('data-darkmode')) {
		const rgb = ink.match(/\d+/g);
		if (rgb) document.body.classList.toggle('lc-dark', +rgb[1] > 145);
	}
	// Keep LuCI's brand, navigation, indicators and mobile menu intact.
	const logo = E('span', { 'aria-hidden': 'true' });
	logo.innerHTML = LOGO.replaceAll('lc-ov-lg', 'lc-panel-lg');
	const bar = E('div', { 'class': 'lc-panel-bar' }, [
		logo, E('strong', {}, 'LimCore'),
		E('a', { href: L.url('admin/status/overview'), 'class': 'lc-back-router' }, [
			E('span', { 'aria-hidden': 'true' }, '←'), _('Back to LuCI')
		])
	]);
	const panel = E('div', { 'class': 'lc-panel' }, [bar, shell]);
	view.before(panel);
	shell.appendChild(view);

	// LuCI themes vary in header height, breadcrumbs and wrapping. Measure
	// the document offset, so wheel scrolling cannot resize the panel itself.
	let layoutFrame;
	const measure = () => {
		layoutFrame = 0;
		if (document.body.dataset.lcLayout !== 'classic') return;
		const top = Math.ceil(view.getBoundingClientRect().top + window.scrollY);
		const footer = panel.closest('.docs-content') && document.querySelector('#maincontent + footer');
		const bottom = footer && window.innerWidth >= 1024 && window.innerHeight >= 640
			? Math.ceil(footer.getBoundingClientRect().height) + 10 : 18;
		const room = window.innerHeight - top - bottom;
		shell.style.setProperty('--lc-room', Math.max(0, room) + 'px');
		shell.classList.toggle('lc-bounded', panel.clientWidth > 740 && room >= 380);
	};
	const scheduleLayout = () => {
		if (!layoutFrame) layoutFrame = requestAnimationFrame(measure);
	};
	const layoutObserver = new ResizeObserver(scheduleLayout);
	for (const part of [bar, rail, document.querySelector('body > header'), document.querySelector('body > footer')])
		if (part) layoutObserver.observe(part);
	window.addEventListener('resize', scheduleLayout);
	document.getElementById('lc-ui-css')?.addEventListener('load', scheduleLayout);
	measure();
	// Older menu-limcore themes defer a tab click until animationend on the
	// first active pane in the whole map. That can be a hidden, nested tab
	// which will never animate. Use the theme's own opt-out for our forms.
	document.addEventListener('click', (event) => {
		if (event.target.closest?.('#view .cbi-tabmenu li a')) event._tabAnimBypass = true;
	}, true);
	const expand = (value) => {
		shell.classList.toggle('expanded', value);
		toggle.setAttribute('aria-expanded', String(value));
	};
	let compact = panel.clientWidth <= 980;
	let expanded = true;
	try { expanded = localStorage.getItem('lc-rail') !== '0'; } catch (e) {}
	expand(expanded && !compact);
	new ResizeObserver(([entry]) => {
		const next = entry.contentRect.width <= 980;
		if (next !== compact) expand(!next && expanded);
		compact = next;
	}).observe(panel);
	toggle.addEventListener('click', () => {
		expand(!shell.classList.contains('expanded'));
		if (compact) return;
		expanded = shell.classList.contains('expanded');
		try { localStorage.setItem('lc-rail', expanded ? '1' : '0'); } catch (e) {}
	});
	// On narrow panels the open rail covers part of the view.
	const collapseOutside = (event) => {
		if (compact && !rail.contains(event.target)) expand(false);
	};
	document.addEventListener('pointerdown', collapseOutside);
	document.addEventListener('focusin', collapseOutside);
	rail.addEventListener('keydown', (event) => {
		if (event.key === 'Escape' && compact && shell.classList.contains('expanded')) {
			expand(false);
			toggle.focus();
		}
	});
}

const desktopView = document.getElementById('view');
if (desktopView && !desktopView.closest('.lc-desktop')) {
	if (!/LimCore/i.test(document.title))
		document.title = [document.title, 'LimCore'].filter(Boolean).join(' | ');
	// Older menu trees survive a package upgrade in LuCI's session cache.
	const tabs = document.getElementById('tabmenu');
	if (tabs) tabs.hidden = true;
	ui.menu.load().then(tree => {
		const app = tree?.children?.admin?.children?.vpn?.children?.limcore;
		if (app?.children?.overview?.title) ui.menu.flushCache?.();
	}).catch(() => {});
	mountDesktop(desktopView);
}

function loadError(message) {
	return E('section', { 'class': 'lc-load-error', role: 'alert' }, [
		E('h2', {}, _('Could not open LimCore')),
		E('p', {}, message),
		E('button', { type: 'button', 'class': 'btn', click: () => location.reload() }, _('Try again'))
	]);
}

const callConfigPage = rpc.declare({
	object: 'luci.limcore.config', method: 'page', params: ['offset'],
	reject: true, nobatch: true
});

const callConfigChanges = rpc.declare({
	object: 'uci', method: 'changes', params: ['config'], reject: true, nobatch: true
});
const callConfigSection = rpc.declare({
	object: 'uci', method: 'get', params: ['config', 'section'], reject: true
});

// rpcd can keep pending edits in a private directory unrelated to the session ID.
// Read them through LuCI's own UCI API. Only fetch sections whose contents changed,
// so large node lists never need to fit in one ubus response.
async function stagedConfig(values) {
	const { changes } = await callConfigChanges('limcore');
	if (!Array.isArray(changes)) throw new Error('Invalid LimCore change list');
	if (!changes.length) return values;

	const names = Object.keys(values).sort((a, b) => values[a]['.index'] - values[b]['.index']);
	const dirty = new Set();
	for (const change of changes) {
		const [action, sid, arg] = change;
		const at = names.indexOf(sid);
		if (action === 'remove' && change.length === 2) {
			if (at >= 0) names.splice(at, 1);
			dirty.delete(sid);
		} else if (action === 'order') {
			if (at >= 0) {
				names.splice(at, 1);
				names.splice(arg, 0, sid);
			}
		} else if (action === 'rename' && change.length === 3) {
			if (at >= 0) names.splice(at, 1, arg);
			dirty.delete(sid);
			dirty.add(arg);
		} else {
			if (at < 0) names.push(sid);
			dirty.add(sid);
		}
	}
	const changed = [...dirty];
	for (let i = 0; i < changed.length; i += 8) {
		await Promise.all(changed.slice(i, i + 8).map(async sid => {
			const section = (await callConfigSection('limcore', sid))?.values;
			if (section?.['.name'] !== sid || !section['.type'])
				throw new Error('LimCore configuration changed');
			values[sid] = section;
		}));
	}
	return Object.fromEntries(names.map((sid, i) => [sid, { ...values[sid], '.index': i }]));
}

// Do not return a partial or mixed configuration to a form. LuCI caches the
// resolved object and can otherwise treat missing sections as new defaults.
async function loadConfigPages() {
	const pieces = [];
	let offset = 0, revision, total;
	do {
		const result = await callConfigPage(offset);
		if (result?.error === 'missing') throw new Error('Missing LimCore configuration');
		if (result?.error === 'changed') throw new Error('LimCore configuration changed');
		if (typeof result?.data !== 'string' || typeof result.revision !== 'string' ||
		    !Number.isSafeInteger(result.next) || !Number.isSafeInteger(result.total) ||
		    result.next <= offset || result.next > result.total ||
		    new TextEncoder().encode(result.data).length !== result.next - offset)
			throw new Error('Invalid LimCore configuration page');
		if (offset && (result.revision !== revision || result.total !== total))
			throw new Error('LimCore configuration changed');
		revision = result.revision;
		total = result.total;
		offset = result.next;
		pieces.push(result.data);
		const spinner = document.querySelector('#view .spinning');
		if (spinner && offset < total)
			spinner.textContent = _('Loading settings… %d%%').format(Math.floor(offset * 100 / total));
	} while (offset < total);
	const base = JSON.parse(pieces.join(''));
	if (!base || typeof base !== 'object' || Array.isArray(base))
		throw new Error('Invalid LimCore configuration');
	const values = await stagedConfig(base);
	if (values.config?.['.name'] !== 'config' || !values.config['.type'])
		throw new Error('Missing LimCore configuration');
	return values;
}

// uci.save() also unloads and re-reads changed packages. Route only LimCore
// reads through the bounded transport for the lifetime of this view, keeping
// LuCI's own cache, staging, validation, writes and other packages intact.
if (desktopView) {
	const load = uci.callLoad;
	uci.callLoad = function(name) {
		return name === 'limcore' ? loadConfigPages() : load.apply(this, arguments);
	};
}

// Only retry the initial read, never a save, an init action or a loaded form.
async function readConfig() {
	for (let attempt = 0; ; attempt++) {
		try {
			await uci.load('limcore');
			return uci.get('limcore', 'config') ? null : _('The LimCore configuration is missing.');
		} catch (err) {
			const reason = String(err?.message || err);
			if (reason === 'Missing LimCore configuration') return _('The LimCore configuration is missing.');
			if (/ubus code 6\b|access denied|permission denied|HTTP error 403/i.test(reason))
				return _('LuCI could not read the LimCore settings. Check your account permissions.');
			const changed = reason === 'LimCore configuration changed';
			if (!changed && !/timed? ?out|aborted by browser|No related RPC reply|ubus code 7\b/i.test(reason))
				return _('LuCI could not read the LimCore settings.');
			if (attempt || document.hidden)
				return changed ? _('Settings changed during loading. Please try again.')
					: _('The router did not respond. Check the connection and try again.');
			// LuCI caches even a rejected load. No editor exists at this point.
			uci.unload('limcore');
			const spinner = document.querySelector('#view .spinning');
			if (spinner) spinner.textContent = _('Waiting for the router. Retrying…');
			await new Promise(resolve => setTimeout(resolve, 1200));
		}
	}
}

// LuCI normally constructs a view once per document. Load its module once,
// then give each visit fresh controller state and a bounded polling lifetime.
const routes = new Map(Object.entries({
	'': 'overview', overview: 'overview', routing: 'routing', dns: 'dns',
	devices: 'devices', 'devices/control': 'devices', 'devices/access': 'access',
	node: 'node', settings: 'preferences', system: 'status', 'system/core': 'status',
	'system/support': 'support', 'system/server': 'server', 'system/diagnostics': 'diagnostics'
}));
const basePath = desktopView && L.url('admin/vpn/limcore');
const timers = new Set();
let started = false, pending = false, revision = 0, sharedRoute = null;

function routeFor(url) {
	if (url.origin !== location.origin || url.hash ||
	    (url.pathname !== basePath && !url.pathname.startsWith(basePath + '/'))) return;
	return routes.get(url.pathname.slice(basePath.length + 1).replace(/\/$/, ''));
}

function pagePoll(fn, interval) {
	timers.add(fn);
	poll.add(fn, interval);
}

function leaveView() {
	for (const fn of timers) poll.remove(fn);
	timers.clear();
	sharedRoute = null;
}

function appView(options) {
	return view.extend({
		...options,
		__init__() {
			// L.require also constructs the module during later navigations.
			if (started) return;
			started = true;
			dom.content(desktopView, E('div', { 'class': 'spinning' }, _('Loading view…')));
			if (window.L.loaded) queueMicrotask(() => openView(this));
			else document.addEventListener('luci-loaded', () => openView(this), { once:true });
		}
	});
}

async function openView(initial) {
	const id = ++revision;
	const target = routeFor(new URL(location.href));
	const section = navSection();
	for (const link of document.querySelectorAll('.lc-rail a')) {
		if (link.classList.contains('lc-nav-' + section)) link.setAttribute('aria-current', 'page');
		else link.removeAttribute('aria-current');
	}
	if (!initial && !pending && sharedRoute && (target === 'routing' || target === 'dns')) {
		sharedRoute(target);
		return;
	}
	if (pending) return; // The outstanding render will start the latest destination.
	pending = true;
	leaveView();
	desktopView.setAttribute('aria-busy', 'true');
	desktopView.inert = true;
	try {
		const mod = initial || await L.require('view.limcore.' + target);
		if (id !== revision) return;
		const controller = Object.create(mod);
		if (!initial) uci.unload('limcore');
		const data = await controller.load();
		if (id !== revision) return;
		const nodes = await controller.render(data);
		if (id !== revision) return;
		dom.content(desktopView, nodes);
		dom.append(desktopView, controller.addFooter());
		desktopView.scrollTop = 0;
		if (!initial && desktopView.getBoundingClientRect().top < 0)
			desktopView.closest('.lc-desktop').scrollIntoView({ block:'start' });
	} catch (error) {
		leaveView();
		dom.content(desktopView, loadError(_('LuCI could not read the LimCore settings.')));
		console.error(error);
	} finally {
		pending = false;
		desktopView.inert = false;
		desktopView.removeAttribute('aria-busy');
		if (id !== revision) {
			leaveView();
			openView();
		}
	}
}

if (desktopView) {
	desktopView.closest('.lc-panel').addEventListener('click', e => {
		const a = e.target.closest('a[href]');
		if (!a || !started || e.defaultPrevented || e.button || e.metaKey || e.ctrlKey || e.altKey || e.shiftKey ||
		    a.target || a.getAttribute('href').startsWith('#') || a.hasAttribute('download') || !routeFor(new URL(a.href))) return;
		e.preventDefault();
		if (a.href === location.href) {
			desktopView.scrollTop = 0;
			return;
		}
		history.pushState(null, '', a.href);
		openView();
	});
	window.addEventListener('popstate', () => {
		if (routeFor(new URL(location.href))) openView();
	});
}

function configView(page) {
	return appView({
		...page,
		async load() {
			// These views only read feature flags, host hints or live device data
			// in load(). Rendering and every write still await a complete map.
			const [error, data] = await Promise.all([ readConfig(), page.load?.call(this) ]);
			if (error) return { error };
			return { data };
		},
		render(result) {
			if (result.error) {
				this.handleSave = this.handleSaveApply = this.handleReset = null;
				return loadError(result.error);
			}
			return page.render.call(this, result.data);
		}
	});
}

function renderNodeLabel(value) {
	const text = String(value == null ? '' : value);
	const children = [];
	const flags = /[\u{1f1e6}-\u{1f1ff}]{2}|\u{1f3f4}[\u{e0061}-\u{e007a}]+\u{e007f}/gu;
	let at = 0, match;
	while ((match = flags.exec(text)) != null) {
		children.push(text.slice(at, match.index));
		const points = [...match[0]].map((c) => c.codePointAt(0));
		let code = points.length === 2
			? points.map((p) => String.fromCharCode(p - 0x1f1e6 + 97)).join('')
			: points.slice(1, -1).map((p) => String.fromCharCode(p - 0xe0000)).join('');
		if (/^gb(eng|sct|wls)$/.test(code)) code = 'gb-' + code.slice(2);
		if (nodeFlagCodes.has(code)) {
			const ns = 'http://www.w3.org/2000/svg';
			const svg = document.createElementNS(ns, 'svg');
			svg.setAttribute('class', 'lc-node-flag');
			svg.setAttribute('viewBox', '0 0 512 512');
			svg.setAttribute('role', 'img');
			svg.setAttribute('aria-label', code.toUpperCase());
			svg.setAttribute('style', 'display:inline-block;vertical-align:middle;width:1.1em;height:1.1em;max-width:none;margin-right:.15em');
			const use = document.createElementNS(ns, 'use');
			use.setAttribute('href', L.resource('limcore/flags/flags.svg') + resourceQuery + '#' + code);
			svg.appendChild(use);
			children.push(svg);
		} else children.push(match[0]);
		at = flags.lastIndex;
	}
	children.push(text.slice(at));
	return E('span', { 'class': 'lc-node-label' }, children);
}

/* Flags in any text of LimCore's pages are drawn from the sprite as renderNodeLabel does: Windows
 * has no flag emoji and shows "FI" in a box. A <select>'s options can hold text only, so there
 * the flag is dropped where the system cannot draw it. */
const FLAG_RE = /[\u{1f1e6}-\u{1f1ff}]{2}|\u{1f3f4}[\u{e0061}-\u{e007a}]+\u{e007f}/u;
const FLAG_RE_ALL = /[\u{1f1e6}-\u{1f1ff}]{2}\s?|\u{1f3f4}[\u{e0061}-\u{e007a}]+\u{e007f}\s?/gu;
const flagEmoji = (() => {
	try {
		const c = document.createElement('canvas');
		c.width = c.height = 32;
		const x = c.getContext('2d', { willReadFrequently: true });
		x.textBaseline = 'top';
		x.font = '24px sans-serif';
		x.fillText('\u{1f1eb}\u{1f1ee}', 0, 0);
		const d = x.getImageData(0, 0, 32, 32).data;
		for (let i = 0; i < d.length; i += 4)
			if (d[i + 3] > 128 && (Math.abs(d[i] - d[i + 1]) > 40 || Math.abs(d[i + 1] - d[i + 2]) > 40))
				return true;
		return false;
	} catch (e) { return true; }
})();

function flagScan(root) {
	const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
		acceptNode: (n) => (FLAG_RE.test(n.data) &&
			!n.parentElement?.closest('option, select, textarea, script, style, svg, .lc-node-label, [contenteditable]'))
			? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT
	});
	const found = [];
	while (walker.nextNode()) found.push(walker.currentNode);
	for (const n of found) n.replaceWith(renderNodeLabel(n.data));
	if (!flagEmoji)
		for (const o of root.querySelectorAll('option'))
			if (FLAG_RE.test(o.text)) o.text = o.text.replace(FLAG_RE_ALL, '');
}

// Keep help beside its label, outside the label's click target. LuCI and
// menu-limcore place descriptions in different columns, sometimes after paint.
let helpId = 0;
const hintSelector = '.cbi-value-description, .cbi-section-descr, .cbi-map-descr, .lc-ui-hint';
function prepareHints(root) {
	const mode = document.body.dataset.lcHints;
	for (const hint of root.querySelectorAll(hintSelector)) {
		if (hint.dataset.lcHint || hint.closest('table') || hint.querySelector('input, button, select')) continue;
		const row = hint.closest('.cbi-value');
		const warning = hint.querySelector('strong, .warning, .alert') ||
			['proxy_mode', 'allow_insecure', 'insecure', '_update_subscriptions'].includes(row?.dataset.name);
		if (warning) {
			hint.dataset.lcHint = 'warning';
			continue;
		}
		const text = hint.textContent.trim();
		if (!text) continue;
		hint.dataset.lcHint = 'plain';
		if (mode !== 'auto' || (text.length < 95 && !hint.querySelector('br'))) continue;
		const title = row?.querySelector(':scope > label.cbi-value-title');
		const heading = hint.closest('.lc-ui-row')?.querySelector('.k > .t') ||
			(hint.closest('.lc-core-info') || hint.closest('.lc-ui-block'))?.previousElementSibling?.closest('h3') ||
			(hint.classList.contains('lc-dev-intro') ? root.querySelector('.lc-page-heading') : null);
		const name = title ? Array.from(title.childNodes).filter(n => n !== hint).map(n => n.textContent).join('').trim()
			: heading?.textContent.trim();
		const label = name ? _('Help for %s').format(name) : _('More information');
		hint.id ||= 'lc-hint-' + (++helpId);
		hint.dataset.lcHint = 'collapsed';
		const control = E('button', {
			type: 'button', 'class': 'lc-info', 'aria-label': label, title: label,
			'aria-expanded': 'false', 'aria-controls': hint.id,
			click: () => {
				const open = hint.dataset.lcHint === 'collapsed';
				hint.dataset.lcHint = open ? 'open' : 'collapsed';
				control.setAttribute('aria-expanded', String(open));
			}
		}, [ E('span', { 'aria-hidden': 'true' }, 'i') ]);
		if (title) {
			// LuCI normally forwards the click through the adjacent field. Once
			// the help button sits beside the label, bind it to the real input.
			const input = row.querySelector('.cbi-value-field input[data-widget-id]');
			if (input?.id && input.dataset.widgetId === title.htmlFor) title.htmlFor = input.id;
			const group = E('div', { 'class': 'cbi-value-title lc-help' });
			title.before(group);
			group.append(title, control, hint);
		} else if (heading) heading.append(control);
		else {
			control.classList.add('lc-info-link');
			control.append(label);
			hint.before(control);
		}
	}
}

// LuCI forwards title clicks from a widget ID to a generated input ID.
// Give the input an accessible name without triggering a second native click.
function bindControls(root) {
	const titleOf = (control) => control.closest('.cbi-value')?.querySelector(':scope > label.cbi-value-title, :scope > .lc-help > label');
	const labelOf = (title) => Array.from(title?.childNodes || [])
		.filter((n) => !n.matches?.('.cbi-value-description')).map((n) => n.textContent).join('').trim();
	for (const input of root.querySelectorAll('.cbi-checkbox > input[id][data-widget-id]:not([aria-label])')) {
		const title = titleOf(input);
		if (!title || title.htmlFor !== input.dataset.widgetId) continue;
		const label = labelOf(title);
		if (label) input.setAttribute('aria-label', label);
	}
	// The LimCore theme replaces native selects with a keyboard-operated popup.
	// Expose the same name, selection and expanded state on the visible control.
	for (const box of root.querySelectorAll('select + .outline-select:not([role])')) {
		const select = box.previousElementSibling;
		const panel = box.querySelector('.outline-select-panel');
		if (!panel) continue;
		const name = select.getAttribute('aria-label') || labelOf(titleOf(select));
		if (!name) continue;
		box.setAttribute('role', 'combobox');
		box.setAttribute('aria-label', name);
		panel.setAttribute('role', 'listbox');
		panel.id ||= 'lc-options-' + (++listId);
		box.setAttribute('aria-controls', panel.id);
		const sync = () => {
			box.setAttribute('aria-expanded', String(box.classList.contains('open')));
			box.setAttribute('aria-disabled', String(select.disabled));
			box.tabIndex = select.disabled ? -1 : 0;
			for (const item of panel.querySelectorAll('.outline-select-option')) {
				item.setAttribute('role', 'option');
				item.setAttribute('aria-selected', String(item.classList.contains('selected')));
			}
		};
		const observer = new MutationObserver(sync);
		observer.observe(box, { subtree: true, childList: true, attributes: true, attributeFilter: ['class'] });
		observer.observe(select, { attributes: true, attributeFilter: ['disabled'] });
		sync();
	}
}
let listId = 0;

/* The device list has a sliding highlight that follows pointer and keyboard focus. */
const SLIDE_BARS = [
	{ bar: '.lc-dev-list', item: ':scope > .lc-dev-node', current: ':scope > .lc-dev-node.on' }
];
const slideReduce = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
const slideHover = window.matchMedia?.('(hover: hover) and (pointer: fine)').matches;

function slideAttach(bar, spec) {
	bar.classList.add('lc-has-slide');
	const pill = E('span', { 'class': 'lc-slide-pill', 'aria-hidden': 'true' });
	bar.appendChild(pill);
	let under = null, shown = false, hovering = null;
	const items = () => [...bar.querySelectorAll(spec.item)];
	const place = (el, instant) => {
		if (under && under !== el) under.removeAttribute('data-under');
		under = el;
		if (!el || !el.offsetWidth) { pill.style.opacity = '0'; shown = false; return; }
		el.setAttribute('data-under', '');
		const jump = instant || !shown || slideReduce;
		if (jump) pill.style.transition = 'none';
		pill.style.width = el.offsetWidth + 'px';
		pill.style.height = el.offsetHeight + 'px';
		pill.style.transform = 'translate(' + el.offsetLeft + 'px,' + el.offsetTop + 'px)';
		pill.style.borderRadius = getComputedStyle(el).borderRadius;
		pill.classList.toggle('cur', el === bar.querySelector(spec.current));
		pill.style.opacity = '1';
		if (jump) { void pill.offsetWidth; pill.style.transition = ''; }
		shown = true;
	};
	/* Reveal a new choice once and leave manual scrolling alone. */
	let shownCur = null;
	const reveal = (cur) => {
		if (!cur || cur === shownCur || !cur.offsetWidth || bar.scrollWidth <= bar.clientWidth + 1) return;
		shownCur = cur;
		const left = cur.offsetLeft, right = left + cur.offsetWidth;
		if (left < bar.scrollLeft || right > bar.scrollLeft + bar.clientWidth)
			bar.scrollLeft = Math.max(0, left - (bar.clientWidth - cur.offsetWidth) / 2);
	};
	const rest = (instant) => {
		const cur = bar.querySelector(spec.current);
		place(hovering || cur, instant);
		reveal(cur);
	};
	if (slideHover) {
		bar.addEventListener('pointerover', (ev) => {
			const it = items().find((x) => x.contains(ev.target));
			if (it && it !== hovering) { hovering = it; place(it); }
		});
		bar.addEventListener('pointerleave', () => { hovering = null; rest(); });
	}
	bar.addEventListener('focusin', (ev) => {
		const it = items().find((x) => x.contains(ev.target));
		if (it) place(it);
	});
	bar.addEventListener('focusout', (ev) => { if (!bar.contains(ev.relatedTarget)) rest(); });
	/* The chosen item changes (a click, a page redraw) or items come and go. */
	let queued = false;
	new MutationObserver((records) => {
		if (records.every((r) => r.target === pill)) return;
		if (hovering && !bar.contains(hovering)) hovering = null;
		if (pill.parentNode !== bar) bar.appendChild(pill);
		if (!queued) { queued = true; requestAnimationFrame(() => { queued = false; rest(); }); }
	}).observe(bar, { subtree: true, childList: true, attributes: true, attributeFilter: [ 'class' ] });
	/* Measured again whenever the bar's size changes: ui.css arrives after the first
	 * measure, and a pill sized by the theme's bare tabs overflowed the bar. */
	if (window.ResizeObserver) new ResizeObserver(() => rest(true)).observe(bar);
	else window.addEventListener('resize', () => rest(true));
	document.getElementById('lc-ui-css')?.addEventListener('load', () => rest(true), { once:true });
	document.fonts?.ready?.then(() => rest(true));
	rest(true);
}

function slideScan() {
	for (const spec of SLIDE_BARS)
		for (const bar of document.querySelectorAll(spec.bar))
			if (!bar.classList.contains('lc-has-slide')) slideAttach(bar, spec);
}

if (!window.__lcSlide) {
	window.__lcSlide = true;
	const pending = new Set();
	const refresh = () => {
		slideScan();
		for (const root of pending) {
			flagScan(root);
			bindControls(root);
			prepareHints(root);
		}
		pending.clear();
	};
	// Ignore LuCI menus, status indicators and other changes outside the app.
	new MutationObserver((mutations) => {
		for (const { target, addedNodes } of mutations) {
			if (!addedNodes.length) continue;
			const root = target.closest?.('#view, #modal_overlay') ||
				Array.from(addedNodes).find((n) => n.id === 'modal_overlay');
			if (!root) continue;
			if (!pending.size) requestAnimationFrame(refresh);
			pending.add(root);
		}
	}).observe(document.body, { childList: true, subtree: true });
	if (desktopView) pending.add(desktopView);
	refresh();
}

/* Keep LuCI's current modal (e.g. a node editor) intact underneath the question. */
function ask(message, action) {
	if (document.getElementById('lc-confirm')) return Promise.resolve(false);
	return new Promise(resolve => {
		const cancel = E('button', { type:'button', autofocus:'' }, [ _('Cancel') ]);
		const accept = E('button', { type:'button', class:'lc-accept' }, [ action ]);
		const dialog = E('dialog', {
			id:'lc-confirm', 'aria-labelledby':'lc-question'
		}, [
			E('strong', {}, [ 'LimCore' ]),
			E('p', { id:'lc-question' }, [ message ]),
			E('div', {}, [ cancel, accept ])
		]);
		function finish(accepted) {
			window.removeEventListener('popstate', dismiss);
			dialog.close();
			dialog.remove();
			resolve(accepted);
		}
		const dismiss = () => finish(false);
		cancel.onclick = dismiss;
		accept.onclick = () => finish(true);
		dialog.addEventListener('cancel', dismiss);
		document.body.appendChild(dialog);
		window.addEventListener('popstate', dismiss);
		dialog.showModal();
	});
}

return baseclass.extend({
	ask,
	groupReorder,
	speedtestStageText(state) {
		switch (state) {
			case 'core':      return _('starting…');
			case 'servers':   return _('server…');
			case 'measuring': return _('response…');
			case 'download':  return _('download…');
			case 'upload':    return _('upload…');
			default:          return _('testing…');
		}
	},
	// The worker publishes one row per node, with its current phase in the
	// last row. Time out a stuck phase, never an advancing serial sweep.
	speedtestTimeout(joined) {
		let deadline = Date.now() + (joined ? 1800000 : 120000), previous;
		return results => {
			const last = results[results.length - 1];
			const progress = last && last.section + ':' + last.state;
			if (progress && progress !== previous) {
				previous = progress;
				deadline = Date.now() + 60000;
			}
			return Date.now() > deadline;
		};
	},
	configView, appView, pagePoll,
	setSharedRoute(fn) { sharedRoute = fn; },
	loadError,
	callOverviewInfo,
	async hasPendingChanges() {
		return Object.values(await callPendingChanges()).some(list => list.length);
	},
	desktopOption,
	pageHeading,
	revealField,
	settingsHeading,
	dns_strategy: helpers.dns_strategy,
	shadowsocks_encrypt_methods: helpers.shadowsocks_encrypt_methods,
	shadowsocks_encrypt_length: helpers.shadowsocks_encrypt_length,
	tls_versions: helpers.tls_versions,
	tls_cipher_suites: helpers.tls_cipher_suites,
	CBIStaticList: helpers.CBIStaticList,
	calcStringMD5: helpers.calcStringMD5,
	decodeBase64Str: helpers.decodeBase64Str,
	getBuiltinFeatures: helpers.getBuiltinFeatures,
	generateRand: helpers.generateRand,
	loadDefaultLabel: helpers.loadDefaultLabel,
	loadModalTitle: helpers.loadModalTitle,
	renderSectionAdd: helpers.renderSectionAdd,
	preserveModalEdits: helpers.preserveModalEdits,
	preserveFormEdits: helpers.preserveFormEdits,
	validateBase64Key: helpers.validateBase64Key,
	validateCertificatePath: helpers.validateCertificatePath,
	validatePortRange: helpers.validatePortRange,
	validateUUID: helpers.validateUUID,
	validateUniqueValue: helpers.validateUniqueValue,

	/* As a button's handler: L.bind(limcore.uploadCertificate, this, type, filename). */
	uploadCertificate: (type, filename, ev) => helpers.uploadCertificate(null, type, filename, ev),

	/* One local sprite avoids an emoji font and hundreds of small files on router
	 * flash. SVG use elements need the SVG namespace; LuCI's E() creates HTML nodes. */
	renderNodeLabel,

	/* Latency bands, shared by every page that shows a delay.
	 *
	 * They used to be per page: the pool table called 270 ms green while the node grid
	 * called the same figure orange, and one number wearing two colours reads as one of
	 * the pages being wrong. The bands are the node grid's, because that is the table
	 * people pick a node from: green is a latency nobody notices, orange shows on
	 * interactive traffic, red means no response. 65535 ms is URLTest's timeout
	 * sentinel rather than a measurement, and 0/absent means nothing has measured it.
	 *
	 * The limits were 150/350 while the node sweep reported a cold dial with the handshake
	 * in it. Measured over a warm connection the same nodes read two to three times lower,
	 * and the bands follow the phone client the figures are compared against. */
	delayBand(delay) {
		if (delay == null || delay === 0)
			return 'none';
		if (delay === 65535)
			return 'dead';
		if (delay < 100)
			return 'good';
		if (delay < 250)
			return 'fair';
		return 'bad';
	},

	/* Inline text colour for a delay, for the pages that style with a colour rather than
	   with a class. */
	delayColor(delay) {
		switch (this.delayBand(delay)) {
			case 'good': return 'var(--lc-positive)';
			case 'none': return 'var(--lc-sub)';
			case 'dead': return 'var(--lc-negative)';
			default:     return 'var(--lc-warning)';
		}
	},

	/* Several menu pages are one form each shows a part of. The form is built whole on
	 * every one of them and the tabs that belong elsewhere are only hidden, never left
	 * out: LuCI resolves a depends() against the options of the same map, and an option
	 * whose dependency it cannot find counts as inactive — and an inactive option is
	 * REMOVED from the config on save. Building only one page's tabs would therefore wipe
	 * every setting that depends on a field living on another page, the first time anyone
	 * pressed Save. Hidden tabs keep their values and save them back unchanged.
	 *
	 * `section` is the tabbed section whose top-level tabs make up the pages; `onPage`
	 * lists the tab names this page shows. */
	renderPage(map, section, onPage, shared) {
		onPage = onPage.slice();
		const style = E('style');
		const syncTabs = () => {
			const offPage = (section.tab_names || []).filter((t) => !onPage.includes(t));
			const css = offPage.map((t) => '[data-tab="%s"]'.format(t)).join(',\n') +
				' { display: none !important; }';
			style.textContent = offPage.length ? css : '';
		};
		syncTabs();

		return map.render().then((node) => {
			/* LuCI opens the first tab, or the one last used under this URL. Either can be
			 * a hidden one, which would leave the page blank until a tab is clicked. The
			 * tab menu already exists when render() resolves (the map builds it before
			 * handing the node back), so this normally settles at once; the retry is only
			 * for a LuCI that builds it later. */
			const settle = (tries, previous) => {
				const menu = node.querySelector('ul.cbi-tabmenu');
				if (!menu) {
					if (tries < 50)
						window.setTimeout(() => settle(tries + 1, previous), 20);
					return;
				}
				prepareForm(node, menu, onPage, shared);
				const params = new URLSearchParams(location.search);
				const requested = previous || params.get('tab');
				const field = params.get('field');
				if (!previous && requested === 'routing' && onPage.includes(requested) && ['proxy_mode', 'ipv6_support'].includes(field)) {
					// Let the theme finish replacing selects and sizing the scroll area.
					requestAnimationFrame(() => requestAnimationFrame(() => {
						const target = document.querySelector('#view [data-tab="routing"] [data-name="' + field + '"]');
						if (!target) return;
						revealField(target);
						target.classList.add('lc-highlight');
						setTimeout(() => target.classList.remove('lc-highlight'), 2200);
					}));
				}
				if (requested && onPage.includes(requested)) {
					const target = Array.from(menu.children).find((li) => li.getAttribute('data-tab') === requested);
					if (target && target.style.display !== 'none') {
						target.querySelector('a')?.click();
						return;
					}
				}
				const active = menu.querySelector(':scope > li.cbi-tab');
				if (active && onPage.includes(active.getAttribute('data-tab')))
					return;
				const first = Array.prototype.find.call(menu.children, (li) =>
					onPage.includes(li.getAttribute('data-tab')) && li.style.display !== 'none');
				first?.querySelector('a')?.click();
			};
			settle(0);
			// A save can replace the whole section, including the tab bar.
			new MutationObserver((changes) => {
				const menu = node.querySelector('ul.cbi-tabmenu');
				if (!menu || menu.classList.contains('lc-pages')) return;
				const prior = changes.flatMap((m) => Array.from(m.removedNodes))
					.map((removed) => removed.querySelector?.('.lc-pages > li.cbi-tab')?.dataset.tab)
					.find((key) => onPage.includes(key));
				settle(0, prior);
			}).observe(node, { childList: true });

			if (shared) shared.connect((page) => {
				onPage.splice(0, onPage.length, ...page.tabs);
				syncTabs();
				settle(0);
				desktopView.scrollTop = 0;
				if (desktopView.getBoundingClientRect().top < 0)
					desktopView.closest('.lc-desktop').scrollIntoView({ block: 'start' });
			});
			return E([ style, node ]);
		});
	},

	/* The node groups in the overview's order: own nodes by folder, then each subscription
	 * under its profile-title (or the URL's fragment or host), sorted as the overview's
	 * tabs were dragged. [{ key, title, nodes: [sid…] }], empty groups left out. Servers
	 * inside a provider's auto-select group (member_of) are left out unless `members`. */
	nodeGroups(members, includeEmpty = false) {
		const byHash = (option) => {
			const out = {};
			for (const e of L.toArray(uci.get('limcore', 'subscription', option))) {
				const m = String(e).match(/^([0-9a-f]{32}) (.+)$/);
				if (m) out[m[1]] = m[2];
			}
			return out;
		};
		const titles = byHash('subscription_title');
		const subs = L.toArray(uci.get('limcore', 'subscription', 'subscription_url')).map((url) => {
			const hash = helpers.calcStringMD5(url.replace(/#.*$/, ''));
			let fallback = url;
			try {
				const u = new URL(url);
				fallback = u.hash ? decodeURIComponent(u.hash.slice(1)) : u.hostname;
			} catch (e) {}
			return { key: hash, title: titles[hash] || fallback, nodes: [] };
		});
		const byKey = {};
		for (const g of subs) byKey[g.key] = g;
		const folders = Object.create(null);
		for (const n of uci.sections('limcore', 'node')) {
			if (n.member_of && !members) continue;
			const g = byKey[n.grouphash];
			if (g) { g.nodes.push(n['.name']); continue; }
			const f = String(n.folder || '').trim();
			(folders[f] = folders[f] || []).push(n['.name']);
		}
		const own = Object.keys(folders).sort((a, b) => a.localeCompare(b))
			.map((f) => ({ key: 'folder:' + f, title: f || _('Own nodes'), nodes: folders[f] }));
		/* The overview puts the unnamed folder first. */
		own.sort((a, b) => (a.key === 'folder:' ? -1 : b.key === 'folder:' ? 1 : 0));
		const groups = own.concat(Object.values(byKey)).filter((g) => includeEmpty || g.nodes.length);
		const saved = L.toArray(uci.get('limcore', 'config', 'group_order'));
		if (saved.length) {
			const at = new Map(groups.map((g, i) => [ g, i ]));
			const rank = (g) => { const i = saved.indexOf(g.key); return (i < 0) ? saved.length + at.get(g) : i; };
			groups.sort((a, b) => rank(a) - rank(b));
		}
		return groups;
	},

	/* The delays the last node checks measured, { sid: ms | null (no answer) }. They are
	 * kept on the router until it restarts, so every page can show them. */
	loadNodeDelays() {
		return L.resolveDefault(callOverviewInfo(), {}).then((st) => st?.last || {});
	},

	/* " · 85 ms", " · no answer" or "" for a node never checked, after a name in a list. */
	delaySuffix(delays, sid) {
		if (!delays || !(sid in delays)) return '';
		const d = delays[sid];
		return ' · ' + ((d == null || this.delayBand(d) === 'dead')
			? _('no answer') : _('%d ms').format(d).replace(/\s+/g, '\u00a0'));
	},

	/* Puts the node options of a rendered <select> widget into <optgroup>s, one per group of
	 * nodeGroups(), in that order. Choices that are not nodes (Direct, URLTest…) stay on top.
	 * Takes the widget node (or a promise of it) and hands it back. */
	groupNodeSelect(widget, members) {
		const apply = (node) => {
			const groups = this.nodeGroups(members);
			for (const select of (node?.querySelectorAll?.('select') || [])) {
				if (select.multiple) continue;
				const opts = new Map([...select.options].map((o) => [ o.value, o ]));
				const value = select.value;
				for (const g of groups) {
					const inside = g.nodes.map((sid) => opts.get(sid)).filter(Boolean);
					if (!inside.length) continue;
					const og = E('optgroup', { 'label': g.title });
					for (const o of inside) og.appendChild(o);
					select.appendChild(og);
				}
				select.value = value;
			}
			return node;
		};
		return (widget && typeof widget.then === 'function') ? widget.then(apply) : apply(widget);
	}
});
