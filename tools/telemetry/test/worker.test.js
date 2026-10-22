import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { deflateSync, gzipSync } from "node:zlib";
import { DatabaseSync } from "node:sqlite";
import worker, { cleanUp, fingerprint, frames, normalizeCode } from "../src/index.js";

/** The parts of Cloudflare's D1 binding the worker uses, over an in-memory SQLite. */
function d1() {
  const db = new DatabaseSync(":memory:");
  db.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));
  const statement = (sql, args = []) => ({
    bind: (...values) => statement(sql, values),
    run: async () => ({ meta: { changes: Number(db.prepare(sql).run(...args).changes) } }),
    all: async () => ({ results: db.prepare(sql).all(...args) }),
    first: async () => db.prepare(sql).get(...args) ?? null,
  });
  return {
    raw: db,
    prepare: (sql) => statement(sql),
    batch: async (statements) => {
      const out = [];
      for (const s of statements) out.push(await s.all());
      return out;
    },
  };
}

function setup(origin = "https://t.example") {
  const sent = [];
  const env = { DB: d1(), ADMIN_TOKEN: "secret", TELEGRAM_BOT_TOKEN: "t", TELEGRAM_CHAT_ID: "1" };
  const waits = [];
  const ctx = { waitUntil: (p) => waits.push(p) };
  globalThis.fetch = async (url, init) => {
    sent.push({ url, body: JSON.parse(init.body) });
    return new Response("{}");
  };
  const call = async (path, body, init = {}) => {
    const request = new Request(`${origin}/${path}`, {
      method: body === undefined ? "GET" : "POST",
      body: body === undefined ? undefined : typeof body === "string" ? body : JSON.stringify(body),
      ...init,
    });
    Object.defineProperty(request, "cf", { value: { country: "RU" } });
    const response = await worker.fetch(request, env, ctx);
    await Promise.all(waits);
    return response;
  };
  return { env, call, sent };
}

const ID = "0123456789abcdef0123456789abcdef";
const base = { id: ID, platform: "android", version: "2.2.8", os: "Android 14", arch: "arm64-v8a", lang: "ru" };
const auth = { headers: { Authorization: "Basic " + btoa("admin:secret") } };

test("ping counts an install once per day", async () => {
  const { env, call } = setup();
  assert.equal((await call("v1/ping", { ...base, mode: "vpn" })).status, 204);
  assert.equal((await call("v1/ping", { ...base, version: "2.2.9" })).status, 204);
  const active = env.DB.raw.prepare("SELECT * FROM active").all();
  assert.equal(active.length, 1);
  assert.equal(active[0].version, "2.2.9");
  assert.equal(active[0].country, "RU");
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM installs").get().n, 1);
});

test("error counts add up and junk is ignored", async () => {
  const { env, call } = setup();
  await call("v1/ping", { ...base, errors: { timeout: 2, "x y": 1, bad: "many", neg: -4 } });
  await call("v1/ping", { ...base, id: "e".repeat(32), errors: { timeout: 5 } });
  const rows = env.DB.raw.prepare("SELECT code, n, installs FROM error_counts ORDER BY code").all();
  assert.deepEqual(rows.map((r) => [r.code, r.n, r.installs]), [["timeout", 7, 2], ["x_y", 1, 1]]);
});

test("bad requests are refused", async () => {
  const { call } = setup();
  assert.equal((await call("v1/ping", { ...base, id: "x" })).status, 400);
  assert.equal((await call("v1/ping", { ...base, platform: "ios" })).status, 400);
  assert.equal((await call("v1/ping", "{nope")).status, 400);
  assert.equal((await call("v1/ping", { ...base, os: "x".repeat(5000) })).status, 413);
  assert.equal((await call("v1/event", { ...base, kind: "other" })).status, 400);
});

test("events group into issues, are scrubbed and notify once", async () => {
  const { env, call, sent } = setup();
  const stack = (line) =>
    `java.lang.IllegalStateException: no tun for 185.1.2.3\n\tat com.limcore.vpn.vpn.LimVpnService.connect(LimVpnService.kt:${line})\n\tat kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)`;
  await call("v1/event", { ...base, kind: "crash", code: "uncaught", stack: stack(157), device: "Pixel 7" });
  await call("v1/event", { ...base, kind: "crash", code: "uncaught", stack: stack(160) });
  await call("v1/event", { ...base, kind: "error", code: "connect", message: "dial tcp 185.1.2.3:443: timeout" });
  const issues = env.DB.raw.prepare("SELECT * FROM issues ORDER BY kind").all();
  assert.equal(issues.length, 2);
  assert.equal(issues[0].count, 2);
  assert.match(issues[0].title, /<ip>/);
  assert.equal(issues[1].title, "connect: dial tcp <ip>:443: timeout");
  assert.equal(sent.length, 2);

  // Resolved, then seen again: reopened with one more notification.
  await env.DB.prepare("UPDATE issues SET status = 'resolved'").run();
  await call("v1/event", { ...base, kind: "error", code: "connect", message: "dial tcp 185.9.9.9:443: timeout" });
  assert.equal(env.DB.raw.prepare("SELECT status FROM issues WHERE kind = 'error'").get().status, "open");
  assert.equal(sent.length, 3);
  assert.match(sent[2].body.text, /^Reopened/);
});

test("too many events from one install are dropped", async () => {
  const { env, call } = setup();
  for (let i = 0; i < 35; i++) await call("v1/event", { ...base, kind: "error", code: "connect", message: "x" });
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM events").get().n, 30);
});

test("logs get a code and can be opened by it", async () => {
  const { call, sent } = setup();
  const response = await call("v1/logs", { ...base, logs: "connect to sub.example.com failed", note: "не работает" });
  assert.equal(response.status, 200);
  const { code } = await response.json();
  assert.match(code, /^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
  assert.match(sent[0].body.text, new RegExp(code));
  assert.equal((await call(`logs/${code}`)).status, 401);
  const page = await (await call(`logs/${code.toLowerCase().replace("-", "")}`, undefined, auth)).text();
  assert.match(page, /connect to &lt;host&gt; failed/);
  assert.match(page, /не работает/);
  const raw = await call(`logs/${code}?raw=1`, undefined, auth);
  assert.equal(await raw.text(), "connect to <host> failed");
});

test("dashboard pages render", async () => {
  const { call } = setup();
  await call("v1/ping", { ...base, errors: { timeout: 3, dns: 1 } });
  await call("v1/ping", { ...base, id: "f".repeat(32), platform: "windows", version: "2.6.4", mode: "tun", errors: { timeout: 2 } });
  await call("v1/event", { ...base, kind: "crash", code: "uncaught", stack: "java.lang.Error: <b>\n\tat a.B.c(B.kt:1)" });
  assert.equal((await call("", undefined, { headers: { Authorization: "Basic " + btoa("a:wrong") } })).status, 401);
  const overview = await (await call("", undefined, auth)).text();
  assert.match(overview, /2 users this month/);
  assert.match(overview, /java.lang.Error: &lt;b&gt;/);
  assert.match(overview, /0.0%/); // the only android install crashed this week
  assert.match(overview, /timeout<\/td><td class="num">3<\/td><td class="num">1<\/td><td class="num">100.0%/);
  const fp = overview.match(/\/issue\/([0-9a-f]{16})/)[1];
  assert.match(await (await call(`issue/${fp}`, undefined, auth)).text(), /Mark resolved/);
  const status = await call(`issue/${fp}/status`, "status=resolved", {
    headers: { ...auth.headers, "Content-Type": "application/x-www-form-urlencoded" },
    redirect: "manual",
  });
  assert.equal(status.status, 303);
  assert.match(await (await call(`issue/${fp}`, undefined, auth)).text(), /Reopen/);
});

test("Telegram links use PUBLIC_URL for logs, new issues and reopened issues", async () => {
  const { env, call, sent } = setup("https://limcore-telemetry.example.workers.dev");
  env.PUBLIC_URL = "https://stats.limcore.org/";
  const response = await call("v1/logs", { ...base, logs: "canonical URL regression test" });
  assert.equal(response.status, 200);
  const { code } = await response.json();
  assert.equal(sent[0].body.text.split("\n").at(-1), `https://stats.limcore.org/logs/${code}`);

  const event = { ...base, kind: "error", code: "connect", message: "test failure" };
  assert.equal((await call("v1/event", event)).status, 204);
  const { fingerprint: fp } = env.DB.raw.prepare("SELECT fingerprint FROM issues").get();
  assert.equal(sent[1].body.text.split("\n").at(-1), `https://stats.limcore.org/issue/${fp}`);
  await env.DB.prepare("UPDATE issues SET status = 'resolved'").run();
  assert.equal((await call("v1/event", event)).status, 204);
  assert.match(sent[2].body.text, /^Reopened/);
  assert.equal(sent[2].body.text.split("\n").at(-1), `https://stats.limcore.org/issue/${fp}`);
  assert.equal(sent.length, 3);
  assert.ok(sent.every(({ body }) => !body.text.includes("workers.dev")));
});

test("Telegram links fall back to the request origin without PUBLIC_URL", async () => {
  const { call, sent } = setup();
  const response = await call("v1/logs", { ...base, logs: "local test" });
  const { code } = await response.json();
  assert.equal(sent[0].body.text.split("\n").at(-1), `https://t.example/logs/${code}`);
});

test("fingerprints ignore line numbers and addresses", async () => {
  assert.deepEqual(frames("x\n\tat a.B.c(B.kt:12)\nmain.main()\n\t/go/src/x.go:5 +0x1d"), ["at a.B.c(B.kt)", "main.main()"]);
  const a = await fingerprint("android", "crash", "uncaught", "E: one\n\tat a.B.c(B.kt:12)", "");
  const b = await fingerprint("android", "crash", "uncaught", "E: two\n\tat a.B.c(B.kt:40)", "");
  const c = await fingerprint("android", "crash", "uncaught", "E: one\n\tat a.B.d(B.kt:12)", "");
  assert.equal(a, b);
  assert.notEqual(a, c);
  assert.equal(await fingerprint("linux", "error", "x", "", "port 1234"), await fingerprint("linux", "error", "x", "", "port 99"));
});

test("codes are read leniently", () => {
  assert.equal(normalizeCode("k7m2 q9xa"), "K7M2-Q9XA");
  assert.equal(normalizeCode("K7M2-Q9XA"), "K7M2-Q9XA");
});

test("old data is removed", async () => {
  const { env } = setup();
  const old = "2020-01-01T00:00:00.000Z";
  env.DB.raw.exec(`INSERT INTO logs VALUES ('AAAA-BBBB', '${old}', '${ID}', 'linux', '', '', '', '', '', 'x')`);
  env.DB.raw.exec(`INSERT INTO active VALUES ('2020-01-01', '${ID}', 'linux', '', '', '')`);
  await cleanUp(env);
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM logs").get().n, 0);
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM active").get().n, 0);
});

/** What the apps send: zlib, cut in pieces, base64 each. */
function parts(text, size = 40) {
  const bytes = deflateSync(Buffer.from(text, "utf8"));
  const out = [];
  for (let i = 0; i < bytes.length; i += size) out.push(bytes.subarray(i, i + size).toString("base64"));
  return out;
}
const UPLOAD = "f".repeat(32);
const piece = (data, n, total, extra = {}) => ({ ...base, upload: UPLOAD, n, total, data, ...extra });

test("logs in parts are put together when the last piece arrives", async () => {
  const { call, sent, env } = setup();
  const text = Array.from({ length: 200 }, (_, i) => `line ${i}: connect to sub.example.com failed`).join("\n");
  const chunks = parts(text);
  assert.ok(chunks.length > 3);
  for (let n = 0; n < chunks.length - 1; n++) {
    const response = await call("v1/logs/part", piece(chunks[n], n, chunks.length, n === 0 ? { note: "частями" } : {}));
    assert.equal(response.status, 200);
    assert.equal((await response.json()).code, undefined);
  }
  assert.equal(sent.length, 0);
  const last = await call("v1/logs/part", piece(chunks.at(-1), chunks.length - 1, chunks.length));
  const { code } = await last.json();
  assert.match(code, /^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
  assert.match(sent[0].body.text, new RegExp(code));
  assert.match(sent[0].body.text, /частями/);
  const raw = await call(`logs/${code}?raw=1`, undefined, auth);
  assert.equal(await raw.text(), text.replaceAll("sub.example.com", "<host>"));
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM log_parts").get().n, 0);
});

test("parts may come in any order and be sent twice", async () => {
  const { call } = setup();
  const chunks = parts("x ".repeat(300));
  const order = chunks.map((_, i) => i).reverse();
  let code;
  for (const n of [order[0], order[0], ...order.slice(1)]) {
    const answer = await (await call("v1/logs/part", piece(chunks[n], n, chunks.length))).json();
    if (answer.code) code = answer.code;
  }
  assert.match(code, /^[A-Z2-9]{4}-[A-Z2-9]{4}$/);
});

test("broken parts are refused", async () => {
  const { call, env } = setup();
  const [only] = parts("hello");
  assert.equal((await call("v1/logs/part", piece(only, 0, 1, { upload: "short" }))).status, 400);
  assert.equal((await call("v1/logs/part", piece(only, 1, 1))).status, 400);
  assert.equal((await call("v1/logs/part", piece(only, 0, 999))).status, 400);
  assert.equal((await call("v1/logs/part", piece("not base64!", 0, 1))).status, 400);
  assert.equal((await call("v1/logs/part", piece(Buffer.from("not zlib").toString("base64"), 0, 1))).status, 400);
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM logs").get().n, 0);
});

test("a compression bomb is refused", async () => {
  const { call, env } = setup();
  const bomb = deflateSync(Buffer.alloc(8_000_000)).toString("base64");
  assert.ok(bomb.length < 16_000);
  assert.equal((await call("v1/logs/part", piece(bomb, 0, 1))).status, 400);
  assert.equal(env.DB.raw.prepare("SELECT COUNT(*) AS n FROM logs").get().n, 0);
});

test("routers send gzip", async () => {
  const { call } = setup();
  const data = gzipSync(Buffer.from("router log line\n".repeat(50))).toString("base64");
  const { code } = await (await call("v1/logs/part", piece(data, 0, 1, { platform: "openwrt", format: "gzip" }))).json();
  const raw = await call(`logs/${code}?raw=1`, undefined, auth);
  assert.equal(await raw.text(), "router log line\n".repeat(50).trim());
  assert.equal((await call("v1/logs/part", piece(data, 0, 1, { upload: "e".repeat(32), format: "zip" }))).status, 400);
});
