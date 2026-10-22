-- LimCore telemetry (Cloudflare D1). Apply with:
--   npx wrangler d1 execute limcore-telemetry --remote --file schema.sql
-- Every statement is idempotent, so the file can be applied again after changes.

-- One row per installation: a random id the app makes on first start (no hardware ids).
CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY,
  platform TEXT NOT NULL,
  first_seen TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  version TEXT,
  os TEXT,
  arch TEXT,
  lang TEXT,
  country TEXT
);

-- Installs active on a day (UTC): daily/weekly/monthly users by platform, version, country.
CREATE TABLE IF NOT EXISTS active (
  day TEXT NOT NULL,
  id TEXT NOT NULL,
  platform TEXT NOT NULL,
  version TEXT,
  country TEXT,
  mode TEXT,
  PRIMARY KEY (day, id)
);
CREATE INDEX IF NOT EXISTS active_platform ON active (platform, day);

-- Connection errors by class (timeout, dns, tun…), counted by the apps between two pings.
-- Anonymous and on with the usage ping; messages and logs only come as events.
CREATE TABLE IF NOT EXISTS error_counts (
  day TEXT NOT NULL,
  platform TEXT NOT NULL,
  version TEXT NOT NULL,
  code TEXT NOT NULL,
  n INTEGER NOT NULL DEFAULT 0,
  installs INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (day, platform, version, code)
);

-- Crashes and errors grouped by fingerprint (platform, kind, code, normalised stack).
CREATE TABLE IF NOT EXISTS issues (
  fingerprint TEXT PRIMARY KEY,
  platform TEXT NOT NULL,
  kind TEXT NOT NULL,
  code TEXT NOT NULL,
  title TEXT NOT NULL,
  first_seen TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  first_version TEXT,
  last_version TEXT,
  count INTEGER NOT NULL DEFAULT 0,
  -- open | resolved; a new event reopens a resolved issue.
  status TEXT NOT NULL DEFAULT 'open'
);
CREATE INDEX IF NOT EXISTS issues_last ON issues (status, last_seen);

CREATE TABLE IF NOT EXISTS events (
  fingerprint TEXT NOT NULL,
  at TEXT NOT NULL,
  id TEXT NOT NULL,
  platform TEXT NOT NULL,
  version TEXT,
  os TEXT,
  device TEXT,
  country TEXT,
  message TEXT,
  stack TEXT,
  log TEXT
);
CREATE INDEX IF NOT EXISTS events_fingerprint ON events (fingerprint, at);
CREATE INDEX IF NOT EXISTS events_install ON events (id, at);

-- Logs a user sent from the Logs screen; they tell support the code.
CREATE TABLE IF NOT EXISTS logs (
  code TEXT PRIMARY KEY,
  at TEXT NOT NULL,
  id TEXT NOT NULL,
  platform TEXT NOT NULL,
  version TEXT,
  os TEXT,
  device TEXT,
  country TEXT,
  note TEXT,
  body TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS logs_install ON logs (id, at);

-- Pieces of a logs upload (POST /v1/logs/part) until all of them have arrived.
CREATE TABLE IF NOT EXISTS log_parts (
  upload TEXT NOT NULL,
  n INTEGER NOT NULL,
  total INTEGER NOT NULL,
  at TEXT NOT NULL,
  id TEXT NOT NULL,
  note TEXT,
  data TEXT NOT NULL,
  PRIMARY KEY (upload, n)
);
CREATE INDEX IF NOT EXISTS log_parts_at ON log_parts (at);
