import { afterEach, beforeEach, describe, expect, test } from 'bun:test';
import pairResponse from '../../contract/pair-response.json';
import request from '../../contract/sync-request.json';
import syncResponse from '../../contract/sync-response.json';
import { open } from '../src/db.ts';
import { serve } from '../src/server.ts';
import { Store } from '../src/store.ts';

const [ada, zuri] = request.profiles.map(profile => profile.id) as [string, string];
const minute = 60_000;

let now: number;
let store: Store;
let server: ReturnType<typeof serve>;
let logged: string[];

beforeEach(() => {
  now = Date.UTC(2026, 11, 28, 15);
  logged = [];
  store = new Store(open(':memory:'), () => now);
  server = serve(store, { port: 0, log: line => logged.push(line) });
});

afterEach(async () => {
  await server.stop(true);
});

function post(path: string, body: unknown, token?: string) {
  return fetch(new URL(path, server.url), {
    method: 'POST',
    headers: token ? { authorization: `Bearer ${token}` } : {},
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });
}

async function pair(name = 'Tablet') {
  const response = await post('/v1/pair', { code: store.createCode(name) });
  expect(response.status).toBe(200);
  return (await response.json()) as { device: number; token: string };
}

function batch(changes: Record<string, unknown> = {}) {
  return { ...structuredClone(request), ...changes };
}

const rows = (sql: string) => store.db.query(sql).all() as Record<string, unknown>[];
const count = (table: string) => rows(`SELECT count(*) AS n FROM ${table}`)[0]!.n;

describe('pairing', () => {
  test('a code gives one device a token in the agreed shape', async () => {
    const paired = await pair();
    expect(Object.keys(paired).sort()).toEqual(Object.keys(pairResponse).sort());
    expect(paired.token.length).toBeGreaterThanOrEqual(43);
    expect(rows('SELECT name FROM devices')).toEqual([{ name: 'Tablet' }]);
  });

  test('codes and tokens are not stored readable', async () => {
    const code = store.createCode('Tablet');
    const { token } = (await (await post('/v1/pair', { code })).json()) as { token: string };
    const saved = JSON.stringify([rows('SELECT * FROM devices'), rows('SELECT * FROM pairings')]);
    expect(saved).not.toContain(token);
    expect(saved).not.toContain(code);
    expect(saved).not.toContain(code.replace('-', ''));
  });

  test('a code can be typed in lower case and without the dash', async () => {
    const code = store.createCode('Tablet').toLowerCase().replace('-', ' ');
    expect((await post('/v1/pair', { code })).status).toBe(200);
  });

  test('a used, expired or unknown code gets the same answer', async () => {
    const used = store.createCode('Tablet');
    await post('/v1/pair', { code: used });
    const expired = store.createCode('Phone');
    now += 10 * minute;
    const answers = [];
    for (const code of [used, expired, 'AAAAA-AAAAA']) {
      const response = await post('/v1/pair', { code });
      answers.push([response.status, await response.text()]);
    }
    expect(answers[0]![0]).toBe(401);
    expect(answers[1]).toEqual(answers[0]);
    expect(answers[2]).toEqual(answers[0]);
    expect(count('devices')).toBe(1);
  });

  test('wrong codes from someone else do not stop a right one', async () => {
    const code = store.createCode('Tablet');
    for (let i = 0; i < 30; i++) expect((await post('/v1/pair', { code: 'AAAAA-AAAAA' })).status).toBe(401);
    expect((await post('/v1/pair', { code })).status).toBe(200);
  });
});

describe('who can sync', () => {
  test('a missing, wrong or revoked token is refused', async () => {
    const { device, token } = await pair();
    expect((await post('/v1/sync', batch())).status).toBe(401);
    expect((await post('/v1/sync', batch(), 'wrong')).status).toBe(401);
    expect(store.revoke(device)).toBe(true);
    expect((await post('/v1/sync', batch(), token)).status).toBe(401);
    expect(count('events')).toBe(0);
  });

  test('a device revoked while it sends a batch is refused', async () => {
    const { device, token } = await pair();
    const text = JSON.stringify(batch());
    const slow = new ReadableStream({
      async start(controller) {
        controller.enqueue(new TextEncoder().encode(text.slice(0, 100)));
        await Bun.sleep(50);
        store.revoke(device);
        controller.enqueue(new TextEncoder().encode(text.slice(100)));
        controller.close();
      },
    });
    const headers = { authorization: `Bearer ${token}` };
    const response = await fetch(new URL('/v1/sync', server.url), { method: 'POST', headers, body: slow });
    expect(response.status).toBe(401);
    expect(count('events')).toBe(0);
    expect(rows('SELECT seen_at FROM devices')).toEqual([{ seen_at: null }]);
  });

  test('a device cannot change what another device sent', async () => {
    const tablet = await pair('Tablet');
    const phone = await pair('Phone');
    await post('/v1/sync', batch(), tablet.token);
    const days = [{ profile: ada, date: '2026-12-28', device: 99 * minute, extra: {} }];
    const events = [{ ...request.events[0]!, data: { type: 'forged' } }];
    const profiles = [{ id: ada, name: 'Mallory' }];
    expect((await post('/v1/sync', batch({ profiles, days, events }), phone.token)).status).toBe(200);
    const mine = `device_id = ${tablet.device}`;
    expect(rows(`SELECT data->>'name' AS name FROM profiles WHERE ${mine} AND id = '${ada}'`)).toEqual([
      { name: 'Ada' },
    ]);
    expect(rows(`SELECT device_ms FROM days WHERE ${mine} AND date = '2026-12-28'`)).toEqual([{ device_ms: 360_000 }]);
    expect(rows(`SELECT type FROM events WHERE ${mine} AND id = 'booted:412'`)).toEqual([{ type: 'device.booted' }]);
  });
});

describe('storing a batch', () => {
  let token: string;
  beforeEach(async () => {
    token = (await pair()).token;
  });
  const sync = async (changes: Record<string, unknown> = {}) => {
    const response = await post('/v1/sync', batch(changes), token);
    expect([response.status, response.status === 200 ? '' : await response.clone().text()]).toEqual([200, '']);
    return response.json();
  };
  const day = (date = '2026-12-28') =>
    rows(`SELECT device_ms, untracked_ms, extra FROM days WHERE date = '${date}'`)[0]!;
  const clock = () =>
    rows("SELECT ms FROM day_apps WHERE date = '2026-12-28' AND pkg = 'com.android.deskclock'")[0]!.ms;

  test('the example is stored and answered in the agreed shape', async () => {
    expect(await sync()).toEqual(syncResponse);
    expect(count('events')).toBe(request.events.length);
    expect(day()).toEqual({
      device_ms: 360_000,
      untracked_ms: 15_000,
      extra: '{"apps":{"com.android.deskclock":900000}}',
    });
    expect(day('2026-12-27')).toEqual({ device_ms: 1_200_000, untracked_ms: 0, extra: '{}' });
    expect(clock()).toBe(300_000);
    expect(count('children')).toBe(2);
    expect(count('apps')).toBe(2);
    const used = rows("SELECT * FROM events WHERE type = 'app.used'")[0]!;
    expect(used).toMatchObject({ profile_id: ada, day: '2026-12-28', wall: 1798470660000, received_at: now });
    expect(JSON.parse(used.data as string)).toEqual(request.events[3]!.data);
    expect(JSON.parse(used.at as string)).toEqual(request.events[3]!.at);
  });

  test('sending the same batch again changes nothing', async () => {
    await sync();
    const before = ['events', 'days', 'day_apps', 'profiles', 'profile_versions', 'children'].map(table =>
      rows(`SELECT * FROM ${table}`),
    );
    now += minute;
    expect(await sync()).toEqual(syncResponse);
    expect(
      ['events', 'days', 'day_apps', 'profiles', 'profile_versions', 'children'].map(table =>
        rows(`SELECT * FROM ${table}`),
      ),
    ).toEqual(before);
  });

  test('an older batch adds events and leaves everything else', async () => {
    await sync({ batch: 5 });
    const late = { ...request.events[0]!, id: 'late' };
    await sync({
      batch: 4,
      device: { managed: false },
      profiles: [{ id: ada, name: 'Old name' }],
      apps: [],
      days: [{ profile: ada, date: '2026-12-28', device: 9_000_000, extra: {} }],
      events: [late],
    });
    expect(count('events')).toBe(request.events.length + 1);
    expect(day().device_ms).toBe(360_000);
    expect(rows(`SELECT data->>'name' AS name FROM profiles WHERE id = '${ada}'`)).toEqual([{ name: 'Ada' }]);
    expect(rows("SELECT info->>'managed' AS managed FROM devices")).toEqual([{ managed: 1 }]);
    expect(rows('SELECT count(*) AS n FROM apps WHERE removed_at IS NULL')).toEqual([{ n: 2 }]);
  });

  test('a damaged log on the device does not lower the totals', async () => {
    await sync();
    await sync({
      batch: 2,
      days: [
        {
          profile: ada,
          date: '2026-12-28',
          apps: { 'com.android.deskclock': 1000, other: 500 },
          device: 1500,
          untracked: 20_000,
        },
      ],
    });
    expect(day()).toEqual({ device_ms: 360_000, untracked_ms: 20_000, extra: '{}' });
    expect(clock()).toBe(300_000);
    expect(count('day_apps')).toBe(2);
    await sync({ batch: 3, days: [] });
    expect(count('days')).toBe(2);
  });

  test('unknown event types and fields are kept as they came', async () => {
    const data = { type: 'later.version', nested: { list: [1, 2] } };
    await sync({ events: [{ ...request.events[0]!, id: 'new', data }], somethingNew: true });
    expect(JSON.parse(rows("SELECT data FROM events WHERE type = 'later.version'")[0]!.data as string)).toEqual(data);
  });

  test('a changed profile keeps its earlier versions', async () => {
    await sync();
    now += minute;
    await sync({ batch: 2, profiles: [{ ...request.profiles[0]!, name: 'Ada B' }, request.profiles[1]!] });
    expect(
      rows(`SELECT data->>'name' AS name, at FROM profile_versions WHERE profile_id = '${ada}' ORDER BY at`),
    ).toEqual([
      { name: 'Ada', at: now - minute },
      { name: 'Ada B', at: now },
    ]);
    expect(count('children')).toBe(2);
  });

  test('a newer batch with the same profiles adds no versions', async () => {
    await sync();
    await sync({ batch: 2 });
    expect(count('profile_versions')).toBe(2);
  });

  test('a profile that is gone is archived with its history, and can return', async () => {
    const archived = () => rows(`SELECT archived_at FROM profiles WHERE id = '${zuri}'`)[0]!.archived_at;
    await sync();
    await sync({ batch: 2, profiles: [request.profiles[0]!] });
    expect(archived()).toBe(now);
    expect(rows(`SELECT count(*) AS n FROM events WHERE profile_id = '${zuri}'`)).toEqual([{ n: 1 }]);
    await sync({ batch: 3 });
    expect(archived()).toBeNull();
  });

  test('an app that is gone is marked removed until it returns', async () => {
    await sync();
    await sync({ batch: 2, apps: [request.apps[0]!] });
    const removed = () => rows('SELECT pkg FROM apps WHERE removed_at IS NOT NULL');
    expect(removed()).toEqual([{ pkg: 'com.android.calendar' }]);
    await sync({ batch: 3 });
    expect(removed()).toEqual([]);
  });

  test('PIN hashes and photos are dropped even if an app sends them', async () => {
    await sync({ profiles: [{ ...request.profiles[0]!, pin: 'secret-hash', photos: ['photo-name'] }] });
    const saved = JSON.stringify([rows('SELECT * FROM profiles'), rows('SELECT * FROM profile_versions')]);
    expect(saved).not.toContain('secret-hash');
    expect(saved).not.toContain('photo-name');
  });

  test('time for a profile the server has not seen is kept', async () => {
    await sync({ profiles: [] });
    expect(count('profiles')).toBe(2);
    expect(day().device_ms).toBe(360_000);
  });
});

describe('bad requests', () => {
  test('a batch is stored whole or not at all', async () => {
    const { token } = await pair();
    const events = [...request.events, { ...request.events[0]!, id: 'broken', at: { wall: 'noon' } }];
    const response = await post('/v1/sync', batch({ events }), token);
    expect(response.status).toBe(400);
    expect(await response.json()).toEqual({ error: `events[${request.events.length}].at.wall must be a whole number` });
    expect((count('events') as number) + (count('profiles') as number)).toBe(0);
  });

  test.each([
    ['version', { version: 2 }, 'version 2 is not supported'],
    ['batch', { batch: -1 }, 'batch must be a whole number'],
    ['profile id', { profiles: [{ id: 'a', name: 'A' }] }, 'profiles[0].id must be a profile id'],
    ['date', { days: [{ profile: ada, date: 'today' }] }, 'days[0].date must be a date'],
    ['impossible date', { days: [{ profile: ada, date: '2026-02-31' }] }, 'days[0].date must be a date'],
    [
      'time',
      { days: [{ profile: ada, date: '2026-12-28', apps: { a: 1.5 } }] },
      'days[0].apps.a must be a whole number',
    ],
    ['too many events', { events: Array(501).fill(request.events[0]) }, 'events has more than 500 items'],
    ['list', { apps: {} }, 'apps must be a list'],
  ])('a wrong %s is explained', async (_, changes, error) => {
    const { token } = await pair();
    const response = await post('/v1/sync', batch(changes), token);
    expect([response.status, await response.json()]).toEqual([400, { error }]);
  });

  test('broken JSON and a body over 1 MB are refused', async () => {
    const { token } = await pair();
    expect((await post('/v1/sync', '{"version":', token)).status).toBe(400);
    expect((await post('/v1/pair', 'null')).status).toBe(400);
    const large = batch({ device: { padding: 'x'.repeat(1024 * 1024) } });
    expect((await post('/v1/sync', large, token)).status).toBe(413);
  });

  test('other paths and methods are not found', async () => {
    expect((await fetch(new URL('/v1/devices', server.url))).status).toBe(404);
    expect((await fetch(new URL('/v1/sync', server.url))).status).toBe(404);
  });

  test('the log has no tokens, codes or names', async () => {
    const code = store.createCode('Tablet');
    const { token } = (await (await post('/v1/pair', { code })).json()) as { token: string };
    await post('/v1/sync', batch(), token);
    await post('/v1/sync', '{"name":"Ada"', token);
    store.sync = () => {
      throw new Error('unexpected value "Ada"');
    };
    expect((await post('/v1/sync', batch(), token)).status).toBe(500);
    const log = logged.join('\n');
    expect(log).toContain('POST /v1/sync 200');
    expect(log).toContain('POST /v1/sync 500');
    for (const secret of [token, code, 'Ada', 'Tablet']) expect(log).not.toContain(secret);
  });
});

test('health says nothing about the family', async () => {
  const response = await fetch(new URL('/health', server.url));
  expect([response.status, await response.json()]).toEqual([200, { ok: true }]);
  store.db.close();
  expect((await fetch(new URL('/health', server.url))).status).toBe(503);
});
