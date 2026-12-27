/*
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Copyright (C) 2024-2026 l_limon_l
 */

'use strict';
'require dom';
'require fs';
'require poll';
'require rpc';
'require uci';
'require ui';
'require view';

'require limcore';
'require limcore.node-share as nodeShare';

/* The landing page: first whether the VPN works, through which server and how fast; then
 * the servers by subscription; then routing, devices and updates at a glance. It writes
 * nothing of its own — every control sets the same option its settings page does.
 *
 * Colours come from the LuCI theme's own text colour (currentColor mixed into tints), so
 * the page sits right on light and dark themes alike. The one fixed colour is the power
 * button's green while the VPN is on, as in the LimCore apps. */

const callServiceList = rpc.declare({
	object: 'rc',
	method: 'list',
	params: ['name'],
	expect: { '': {} }
});

const callServiceInit = rpc.declare({
	object: 'rc',
	method: 'init',
	params: ['name', 'action'],
	expect: { '': {} }
});

const callActiveNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_active_node',
	params: ['tag'],
	expect: { '': {} }
});

const callOverviewStats = rpc.declare({
	object: 'luci.limcore',
	method: 'overview_stats',
	expect: { '': {} }
});

const callDevices = rpc.declare({
	object: 'luci.limcore',
	method: 'devices',
	expect: { '': {} }
});

const callGroupOrderSet = rpc.declare({
	object: 'luci.limcore',
	method: 'group_order_set',
	params: ['order'],
	expect: { '': {} }
});

const callSelectNode = rpc.declare({
	object: 'luci.limcore',
	method: 'clash_select_node',
	params: ['tag', 'name'],
	expect: { '': {} }
});

const callNodesProbeStart = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_start',
	params: ['targets'],
	expect: { '': {} }
});

const callNodesProbeStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'nodes_probe_status',
	expect: { '': {} }
});

const callSpeedtestStart = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_start',
	params: ['targets'],
	expect: { '': {} }
});

const callSpeedtestStatus = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_status',
	expect: { '': {} }
});

const callSpeedtestStop = rpc.declare({
	object: 'luci.limcore',
	method: 'speedtest_stop',
	expect: { '': {} }
});

const callCheckAll = rpc.declare({
	object: 'luci.limcore',
	method: 'check_all_updates',
	params: ['refresh'],
	expect: { '': {} }
});

const css = '\
.lc-ov {\
 --lc-tile: color-mix(in srgb, currentColor 5.5%, transparent);\
 --lc-well: color-mix(in srgb, currentColor 3.5%, transparent);\
 --lc-chip: color-mix(in srgb, currentColor 9%, transparent);\
 --lc-sel: color-mix(in srgb, currentColor 12%, transparent);\
 --lc-edge: color-mix(in srgb, currentColor 7%, transparent);\
 --lc-line: color-mix(in srgb, currentColor 14%, transparent);\
 --lc-selline: color-mix(in srgb, currentColor 50%, transparent);\
 --lc-muted: color-mix(in srgb, currentColor 66%, transparent);\
 --lc-good: color-mix(in srgb, #4fae5f 15%, transparent); --lc-ok: color-mix(in srgb, #4fae5f 72%, currentColor);\
 --lc-mid: color-mix(in srgb, #f0a830 16%, transparent); --lc-bad: color-mix(in srgb, #f0645a 16%, transparent);\
 --lc-warn: color-mix(in srgb, #f0a830 72%, currentColor); --lc-err: color-mix(in srgb, #f0645a 74%, currentColor);\
 --lc-on: #2e7d32; --lc-halo: rgba(46, 125, 50, .18);\
 --lc-mono: "Cascadia Mono", Consolas, "JetBrains Mono", "DejaVu Sans Mono", monospace;\
 --lc-ease: cubic-bezier(0.16, 1, 0.3, 1);\
 display: flex; flex-direction: column; gap: 28px; max-width: 1240px; margin: 4px 0 40px;\
 font-size: 13px; line-height: 1.4; font-variant-numeric: tabular-nums; -webkit-font-smoothing: antialiased; }\
.lc-ov * { box-sizing: border-box; }\
.lc-ov button { font: inherit; color: inherit; min-height: 0; box-shadow: none; text-shadow: none; }\
.lc-ov a { color: inherit; text-decoration: none; }\
.lc-ov .muted { color: var(--lc-muted); }\
.lc-ov .mono { font-family: var(--lc-mono); font-size: 11px; letter-spacing: 0; }\
.lc-ov h2.lc-ov-h { margin: 0; padding: 0; font-size: 15px; line-height: 20px; font-weight: 600; letter-spacing: -0.005em; border: 0; background: none; }\
.lc-ov-head { display: flex; flex-wrap: wrap; align-items: center; gap: 12px 14px; padding: 0 4px; }\
.lc-ov-brand { display: flex; align-items: center; gap: 12px; }\
.lc-ov-brand svg { width: 36px; height: 36px; }\
.lc-ov-brand h1 { margin: 0; padding: 0; font-size: 26px; line-height: 32px; font-weight: 600; letter-spacing: -0.02em; border: 0; background: none; }\
.lc-ov-chip { padding: 4px 10px; border-radius: 999px; background: var(--lc-chip); color: var(--lc-muted); }\
.lc-ov-hero { display: flex; flex-wrap: wrap; gap: 24px 32px; align-items: center; padding: 28px 32px; border-radius: 24px;\
 background: var(--lc-tile); border: 1px solid var(--lc-edge); }\
.lc-ov-power { width: 84px; height: 84px; flex-shrink: 0; border-radius: 999px; border: 0; padding: 0; display: flex; align-items: center; justify-content: center;\
 background: var(--lc-chip); cursor: pointer; transition: transform 120ms, background-color 240ms var(--lc-ease), box-shadow 360ms var(--lc-ease); }\
.lc-ov-power:hover { background: var(--lc-sel); }\
.lc-ov-power:active { transform: scale(.97); }\
.lc-ov-power.on, .lc-ov-power.on:hover { background: var(--lc-on); color: #fff; box-shadow: 0 0 0 10px var(--lc-halo); }\
.lc-ov-power[disabled] { opacity: .5; cursor: default; }\
.lc-ov-state { flex: 1 1 280px; min-width: 0; display: flex; flex-direction: column; gap: 8px; }\
.lc-ov-title { font-size: 24px; line-height: 30px; font-weight: 600; letter-spacing: -0.015em; }\
.lc-ov-via { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; font-size: 14px; line-height: 20px; }\
.lc-ov-via strong { font-weight: 600; }\
.lc-ov-ping { color: var(--lc-ok); display: inline-block; padding: 2px 7px; border-radius: 6px; background: var(--lc-good); white-space: nowrap; line-height: 16px; }\
.lc-ov-ping:empty { display: none; }\
.lc-ov-node .lc-ov-ping { flex: none; min-width: calc(7ch + 14px); text-align: center; }\
.lc-ov-node .lc-ov-ping:empty { display: inline-block; visibility: hidden; }\
.lc-ov-node.auto .lc-ov-ping:empty { display: none; }\
.lc-ov-ping.mid { background: var(--lc-mid); color: var(--lc-warn); } .lc-ov-ping.bad { background: var(--lc-bad); color: var(--lc-err); }\
.lc-ov-node .s.good { color: var(--lc-ok); } .lc-ov-node .s.mid { color: var(--lc-warn); } .lc-ov-node .s.bad { color: var(--lc-err); }\
.lc-ov-meters { flex: 1 1 320px; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }\
.lc-ov-meter { padding: 16px 18px 14px; border-radius: 18px; background: var(--lc-well); border: 1px solid var(--lc-edge); }\
.lc-ov-meter .v { font-size: 22px; line-height: 28px; font-weight: 600; letter-spacing: -0.015em; margin-top: 4px; white-space: nowrap; }\
.lc-ov-meter svg { display: block; width: 100%; height: 28px; margin-top: 10px; }\
.lc-ov-cols { display: flex; flex-wrap: wrap; gap: 28px 24px; align-items: flex-start; }\
.lc-ov-main { flex: 999 1 560px; min-width: 0; display: flex; flex-direction: column; gap: 12px; }\
.lc-ov-side { flex: 1 1 320px; min-width: 0; display: flex; flex-direction: column; gap: 28px; }\
.lc-ov-block { display: flex; flex-direction: column; gap: 12px; }\
.lc-ov-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 0 6px; min-height: 34px; }\
.lc-ov-bar .lc-ov-h { margin-right: auto !important; }\
.lc-ov-btn { height: 34px; padding: 0 16px; border-radius: 999px; border: 1px solid var(--lc-line); background: transparent; cursor: pointer; font-weight: 500;\
 transition: transform 120ms, background-color 120ms, border-color 120ms; }\
.lc-ov-btn:hover { background: var(--lc-tile); border-color: var(--lc-selline); }\
.lc-ov-btn:active { transform: scale(.97); }\
.lc-ov-btn[disabled] { opacity: .45; cursor: default; }\
.lc-ov-btn.fill { border-color: transparent; background: var(--lc-chip); }\
.lc-ov-btn.fill:hover { background: var(--lc-sel); }\
.lc-ov-btn.stop { border-color: var(--lc-bad); }\
.lc-ov-card { border-radius: 24px; background: var(--lc-tile); border: 1px solid var(--lc-edge); padding: 16px; display: flex; flex-direction: column; gap: 14px; }\
.lc-ov-tabs { display: flex; flex-wrap: wrap; gap: 8px; }\
.lc-ov-tab { height: 34px; padding: 0 16px; border-radius: 999px; border: 1px solid transparent; background: var(--lc-chip); cursor: pointer;\
 display: inline-flex; align-items: center; gap: 6px; transition: background-color 120ms, border-color 120ms; }\
.lc-ov-tab:hover { background: var(--lc-sel); }\
.lc-ov-tab.on { background: var(--lc-sel); border-color: var(--lc-selline); font-weight: 600; }\
.lc-ov-tab.live::before { content: ""; width: 7px; height: 7px; border-radius: 999px; background: var(--lc-on); box-shadow: 0 0 0 3px var(--lc-halo); }\
.lc-ov-tab.dragging { opacity: .4; }\
.lc-ov-tab.drop { box-shadow: inset 3px 0 0 var(--lc-selline); }\
.lc-ov-tab.drop-after { box-shadow: inset -3px 0 0 var(--lc-selline); }\
.lc-ov-sub { display: flex; flex-wrap: wrap; align-items: center; gap: 12px 20px; padding: 12px 12px 12px 16px; border-radius: 16px; background: var(--lc-well); }\
.lc-ov-sub:empty { display: none; }\
.lc-ov-quota { flex: 1 1 240px; min-width: 0; }\
.lc-ov-quota .t { display: flex; justify-content: space-between; flex-wrap: wrap; gap: 4px 12px; font-size: 12px; color: var(--lc-muted); }\
.lc-ov-quota .track { height: 6px; border-radius: 999px; background: var(--lc-line); margin-top: 8px; overflow: hidden; }\
.lc-ov-quota .fillbar { height: 100%; border-radius: 999px; background: currentColor; opacity: .75; }\
.lc-ov-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(196px, 1fr)); gap: 10px; }\
.lc-ov-node { position: relative; min-height: 72px; padding: 12px 14px; border-radius: 16px; border: 1px solid transparent; background: var(--lc-well);\
 display: flex; flex-direction: column; justify-content: center; gap: 8px; cursor: pointer; text-align: left; min-width: 0;\
 transition: background-color 120ms, border-color 120ms, transform 120ms; }\
.lc-ov-node:hover { background: var(--lc-sel); }\
.lc-ov-node:active { transform: scale(.985); }\
.lc-ov-node.active { background: var(--lc-sel); border-color: var(--lc-selline); }\
.lc-ov-node.busy { opacity: .5; pointer-events: none; }\
.lc-ov-node.auto { grid-column: span 2; }\
.lc-ov-node .top { display: flex; align-items: center; gap: 8px; min-width: 0; min-height: 22px; }\
.lc-ov-node .n { flex: 1; min-width: 0; font-size: 14px; line-height: 20px; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }\
.lc-ov-node.auto .n { font-weight: 600; }\
.lc-ov-node .low { display: flex; align-items: center; gap: 8px; min-width: 0; }\
.lc-ov-node .p { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--lc-muted); }\
.lc-ov-node.auto .p { font-size: 12px; white-space: normal; }\
.lc-ov-node .s { white-space: nowrap; color: var(--lc-muted); }\
.lc-ov-node .s:empty { display: none; }\
.lc-ov-tools { display: none; gap: 2px; margin: -2px -4px -2px 0; }\
.lc-ov-node:hover .lc-ov-tools, .lc-ov-node:focus-within .lc-ov-tools { display: inline-flex; }\
.lc-ov-more { display: none; }\
@media (hover: none) {\
 .lc-ov-more { display: inline-flex; }\
 .lc-ov-node:not(.auto) .n { padding-right: 24px; }\
 .lc-ov-node:focus-within .lc-ov-tools { display: none; }\
 .lc-ov-node.open .lc-ov-tools { display: flex; }\
 .lc-ov-node.open .lc-ov-more { background: var(--lc-chip); color: inherit; }\
}\
@media (max-width: 600px), (hover: none) {\
 .lc-ov-node { display: grid; grid-template-columns: minmax(0, 1fr) auto auto; align-content: center; gap: 6px 8px; }\
 .lc-ov-node .top, .lc-ov-node .low { display: contents; }\
 .lc-ov-node .n { grid-area: 1 / 1 / 2 / 4; white-space: normal; overflow-wrap: anywhere; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; }\
 .lc-ov-node .lc-ov-more { position: absolute; top: 7px; right: 7px; }\
 .lc-ov-node .p { grid-area: 2 / 1; align-self: center; }\
 .lc-ov-node .s { grid-area: 2 / 2; align-self: center; }\
 .lc-ov-node .lc-ov-ping { grid-area: 2 / 3; min-width: 0; }\
 .lc-ov-node .lc-ov-tools { grid-area: 3 / 1 / 4 / 4; justify-content: space-between; margin: 0; }\
 .lc-ov-node.auto .n { grid-area: 1 / 1; }\
 .lc-ov-node.auto .lc-ov-tools { grid-area: 1 / 2; display: inline-flex; margin: -3px -4px -3px 0; }\
 .lc-ov-node.auto .lc-ov-ping { grid-area: 1 / 3; }\
 .lc-ov-node.auto .p { grid-area: 2 / 1 / 3 / 4; }\
}\
.lc-ov-mini { width: 26px; height: 26px; padding: 0; border: 0; border-radius: 8px; background: transparent; cursor: pointer;\
 display: inline-flex; align-items: center; justify-content: center; color: var(--lc-muted); transition: background-color 120ms; }\
.lc-ov-mini:hover { background: var(--lc-chip); color: inherit; }\
.lc-ov-hint { font-size: 12px; line-height: 1.5; color: var(--lc-muted); padding: 0 6px; }\
.lc-ov-card .lc-ov-hint { padding: 2px 4px 0; }\
.lc-ov-rows { border-radius: 22px; background: var(--lc-tile); border: 1px solid var(--lc-edge); overflow: hidden; }\
.lc-ov-row { display: flex; align-items: center; gap: 12px; min-height: 54px; padding: 10px 18px; transition: background-color 120ms; }\
.lc-ov-row + .lc-ov-row { border-top: 1px solid var(--lc-line); }\
a.lc-ov-row:hover { background: var(--lc-well); }\
.lc-ov-row .k { flex: 1; min-width: 0; font-size: 14px; line-height: 20px; }\
.lc-ov-row .k small { display: block; font-size: 12px; line-height: 16px; color: var(--lc-muted); margin-top: 2px; }\
.lc-ov-row .val { font-size: 12px; color: var(--lc-muted); text-align: right; }\
.lc-ov-row .val.warn { color: var(--lc-warn); font-weight: 600; }\
.lc-ov-row .val.ok { color: var(--lc-ok); }\
.lc-ov-picks { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: .2em .8em; }\
.lc-ov-pick { display: flex; align-items: center; gap: .3em; cursor: pointer; }\
.lc-ov-poolgrp { margin-bottom: .8em; }\
.lc-ov-poolhead { margin-bottom: .3em; }\
@media (max-width: 600px) {\
 .lc-ov { gap: 22px; }\
 .lc-ov-hero { display: grid; grid-template-columns: 60px minmax(0,1fr); padding: 20px; gap: 20px; border-radius: 22px; }\
 .lc-ov-power { width: 60px; height: 60px; }\
 .lc-ov-power.on, .lc-ov-power.on:hover { box-shadow: 0 0 0 6px var(--lc-halo); }\
 .lc-ov-state { gap: 4px; overflow-wrap: anywhere; }\
 .lc-ov-via { gap: 4px 8px; font-size: 13px; }\
 .lc-ov-meters { grid-column: 1 / -1; gap: 8px; }\
 .lc-ov-meter { min-width: 0; padding: 12px; border-radius: 14px; }\
 .lc-ov-meter .muted { min-height: 32px; line-height: 16px; }\
 .lc-ov-meter .v { font-size: clamp(15px,4.6vw,20px); line-height: 24px; font-variant-numeric: tabular-nums; }\
 .lc-ov-meter svg { margin-top: 8px; height: 24px; }\
 .lc-ov-title { font-size: 22px; line-height: 28px; }\
 .lc-ov-card { padding: 12px; border-radius: 20px; }\
 .lc-ov-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }\
 .lc-ov-node { min-height: 66px; padding: 10px 12px; }\
 .lc-ov-main > .lc-ov-bar .lc-ov-h { flex-basis: 100%; }\
}\
.lc-ov :focus-visible { outline: 1px solid currentColor; outline-offset: 3px; }';

/* Lucide icons (ISC), as the LimCore apps draw them. */
const ICONS = {
	search: '<circle cx="10.5" cy="10.5" r="7"/><path d="m16 16 5 5"/>',
	spark: '<path d="M13 2 4 14h7l-1 8 10-13h-8Z"/>',
	route: '<circle cx="6" cy="6" r="3"/><circle cx="18" cy="18" r="3"/><path d="M9 6h8a3 3 0 0 1 0 6H7a3 3 0 0 0 0 6h8"/>',
	shield: '<path d="M12 2 3.5 5.5V12q0 6 8.5 10 8.5-4 8.5-10V5.5Z"/><path d="m8 12 3 3 5-6"/>',
	power: '<path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.77.04"/>',
	chevron: '<path d="m9 18 6-6-6-6"/>',
	pencil: '<path d="M21.17 6.81a1 1 0 0 0-3.99-3.99L3.84 16.17a2 2 0 0 0-.5.83l-1.32 4.35a.5.5 0 0 0 .62.62l4.35-1.32a2 2 0 0 0 .83-.5z"/>',
	share: '<path d="M4 12v8a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-8"/><path d="m16 6-4-4-4 4"/><path d="M12 2v13"/>',
	timer: '<path d="M10 2h4"/><path d="M12 14l3-3"/><circle cx="12" cy="14" r="8"/>',
	gauge: '<path d="m12 14 4-4"/><path d="M3.34 19a10 10 0 1 1 17.32 0"/>',
	more: '<circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/><circle cx="5" cy="12" r="1"/>',
	gear: '<path d="M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z"/><circle cx="12" cy="12" r="3"/>'
};

function svgIcon(name, size) {
	const wrap = E('span', { 'aria-hidden': 'true', 'style': 'display:inline-flex' });
	wrap.innerHTML = '<svg width="%d" height="%d" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">%s</svg>'
		.format(size || 16, size || 16, ICONS[name]);
	return wrap;
}

const LOGO = '<svg width="32" height="32" viewBox="0 0 32 32" aria-hidden="true"><defs><linearGradient id="lc-ov-lg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#363636"/><stop offset="1" stop-color="#171717"/></linearGradient></defs><rect width="32" height="32" rx="9" fill="url(#lc-ov-lg)"/><path d="M16 6.5l7.5 3v6.2c0 4.6-3.2 8.2-7.5 9.8-4.3-1.6-7.5-5.2-7.5-9.8V9.5z" fill="#e6e6e6"/><path d="M12.3 16.1l2.6 2.6 5-5.2" fill="none" stroke="#171717" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>';

const MODES = {
	proxy_banned_ru: _('Russia'),
	global: _('Global'),
	custom: _('Custom routing'),
	custom_json: _('Custom JSON')
};

const MODE_HINTS = {
	proxy_banned_ru: _('Blocked sites through the VPN, the rest direct'),
	global: _('Everything through the VPN'),
	custom: _('Your own rules'),
	custom_json: _('Your own core config')
};

const SOURCES = {
	refilter: 'Re:filter', itdog_russia_inside: 'itdog', youtube: 'YouTube', discord: 'Discord', telegram: 'Telegram',
	ai: _('AI'), google_ai: 'Google AI', spotify: 'Spotify', github: 'GitHub', aws: 'AWS', meta: 'Meta', twitter: 'X'
};

const PROTOCOLS = {
	vless: 'VLESS', vmess: 'VMess', trojan: 'Trojan', shadowsocks: 'Shadowsocks', hysteria: 'Hysteria',
	hysteria2: 'Hysteria2', tuic: 'TUIC', wireguard: 'WireGuard', amneziawg: 'AmneziaWG', socks: 'SOCKS',
	http: 'HTTP', ssh: 'SSH', anytls: 'AnyTLS', shadowtls: 'ShadowTLS', naive: 'Naive', trusttunnel: 'TrustTunnel',
	openvpn: 'OpenVPN', openconnect: 'OpenConnect', urltest: _('Group')
};

const TRANSPORTS = { ws: 'WS', grpc: 'gRPC', xhttp: 'XHTTP', httpupgrade: 'HTTPUpgrade', http: 'HTTP', quic: 'QUIC' };

function nodeLabel(sid) {
	return uci.get('limcore', sid, 'label') || sid;
}

/* "VLESS · Reality", "Trojan · TLS", "VLESS · XHTTP": what the server is, at a glance. */
function protoLabel(sid) {
	const n = uci.get('limcore', sid) ? uci.sections('limcore', 'node').find((x) => x['.name'] === sid) : null;
	if (!n) return '';
	const parts = [ PROTOCOLS[n.type] || (n.type || '').toUpperCase() ];
	if (n.type === 'urltest') {
		const members = L.toArray(n.urltest_nodes).length;
		return members ? '%s · %d'.format(parts[0], members) : parts[0];
	}
	if (n.transport && TRANSPORTS[n.transport]) parts.push(TRANSPORTS[n.transport]);
	if (n.tls_reality === '1') parts.push('Reality');
	else if (n.tls === '1' && !n.transport) parts.push('TLS');
	return parts.join(' · ');
}

/* The node behind a sing-box outbound tag, as the settings pages name it. */
function tagLabel(tag) {
	const m = tag && tag.match(/^cfg-(.+)-out$/);
	return m ? nodeLabel(m[1]) : tag;
}

function fmtBytes(b) {
	const gb = b / 1073741824;
	if (gb >= 100) return _('%d GB').format(Math.round(gb));
	if (gb >= 1) return _('%s GB').format(gb.toFixed(1));
	return _('%d MB').format(Math.round(b / 1048576));
}

function fmtRate(bytesPerSec) {
	const mbit = bytesPerSec * 8 / 1000000;
	if (mbit >= 100) return _('%s Mbit/s').format(mbit.toFixed(0));
	if (mbit >= 0.1) return _('%s Mbit/s').format(mbit.toFixed(1));
	return _('%s kbit/s').format((bytesPerSec * 8 / 1000).toFixed(0));
}

function fmtUptime(s) {
	const d = Math.floor(s / 86400), h = Math.floor(s % 86400 / 3600), m = Math.floor(s % 3600 / 60);
	if (d) return _('%d d %d h').format(d, h);
	if (h) return _('%d h %d min').format(h, m);
	return _('%d min').format(m);
}

/* The band names limcore.delayBand gives, as the ping pill's class. */
function pingClass(delay) {
	const band = limcore.delayBand(delay);
	return (band === 'dead' || band === 'bad') ? 'bad' : (band === 'fair') ? 'mid' : '';
}

return view.extend({
	load() {
		return Promise.all([
			uci.load('limcore'),
			limcore.getBuiltinFeatures(),
			L.resolveDefault(callServiceList('limcore'), {})
		]);
	},

	render([, features, services]) {
		/* rc list runs the init script to answer, and while LimCore is restarting - a switch
		 * or a node was just changed - it times out and says nothing. Nothing is not "off":
		 * an unknown state is shown as such and read again below. */
		const svc = services?.limcore || null;
		let running = svc ? !!svc.running : null;
		const mode = uci.get('limcore', 'config', 'routing_mode') || 'proxy_banned_ru';
		const rules = uci.sections('limcore', 'proxy_ru_rule').filter((r) => r.enabled !== '0' && r.source);
		/* The servers inside a provider's auto-select group are its business, not choices of
		 * their own: they are reached through the group. */
		const nodes = uci.sections('limcore', 'node').filter((n) => !n.member_of);
		const mainNode = uci.get('limcore', 'config', 'main_node') || 'nil';
		const channel = uci.get('limcore', 'config', 'update_channel') === 'dev' ? 'dev' : 'release';

		/* --- header --------------------------------------------------------------------- */
		const versionChip = E('span', { 'class': 'lc-ov-chip mono' }, channel === 'dev' ? _('beta') : '…');
		const brand = E('div', { 'class': 'lc-ov-brand' });
		brand.innerHTML = LOGO;
		brand.appendChild(E('h1', {}, 'LimCore'));
		const header = E('div', { 'class': 'lc-ov-head' }, [
			brand,
			versionChip
		]);

		/* --- status ------------------------------------------------------------------- */
		const powerBtn = E('button', { 'class': 'lc-ov-power', 'type': 'button' }, [ svgIcon('power', 68), svgIcon('shield', 68) ]);
		const titleEl = E('div', { 'class': 'lc-ov-title', 'role': 'status' }, '…');
		const viaName = E('strong', {}, '');
		const viaProto = E('span', { 'class': 'mono muted' }, '');
		const viaPing = E('span', { 'class': 'lc-ov-ping mono' }, '');
		const viaEl = E('div', { 'class': 'lc-ov-via', 'style': 'display:none' }, [ viaName, viaProto, viaPing ]);
		const howEl = E('div', { 'class': 'muted', 'style': 'font-size:12px' }, '');
		const offEl = E('div', { 'class': 'muted', 'style': 'font-size:14px;display:none' }, '');
		let howText = '', uptimeText = '';
		const paintHow = () => { howEl.textContent = [ howText, uptimeText ].filter((x) => x).join(' · '); };

		const meter = (label) => {
			const v = E('div', { 'class': 'v' }, '—');
			const line = document.createElementNS('http://www.w3.org/2000/svg', 'polyline');
			line.setAttribute('fill', 'none');
			line.setAttribute('stroke', 'currentColor');
			line.setAttribute('stroke-width', '1.5');
			line.setAttribute('stroke-linejoin', 'round');
			line.setAttribute('opacity', '.6');
			line.setAttribute('points', '0,22 120,22');
			const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
			svg.setAttribute('viewBox', '0 0 120 24');
			svg.setAttribute('preserveAspectRatio', 'none');
			svg.setAttribute('aria-hidden', 'true');
			svg.appendChild(line);
			return { v, line, hist: [], el: E('div', { 'class': 'lc-ov-meter' }, [ E('div', { 'class': 'muted', 'style': 'font-size:12px' }, label), v, svg ]) };
		};
		const downM = meter(_('Download speed')), upM = meter(_('Upload speed'));
		const drawMeter = (m, rate) => {
			m.hist.push(rate);
			if (m.hist.length > 30) m.hist.shift();
			m.v.textContent = (rate == null) ? '—' : fmtRate(rate);
			const max = Math.max(1, ...m.hist.map((x) => x || 0));
			const n = m.hist.length;
			m.line.setAttribute('points', m.hist.map((x, i) =>
				'%s,%s'.format(n > 1 ? (i * 120 / (n - 1)).toFixed(1) : '120', (22 - (x || 0) / max * 20).toFixed(1))).join(' '));
		};

		let switching = false;
		const paintPower = (st) => {
			powerBtn.disabled = !st || switching;
			const on = !!(st && st.running);
			powerBtn.classList.toggle('on', on);
			powerBtn.setAttribute('aria-label', on ? _('Turn the VPN off') : _('Turn the VPN on'));
			powerBtn.setAttribute('aria-pressed', on ? 'true' : 'false');
			titleEl.textContent = !st ? '…' : on ? _('Connected')
				: st.enabled ? _('Starting…') : _('Not connected');
			viaEl.style.display = nodes.length ? '' : 'none';
			howEl.style.display = on ? '' : 'none';
			offEl.style.display = (st && !on) ? '' : 'none';
			offEl.textContent = (st && st.enabled) ? _('LimCore is starting or could not start: the Diagnostics page says why.')
				: _('Traffic goes direct');
			if (!features.core_type) {
				offEl.style.display = '';
				offEl.textContent = _('No core is installed: install it under System tools → Core and updates.');
			}
		};
		paintPower(svc);

		powerBtn.addEventListener('click', () => {
			const on = !powerBtn.classList.contains('on');
			if (!on && !confirm(_('Turn the VPN off? Traffic will go directly, without the VPN, until it is switched back on.')))
				return;
			switching = true;
			powerBtn.disabled = true;
			titleEl.textContent = on ? _('Starting…') : _('Stopping…');
			/* enable/disable as well as start/stop, and first: a switch left off should stay
			 * off across a reboot, and stopping a running core outlasts rpcd's wait. */
			const steps = on ? [ 'enable', 'start' ] : [ 'disable', 'stop' ];
			return steps.reduce((p, a) => p.then(() => callServiceInit('limcore', a).then((reply) => {
				if (reply?.result === false || reply?.error) throw new Error(reply.error || a);
			})), Promise.resolve())
				.then(() => window.setTimeout(() => location.reload(), 1500))
				.catch((err) => {
					switching = false;
					paintPower(null);
					ui.addNotification(null, E('p', {}, err.message || _('Check failed')), 'error');
					return refreshSvc();
				});
		});

		const meters = E('div', { 'class': 'lc-ov-meters' }, [ downM.el, upM.el ]);
		const ping = E('button', { 'class': 'lc-ping', type: 'button', disabled: '' }, [ svgIcon('gauge', 18), _('Ping test') ]);
		const hero = E('section', { 'class': 'lc-ov-hero', 'aria-label': _('Status') }, [
			E('a', { 'class': 'lc-mode', href: L.url('admin/vpn/limcore/routing') }, [
				svgIcon('route', 17), E('span', {}, MODES[mode] || mode), svgIcon('chevron', 15)
			]),
			E('div', { 'class': 'lc-ov-state' }, [ powerBtn, titleEl, howEl, offEl ]),
			E('div', { 'class': 'lc-selected' }, [ viaEl, ping ])
		]);

		/* Speed from the core's byte counters, two polls apart. */
		let lastStats = null;
		const refreshStats = () => L.resolveDefault(callOverviewStats(), null).then((st) => {
			if (!st || !st.running || st.down == null || st.up == null) {
				lastStats = null;
				uptimeText = '';
				drawMeter(downM, null); drawMeter(upM, null);
				return paintHow();
			}
			const now = Date.now();
			if (lastStats && st.down != null && lastStats.down != null && now > lastStats.at) {
				const dt = (now - lastStats.at) / 1000;
				drawMeter(downM, Math.max(0, (st.down - lastStats.down) / dt));
				drawMeter(upM, Math.max(0, (st.up - lastStats.up) / dt));
			}
			lastStats = { at: now, down: st.down, up: st.up };
			uptimeText = (st.uptime != null) ? _('running for %s').format(fmtUptime(st.uptime)) : '';
			paintHow();
		});

		/* --- nodes, in the order the subscriptions give them ------------------------------ */
		const AUTO = 'main-urltest-out';
		const isPool = (mainNode === 'urltest');
		const groupMain = nodes.some((n) => n['.name'] === mainNode && n.type === 'urltest');
		/* Only members that still exist: a pool keeps the names of nodes a removed
		 * subscription took with it. */
		const pool = [].concat(uci.get('limcore', 'config', 'main_urltest_nodes') || [])
			.filter((sid) => nodes.some((n) => n['.name'] === sid));

		const choose = (tile, sid) => {
			if (running == null || tile.classList.contains?.('busy'))
				return;
			/* Turning on a pool that has no members yet means choosing them first. */
			if (sid === null && !pool.length)
				return editPool();
			if (running && isPool && (sid === null || pool.includes(sid))) {
				/* The pool keeps running and only the pick changes: no restart. */
				tile.classList.add('busy');
				return L.resolveDefault(callSelectNode('main-out', sid ? 'cfg-' + sid + '-out' : AUTO), {}).then((ret) => {
					tile.classList.remove('busy');
					if (!ret || ret.result !== true)
						ui.addNotification(null, E('p', ret?.error || _('Could not switch')), 'error');
					return refreshActive();
				});
			}
			// Without a core, persist the main node and keep the pool list for later.
			if (!running && mainNode === (sid || 'urltest'))
				return;
			const target = sid ? nodeLabel(sid) : _('Best node');
			if (running && !confirm(_('Make %s the main node? LimCore restarts and the connection drops for a few seconds.').format(target)))
				return;
			tile.classList.add('busy');
			uci.set('limcore', 'config', 'main_node', sid || 'urltest');
			return uci.save().then(() => ui.changes.apply(true))
				.finally(() => tile.classList.remove('busy'));
		};

		const mini = (iconName, title, onClick, href) => E(href ? 'a' : 'button', {
			'class': 'lc-ov-mini', 'type': href ? null : 'button', 'href': href || null,
			'title': title, 'aria-label': title,
			'click': (ev) => { ev.stopPropagation(); return onClick ? onClick(ev) : null; }
		}, svgIcon(iconName, 14));

		const liveHashes = [].concat(uci.get('limcore', 'subscription', 'subscription_url') || [])
			.map((url) => limcore.calcStringMD5(url.replace(/#.*$/, '')));

		const makeTile = (sid, label, sub) => {
			const delay = E('span', { 'class': 'lc-ov-ping mono' }, '');
			const speed = E('span', { 'class': 's mono' }, '');
			const proto = E('span', { 'class': 'p mono' }, sub);
			const tools = E('span', { 'class': 'lc-ov-tools' });
			/* Touch screens have no hover: the tools wait behind one button, else they
			 * crowd the name out of a phone's two-column grid. */
			const more = sid ? E('button', {
				'class': 'lc-ov-mini lc-ov-more', 'type': 'button', 'title': _('Actions'), 'aria-label': _('Actions'), 'aria-expanded': 'false',
				'click': (ev) => {
					ev.stopPropagation();
					more.setAttribute('aria-expanded', String(tile.classList.toggle('open')));
				}
			}, svgIcon('more', 14)) : '';
			const tile = E('div', {
				'class': 'lc-ov-node' + (sid ? '' : ' auto'), 'role': 'button', 'tabindex': '0', 'title': label
			}, [
				E('div', { 'class': 'top' }, [ E('span', { 'class': 'n' }, sid ? limcore.renderNodeLabel(label) : [ svgIcon('spark', 19), label ]), more, tools, delay ]),
				E('div', { 'class': 'low' }, [ proto, speed ])
			]);
			const row = { sid, delay, speed, proto, tile };
			tile.addEventListener('click', () => choose(tile, sid));
			tile.addEventListener('keydown', (ev) => {
				if (ev.target === tile && (ev.key === 'Enter' || ev.key === ' ')) { ev.preventDefault(); choose(tile, sid); }
			});
			/* One node's delay or speed on its own, without choosing it: the click stops here. */
			if (sid) {
				if (!liveHashes.includes(uci.get('limcore', sid, 'grouphash')))
					tools.appendChild(mini('pencil', _('Edit node'), null,
						L.url('admin/vpn/limcore/node') + '?edit=' + encodeURIComponent(sid)));
				tools.appendChild(mini('share', _('Export node'), () => nodeShare.show(sid)));
				tools.appendChild(mini('timer', _('Check the delay of this node'), () => runDelay([ row ])));
				tools.appendChild(mini('gauge', _('Check the speed of this node'), () => runSpeed([ row ])));
			}
			return row;
		};

		const nodeRows = nodes.map((n) => makeTile(n['.name'], nodeLabel(n['.name']), protoLabel(n['.name'])));

		/* Best node sits first, over every subscription: its pool is picked from all of
		 * them and from own nodes too. Choosing it hands the choice to the pool, or turns
		 * the pool on. Its settings open from the gear. */
		const autoTile = makeTile(null, _('Best node'), pool.length
			? _('Picks the fastest of %d and leaves a node that stops answering').format(pool.length)
			: _('Not set up yet: press the gear to pick its nodes'));
		autoTile.proto.classList.remove('mono');
		autoTile.tile.querySelector('.lc-ov-tools').appendChild(mini('gear', _('Pick the nodes'), () => editPool()));
		autoTile.tile.querySelector('.lc-ov-tools').style.display = 'inline-flex';

		/* Which nodes the pool measures and picks from, grouped the way the tiles are. */
		const editPool = () => {
			const checks = {};
			const body = groups.map((g) => {
				const picks = g.rows.map((r) => {
					const cb = E('input', { 'type': 'checkbox', 'checked': pool.includes(r.sid) ? '' : null });
					checks[r.sid] = cb;
					return E('label', { 'class': 'lc-ov-pick' }, [ cb, ' ', limcore.renderNodeLabel(nodeLabel(r.sid)) ]);
				});
				const setAll = (on) => (ev) => {
					ev.preventDefault();
					for (const r of g.rows) checks[r.sid].checked = on;
				};
				return E('div', { 'class': 'lc-ov-poolgrp' }, [
					E('div', { 'class': 'lc-ov-poolhead' }, [
						E('strong', {}, limcore.renderNodeLabel(g.title)), ' ',
						E('a', { 'href': '#', 'click': setAll(true) }, _('check all')), ' · ',
						E('a', { 'href': '#', 'click': setAll(false) }, _('uncheck all'))
					]),
					E('div', { 'class': 'lc-ov-picks' }, picks)
				]);
			});
			const err = E('p', { 'style': 'color:#c00' }, '');
			const save = (turnOn) => {
				const chosen = nodeRows.filter((r) => checks[r.sid]?.checked).map((r) => r.sid);
				if (!chosen.length) {
					err.textContent = _('Pick at least one node.');
					return;
				}
				uci.set('limcore', 'config', 'main_urltest_nodes', chosen);
				if (turnOn)
					uci.set('limcore', 'config', 'main_node', 'urltest');
				ui.hideModal();
				return uci.save().then(() => ui.changes.apply(true));
			};
			ui.showModal(_('Best node'), [
				E('p', {}, _('Best node measures these nodes and keeps traffic on the fastest one, leaving a node that stops answering.<br>Nodes from different subscriptions can be mixed.<br>Saving restarts LimCore.')),
				E('div', {}, body),
				err,
				E('div', { 'class': 'right' }, [
					E('button', { 'class': 'btn', 'click': ui.hideModal }, _('Cancel')), ' ',
					isPool
						? E('button', { 'class': 'btn cbi-button-action', 'click': () => save(false) }, _('Save'))
						: E('button', { 'class': 'btn cbi-button-action', 'click': () => save(true) }, _('Save and turn on'))
				])
			]);
		};

		const paintPing = (el, delay) => {
			el.classList.remove('mid', 'bad');
			if (delay == null || limcore.delayBand(delay) === 'dead') { el.textContent = '—'; el.classList.add('bad'); el.title = _('no answer'); return; }
			el.textContent = '%d ms'.format(delay);
			el.title = '';
			const cls = pingClass(delay);
			if (cls) el.classList.add(cls);
		};
		const paint = (row, delay) => paintPing(row.delay, delay);

		/* Down / up in Mbit/s under the name. Below 10 is why video buffers, however well
		 * the node pings. Grey until final. */
		const paintSpeed = (row, r) => {
			const el = row.speed;
			el.title = '';
			el.classList.remove('good', 'mid', 'bad');
			if (r.state === 'error') {
				el.textContent = '↓ – ↑ –';
				el.classList.add('bad');
				if (r.error) el.title = r.error;
				return;
			}
			const dl = (r.download == null) ? null : (r.download * 8) / 1000000;
			const up = (r.upload == null) ? null : (r.upload * 8) / 1000000;
			const fmt = (v) => (v == null) ? '–' : (v >= 100 ? v.toFixed(0) : v.toFixed(1));
			if (r.state !== 'done' && dl == null) {
				el.textContent = _('testing…');
				el.style.opacity = '.6';
				return;
			}
			el.style.opacity = (r.state !== 'done') ? '.6' : '';
			el.textContent = '↓ %s ↑ %s'.format(fmt(dl), fmt(up));
			/* The bands the Nodes page uses: under 10 Mbit/s is why video buffers. */
			if (r.state === 'done')
				el.classList.add((dl == null || dl < 10) ? 'bad' : (dl < 50) ? 'mid' : 'good');
		};

		/* Both checks measure the group on screen. */
		let matches = null;
		const shownRows = () => matches || groups[shown]?.rows || [];
		const rowOf = (sid) => nodeRows.find((x) => x.sid === sid);

		const sweepMsg = E('span', { 'class': 'lc-progress muted', 'role': 'status', 'style': 'font-size:12px' }, '');
		let delayBusy = false;
		const runDelay = (rows) => {
			if (delayBusy || !rows.length) return Promise.resolve();
			delayBusy = true;
			for (const r of rows) { r.delay.textContent = '…'; r.delay.classList.remove('mid', 'bad'); }
			sweepMsg.style.color = '';
			sweepMsg.textContent = _('Testing…');
			return callNodesProbeStart(rows.map((r) => r.sid).join(' ')).then((res) => {
				if (!res || res.result !== true)
					throw new Error(res?.error || _('could not start the test'));
				const total = res.total || rows.length;
				/* The router checks 12 nodes at a time, up to ~13 s for a dead one. */
				const deadline = Date.now() + 90000 + Math.ceil(total / 12) * 13000;
				const step = () => new Promise((ok) => window.setTimeout(ok, 1500))
					.then(callNodesProbeStatus)
					.then((st) => {
						if (typeof st?.running !== 'boolean') throw new Error(_('RPC error'));
						for (const r of (st?.results || [])) {
							const row = rowOf(r.section);
							if (row) paint(row, r.delay);
						}
						const seen = (st?.results || []).length;
						if (!st || st.running !== true) {
							sweepMsg.textContent = _('Tested %d of %d nodes.').format(seen, total);
							return;
						}
						sweepMsg.textContent = _('Testing… %d of %d').format(seen, total);
						if (Date.now() > deadline) {
							sweepMsg.textContent = _('Test timed out.');
							return;
						}
						return step();
					});
				return step();
			}).catch((e) => { sweepMsg.textContent = e.message || _('Test failed'); })
				.finally(() => {
					delayBusy = false;
					for (const r of rows)
						if (r.delay.textContent === '…') r.delay.textContent = '—';
				});
		};
		const sweepBtn = E('button', {
			'class': 'lc-ov-btn', 'type': 'button',
			'disabled': nodes.length ? null : '',
			'click': ui.createHandlerFn(this, () => runDelay(shownRows())),
			'title': _('Check delay'), 'aria-label': _('Check delay')
		}, svgIcon('timer', 18));

		/* One node at a time on the router, since two transfers over one line measure each
		 * other. A press while another run is going queues these nodes behind it. */
		let speedStopped = false;
		const stopBtn = E('button', {
			'class': 'lc-ov-btn stop', 'type': 'button',
			'style': 'display:none',
			'click': () => {
				speedStopped = true;
				stopBtn.disabled = true;
				stopBtn.textContent = _('Stopping…');
				return L.resolveDefault(callSpeedtestStop(), {});
			}
		}, [ _('Stop') ]);
		const showStop = (on) => {
			stopBtn.style.display = on ? '' : 'none';
			if (on) { stopBtn.disabled = false; stopBtn.textContent = _('Stop'); }
		};

		const runSpeed = (rows) => {
			if (!rows.length) return Promise.resolve();
			const mine = {};
			for (const r of rows) mine[r.sid] = true;

			speedStopped = false;
			showStop(true);
			sweepMsg.style.color = '';
			sweepMsg.textContent = _('Starting…');

			return callSpeedtestStart(rows.map((r) => r.sid).join(' ')).then((res) => {
				const attached = (res && res.result !== true && res.running === true);
				const queued = (res && res.result === true && res.queued === true);
				if (!res || (res.result !== true && !attached))
					throw new Error(res?.error || _('could not start the test'));

				if (attached)
					sweepMsg.textContent = _('A test was already running — showing it.');
				else {
					if (queued)
						sweepMsg.textContent = _('Queued — these nodes are measured once the running test finishes.');
					for (const r of rows) { r.speed.textContent = '…'; r.speed.style.color = ''; r.speed.title = ''; }
				}

				const total = rows.length;
				const deadline = Date.now() + ((queued || attached) ? 1800000 : Math.max(120000, total * 60000));

				const step = () => new Promise((ok) => window.setTimeout(ok, 1500))
					.then(callSpeedtestStatus)
					.then((st) => {
						if (typeof st?.running !== 'boolean') throw new Error(_('RPC error'));
						const results = st.results || [];
						for (const r of results) {
							const row = rowOf(r.section);
							if (row) paintSpeed(row, r);
						}
						const ours = results.filter((r) => mine[r.section]);

						if (!st || st.running !== true) {
							showStop(false);
							/* A node the run never finished keeps no half figure that reads as live. */
							const final = {};
							for (const r of ours)
								if (r.state === 'done' || r.state === 'error') final[r.section] = true;
							for (const r of rows)
								if (!final[r.sid]) { r.speed.textContent = ''; r.speed.style.color = ''; }
							const done = ours.filter((r) => r.state === 'done').length;
							sweepMsg.textContent = speedStopped
								? _('Stopped — %d of %d nodes measured.').format(done, total)
								: _('Tested %d of %d nodes.').format(done, total);
							return;
						}

						const waiting = (st.pending || []).filter((sec) => mine[sec]).length;
						sweepMsg.textContent = (!ours.length && waiting)
							? _('Queued — %d nodes waiting for the running test.').format(waiting)
							: _('Testing… %d of %d').format(ours.length, total);

						if (Date.now() > deadline) {
							showStop(false);
							sweepMsg.style.color = '#c33';
							sweepMsg.textContent = _('Test timed out.');
							return;
						}
						return step();
					});
				return step();
			}).catch((e) => {
				showStop(false);
				sweepMsg.style.color = '#c33';
				sweepMsg.textContent = e.message || _('Test failed');
			}).finally(() => {
				for (const r of rows)
					if (r.speed.textContent === '…') r.speed.textContent = '';
			});
		};

		const speedBtn = E('button', {
			'class': 'lc-ov-btn', 'type': 'button',
			'disabled': nodes.length ? null : '',
			'click': ui.createHandlerFn(this, () => runSpeed(shownRows())),
			'title': _('Check speed'), 'aria-label': _('Check speed')
		}, svgIcon('gauge', 19));

		/* Nodes grouped by subscription, named after the provider's profile-title when it
		 * sends one and after the URL fragment or host otherwise. Own nodes come first,
		 * split by the folders the Nodes page sorts them into. */
		const byHash = (option) => {
			const out = {};
			for (const e of (uci.get('limcore', 'subscription', option) || [])) {
				const m = e.match(/^([0-9a-f]{32}) (.+)$/);
				if (m) out[m[1]] = m[2];
			}
			return out;
		};
		const titles = byHash('subscription_title');
		const infos = byHash('subscription_info');
		const groups = (uci.get('limcore', 'subscription', 'subscription_url') || []).map((url) => {
			const hash = limcore.calcStringMD5(url.replace(/#.*$/, ''));
			let fallback = url;
			try {
				const u = new URL(url);
				fallback = u.hash ? decodeURIComponent(u.hash.slice(1)) : u.hostname;
			} catch (e) {}
			return { hash, title: titles[hash] || fallback, info: infos[hash] || null };
		});
		const known = groups.map((g) => g.hash);
		const isOwn = (sid) => !known.includes(uci.get('limcore', sid, 'grouphash'));
		const folderOf = (sid) => String(uci.get('limcore', sid, 'folder') || '').trim();
		const folders = [...new Set(nodes.filter((n) => isOwn(n['.name']) && folderOf(n['.name']))
			.map((n) => folderOf(n['.name'])))].sort((a, b) => a.localeCompare(b));
		for (const f of folders.reverse())
			groups.unshift({ hash: null, folder: f, title: f });
		if (nodes.some((n) => isOwn(n['.name']) && !folderOf(n['.name'])))
			groups.unshift({ hash: null, folder: '', title: _('Own nodes') });
		for (const g of groups)
			g.rows = nodeRows.filter((r) => g.hash ? uci.get('limcore', r.sid, 'grouphash') === g.hash
			                                       : isOwn(r.sid) && folderOf(r.sid) === g.folder);
		/* The order the tabs were dragged into; a group it does not name keeps its place
		 * behind the ones it does. */
		const groupKey = (g) => g.hash || ('folder:' + g.folder);
		const savedOrder = L.toArray(uci.get('limcore', 'config', 'group_order'));
		if (savedOrder.length) {
			const at = new Map(groups.map((g, i) => [ g, i ]));
			const rank = (g) => { const i = savedOrder.indexOf(groupKey(g)); return (i < 0) ? savedOrder.length + at.get(g) : i; };
			groups.sort((a, b) => rank(a) - rank(b));
		}

		const gridEl = E('div', { 'class': 'lc-ov-grid' });
		const tabsEl = E('div', { 'class': 'lc-ov-tabs', 'role': 'tablist', 'aria-label': _('Subscriptions') });
		const subEl = E('div', { 'class': 'lc-ov-sub' });
		let shown = groups.findIndex((g) => g.rows.some((r) => r.sid === mainNode));
		try {
			const back = sessionStorage.getItem('limcore-ov-group');
			sessionStorage.removeItem('limcore-ov-group');
			if (back && groups.some((g) => g.hash === back))
				shown = groups.findIndex((g) => g.hash === back);
		} catch (e) {}
		if (shown < 0) shown = 0;

		const updateSub = (g, btn) => {
			if (!confirm(_('Update subscription %s? If the provider changed anything, the core restarts at the end and the connection drops for a moment.').format(g.title)))
				return;
			btn.disabled = true;
			btn.textContent = _('Fetching nodes…');
			return fs.exec_direct('/etc/limcore/scripts/update_subscriptions.uc', [ g.hash ])
				.then((out) => {
					if (!String(out).includes('LIMCORE_SUB_OK'))
						throw new Error(_('the update did not finish, the LimCore log has the details'));
					/* Back on this subscription after the reload, not on the main node's. */
					try { sessionStorage.setItem('limcore-ov-group', g.hash); } catch (e) {}
					location.reload();
				})
				.catch((err) => {
					btn.disabled = false;
					btn.textContent = _('Update');
					ui.addNotification(null, E('p', _('An error occurred during updating subscriptions: %s').format(err?.message || err)), 'error');
				});
		};

		/* Traffic used and left, and until when, as the provider reports them in the
		 * subscription-userinfo header. */
		const quotaEl = (info) => {
			if (!info) return '';
			const [ up, down, total, expire ] = info.split(' ').map((x) => +x || 0);
			const used = up + down;
			const left = [];
			const usedText = total ? _('Traffic: %s of %s').format(fmtBytes(used), fmtBytes(total))
				: _('Traffic: %s').format(fmtBytes(used));
			let until = '';
			if (expire) {
				const d = new Date(expire * 1000);
				until = _('until %s').format(d.toLocaleDateString(document.documentElement.lang || undefined,
					{ day: 'numeric', month: 'long', year: (d.getFullYear() !== new Date().getFullYear()) ? 'numeric' : undefined }));
			}
			left.push(E('div', { 'class': 't' }, [ E('span', {}, usedText), E('span', {}, until) ]));
			if (total)
				left.push(E('div', { 'class': 'track' },
					E('div', { 'class': 'fillbar', 'style': 'width:%d%%'.format(Math.min(100, Math.round(used * 100 / total))) })));
			return E('div', { 'class': 'lc-ov-quota' }, left);
		};

		const search = E('input', { type: 'search', 'class': 'lc-search', placeholder: _('Search servers'), 'aria-label': _('Search servers') });
		const ownTitle = E('strong', { 'class': 'lc-own' });
		const filter = () => {
			const term = search.value.trim().toLowerCase();
			matches = term ? nodeRows.filter((r) => (r.tile.title + ' ' + r.proto.textContent).toLowerCase().includes(term)) : null;
			tabsEl.hidden = subEl.hidden = !!matches;
			dom.content(ownTitle, [ matches ? _('Servers') : groups[0]?.folder || _('My servers'), E('small', {}, String(shownRows().length)) ]);
			const tiles = shownRows().map((r) => r.tile);
			if (!matches && nodes.length) tiles.unshift(autoTile.tile);
			sweepBtn.disabled = speedBtn.disabled = !shownRows().length;
			dom.content(gridEl, tiles.length ? tiles : E('em', {}, _('No servers found')));
		};
		search.addEventListener('input', filter);
		const showGroup = (i) => {
			shown = i;
			const g = groups[i];
			filter();
			Array.prototype.forEach.call(tabsEl.children, (b, j) => {
				b.classList.toggle('on', j === i);
				b.setAttribute('aria-selected', j === i ? 'true' : 'false');
			});
			if (g && g.hash) {
				const btn = E('button', { 'class': 'lc-ov-btn fill', 'type': 'button' }, _('Update'));
				btn.addEventListener('click', () => updateSub(g, btn));
				dom.content(subEl, [ quotaEl(g.info) || E('span', { 'class': 'muted', 'style': 'flex:1;font-size:12px' },
					_('%d servers').format(g.rows.length)), btn ]);
			} else
				dom.content(subEl, '');
		};

		/* The group the traffic is on, seen without opening every tab. */
		const markLive = () => groups.forEach((g, i) => tabsEl.children[i]?.classList.toggle('live',
			g.rows.some((r) => r.tile.classList.contains('active'))));

		/* Tabs are dragged into the order wanted; it is kept on the router, so every browser
		 * shows the same. */
		let dragFrom = -1;
		const clearDrop = () => Array.prototype.forEach.call(tabsEl.children, (b) => b.classList.remove('drop', 'drop-after', 'dragging'));
		const moveGroup = (from, to) => {
			if (from < 0 || from === to)
				return;
			const cur = groups[shown];
			groups.splice(to, 0, groups.splice(from, 1)[0]);
			shown = groups.indexOf(cur);
			renderTabs();
			showGroup(shown);
			markLive();
			return L.resolveDefault(callGroupOrderSet(groups.map(groupKey)), {}).then((res) => {
				if (res?.result !== true)
					ui.addNotification(null, E('p', _('Could not save the order of the groups.')));
			});
		};
		const renderTabs = () => tabsEl.replaceChildren(...groups.map((g, i) => E('button', {
			'class': 'lc-ov-tab',
			'type': 'button',
			'role': 'tab',
			'draggable': 'true',
			'title': _('Drag to change the order'),
			'click': () => showGroup(i),
			'dragstart': (ev) => {
				dragFrom = i;
				ev.dataTransfer.effectAllowed = 'move';
				ev.dataTransfer.setData('text/plain', String(i));
				ev.currentTarget.classList.add('dragging');
			},
			'dragover': (ev) => {
				if (dragFrom < 0) return;
				ev.preventDefault();
				ev.dataTransfer.dropEffect = 'move';
				clearDrop();
				if (i !== dragFrom) ev.currentTarget.classList.add(i > dragFrom ? 'drop-after' : 'drop');
			},
			'drop': (ev) => {
				ev.preventDefault();
				const from = dragFrom;
				dragFrom = -1;
				clearDrop();
				moveGroup(from, i);
			},
			'dragend': () => { dragFrom = -1; clearDrop(); }
		}, [ limcore.renderNodeLabel(g.title), E('span', { 'class': 'muted' }, ' · %d'.format(g.rows.length)) ])));

		const withTabs = groups.length > 1 || groups.some((g) => g.hash);
		if (withTabs)
			renderTabs();
		showGroup(shown);

		/* Asked of the core after the page is up: the name, protocol and delay of the node
		 * the traffic is on. */
		let activeTag = null, selected = null;
		const selectForPing = (sid) => {
			selected = rowOf(sid);
			ping.disabled = !selected;
		};
		ping.addEventListener('click', async () => {
			if (!selected || delayBusy) return;
			const row = selected;
			ping.disabled = true;
			viaPing.textContent = '…';
			try { await runDelay([ row ]); }
			finally {
				ping.disabled = !selected;
				if (selected === row) {
					viaPing.className = row.delay.className;
					viaPing.textContent = row.delay.textContent;
				}
			}
		});
		const refreshActive = () => {
			if (!running) {
				selectForPing(mainNode);
				dom.content(viaName, selected ? limcore.renderNodeLabel(nodeLabel(mainNode)) : isPool ? _('Best node') : _('No active node'));
				viaProto.textContent = selected ? protoLabel(mainNode) : '';
				viaPing.textContent = selected?.delay.textContent || '';
				viaPing.className = selected?.delay.className || 'lc-ov-ping mono';
				for (const row of nodeRows) row.tile.classList.toggle('active', row.sid === mainNode);
				autoTile.tile.classList.toggle('active', isPool);
				markLive();
				return Promise.resolve();
			}
			return L.resolveDefault(callActiveNode('main-out'), {}).then((ret) => {
				if (!ret || ret.error || !ret.node) {
					dom.content(viaName, _('no active node'));
					viaProto.textContent = '';
					viaPing.textContent = '';
					activeTag = null;
					selectForPing(null);
				} else {
					/* With a single node as the main one there is no group to ask: the answer
					 * is main-out itself, and the node behind it is the one configured. */
					activeTag = /^cfg-.+-out$/.test(ret.node) ? ret.node
						: (/^(nil|urltest)$/.test(mainNode) ? ret.node : 'cfg-' + mainNode + '-out');
					/* A provider's group is named the way its app names it; the member it is on
					 * carries the provider's internal tag, which means nothing to anyone. */
					const sid = groupMain ? mainNode : (activeTag.match(/^cfg-(.+)-out$/) || [])[1];
					selectForPing(sid);
					dom.content(viaName, limcore.renderNodeLabel(groupMain ? nodeLabel(mainNode) : tagLabel(activeTag)));
					viaProto.textContent = sid ? protoLabel(sid) : '';
					if (limcore.delayBand(ret.delay) === 'none') { viaPing.textContent = ''; viaPing.className = 'lc-ov-ping mono'; }
					else paintPing(viaPing, ret.delay);
				}
				/* In the pool the pick is either held on a node or left to URLTest. */
				const held = isPool && /^cfg-.+-out$/.test(ret?.selected || '');
				howText = isPool ? (held ? _('Held on this node by hand') : _('Best node picked it'))
					: groupMain ? _('The provider\'s group picks the server') : _('Main node');
				paintHow();
				for (const row of nodeRows)
					row.tile.classList.toggle('active', groupMain ? row.sid === mainNode
					                                              : activeTag === 'cfg-' + row.sid + '-out');
				autoTile.tile.classList.toggle('active', isPool && !held);
				markLive();
			});
		};

		/* The last delays measured, kept on the router across checks of other groups and
		 * the reload after a node is chosen, so the tiles are not blank until someone
		 * presses Check. While a check runs its own figures are newer. */
		L.resolveDefault(callNodesProbeStatus(), null).then((st) => {
			if (!st) return;
			const last = Object.assign({}, st.last || {});
			if (st.running)
				for (const r of (st.results || [])) last[r.section] = r.delay;
			for (const sid in last) {
				const row = rowOf(sid);
				if (row) paint(row, last[sid]);
			}
		});

		const nodesBlock = E('section', { 'class': 'lc-ov-main', 'aria-label': _('Servers') }, [
			E('div', { 'class': 'lc-ov-bar' }, [
				E('h2', { 'class': 'lc-ov-h' }, _('Servers')),
				sweepBtn, speedBtn, stopBtn
			]),
			sweepMsg,
			nodes.length ? E('label', { 'class': 'lc-find' }, [ svgIcon('search', 17), search ]) : '',
			E('div', { 'class': 'lc-ov-card' }, [
				withTabs ? tabsEl : nodes.length ? ownTitle : '',
				subEl,
				nodes.length ? gridEl : E('em', {}, [ _('No nodes configured.') + ' ', E('a', { 'href': L.url('admin/vpn/limcore/node') + '?tab=subscription', 'style': 'text-decoration:underline' }, _('Add a subscription')) ]),
				nodes.length ? E('div', { 'class': 'lc-ov-hint' }, isPool
					? _('Click a node to hold traffic on it; the change is immediate. Best node hands the choice back to the pool.')
					: _('Click a node to make it the main node. LimCore restarts to apply it.')) : ''
			])
		]);

		/* --- polling ------------------------------------------------------------------------ */
		const refreshSvc = () => L.resolveDefault(callServiceList('limcore'), {}).then((res) => {
			const st = res?.limcore;
			if (switching)
				return;
			if (!st) {
				running = null;
				paintPower(null);
				return;
			}
			const was = running;
			running = !!st.running;
			paintPower(st);
			if (running !== was) refreshActive();
		});
		poll.add(() => document.hidden ? Promise.resolve() : refreshSvc(), 5);
		refreshActive();
		poll.add(() => document.hidden ? Promise.resolve() : refreshActive(), 10);
		if (new URLSearchParams(location.search).get('panel') !== 'stats')
			return E('div', { 'class': 'lc-ov lc-home' }, [ E('style', {}, css), nodesBlock, hero ]);

		refreshStats();
		poll.add(() => document.hidden ? Promise.resolve() : refreshStats(), 3);

		/* --- routing, devices --------------------------------------------------------------- */
		const rowLink = (path, k, v, sub) => E('a', { 'class': 'lc-ov-row', 'href': L.url('admin/vpn/limcore/' + path) }, [
			E('span', { 'class': 'k' }, sub ? [ k, E('small', {}, sub) ] : k),
			v,
			E('span', { 'class': 'muted', 'style': 'display:inline-flex' }, svgIcon('chevron', 16))
		]);
		const listNames = rules.map((r) => SOURCES[r.source] || r.source);
		const listsVal = (mode === 'proxy_banned_ru' && !rules.length)
			? E('span', { 'class': 'val warn' }, _('none: everything goes direct'))
			: E('span', { 'class': 'val' }, listNames.length ? listNames.slice(0, 3).join(', ') + (listNames.length > 3 ? ' +%d'.format(listNames.length - 3) : '') : '—');
		const devicesVal = E('span', { 'class': 'val mono' }, '…');
		L.resolveDefault(callDevices(), null).then((ret) => {
			const list = ret?.devices || [];
			const online = list.filter((d) => d.online).length;
			const paused = list.filter((d) => d.paused).length;
			devicesVal.textContent = list.length ? (paused
				? _('%d online · %d paused').format(online, paused)
				: _('%d online of %d').format(online, list.length)) : '—';
		});
		const routingBlock = E('div', { 'class': 'lc-ov-block' }, [
			E('div', { 'class': 'lc-ov-bar' }, E('h2', { 'class': 'lc-ov-h' }, _('Routing'))),
			E('div', { 'class': 'lc-ov-rows' }, [
				rowLink('routing', MODES[mode] || mode, '', MODE_HINTS[mode]),
				mode == 'proxy_banned_ru' ? rowLink('routing', _('Lists'), listsVal) : '',
				rowLink('devices/control', _('Devices'), devicesVal)
			].filter((x) => x))
		]);

		/* --- updates and channel -------------------------------------------------------- */
		const updRows = E('div', { 'class': 'lc-ov-rows' }, E('div', { 'class': 'lc-ov-row' }, E('span', { 'class': 'k muted' }, _('Collecting data...'))));
		const showUpdates = (ret, tries) => {
			if (ret && (ret.pending || ret.refreshing) && tries < 30)
				window.setTimeout(() => L.resolveDefault(callCheckAll(''), null)
					.then((next) => showUpdates(next, tries + 1)), 3000);
			if (ret && ret.pending && tries < 30)
				return;
			/* "1.14.3-extended-2.7.3-lite" is sing-box-extended 2.7.3: the part people compare. */
			const short = (v) => v ? String(v).replace(/^.*-extended-/, '').replace(/-lite$/, '') : v;
			const rows = (!ret || !ret.components)
				? [ E('div', { 'class': 'lc-ov-row' }, E('span', { 'class': 'k muted' }, _('Could not check components'))) ]
				: ret.components.map((c) => {
					let text, warn = false;
					if (c.latest === null) text = (short(c.installed) || '?') + ' · ' + _('could not check');
					else if (c.update_available) { text = '%s → %s'.format(short(c.installed), short(c.latest)); warn = true; }
					else if (!c.installed) text = '—';
					else text = short(c.installed) + ' · ' + _('latest');
					const name = (c.name === 'LimCore App') ? 'LimCore'
						: /lite/.test(c.name) ? _('Core (lite)') : _('Core');
					return E('div', { 'class': 'lc-ov-row' }, [ E('span', { 'class': 'k' }, name), E('span', { 'class': 'val mono' + (warn ? ' warn' : (c.latest !== null ? ' ok' : '')) }, text) ]);
				});
			const app = ret?.components?.find((c) => c.name === 'LimCore App');
			if (app && app.installed)
				versionChip.textContent = app.installed + (channel === 'dev' ? ' · ' + _('beta') : '');
			dom.content(updRows, rows);
		};
		L.resolveDefault(callCheckAll(''), null).then((ret) => showUpdates(ret, 0));

		const updatesBlock = E('div', { 'class': 'lc-ov-block' }, [
			E('div', { 'class': 'lc-ov-bar' }, [
				E('h2', { 'class': 'lc-ov-h' }, _('Updates')),
				E('a', { 'class': 'muted', 'style': 'font-size:12px', 'href': L.url('admin/vpn/limcore/system/core') }, _('Core and logs'))
			]),
			updRows
		]);

		return E('div', { 'class': 'lc-ov lc-stats' }, [
			E('style', {}, css), header, E('h2', {}, _('Statistics')), meters,
			E('div', { 'class': 'lc-summary' }, [ routingBlock, updatesBlock ])
		]);
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
