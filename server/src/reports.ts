import type { Json } from './batch.ts';
import { describe, describeExtra, type Names } from './describe.ts';
import type { Store } from './store.ts';

const HOUR = 3_600_000;
const MINUTE = 60_000;
const DAY = 24 * HOUR;
const AWAY = 2 * DAY;
const TREND = 30;

export interface App {
  pkg: string;
  label: string;
  ms: number;
}

/**
 * How far a day can be trusted. 'complete' and 'today' have everything the child's devices know. 'partial' misses
 * something and 'missing' everything, because a device has not reported since. 'before' is older than any record.
 */
export type State = 'complete' | 'today' | 'partial' | 'missing' | 'before';

export interface Day {
  date: string;
  state: State;
  used: number;
  untracked: number;
  /** The clock was changed by hand, so the day may hold more or less than one day. */
  held: boolean;
  apps: App[];
  extra: string[];
}

/** The date where the server runs. TZ sets its time zone. */
export const localDate = (time: number) => new Date(time).toLocaleDateString('sv');

export function shiftDate(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * DAY).toISOString().slice(0, 10);
}

const byTime = (a: App, b: App) => b.ms - a.ms || a.label.localeCompare(b.label);

function names(store: Store, device: number): Names {
  const label = store.db.query('SELECT label FROM apps WHERE device_id = $device AND pkg = $pkg');
  const profile = store.db.query("SELECT data->>'name' AS name FROM profiles WHERE device_id = $device AND id = $id");
  return {
    app: pkg => (label.get({ device, pkg }) as { label: string } | null)?.label ?? pkg,
    child: id => (profile.get({ device, id }) as { name: string | null } | null)?.name ?? 'a removed child',
  };
}

/** Every date from [from] to [to], both included. */
export function childDays(store: Store, child: number, from: string, to: string): Day[] {
  const range = { child, from, to };
  const rows = store.db
    .query(
      `SELECT days.* FROM days JOIN profiles ON profiles.device_id = days.device_id AND profiles.id = days.profile_id
       WHERE child_id = $child AND date BETWEEN $from AND $to`,
    )
    .all(range) as { device_id: number; date: string; device_ms: number; untracked_ms: number; extra: string }[];
  const apps = store.db
    .query(
      `SELECT date, day_apps.pkg, max(coalesce(label, day_apps.pkg)) AS label, sum(ms) AS ms FROM day_apps
       JOIN profiles ON profiles.device_id = day_apps.device_id AND profiles.id = day_apps.profile_id
       LEFT JOIN apps ON apps.device_id = day_apps.device_id AND apps.pkg = day_apps.pkg
       WHERE child_id = $child AND date BETWEEN $from AND $to GROUP BY date, day_apps.pkg`,
    )
    .all(range) as (App & { date: string })[];
  const held = store.db
    .query(
      `SELECT day FROM events WHERE type = 'clock.held' AND day BETWEEN $from AND $to
         AND device_id IN (SELECT device_id FROM profiles WHERE child_id = $child)
       UNION SELECT info->>'heldDay' FROM devices WHERE id IN (SELECT device_id FROM profiles WHERE child_id = $child)`,
    )
    .all(range) as { day: string | null }[];
  const { first } = store.db
    .query(
      `SELECT min(date) AS first FROM (
         SELECT date FROM days JOIN profiles ON profiles.device_id = days.device_id AND profiles.id = days.profile_id WHERE child_id = $child
         UNION ALL
         SELECT day FROM events JOIN profiles ON profiles.device_id = events.device_id AND profiles.id = events.profile_id WHERE child_id = $child)`,
    )
    .get({ child }) as { first: string | null };
  // Only devices that still report this child can have something the server does not know yet.
  const reported = (
    store.db
      .query(
        `SELECT seen_at FROM devices WHERE revoked_at IS NULL
         AND id IN (SELECT device_id FROM profiles WHERE child_id = $child AND archived_at IS NULL)`,
      )
      .all({ child }) as { seen_at: number }[]
  ).map(row => localDate(row.seen_at));
  const today = localDate(store.time());

  function state(date: string, known: boolean): State {
    if (!known && (first === null || date < first)) return 'before';
    if (reported.every(last => last > date)) return 'complete';
    if (date === today && reported.every(last => last === today)) return 'today';
    return known || reported.every(last => last >= date) ? 'partial' : 'missing';
  }

  const days: Day[] = [];
  for (let date = from; date <= to; date = shiftDate(date, 1)) {
    const parts = rows.filter(row => row.date === date);
    days.push({
      date,
      state: state(date, parts.length > 0),
      used: parts.reduce((sum, row) => sum + row.device_ms, 0),
      untracked: parts.reduce((sum, row) => sum + row.untracked_ms, 0),
      held: held.some(row => row.day === date),
      apps: apps
        .filter(app => app.date === date)
        .map(({ pkg, label, ms }) => ({ pkg, label, ms }))
        .sort(byTime),
      extra: parts.map(row => describeExtra(JSON.parse(row.extra), names(store, row.device_id))).filter(Boolean),
    });
  }
  return days;
}

export interface Hours {
  /** The 24 hours up to now, oldest first. */
  bars: { from: number; used: number }[];
  apps: App[];
  /** Time in a day's total that no recorded use explains, such as an app that is still open. */
  untimed: { date: string; ms: number }[];
}

/** Daily totals have no time of day, so this goes by when each app was used. [days] are yesterday and today. */
function lastHours(store: Store, child: number, days: Day[]): Hours {
  const now = store.time();
  const start = now - DAY;
  const uses = store.db
    .query(
      `SELECT day, wall, events.data->>'pkg' AS pkg, coalesce(label, events.data->>'pkg') AS label, events.data->>'time' AS ms,
         events.data->>'approved' AS approved
       FROM events JOIN profiles ON profiles.device_id = events.device_id AND profiles.id = events.profile_id
       LEFT JOIN apps ON apps.device_id = events.device_id AND apps.pkg = events.data->>'pkg'
       WHERE child_id = $child AND type = 'app.used' AND (day >= $first OR wall > $start - ${DAY})`,
    )
    .all({ child, start, first: days[0]!.date }) as (App & { day: string; wall: number; approved: number })[];
  const bars = Array.from({ length: 24 }, (_, index) => ({ from: start + index * HOUR, used: 0 }));
  const apps = new Map<string, App>();
  const timed = new Map<string, number>();
  for (const { day, wall, pkg, label, ms, approved } of uses) {
    if (!Number.isSafeInteger(ms) || ms <= 0) continue;
    timed.set(day, (timed.get(day) ?? 0) + ms);
    let inside = 0;
    for (const bar of bars) {
      const part = Math.max(0, Math.min(wall + ms, bar.from + HOUR) - Math.max(wall, bar.from));
      bar.used += part;
      inside += part;
    }
    if (inside > 0 && approved) apps.set(pkg, { pkg, label, ms: inside + (apps.get(pkg)?.ms ?? 0) });
  }
  const untimed = days
    .map(({ date, used }) => ({ date, ms: used - (timed.get(date) ?? 0) }))
    .filter(({ ms }) => ms >= MINUTE);
  return { bars, apps: [...apps.values()].sort(byTime), untimed };
}

export interface EventQuery {
  day?: string;
  type?: string;
  /** Where the page before this one ended. */
  before?: string;
  limit?: number;
}

/** Where a list of events starts, as a day or a moment. */
interface Since {
  day?: string;
  wall?: number;
}

/** This child's events and those of the whole device, newest first. */
export function childEvents(
  store: Store,
  child: number,
  { day, type, before, limit = 100 }: EventQuery,
  since: Since = {},
) {
  const [wall, row] = before ? before.split(':').map(Number) : [null, null];
  const rows = store.db
    .query(
      `SELECT rowid AS row, device_id, id, type, day, wall, at->>'zone' AS zone, data FROM events
       WHERE EXISTS (SELECT 1 FROM profiles WHERE child_id = $child AND profiles.device_id = events.device_id
           AND (events.profile_id IS NULL OR events.profile_id = profiles.id OR instr(events.data, profiles.id)))
         AND ($day IS NULL OR day = $day) AND ($type IS NULL OR type = $type)
         AND ($sinceDay IS NULL OR day >= $sinceDay) AND ($sinceWall IS NULL OR wall >= $sinceWall)
         AND ($wall IS NULL OR (wall, rowid) < ($wall, $row))
       ORDER BY wall DESC, rowid DESC LIMIT $limit`,
    )
    .all({
      sinceDay: since.day ?? null,
      sinceWall: since.wall ?? null,
      child,
      day: day ?? null,
      type: type ?? null,
      wall: wall ?? null,
      row: row ?? null,
      limit: limit + 1,
    }) as {
    row: number;
    device_id: number;
    id: string;
    type: string;
    day: string;
    wall: number;
    zone: string | null;
    data: string;
  }[];
  const shown = rows.slice(0, limit);
  const last = shown.at(-1);
  return {
    events: shown.map(({ device_id: device, id, type, day, wall, zone, data }) => {
      const details = JSON.parse(data) as Json;
      return { device, id, type, day, wall, zone, data: details, text: describe(type, details, names(store, device)) };
    }),
    next: rows.length > limit && last ? `${last.wall}:${last.row}` : undefined,
  };
}

export function deviceReports(store: Store) {
  const now = store.time();
  const rows = store.db.query('SELECT id, name, seen_at, revoked_at, info FROM devices ORDER BY id').all() as {
    id: number;
    name: string;
    seen_at: number | null;
    revoked_at: number | null;
    info: string;
  }[];
  return rows.map(({ id, name, seen_at: seen, revoked_at: revoked, info: saved }) => {
    const info = JSON.parse(saved) as Json;
    const problems: string[] = [];
    if (revoked === null) {
      if (seen === null) problems.push('Nothing received yet');
      else {
        if (now - seen > AWAY) problems.push(`Nothing received for ${Math.floor((now - seen) / DAY)} days`);
        if (info.usageAccess === false) problems.push('Usage access is off, so app time is not measured');
        if (info.alerts === false) problems.push('Timer alerts are off');
        if (info.heldDay) problems.push('The clock was changed by hand');
      }
    }
    return { id, name, seen, revoked: revoked !== null, info, problems };
  });
}

// A current profile cannot tell us historical limits or a shared allowance across devices.
function allowance(store: Store, child: number, day: Day) {
  if (day.held || day.state !== 'today') return null;
  const rows = store.db
    .query(
      `
    SELECT p.data, d.extra FROM profiles p
    JOIN devices v ON v.id=p.device_id AND v.revoked_at IS NULL
    LEFT JOIN days d ON d.device_id=p.device_id AND d.profile_id=p.id AND d.date=$date
    WHERE p.child_id=$child AND p.archived_at IS NULL
  `,
    )
    .all({ child, date: day.date }) as { data: string; extra: string | null }[];
  if (rows.length !== 1) return null;
  const { data, extra } = rows[0]!;
  const rules = JSON.parse(data).rules;
  if (!rules?.budgets) return null;
  const weekday = new Date(day.date + 'T00:00:00Z')
    .toLocaleDateString('en-US', { weekday: 'long', timeZone: 'UTC' })
    .toUpperCase();
  const dates: unknown[] = Array.isArray(rules.dates) ? rules.dates : [];
  let first = '';
  let key = weekday;
  let free = false;
  for (const item of dates) {
    if (!item || typeof item !== 'object' || !('first' in item) || !('last' in item)) continue;
    if (
      typeof item.first !== 'string' ||
      typeof item.last !== 'string' ||
      item.first > day.date ||
      item.last < day.date ||
      item.first < first
    )
      continue;
    first = item.first;
    key = 'limitsLike' in item && typeof item.limitsLike === 'string' ? item.limitsLike : weekday;
    free = 'unrestricted' in item && item.unrestricted === true;
  }
  if (free || (Array.isArray(rules.unrestricted) && rules.unrestricted.includes(key))) return null;
  const limit = rules.budgets[key]?.device;
  const bonus = extra ? (JSON.parse(extra)?.device ?? 0) : 0;
  if (![limit, bonus].every(value => Number.isSafeInteger(value) && value >= 0)) return null;
  return limit + bonus;
}

export function report(store: Store, query: EventQuery & { child?: number; range?: number }) {
  const today = localDate(store.time());
  const children = store.children().map(({ id, name }) => ({
    id,
    name: name ?? 'Unnamed',
    today: childDays(store, id, today, today)[0]!,
  }));
  const child = query.child === undefined ? children[0] : children.find(row => row.id === query.child);
  let chosen = null;
  if (child) {
    const range = query.range ?? TREND;
    const recent = childDays(store, child.id, shiftDate(today, 1 - Math.max(14, range)), today);
    const days = recent.slice(-range);
    const apps = new Map<string, App>();
    for (const app of days.flatMap(day => day.apps)) {
      apps.set(app.pkg, { ...app, ms: app.ms + (apps.get(app.pkg)?.ms ?? 0) });
    }
    // A chosen day can lie outside the range, so it replaces it.
    const since = query.day ? {} : range === 1 ? { wall: store.time() - DAY } : { day: days[0]!.date };
    const timeline = childEvents(store, child.id, query, since);
    const hours = range === 1 ? lastHours(store, child.id, recent.slice(-2)) : null;
    chosen = {
      ...child,
      days,
      recent,
      allowance: allowance(store, child.id, child.today),
      hours,
      apps: hours?.apps ?? [...apps.values()].sort(byTime),
      ...timeline,
    };
  }
  return { now: store.time(), today, children, chosen, devices: deviceReports(store) };
}
