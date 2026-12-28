import { Database } from 'bun:sqlite';
import { chmodSync, mkdirSync } from 'node:fs';
import { dirname } from 'node:path';

/** Applied in order and never edited once released. The database remembers how many it has. */
export const migrations = [
  `
  CREATE TABLE devices (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    paired_at INTEGER NOT NULL,
    seen_at INTEGER,
    revoked_at INTEGER,
    last_batch INTEGER NOT NULL DEFAULT -1,
    info TEXT NOT NULL DEFAULT '{}'
  ) STRICT;

  CREATE TABLE pairings (
    code_hash TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    expires_at INTEGER NOT NULL
  ) STRICT;

  -- One real child. A restored backup or a second device gives the same child another profile.
  CREATE TABLE children (id INTEGER PRIMARY KEY, created_at INTEGER NOT NULL) STRICT;

  CREATE TABLE profiles (
    device_id INTEGER NOT NULL REFERENCES devices (id),
    id TEXT NOT NULL,
    child_id INTEGER NOT NULL REFERENCES children (id),
    data TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    archived_at INTEGER,
    PRIMARY KEY (device_id, id)
  ) STRICT;
  CREATE INDEX profiles_child ON profiles (child_id);

  CREATE TABLE profile_versions (
    id INTEGER PRIMARY KEY,
    device_id INTEGER NOT NULL,
    profile_id TEXT NOT NULL,
    at INTEGER NOT NULL,
    data TEXT NOT NULL,
    FOREIGN KEY (device_id, profile_id) REFERENCES profiles (device_id, id) ON DELETE CASCADE
  ) STRICT;
  CREATE INDEX profile_versions_profile ON profile_versions (device_id, profile_id);

  CREATE TABLE apps (
    device_id INTEGER NOT NULL REFERENCES devices (id),
    pkg TEXT NOT NULL,
    label TEXT NOT NULL,
    stamp INTEGER NOT NULL,
    removed_at INTEGER,
    PRIMARY KEY (device_id, pkg)
  ) STRICT;

  CREATE TABLE days (
    device_id INTEGER NOT NULL,
    profile_id TEXT NOT NULL,
    date TEXT NOT NULL,
    device_ms INTEGER NOT NULL,
    untracked_ms INTEGER NOT NULL,
    extra TEXT NOT NULL,
    PRIMARY KEY (device_id, profile_id, date),
    FOREIGN KEY (device_id, profile_id) REFERENCES profiles (device_id, id) ON DELETE CASCADE
  ) STRICT;

  CREATE TABLE day_apps (
    device_id INTEGER NOT NULL,
    profile_id TEXT NOT NULL,
    date TEXT NOT NULL,
    pkg TEXT NOT NULL,
    ms INTEGER NOT NULL,
    PRIMARY KEY (device_id, profile_id, date, pkg),
    FOREIGN KEY (device_id, profile_id, date) REFERENCES days (device_id, profile_id, date) ON DELETE CASCADE
  ) STRICT;

  -- A null profile_id means the event is about the whole device.
  CREATE TABLE events (
    device_id INTEGER NOT NULL REFERENCES devices (id),
    id TEXT NOT NULL,
    profile_id TEXT,
    type TEXT NOT NULL,
    day TEXT NOT NULL,
    wall INTEGER NOT NULL,
    at TEXT NOT NULL,
    data TEXT NOT NULL,
    received_at INTEGER NOT NULL,
    PRIMARY KEY (device_id, id),
    FOREIGN KEY (device_id, profile_id) REFERENCES profiles (device_id, id) ON DELETE CASCADE
  ) STRICT;
  CREATE INDEX events_profile ON events (device_id, profile_id, day);
  CREATE INDEX events_received ON events (received_at);
  `,
  `
  CREATE TABLE parent (id INTEGER PRIMARY KEY CHECK (id = 1), password_hash TEXT NOT NULL) STRICT;
  CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL) STRICT;
  `,
];

export function open(path: string): Database {
  if (path !== ':memory:') mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
  const db = new Database(path, { create: true, readwrite: true, strict: true });
  try {
    // Only this user can read it. SQLite gives its -wal and -shm files the same mode.
    if (path !== ':memory:') chmodSync(path, 0o600);
    db.run('PRAGMA busy_timeout = 5000');
    db.run('PRAGMA journal_mode = WAL');
    // A device forgets what the server confirmed, so a confirmed batch has to survive a power cut.
    db.run('PRAGMA synchronous = FULL');
    db.run('PRAGMA foreign_keys = ON');
    migrate(db);
    return db;
  } catch (error) {
    db.close();
    throw error;
  }
}

function migrate(db: Database) {
  db.transaction(() => {
    const { user_version: version } = db.query('PRAGMA user_version').get() as { user_version: number };
    if (version > migrations.length) throw new Error('This database was written by a newer version of the server.');
    for (const sql of migrations.slice(version)) db.run(sql);
    db.run(`PRAGMA user_version = ${migrations.length}`);
  }).immediate();
}
