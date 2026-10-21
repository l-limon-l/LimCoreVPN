# LimCore telemetry

A Cloudflare Worker with a D1 database that collects, from every LimCore app:

- **usage** — one anonymous ping per install per UTC day: a random install id, platform
  (android, windows, linux, decky, openwrt), version, OS, CPU, language, connection mode, and how
  many connection errors of each class (timeout, dns, tun…) happened since the last ping;
- **crashes and errors** — sent only as the user allows (Settings: Ask / Send automatically /
  Don't send), with the end of the log; grouped into issues by stack;
- **logs** — sent by the user from the Logs screen; the app shows a code like `K7M2-Q9XA` that the
  user gives to support.

Texts are scrubbed on the device (URLs, IPs, host names, UUIDs, keys, HWIDs, user names in paths)
and again here: `src/scrub.js`, the Kotlin `Scrubber` and the C++ `Scrubber` all pass
`scrub-cases.json`. The worker keeps no IP addresses, only the country Cloudflare derives.
Retention: events 90 days, logs 30 days, daily activity 400 days.

## Deploy (once)

Needs Node.js and a free Cloudflare account.

```sh
cd tools/telemetry
npx wrangler login                                   # opens the browser
npx wrangler d1 create limcore-telemetry             # prints database_id: put it into wrangler.toml
npx wrangler d1 execute limcore-telemetry --remote --file schema.sql
npx wrangler secret put ADMIN_TOKEN                  # the dashboard password, any long random text
npx wrangler deploy                                  # prints https://limcore-telemetry.<account>.workers.dev
```

The production dashboard is at `https://stats.limcore.org`. `PUBLIC_URL` in
`wrangler.toml` sets the address used in Telegram notifications for logs and issues,
even when older apps submit through `workers.dev`. Keep `workers_dev = true` so
those released apps continue working. Without `PUBLIC_URL`, local deployments use
the incoming request's address.

Optional Telegram alerts (new and reopened issues, received logs, a daily summary at 06:17 UTC):
create a bot with @BotFather, write to it once, take your chat id from
`https://api.telegram.org/bot<token>/getUpdates`, then

```sh
npx wrangler secret put TELEGRAM_BOT_TOKEN
npx wrangler secret put TELEGRAM_CHAT_ID
```

Then put the worker's URL into the apps — the same value in all three places — and release them:

- `shared/src/main/kotlin/com/limcore/vpn/telemetry/Telemetry.kt` — `ENDPOINT` (Android)
- `windows/src/core/Telemetry.h` — `Telemetry::Endpoint` (Windows, Linux, Decky)
- `openwrt/root/usr/bin/limcore-telemetry` — `ENDPOINT` (routers)

While they are empty nothing is sent and the telemetry settings are hidden.

`workers.dev` can be slow or blocked from some Russian networks. The apps send through the running
VPN when it is up; a custom domain on Cloudflare (Workers → Settings → Domains) helps otherwise.

## Dashboard

Open the worker's URL; the browser asks for a password: any user name, the password is
`ADMIN_TOKEN`. It shows daily active installs per platform, versions with their crash-free share,
countries, modes, connection error classes, open issues (resolve them; a new event reopens one)
and received logs; the box at the top opens logs by their code.

## Development

```sh
npm test          # node:test, D1 emulated over node:sqlite (Node 22+)
npx wrangler dev  # local worker with a local D1 (apply schema.sql with --local first)
```

After changing the schema, apply `schema.sql` again (every statement is idempotent).
