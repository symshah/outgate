-- OutGate Family hub schema — migration 001 (init).
-- Conventions (Claude consult #6): instants are UTC unix millis INTEGER;
-- calendar days are TEXT 'YYYY-MM-DD' in the DEVICE's local date; timezone on device row.
-- Every table lives in one DB; policy_snapshot is append-only immutable.

CREATE TABLE family (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    parent_pin_hash TEXT,
    telegram_chat_id TEXT,
    email           TEXT,
    smtp_settings   TEXT,
    created_at      INTEGER NOT NULL
);

CREATE TABLE child (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    name        TEXT NOT NULL,
    age_profile TEXT NOT NULL,              -- under10 | 10-13 | teen
    mode        TEXT NOT NULL DEFAULT 'lite', -- full | lite
    created_at  INTEGER NOT NULL
);

CREATE TABLE device (
    id                      INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id                INTEGER REFERENCES child(id),
    model                   TEXT,
    android_version         TEXT,
    agent_version           TEXT,
    timezone                TEXT,            -- IANA name; usage_daily local dates are in this tz
    device_key_pub          TEXT,            -- DPAPI-encrypted at rest (3.3 pairing)
    assigned_child_id       INTEGER,
    applied_policy_version  INTEGER,         -- acked by the agent; "behind" = < latest snapshot
    last_seen_at            INTEGER,
    status                  TEXT DEFAULT 'offline'
);

CREATE TABLE app (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id       INTEGER NOT NULL REFERENCES device(id),
    package         TEXT NOT NULL,
    label           TEXT,
    category        TEXT,
    content_rating  TEXT,
    state           TEXT NOT NULL DEFAULT 'ask', -- allowed | offline | blocked | ask
    first_seen      INTEGER NOT NULL,
    UNIQUE (device_id, package)
);

-- Append-only immutable policy history. "Publish" compiles the editable model
-- (schedule/limit/app tables) into a new snapshot; version is global AUTOINCREMENT
-- so it stays strictly increasing even if a device moves between children.
CREATE TABLE policy_snapshot (
    version     INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id    INTEGER NOT NULL REFERENCES child(id),
    json        TEXT NOT NULL,
    sha256      TEXT NOT NULL,
    created_at  INTEGER NOT NULL
);

CREATE TABLE schedule (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id    INTEGER NOT NULL REFERENCES child(id),
    name        TEXT,
    days        TEXT NOT NULL,              -- JSON array [0..6], Sunday=0 (matches agent schema)
    start       TEXT NOT NULL,              -- HH:mm
    "end"       TEXT NOT NULL,
    allow_list  TEXT                        -- JSON array of package names; null = all
);

CREATE TABLE limit_row (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    child_id        INTEGER NOT NULL REFERENCES child(id),
    package         TEXT,                   -- null = whole-phone daily limit
    minutes_per_day INTEGER NOT NULL,
    UNIQUE (child_id, package)
);

CREATE TABLE usage_daily (
    device_id          INTEGER NOT NULL REFERENCES device(id),
    local_date         TEXT NOT NULL,       -- YYYY-MM-DD in device timezone
    package            TEXT NOT NULL,
    foreground_seconds INTEGER NOT NULL DEFAULT 0,
    launches           INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (device_id, local_date, package)
);

CREATE TABLE domain_daily (
    device_id      INTEGER NOT NULL REFERENCES device(id),
    local_date     TEXT NOT NULL,
    package        TEXT NOT NULL,
    domain         TEXT NOT NULL,
    count          INTEGER NOT NULL DEFAULT 0,
    blocked_count  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (device_id, local_date, package, domain)
);

-- Events from the agent: dedup on (device_id, agent_event_id) so lost acks can't duplicate.
CREATE TABLE event (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id      INTEGER NOT NULL REFERENCES device(id),
    agent_event_id TEXT NOT NULL,           -- UUID generated on the agent outbox row
    ts             INTEGER NOT NULL,
    type           TEXT NOT NULL,
    package        TEXT,
    detail         TEXT,
    UNIQUE (device_id, agent_event_id)
);

-- One-off grants (requests) are separate from standing rules (schedule/limit tables).
CREATE TABLE request (
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id        INTEGER NOT NULL REFERENCES device(id),
    agent_event_id   TEXT NOT NULL,
    kind             TEXT NOT NULL,         -- more_time | install | unblock
    minutes_requested INTEGER,
    package          TEXT,
    reason           TEXT,
    status           TEXT NOT NULL DEFAULT 'pending', -- pending | approved | denied | expired
    resolved_at      INTEGER,
    UNIQUE (device_id, agent_event_id)
);

-- Commands to the agent; agent dedupes on command_id so re-send is always safe.
CREATE TABLE command (
    command_id   TEXT PRIMARY KEY,         -- UUID
    device_id    INTEGER NOT NULL REFERENCES device(id),
    type         TEXT NOT NULL,            -- grant_time | set_policy | release_device | ...
    payload_json TEXT,
    status       TEXT NOT NULL DEFAULT 'queued', -- queued | sent | acked | expired
    attempts     INTEGER NOT NULL DEFAULT 0,
    created_at   INTEGER NOT NULL,
    expires_at   INTEGER
);

CREATE INDEX idx_device_child ON device(child_id);
CREATE INDEX idx_event_device_ts ON event(device_id, ts);
CREATE INDEX idx_request_status ON request(status);
CREATE INDEX idx_command_device ON command(device_id, status);
CREATE INDEX idx_usage_date ON usage_daily(local_date);
CREATE INDEX idx_domain_date ON domain_daily(local_date);
