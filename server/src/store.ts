import type { Database } from 'bun:sqlite';
import { createHash, randomBytes, randomInt } from 'node:crypto';
import type { Batch } from './batch.ts';

const CODE_LIFE = 10 * 60_000;
const EVENT_LIFE = 400 * 24 * 3_600_000;
// Leaves out letters that look like digits.
const LETTERS = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';

/** Codes and tokens are long and random, so a plain hash is enough to keep them unreadable. */
export const hash = (secret: string) => createHash('sha256').update(secret).digest('hex');
const plain = (code: string) => code.toUpperCase().replace(/[^0-9A-Z]/g, '');

export class Store {
  constructor(
    readonly db: Database,
    private readonly now: () => number = Date.now,
  ) {}

  // Devices

  /** A code that pairs one device called [name] within ten minutes. */
  createCode(name: string): string {
    const code = Array.from({ length: 10 }, () => LETTERS[randomInt(LETTERS.length)]).join('');
    this.db.query('DELETE FROM pairings WHERE expires_at <= $now').run({ now: this.now() });
    this.db
      .query('INSERT INTO pairings (code_hash, name, expires_at) VALUES ($hash, $name, $expires)')
      .run({ hash: hash(code), name, expires: this.now() + CODE_LIFE });
    return `${code.slice(0, 5)}-${code.slice(5)}`;
  }

  /** Uses up a code. The token is readable only in this result. */
  pair(code: string): { device: number; token: string } | null {
    return this.db
      .transaction(() => {
        const now = this.now();
        const pairing = this.db
          .query('DELETE FROM pairings WHERE code_hash = $hash RETURNING name, expires_at')
          .get({ hash: hash(plain(code)) }) as { name: string; expires_at: number } | null;
        if (!pairing || pairing.expires_at <= now) return null;
        const token = randomBytes(32).toString('base64url');
        const { id } = this.db
          .query('INSERT INTO devices (name, token_hash, paired_at) VALUES ($name, $hash, $now) RETURNING id')
          .get({ name: pairing.name, hash: hash(token), now }) as { id: number };
        return { device: id, token };
      })
      .immediate();
  }

  authenticate(token: string): number | null {
    const device = this.db
      .query('SELECT id FROM devices WHERE token_hash = $hash AND revoked_at IS NULL')
      .get({ hash: hash(token) }) as { id: number } | null;
    return device?.id ?? null;
  }

  revoke(device: number): boolean {
    const sql = 'UPDATE devices SET revoked_at = $now WHERE id = $device AND revoked_at IS NULL';
    return this.db.query(sql).run({ now: this.now(), device }).changes > 0;
  }

  devices() {
    return this.db.query('SELECT id, name, paired_at, seen_at, revoked_at FROM devices ORDER BY id').all() as {
      id: number;
      name: string;
      paired_at: number;
      seen_at: number | null;
      revoked_at: number | null;
    }[];
  }

  // What devices send

  /**
   * Stores a batch whole or not at all. Everything belongs to [device], so a device can never reach another's data.
   * An older batch can still bring events, but not replace newer profiles, apps or totals. False when it is revoked.
   */
  sync(device: number, batch: Batch): boolean {
    return this.db
      .transaction(() => {
        const now = this.now();
        // Checked again here because a device can be revoked while its batch is still arriving.
        const row = this.db
          .query('SELECT last_batch FROM devices WHERE id = $device AND revoked_at IS NULL')
          .get({ device }) as { last_batch: number } | null;
        if (!row) return false;
        this.db.query('UPDATE devices SET seen_at = $now WHERE id = $device').run({ now, device });
        if (batch.batch > row.last_batch) {
          this.db
            .query('UPDATE devices SET last_batch = $batch, info = $info WHERE id = $device')
            .run({ batch: batch.batch, info: JSON.stringify(batch.device), device });
          this.saveProfiles(device, batch.profiles, now);
          this.saveApps(device, batch.apps, now);
          this.saveDays(device, batch.days, now);
        }
        this.saveEvents(device, batch.events, now);
        return true;
      })
      .immediate();
  }

  private saveProfiles(device: number, profiles: Batch['profiles'], now: number) {
    this.db
      .query(
        `UPDATE profiles SET archived_at = $now WHERE device_id = $device AND archived_at IS NULL
         AND id NOT IN (SELECT value FROM json_each($ids))`,
      )
      .run({ now, device, ids: JSON.stringify(profiles.map(profile => profile.id)) });
    const version = this.db.query(
      'INSERT INTO profile_versions (device_id, profile_id, at, data) VALUES ($device, $id, $now, $data)',
    );
    const update = this.db.query(
      'UPDATE profiles SET data = $data, updated_at = $now WHERE device_id = $device AND id = $id AND data <> $data',
    );
    const unarchive = this.db.query('UPDATE profiles SET archived_at = NULL WHERE device_id = $device AND id = $id');
    for (const profile of profiles) {
      const id = profile.id;
      const data = JSON.stringify(profile);
      this.ensureProfile(device, id, now);
      if (update.run({ data, now, device, id }).changes > 0) version.run({ device, id, now, data });
      unarchive.run({ device, id });
    }
  }

  /** Time or an event can arrive for a profile the server never saw. It stays archived until a device lists it. */
  private ensureProfile(device: number, id: string, now: number) {
    if (this.db.query('SELECT 1 FROM profiles WHERE device_id = $device AND id = $id').get({ device, id })) return;
    const { lastInsertRowid: child } = this.db.query('INSERT INTO children (created_at) VALUES ($now)').run({ now });
    this.db
      .query(
        `INSERT INTO profiles (device_id, id, child_id, data, updated_at, archived_at)
         VALUES ($device, $id, $child, '{}', $now, $now)`,
      )
      .run({ device, id, child, now });
  }

  private saveApps(device: number, apps: Batch['apps'], now: number) {
    this.db
      .query(
        `UPDATE apps SET removed_at = $now WHERE device_id = $device AND removed_at IS NULL
         AND pkg NOT IN (SELECT value FROM json_each($packages))`,
      )
      .run({ now, device, packages: JSON.stringify(apps.map(app => app.pkg)) });
    const save = this.db.query(
      `INSERT INTO apps (device_id, pkg, label, stamp) VALUES ($device, $pkg, $label, $stamp)
       ON CONFLICT DO UPDATE SET label = excluded.label, stamp = excluded.stamp, removed_at = NULL`,
    );
    for (const app of apps) save.run({ device, ...app });
  }

  /** Used time only goes up, because a device whose log was damaged starts counting again from zero. */
  private saveDays(device: number, days: Batch['days'], now: number) {
    const saveDay = this.db.query(
      `INSERT INTO days (device_id, profile_id, date, device_ms, untracked_ms, extra)
       VALUES ($device, $profile, $date, $ms, $untracked, $extra)
       ON CONFLICT DO UPDATE SET device_ms = max(device_ms, excluded.device_ms),
         untracked_ms = max(untracked_ms, excluded.untracked_ms), extra = excluded.extra`,
    );
    const saveApp = this.db.query(
      `INSERT INTO day_apps (device_id, profile_id, date, pkg, ms) VALUES ($device, $profile, $date, $pkg, $ms)
       ON CONFLICT DO UPDATE SET ms = max(ms, excluded.ms)`,
    );
    for (const { profile, date, device: ms, untracked, apps, extra } of days) {
      this.ensureProfile(device, profile, now);
      saveDay.run({ device, profile, date, ms, untracked, extra: JSON.stringify(extra) });
      for (const [pkg, time] of apps) saveApp.run({ device, profile, date, pkg, ms: time });
    }
  }

  private saveEvents(device: number, events: Batch['events'], now: number) {
    const save = this.db.query(
      `INSERT INTO events (device_id, id, profile_id, type, day, wall, at, data, received_at)
       VALUES ($device, $id, $profile, $type, $day, $wall, $at, $data, $now) ON CONFLICT (device_id, id) DO NOTHING`,
    );
    for (const { at, data, ...event } of events) {
      if (event.profile) this.ensureProfile(device, event.profile, now);
      save.run({ device, ...event, at: JSON.stringify(at), data: JSON.stringify(data), now });
    }
  }

  // Children

  /** Each child under the name their most recently changed profile has. */
  children() {
    return this.db
      .query(
        `SELECT children.id, count(*) AS profiles,
           (SELECT data->>'name' FROM profiles WHERE child_id = children.id ORDER BY updated_at DESC LIMIT 1) AS name
         FROM children JOIN profiles ON profiles.child_id = children.id GROUP BY children.id ORDER BY children.id`,
      )
      .all() as { id: number; name: string | null; profiles: number }[];
  }

  /** Moves every profile of [from] to [into], for a child who got a new profile on a restored or second device. */
  merge(from: number, into: number): boolean {
    return this.db
      .transaction(() => {
        if (from === into || !this.hasChild(from) || !this.hasChild(into)) return false;
        this.db.query('UPDATE profiles SET child_id = $into WHERE child_id = $from').run({ from, into });
        this.db.query('DELETE FROM children WHERE id = $from').run({ from });
        return true;
      })
      .immediate();
  }

  /** Deletes a child with everything recorded about them. A device that still has the profile will send it again. */
  deleteChild(child: number): boolean {
    return this.db
      .transaction(() => {
        if (!this.hasChild(child)) return false;
        // Another child's event can name this one, such as a session that moved between them.
        this.db
          .query(
            `DELETE FROM events WHERE EXISTS (SELECT 1 FROM profiles
             WHERE child_id = $child AND profiles.device_id = events.device_id AND instr(events.data, profiles.id))`,
          )
          .run({ child });
        this.db.query('DELETE FROM profiles WHERE child_id = $child').run({ child });
        this.db.query('DELETE FROM children WHERE id = $child').run({ child });
        return true;
      })
      .immediate();
  }

  private hasChild(child: number) {
    return this.db.query('SELECT 1 FROM children WHERE id = $child').get({ child }) !== null;
  }

  /** Goes by when the server got an event, because a child can change the clock on the device. */
  prune(): number {
    return this.db.query('DELETE FROM events WHERE received_at < $before').run({ before: this.now() - EVENT_LIFE })
      .changes;
  }

  time(): number {
    return this.now();
  }

  healthy(): boolean {
    try {
      return this.db.query('SELECT 1').get() !== null;
    } catch {
      return false;
    }
  }
}
