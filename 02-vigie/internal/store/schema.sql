CREATE TABLE IF NOT EXISTS sessions (
  token_hash BLOB PRIMARY KEY,
  expires_at INTEGER NOT NULL
) STRICT;

-- Tous les instants sont en millisecondes Unix.
CREATE TABLE IF NOT EXISTS monitors (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  name              TEXT NOT NULL,
  url               TEXT NOT NULL,
  interval_s        INTEGER NOT NULL,
  timeout_ms        INTEGER NOT NULL,
  expected_status   INTEGER NOT NULL DEFAULT 0, -- 0 : tout code 2xx
  keyword           TEXT NOT NULL DEFAULT '',
  failure_threshold INTEGER NOT NULL,
  paused            INTEGER NOT NULL DEFAULT 0,
  public            INTEGER NOT NULL DEFAULT 0,
  -- Incrémentée à chaque modification : une vérification lancée avant est ignorée à son retour.
  revision          INTEGER NOT NULL DEFAULT 1,
  state             TEXT NOT NULL DEFAULT 'pending' CHECK (state IN ('pending', 'up', 'down')),
  failures          INTEGER NOT NULL DEFAULT 0,
  next_check_at     INTEGER NOT NULL,
  last_checked_at   INTEGER,
  last_error        TEXT NOT NULL DEFAULT '',
  cert_expires_at   INTEGER
) STRICT;
CREATE INDEX IF NOT EXISTS monitors_due ON monitors (next_check_at) WHERE paused = 0;

CREATE TABLE IF NOT EXISTS checks (
  id         INTEGER PRIMARY KEY,
  monitor_id INTEGER NOT NULL REFERENCES monitors ON DELETE CASCADE,
  at         INTEGER NOT NULL,
  ok         INTEGER NOT NULL,
  status     INTEGER NOT NULL,
  latency_ms INTEGER NOT NULL,
  error      TEXT NOT NULL
) STRICT;
CREATE INDEX IF NOT EXISTS checks_monitor ON checks (monitor_id, at);
CREATE INDEX IF NOT EXISTS checks_at ON checks (at);

CREATE TABLE IF NOT EXISTS incidents (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  monitor_id  INTEGER NOT NULL REFERENCES monitors ON DELETE CASCADE,
  started_at  INTEGER NOT NULL,
  resolved_at INTEGER,
  cause       TEXT NOT NULL
) STRICT;
CREATE INDEX IF NOT EXISTS incidents_monitor ON incidents (monitor_id, started_at);
-- Un seul incident ouvert par sonde.
CREATE UNIQUE INDEX IF NOT EXISTS incidents_open ON incidents (monitor_id) WHERE resolved_at IS NULL;

-- Notifications à livrer, écrites dans la même transaction que l'incident : un arrêt brutal n'en perd aucune.
CREATE TABLE IF NOT EXISTS outbox (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  payload      TEXT NOT NULL,
  attempts     INTEGER NOT NULL DEFAULT 0,
  next_at      INTEGER NOT NULL,
  delivered_at INTEGER,
  failed_at    INTEGER,
  last_error   TEXT NOT NULL DEFAULT ''
) STRICT;
CREATE INDEX IF NOT EXISTS outbox_due ON outbox (next_at) WHERE delivered_at IS NULL AND failed_at IS NULL;
