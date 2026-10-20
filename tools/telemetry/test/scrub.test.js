import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { scrub } from "../src/scrub.js";

const cases = JSON.parse(readFileSync(new URL("../scrub-cases.json", import.meta.url), "utf8"));

test("scrub-cases.json", () => {
  for (const c of cases) assert.equal(scrub(c.in), c.out, c.in);
});

// Logs go up to 1 MB: no rule may backtrack quadratically on long runs without spaces.
test("scrub is fast on long runs", () => {
  const input = ["x".repeat(300_000), "a.".repeat(100_000), "1:".repeat(100_000), "a@".repeat(50_000), "1.".repeat(100_000)].join(" ");
  const started = Date.now();
  scrub(input);
  assert.ok(Date.now() - started < 3000, `took ${Date.now() - started} ms`);
});
