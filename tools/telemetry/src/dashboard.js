// HTML pages of the dashboard. Plain server-rendered pages, no scripts.

import { PLATFORMS } from "./platforms.js";

const COLORS = { android: "#3ddc84", windows: "#4ca3f5", linux: "#f5b83d", decky: "#b07cf5", openwrt: "#f57c7c" };

const esc = (value) =>
  String(value ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);

const day = (date, back = 0) => new Date(date.getTime() - back * 86_400_000).toISOString().slice(0, 10);

function page(title, content) {
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(title)}</title>
<style>
:root { --bg: #f4f4f4; --card: #fff; --ink: #1a1a1a; --muted: #6b6b6b; --line: #e2e2e2; --accent: #1a1a1a; --bad: #d64545; --good: #2e9e5b; }
@media (prefers-color-scheme: dark) { :root { --bg: #121212; --card: #1f1f1f; --ink: #e6e6e6; --muted: #9a9a9a; --line: #2f2f2f; --accent: #e6e6e6; --bad: #ff6b6b; --good: #5fd08a; } }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--ink); font: 14px/1.45 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; }
main { max-width: 1180px; margin: 0 auto; padding: 20px 16px 48px; }
header { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; justify-content: space-between; margin-bottom: 16px; }
h1 { font-size: 20px; margin: 0; } h2 { font-size: 15px; margin: 0 0 10px; } a { color: inherit; }
.grid { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); margin-bottom: 12px; }
.card { background: var(--card); border: 1px solid var(--line); border-radius: 14px; padding: 14px; margin-bottom: 12px; overflow-x: auto; }
.stat .n { font-size: 26px; font-weight: 650; } .stat .l { color: var(--muted); font-size: 12px; }
.dot { display: inline-block; width: 9px; height: 9px; border-radius: 50%; margin-right: 6px; }
table { width: 100%; border-collapse: collapse; } th, td { text-align: left; padding: 6px 8px; border-bottom: 1px solid var(--line); vertical-align: top; }
th { color: var(--muted); font-weight: 500; font-size: 12px; } td.num, th.num { text-align: right; font-variant-numeric: tabular-nums; }
.muted { color: var(--muted); } .bad { color: var(--bad); } .good { color: var(--good); }
.tag { display: inline-block; padding: 1px 7px; border-radius: 99px; border: 1px solid var(--line); font-size: 12px; }
pre { white-space: pre-wrap; word-break: break-word; font: 12px/1.5 ui-monospace, Consolas, monospace; margin: 0; }
form.inline { display: inline; } input, button { font: inherit; color: inherit; background: var(--card); border: 1px solid var(--line); border-radius: 8px; padding: 6px 10px; }
button { cursor: pointer; } svg text { fill: var(--muted); font-size: 10px; }
.two { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(320px, 1fr)); } .two > .card { margin-bottom: 0; }
</style></head><body><main>${content}</main></body></html>`;
}

function platformName(p) {
  return `<span class="dot" style="background:${COLORS[p] || "#888"}"></span>${esc(p)}`;
}

/** Daily active installs as stacked bars per platform. */
function chart(rows, days, today) {
  const dates = Array.from({ length: days }, (_, i) => day(today, days - 1 - i));
  const byDay = new Map(dates.map((d) => [d, {}]));
  for (const r of rows) if (byDay.has(r.day)) byDay.get(r.day)[r.platform] = r.n;
  const max = Math.max(1, ...dates.map((d) => Object.values(byDay.get(d)).reduce((a, b) => a + b, 0)));
  const w = 900, h = 180, pad = 22, bw = (w - pad) / days;
  let bars = "";
  dates.forEach((d, i) => {
    let y = h - pad;
    const counts = byDay.get(d);
    const total = Object.values(counts).reduce((a, b) => a + b, 0);
    for (const p of PLATFORMS) {
      const n = counts[p] || 0;
      if (!n) continue;
      const bh = ((h - pad - 8) * n) / max;
      y -= bh;
      bars += `<rect x="${(pad + i * bw + 1).toFixed(1)}" y="${y.toFixed(1)}" width="${(bw - 2).toFixed(1)}" height="${bh.toFixed(1)}" rx="2" fill="${COLORS[p]}"><title>${d} ${p}: ${n}</title></rect>`;
    }
    if (i % 5 === days % 5 || i === days - 1) bars += `<text x="${(pad + i * bw + bw / 2).toFixed(1)}" y="${h - 6}" text-anchor="middle">${d.slice(5)}</text>`;
    if (i === days - 1 && total) bars += `<text x="${(pad + i * bw + bw / 2).toFixed(1)}" y="${(y - 3).toFixed(1)}" text-anchor="middle">${total}</text>`;
  });
  bars += `<text x="0" y="12">${max}</text>`;
  return `<svg viewBox="0 0 ${w} ${h}" width="100%" role="img" aria-label="Daily active installs">${bars}</svg>`;
}

function issuesTable(issues) {
  if (!issues.length) return `<p class="muted">No open issues.</p>`;
  return `<table><tr><th>Issue</th><th>Platform</th><th class="num">Events</th><th class="num">Installs</th><th>Versions</th><th>Last seen</th></tr>${issues
    .map(
      (i) => `<tr><td><a href="/issue/${i.fingerprint}">${esc(i.title)}</a><br><span class="tag">${esc(i.kind)}</span> <span class="muted">${esc(i.code)}</span></td>
<td>${platformName(i.platform)}</td><td class="num">${i.count}</td><td class="num">${i.installs}</td>
<td class="muted">${esc(i.first_version)}${i.first_version !== i.last_version ? ` – ${esc(i.last_version)}` : ""}</td><td class="muted">${esc(i.last_seen.slice(0, 16).replace("T", " "))}</td></tr>`,
    )
    .join("")}</table>`;
}

export async function renderOverview(db, today) {
  const d1 = day(today), d7 = day(today, 6), d30 = day(today, 29);
  const q = (sql, ...args) => db.prepare(sql).bind(...args);
  const [daily, weekly, monthly, total, fresh, versions, countries, modes, issues, crashed, logs, errors] = (
    await db.batch([
      q("SELECT day, platform, COUNT(*) AS n FROM active WHERE day >= ? GROUP BY day, platform", d30),
      q("SELECT platform, COUNT(DISTINCT id) AS n FROM active WHERE day >= ? GROUP BY platform", d7),
      q("SELECT platform, COUNT(DISTINCT id) AS n FROM active WHERE day >= ? GROUP BY platform", d30),
      q("SELECT platform, COUNT(*) AS n FROM installs GROUP BY platform"),
      q("SELECT platform, COUNT(*) AS n FROM installs WHERE first_seen >= ? GROUP BY platform", d7),
      q("SELECT platform, version, COUNT(DISTINCT id) AS n FROM active WHERE day >= ? GROUP BY platform, version ORDER BY platform, n DESC", d7),
      q("SELECT country, COUNT(DISTINCT id) AS n FROM active WHERE day >= ? GROUP BY country ORDER BY n DESC LIMIT 12", d30),
      q("SELECT platform, mode, COUNT(DISTINCT id) AS n FROM active WHERE day >= ? AND mode != '' GROUP BY platform, mode ORDER BY platform, n DESC", d7),
      q(`SELECT i.*, (SELECT COUNT(DISTINCT e.id) FROM events e WHERE e.fingerprint = i.fingerprint) AS installs
         FROM issues i WHERE status = 'open' ORDER BY last_seen DESC LIMIT 60`),
      q(`SELECT e.platform, e.version, COUNT(DISTINCT e.id) AS n FROM events e JOIN issues i USING (fingerprint)
         WHERE i.kind = 'crash' AND e.at >= ? GROUP BY e.platform, e.version`, d7),
      q("SELECT code, at, platform, version, os, note, length(body) AS size FROM logs ORDER BY at DESC LIMIT 15"),
      q(`SELECT platform, code, SUM(n) AS n, SUM(installs) AS installs FROM error_counts WHERE day >= ?
         GROUP BY platform, code ORDER BY n DESC LIMIT 30`, d7),
    ])
  ).map((r) => r.results);

  const sum = (rows, p) => rows.find((r) => r.platform === p)?.n || 0;
  const today_ = (p) => daily.find((r) => r.day === d1 && r.platform === p)?.n || 0;
  const used = PLATFORMS.filter((p) => sum(total, p));
  const stats = (used.length ? used : PLATFORMS.slice(0, 3))
    .map(
      (p) => `<div class="card stat"><div>${platformName(p)}</div><div class="n">${today_(p)}</div>
<div class="l">today · ${sum(weekly, p)} week · ${sum(monthly, p)} month</div><div class="l">${sum(total, p)} installs · +${sum(fresh, p)} this week</div></div>`,
    )
    .join("");
  const crashMap = new Map(crashed.map((r) => [`${r.platform} ${r.version}`, r.n]));
  const versionRows = versions
    .map((v) => {
      const c = crashMap.get(`${v.platform} ${v.version}`) || 0;
      const free = v.n ? (100 * (1 - c / v.n)).toFixed(1) : "100.0";
      return `<tr><td>${platformName(v.platform)}</td><td>${esc(v.version || "?")}</td><td class="num">${v.n}</td><td class="num ${c ? "bad" : "good"}">${free}%</td></tr>`;
    })
    .join("");
  const all = (rows) => rows.reduce((a, r) => a + r.n, 0);

  return page(
    "LimCore telemetry",
    `<header><h1>LimCore · ${all(monthly)} users this month</h1>
<form action="/logs" method="get"><input name="code" placeholder="Logs code, e.g. K7M2-Q9XA" size="26"> <button>Open</button></form></header>
<div class="grid">${stats}</div>
<div class="card"><h2>Daily active installs, 30 days</h2>${chart(daily, 30, today)}</div>
<div class="card"><h2>Open issues</h2>${issuesTable(issues)}</div>
<div class="two">
<div class="card"><h2>Versions, last 7 days</h2><table><tr><th>Platform</th><th>Version</th><th class="num">Installs</th><th class="num">Crash-free</th></tr>${versionRows}</table></div>
<div class="card"><h2>Countries, 30 days</h2><table>${countries.map((c) => `<tr><td>${esc(c.country || "?")}</td><td class="num">${c.n}</td></tr>`).join("")}</table>
<h2 style="margin-top:14px">Modes, 7 days</h2><table>${modes.map((m) => `<tr><td>${platformName(m.platform)}</td><td>${esc(m.mode)}</td><td class="num">${m.n}</td></tr>`).join("")}</table></div>
</div>
<div class="card" style="margin-top:12px"><h2>Connection errors, 7 days</h2>${
      errors.length
        ? `<table><tr><th>Platform</th><th>Class</th><th class="num">Errors</th><th class="num">Install-days</th><th class="num">Share of users</th></tr>${errors
            .map((e) => {
              const share = sum(weekly, e.platform) ? ((100 * e.installs) / sum(weekly, e.platform)).toFixed(1) + "%" : "–";
              return `<tr><td>${platformName(e.platform)}</td><td>${esc(e.code)}</td><td class="num">${e.n}</td><td class="num">${e.installs}</td><td class="num">${share}</td></tr>`;
            })
            .join("")}</table>`
        : `<p class="muted">None reported.</p>`
    }</div>
<div class="card"><h2>Received logs</h2>${
      logs.length
        ? `<table><tr><th>Code</th><th>Platform</th><th>OS</th><th>Note</th><th class="num">Size</th><th>At</th></tr>${logs
            .map(
              (l) => `<tr><td><a href="/logs/${esc(l.code)}">${esc(l.code)}</a></td><td>${platformName(l.platform)} ${esc(l.version)}</td><td class="muted">${esc(l.os)}</td>
<td>${esc(l.note)}</td><td class="num">${Math.ceil(l.size / 1024)} KB</td><td class="muted">${esc(l.at.slice(0, 16).replace("T", " "))}</td></tr>`,
            )
            .join("")}</table>`
        : `<p class="muted">None yet.</p>`
    }</div>`,
  );
}

export async function renderIssue(db, fingerprint) {
  const issue = await db.prepare("SELECT * FROM issues WHERE fingerprint = ?").bind(fingerprint).first();
  if (!issue) return page("Not found", `<p><a href="/">←</a> No such issue.</p>`);
  const { results: events } = await db.prepare("SELECT * FROM events WHERE fingerprint = ? ORDER BY at DESC LIMIT 25").bind(fingerprint).all();
  const { results: versions } = await db
    .prepare("SELECT version, COUNT(*) AS n, COUNT(DISTINCT id) AS installs FROM events WHERE fingerprint = ? GROUP BY version ORDER BY n DESC")
    .bind(fingerprint)
    .all();
  const next = issue.status === "open" ? "resolved" : "open";
  const latest = events[0];
  return page(
    issue.title,
    `<header><h1><a href="/">LimCore</a> · ${esc(issue.title)}</h1>
<form class="inline" method="post" action="/issue/${fingerprint}/status"><input type="hidden" name="status" value="${next}"><button>${next === "resolved" ? "Mark resolved" : "Reopen"}</button></form></header>
<div class="card">${platformName(issue.platform)} <span class="tag">${esc(issue.kind)}</span> <span class="tag">${esc(issue.status)}</span> <span class="muted">${esc(issue.code)}</span>
<p>${issue.count} events · first ${esc(issue.first_seen.slice(0, 16).replace("T", " "))} (${esc(issue.first_version)}) · last ${esc(issue.last_seen.slice(0, 16).replace("T", " "))} (${esc(issue.last_version)})</p>
<table><tr><th>Version</th><th class="num">Events</th><th class="num">Installs</th></tr>${versions.map((v) => `<tr><td>${esc(v.version)}</td><td class="num">${v.n}</td><td class="num">${v.installs}</td></tr>`).join("")}</table></div>
${latest?.stack ? `<div class="card"><h2>Stack (latest)</h2><pre>${esc(latest.stack)}</pre></div>` : ""}
<div class="card"><h2>Events</h2><table><tr><th>At</th><th>Version</th><th>OS / device</th><th>Country</th><th>Message</th></tr>${events
      .map(
        (e) => `<tr><td class="muted">${esc(e.at.slice(0, 19).replace("T", " "))}</td><td>${esc(e.version)}</td><td>${esc(e.os)}<br><span class="muted">${esc(e.device)}</span></td><td>${esc(e.country)}</td>
<td><pre>${esc(e.message)}</pre>${e.log ? `<details><summary class="muted">log</summary><pre>${esc(e.log)}</pre></details>` : ""}</td></tr>`,
      )
      .join("")}</table></div>`,
  );
}

export function renderLogs(row) {
  return page(
    `Logs ${row.code}`,
    `<header><h1><a href="/">LimCore</a> · logs ${esc(row.code)}</h1><a href="/logs/${esc(row.code)}?raw=1">Download</a></header>
<div class="card">${platformName(row.platform)} ${esc(row.version)} · ${esc(row.os)} · ${esc(row.device)} · ${esc(row.country)} · ${esc(row.at.slice(0, 19).replace("T", " "))}
${row.note ? `<p>${esc(row.note)}</p>` : ""}</div>
<div class="card"><pre>${esc(row.body)}</pre></div>`,
  );
}
