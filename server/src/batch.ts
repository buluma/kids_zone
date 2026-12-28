export type Json = Record<string, unknown>;

export interface Batch {
  batch: number;
  device: Json;
  profiles: (Json & { id: string })[];
  apps: { pkg: string; label: string; stamp: number }[];
  days: { profile: string; date: string; device: number; untracked: number; apps: [string, number][]; extra: Json }[];
  events: { id: string; profile: string | null; type: string; day: string; wall: number; at: Json; data: Json }[];
}

/** The message names the field and never quotes its value. */
export class Invalid extends Error {}

const PROFILE_ID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

function object(value: unknown, path: string): Json {
  if (typeof value !== 'object' || value === null || Array.isArray(value))
    throw new Invalid(`${path} must be an object`);
  return value as Json;
}

function list<T>(value: unknown, path: string, most: number, item: (value: Json, path: string) => T): T[] {
  if (!Array.isArray(value)) throw new Invalid(`${path} must be a list`);
  if (value.length > most) throw new Invalid(`${path} has more than ${most} items`);
  return value.map((entry, index) => item(object(entry, `${path}[${index}]`), `${path}[${index}]`));
}

function text(value: unknown, path: string, most = 500): string {
  if (typeof value !== 'string' || value.length === 0) throw new Invalid(`${path} must be text`);
  if (value.length > most) throw new Invalid(`${path} is too long`);
  return value;
}

function whole(value: unknown, path: string): number {
  if (!Number.isSafeInteger(value) || (value as number) < 0) throw new Invalid(`${path} must be a whole number`);
  return value as number;
}

function date(value: unknown, path: string): string {
  const time = typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) ? Date.parse(`${value}T00:00:00Z`) : NaN;
  if (Number.isNaN(time) || new Date(time).toISOString().slice(0, 10) !== value)
    throw new Invalid(`${path} must be a date`);
  return value as string;
}

function profileId(value: unknown, path: string): string {
  if (typeof value !== 'string' || !PROFILE_ID.test(value)) throw new Invalid(`${path} must be a profile id`);
  return value;
}

/**
 * Checks what the server relies on. Everything else in a profile, the device or an event is kept as it came, so an
 * updated app does not have to wait for an updated server. The app leaves out fields that have their default value.
 */
export function parseBatch(input: unknown): Batch {
  const body = object(input, 'body');
  if (body.version !== 1) throw new Invalid(`version ${Number(body.version)} is not supported`);
  return {
    batch: whole(body.batch, 'batch'),
    device: object(body.device, 'device'),
    profiles: list(body.profiles, 'profiles', 100, ({ pin, photos, ...profile }, path) => ({
      ...profile,
      id: profileId(profile.id, `${path}.id`),
      name: text(profile.name, `${path}.name`),
    })),
    apps: list(body.apps, 'apps', 2000, (app, path) => ({
      pkg: text(app.pkg, `${path}.pkg`),
      label: text(app.label, `${path}.label`),
      stamp: whole(app.stamp, `${path}.stamp`),
    })),
    days: list(body.days, 'days', 5000, (day, path) => ({
      profile: profileId(day.profile, `${path}.profile`),
      date: date(day.date, `${path}.date`),
      device: whole(day.device ?? 0, `${path}.device`),
      untracked: whole(day.untracked ?? 0, `${path}.untracked`),
      apps: Object.entries(object(day.apps ?? {}, `${path}.apps`)).map(([pkg, ms]): [string, number] => [
        pkg,
        whole(ms, `${path}.apps.${pkg}`),
      ]),
      extra: object(day.extra ?? {}, `${path}.extra`),
    })),
    events: list(body.events, 'events', 500, (event, path) => {
      const at = object(event.at, `${path}.at`);
      const data = object(event.data, `${path}.data`);
      return {
        id: text(event.id, `${path}.id`),
        profile: event.profile == null ? null : profileId(event.profile, `${path}.profile`),
        type: text(data.type, `${path}.data.type`),
        day: date(event.day, `${path}.day`),
        wall: whole(at.wall, `${path}.at.wall`),
        at,
        data,
      };
    }),
  };
}
