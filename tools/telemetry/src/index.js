// LimCore telemetry: a Cloudflare Worker with a D1 database (schema.sql).
//
// The apps send (JSON, POST):
//   /v1/ping   once a day while used: who is active, on which platform and version, and how many
//              connection errors of each class (no texts) the app saw since its last ping;
//   /v1/event  a crash or a failed connection, grouped into issues by fingerprint;
//   /v1/logs   logs the user chose to send from the Logs screen; the answer has a code for support.
// Every body carries the common fields of `common()`. Nothing is stored about the request
// itself except the country Cloudflare derives from the address (the address is not kept).
//
// The dashboard (/, /issue/<fingerprint>, /logs/<code>) asks for HTTP Basic auth: any user name,
// the password is the ADMIN_TOKEN secret. With TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID set, new
// issues, reopened issues and received logs are posted to that chat, plus a daily summary.

import { scrub } from "./scrub.js";
import { renderIssue, renderLogs, renderOverview } from "./dashboard.js";

import { PLATFORMS } from "./platforms.js";
const KINDS = ["crash", "error"];
const LIMITS = { ping: 4_000, event: 200_000, logs: 1_500_000, part: 16_000 };
// Logs also come in parts (POST /v1/logs/part): some Russian networks cut a connection to Cloudflare
// after 16-20 KB, so the apps send zlib-compressed logs in pieces of ~9 KB, one connection each.
const MAX_PARTS = 40;
const EVENTS_PER_DAY = 30;
const LOGS_PER_DAY = 5;
const RETENTION_DAYS = { events: 90, logs: 30, active: 400, errors: 180 };

export default {
  async fetch(request, env, ctx) {
    try {
      return await route(request, env, ctx);
    } catch (error) {
      if (error instanceof HttpError) return new Response(error.message, { status: error.status });
      console.error(error);
      return new Response("internal error", { status: 500 });
    }
  },

  async scheduled(_controller, env, ctx) {
    await cleanUp(env);
    ctx.waitUntil(dailySummary(env));
  },
};

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function route(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (request.method === "POST" && path === "/v1/ping") return ping(await body(request, LIMITS.ping), request, env);
  if (request.method === "POST" && path === "/v1/event") return event(await body(request, LIMITS.event), request, env, ctx);
  if (request.method === "POST" && path === "/v1/logs/part") return logsPart(await body(request, LIMITS.part), request, env, ctx);
  if (request.method === "POST" && path === "/v1/logs") return logs(await body(request, LIMITS.logs), request, env, ctx);
  if (path.startsWith("/v1/")) throw new HttpError(404, "not found");

  if (!authorized(request, env)) {
    return new Response("LimCore telemetry", { status: 401, headers: { "WWW-Authenticate": 'Basic realm="LimCore telemetry"' } });
  }
  if (request.method === "GET" && path === "/") return html(await renderOverview(env.DB, new Date()));
  let match = path.match(/^\/issue\/([0-9a-f]{16})$/);
  if (match && request.method === "GET") return html(await renderIssue(env.DB, match[1]));
  match = path.match(/^\/issue\/([0-9a-f]{16})\/status$/);
  if (match && request.method === "POST") {
    const status = (await request.formData()).get("status") === "resolved" ? "resolved" : "open";
    await env.DB.prepare("UPDATE issues SET status = ? WHERE fingerprint = ?").bind(status, match[1]).run();
    return Response.redirect(new URL(`/issue/${match[1]}`, url).toString(), 303);
  }
  if (request.method === "GET" && path === "/logs") {
    const code = normalizeCode(url.searchParams.get("code") || "");
    return Response.redirect(new URL(`/logs/${code}`, url).toString(), 303);
  }
  match = path.match(/^\/logs\/([A-Za-z0-9-]{1,16})$/);
  if (match && request.method === "GET") {
    const row = await env.DB.prepare("SELECT * FROM logs WHERE code = ?").bind(normalizeCode(match[1])).first();
    if (!row) throw new HttpError(404, "no logs with this code");
    if (url.searchParams.has("raw")) {
      return new Response(row.body, {
        headers: {
          "Content-Type": "text/plain; charset=utf-8",
          "Content-Disposition": `attachment; filename="limcore-${row.code}.txt"`,
        },
      });
    }
    return html(renderLogs(row));
  }
  throw new HttpError(404, "not found");
}

function authorized(request, env) {
  if (!env.ADMIN_TOKEN) return false;
  const header = request.headers.get("Authorization") || "";
  if (!header.startsWith("Basic ")) return false;
  let decoded;
  try {
    decoded = atob(header.slice(6));
  } catch {
    return false;
  }
  return equal(decoded.slice(decoded.indexOf(":") + 1), env.ADMIN_TOKEN);
}

/** Compares in time that doesn't depend on where the strings differ. */
function equal(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function html(text) {
  return new Response(text, { headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } });
}

async function body(request, limit) {
  const length = Number(request.headers.get("Content-Length") || 0);
  if (length > limit) throw new HttpError(413, "too large");
  const text = await request.text();
  if (text.length > limit) throw new HttpError(413, "too large");
  let data;
  try {
    data = JSON.parse(text);
  } catch {
    throw new HttpError(400, "bad json");
  }
  if (!data || typeof data !== "object" || Array.isArray(data)) throw new HttpError(400, "bad json");
  return data;
}

function str(value, max) {
  return typeof value === "string" ? value.trim().slice(0, max) : "";
}

/** The fields every request has. */
export function common(data, request) {
  const id = str(data.id, 64).toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(id)) throw new HttpError(400, "bad id");
  const platform = str(data.platform, 16);
  if (!PLATFORMS.includes(platform)) throw new HttpError(400, "bad platform");
  return {
    id,
    platform,
    version: str(data.version, 32),
    os: str(data.os, 80),
    arch: str(data.arch, 32),
    lang: str(data.lang, 8),
    device: str(data.device, 80),
    country: str(request.cf?.country, 2),
  };
}

function now() {
  return new Date().toISOString();
}

async function touch(env, c, at) {
  await env.DB.prepare(
    `INSERT INTO installs (id, platform, first_seen, last_seen, version, os, arch, lang, country)
     VALUES (?1, ?2, ?3, ?3, ?4, ?5, ?6, ?7, ?8)
     ON CONFLICT (id) DO UPDATE SET platform = ?2, last_seen = ?3, version = ?4, os = ?5, arch = ?6, lang = ?7, country = ?8`,
  ).bind(c.id, c.platform, at, c.version, c.os, c.arch, c.lang, c.country).run();
}

async function ping(data, request, env) {
  const c = common(data, request);
  const at = now();
  const mode = str(data.mode, 24);
  await touch(env, c, at);
  await env.DB.prepare(
    `INSERT INTO active (day, id, platform, version, country, mode) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
     ON CONFLICT (day, id) DO UPDATE SET platform = ?3, version = ?4, country = ?5, mode = ?6`,
  ).bind(at.slice(0, 10), c.id, c.platform, c.version, c.country, mode).run();
  const errors = data.errors && typeof data.errors === "object" && !Array.isArray(data.errors) ? Object.entries(data.errors) : [];
  const counts = errors
    .map(([code, n]) => [str(code, 24).replace(/[^\w.-]/g, "_"), Math.min(Math.max(Math.trunc(Number(n)) || 0, 0), 10_000)])
    .filter(([code, n]) => code && n > 0)
    .slice(0, 20);
  if (counts.length) {
    await env.DB.batch(
      counts.map(([code, n]) =>
        env.DB.prepare(
          `INSERT INTO error_counts (day, platform, version, code, n, installs) VALUES (?1, ?2, ?3, ?4, ?5, 1)
           ON CONFLICT (day, platform, version, code) DO UPDATE SET n = n + ?5, installs = installs + 1`,
        ).bind(at.slice(0, 10), c.platform, c.version, code, n),
      ),
    );
  }
  return new Response(null, { status: 204 });
}

async function sentToday(env, table, id, at) {
  const row = await env.DB.prepare(`SELECT COUNT(*) AS n FROM ${table} WHERE id = ? AND at >= ?`).bind(id, at.slice(0, 10)).first();
  return row ? row.n : 0;
}

/** Lines that are stack frames, without line numbers, offsets and addresses. */
export function frames(stack) {
  return stack
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => /^at /.test(line) || /^[\w./*()-]+\(.*\)$/.test(line) || /^#\d+ /.test(line))
    .map((line) => line.replace(/0x[0-9a-f]+/gi, "").replace(/:\d+/g, "").replace(/\+.*$/, "").replace(/\d+/g, "#"))
    .slice(0, 6);
}

export async function fingerprint(platform, kind, code, stack, message) {
  const head = stack ? stack.split("\n")[0].split(":")[0].trim() : "";
  const shape = stack ? [head, ...frames(stack)].join("\n") : message.replace(/0x[0-9a-f]+|\d+/gi, "#");
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode([platform, kind, code, shape].join("\u0000")));
  return [...new Uint8Array(digest)].slice(0, 8).map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function event(data, request, env, ctx) {
  const c = common(data, request);
  const kind = str(data.kind, 16);
  if (!KINDS.includes(kind)) throw new HttpError(400, "bad kind");
  const code = str(data.code, 64).replace(/[^\w.-]/g, "_") || "unknown";
  const message = scrub(str(data.message, 2_000));
  const stack = scrub(str(data.stack, 60_000));
  const log = scrub(str(data.log, 120_000));
  const at = now();
  if ((await sentToday(env, "events", c.id, at)) >= EVENTS_PER_DAY) return new Response(null, { status: 204 });
  await touch(env, c, at);

  const fp = await fingerprint(c.platform, kind, code, stack, message);
  const title = (stack ? stack.split("\n")[0] : message ? `${code}: ${message}` : code).slice(0, 200);
  const before = await env.DB.prepare("SELECT status FROM issues WHERE fingerprint = ?").bind(fp).first();
  await env.DB.batch([
    env.DB.prepare(
      `INSERT INTO issues (fingerprint, platform, kind, code, title, first_seen, last_seen, first_version, last_version, count, status)
       VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?6, ?7, ?7, 1, 'open')
       ON CONFLICT (fingerprint) DO UPDATE SET last_seen = ?6, last_version = ?7, count = count + 1, status = 'open'`,
    ).bind(fp, c.platform, kind, code, title, at, c.version),
    env.DB.prepare(
      `INSERT INTO events (fingerprint, at, id, platform, version, os, device, country, message, stack, log)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).bind(fp, at, c.id, c.platform, c.version, c.os, c.device, c.country, message, stack, log),
  ]);
  if (!before || before.status === "resolved") {
    const what = before ? "Reopened" : "New";
    ctx.waitUntil(notify(env, `${what} ${kind} on ${c.platform} ${c.version}\n${title}\n${dashboardUrl(request, env, `/issue/${fp}`)}`));
  }
  return new Response(null, { status: 204 });
}

const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

export function newCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(8));
  const chars = [...bytes].map((b) => CODE_ALPHABET[b % CODE_ALPHABET.length]);
  return `${chars.slice(0, 4).join("")}-${chars.slice(4).join("")}`;
}

/** What a user typed or read out: any case, with or without the dash or spaces. */
export function normalizeCode(text) {
  const plain = text.toUpperCase().replace(/[^A-Z0-9]/g, "");
  return plain.length === 8 ? `${plain.slice(0, 4)}-${plain.slice(4)}` : plain.slice(0, 16);
}

async function logs(data, request, env, ctx) {
  const c = common(data, request);
  const text = scrub(str(data.logs, LIMITS.logs));
  if (!text) throw new HttpError(400, "no logs");
  const note = scrub(str(data.note, 2_000));
  return storeLogs(c, text, note, request, env, ctx);
}

async function storeLogs(c, text, note, request, env, ctx) {
  const at = now();
  if ((await sentToday(env, "logs", c.id, at)) >= LOGS_PER_DAY) throw new HttpError(429, "too many logs today");
  await touch(env, c, at);
  let code;
  for (let attempt = 0; attempt < 5; attempt++) {
    code = newCode();
    const result = await env.DB.prepare(
      `INSERT OR IGNORE INTO logs (code, at, id, platform, version, os, device, country, note, body)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).bind(code, at, c.id, c.platform, c.version, c.os, c.device, c.country, note, text).run();
    if (result.meta.changes) break;
    code = null;
  }
  if (!code) throw new HttpError(500, "no free code");
  ctx.waitUntil(notify(env, `Logs ${code} from ${c.platform} ${c.version} (${c.os})${note ? `\n${note}` : ""}\n${dashboardUrl(request, env, `/logs/${code}`)}`));
  return Response.json({ code });
}

/** One piece of zlib-compressed logs (base64); the last piece to arrive completes the upload. */
async function logsPart(data, request, env, ctx) {
  const c = common(data, request);
  const upload = str(data.upload, 64).toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(upload)) throw new HttpError(400, "bad upload");
  const n = data.n;
  const total = data.total;
  if (!Number.isInteger(n) || !Number.isInteger(total) || total < 1 || total > MAX_PARTS || n < 0 || n >= total) {
    throw new HttpError(400, "bad part");
  }
  const chunk = str(data.data, LIMITS.part);
  if (!chunk || !/^[A-Za-z0-9+/]+={0,2}$/.test(chunk)) throw new HttpError(400, "bad data");
  // zlib from the apps; gzip from routers, which have busybox gzip but no zlib in ucode.
  const format = data.format === undefined ? "deflate" : data.format;
  if (format !== "deflate" && format !== "gzip") throw new HttpError(400, "bad format");
  const note = scrub(str(data.note, 2_000));
  const at = now();
  if ((await sentToday(env, "logs", c.id, at)) >= LOGS_PER_DAY) throw new HttpError(429, "too many logs today");
  await env.DB.prepare(
    "INSERT OR REPLACE INTO log_parts (upload, n, total, at, id, note, data) VALUES (?, ?, ?, ?, ?, ?, ?)",
  ).bind(upload, n, total, at, c.id, note, chunk).run();
  const { results } = await env.DB.prepare("SELECT n, total, note, data FROM log_parts WHERE upload = ? AND id = ? ORDER BY n")
    .bind(upload, c.id).all();
  if (results.length !== total || results.some((row, i) => row.n !== i || row.total !== total)) {
    return Response.json({ received: results.length, total });
  }
  // Whoever deletes the pieces assembles the upload; a concurrent last piece finds nothing left.
  const removed = await env.DB.prepare("DELETE FROM log_parts WHERE upload = ? AND id = ?").bind(upload, c.id).run();
  if (removed.meta.changes < total) return Response.json({ received: total, total });
  let text;
  try {
    text = scrub((await inflate(results.map((row) => row.data), format)).trim());
  } catch {
    throw new HttpError(400, "bad logs");
  }
  if (!text) throw new HttpError(400, "no logs");
  return storeLogs(c, text, results[0].note || "", request, env, ctx);
}

/** base64 pieces -> one zlib or gzip stream -> text, refusing more than LIMITS.logs of output. */
async function inflate(pieces, format) {
  // Each piece is decoded on its own, so the apps may cut anywhere (padding inside a piece is fine).
  const bytes = Uint8Array.from(pieces.flatMap((piece) => [...atob(piece)].map((ch) => ch.charCodeAt(0))));
  const reader = new Blob([bytes]).stream().pipeThrough(new DecompressionStream(format)).getReader();
  const decoder = new TextDecoder();
  let text = "";
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.length;
    if (size > LIMITS.logs * 4) {
      await reader.cancel();
      throw new Error("too large");
    }
    text += decoder.decode(value, { stream: true });
  }
  return (text + decoder.decode()).slice(-LIMITS.logs);
}

function dashboardUrl(request, env, path) {
  return new URL(path, env.PUBLIC_URL || request.url).toString();
}

async function notify(env, text) {
  if (!env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) return;
  try {
    await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ chat_id: env.TELEGRAM_CHAT_ID, text: text.slice(0, 4000), disable_web_page_preview: true }),
    });
  } catch (error) {
    console.error("telegram", error);
  }
}

function daysAgo(days, from = new Date()) {
  return new Date(from.getTime() - days * 86_400_000).toISOString();
}

export async function cleanUp(env) {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM events WHERE at < ?").bind(daysAgo(RETENTION_DAYS.events)),
    env.DB.prepare("DELETE FROM logs WHERE at < ?").bind(daysAgo(RETENTION_DAYS.logs)),
    env.DB.prepare("DELETE FROM log_parts WHERE at < ?").bind(daysAgo(1)),
    env.DB.prepare("DELETE FROM active WHERE day < ?").bind(daysAgo(RETENTION_DAYS.active).slice(0, 10)),
    env.DB.prepare("DELETE FROM error_counts WHERE day < ?").bind(daysAgo(RETENTION_DAYS.errors).slice(0, 10)),
    env.DB.prepare("DELETE FROM issues WHERE last_seen < ? AND fingerprint NOT IN (SELECT fingerprint FROM events)").bind(daysAgo(RETENTION_DAYS.events)),
  ]);
}

async function dailySummary(env) {
  if (!env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) return;
  const yesterday = daysAgo(1).slice(0, 10);
  const { results: users } = await env.DB.prepare("SELECT platform, COUNT(*) AS n FROM active WHERE day = ? GROUP BY platform ORDER BY n DESC")
    .bind(yesterday).all();
  const { results: issues } = await env.DB.prepare(
    `SELECT platform, kind, COUNT(*) AS issues, SUM(n) AS events FROM
       (SELECT i.platform, i.kind, COUNT(*) AS n FROM events e JOIN issues i USING (fingerprint)
        WHERE e.at >= ? AND e.at < ? GROUP BY e.fingerprint) GROUP BY platform, kind`,
  ).bind(yesterday, daysAgo(0).slice(0, 10)).all();
  const lines = [`LimCore ${yesterday}`];
  lines.push(users.length ? users.map((u) => `${u.platform}: ${u.n}`).join(", ") : "no active users");
  for (const i of issues) lines.push(`${i.platform} ${i.kind}: ${i.events} in ${i.issues} issue(s)`);
  await notify(env, lines.join("\n"));
}
