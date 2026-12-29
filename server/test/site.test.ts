import { afterEach, beforeEach, describe, expect, test } from 'bun:test';
import request from '../../contract/sync-request.json';
import { parseBatch } from '../src/batch.ts';
import { open } from '../src/db.ts';
import { Parents } from '../src/parents.ts';
import { site } from '../src/site.ts';
import { Store } from '../src/store.ts';

const password = 'correct horse battery';
const pages = ['/', '/v1/devices', '/v1/children', '/v1/children/1/days', '/v1/children/1/events'];

let now: number;
let store: Store;
let parents: Parents;
let server: ReturnType<typeof site>;
let logged: string[];
let token: string;

beforeEach(async () => {
  now = Date.UTC(2026, 11, 28, 16);
  logged = [];
  store = new Store(open(':memory:'), () => now);
  parents = new Parents(store.db, () => now, 0);
  await parents.setPassword(password);
  const paired = store.pair(store.createCode('Tablet'))!;
  token = paired.token;
  store.sync(paired.device, parseBatch(request));
  server = site(store, parents, { port: 0, log: line => logged.push(line) });
});
afterEach(() => server.stop(true));

const get = (path: string, headers: Record<string, string> = {}) =>
  fetch(new URL(path, server.url), { headers, redirect: 'manual' });
const post = (path: string, form: Record<string, string>, headers: Record<string, string> = {}) =>
  fetch(new URL(path, server.url), { method: 'POST', body: new URLSearchParams(form), headers, redirect: 'manual' });

async function login(): Promise<{ cookie: string }> {
  const response = await post('/login', { password });
  expect([response.status, response.headers.get('location')]).toEqual([303, '/']);
  return { cookie: response.headers.get('set-cookie')!.split(';')[0]! };
}

describe('access', () => {
  test('needs the parent password', async () => {
    for (const path of pages) {
      const response = await get(path);
      expect([path, response.status]).toEqual([path, path === '/' ? 303 : 401]);
      expect(await response.text()).not.toContain('Ada');
    }
    const session = await login();
    for (const path of pages) expect([path, (await get(path, session)).status]).toEqual([path, 200]);
  });

  test('is refused to a device token everywhere', async () => {
    for (const path of pages) {
      expect((await get(path, { authorization: `Bearer ${token}` })).status).not.toBe(200);
      expect((await get(path, { cookie: `__Host-kidszone=${token}` })).status).not.toBe(200);
    }
  });

  test('is refused after a wrong password', async () => {
    const response = await post('/login', { password: 'wrong password!' });
    expect([response.status, response.headers.get('set-cookie')]).toEqual([401, null]);
  });

  test('uses a cookie that scripts and other sites cannot use', async () => {
    const cookie = (await post('/login', { password })).headers.get('set-cookie')!;
    for (const part of ['__Host-kidszone=', 'HttpOnly', 'Secure', 'SameSite=Strict', 'Path=/'])
      expect(cookie).toContain(part);
    expect(JSON.stringify(store.db.query('SELECT * FROM sessions').all())).not.toContain(cookie.split(/[=;]/)[1]!);
  });

  test('ends after 30 days, on logout and with a new password', async () => {
    const old = await login();
    now += 30 * 24 * 3_600_000;
    expect((await get('/', old)).status).toBe(303);
    const first = await login();
    const second = await login();
    expect((await post('/logout', {}, first)).status).toBe(303);
    expect((await get('/', first)).status).toBe(303);
    expect((await get('/', second)).status).toBe(200);
    await parents.setPassword('another long password');
    expect((await get('/', second)).status).toBe(303);
  });

  test('is refused when the password changes while the old one is checked', async () => {
    const password_hash = await Bun.password.hash('another long password');
    const old = parents.login(password);
    await Bun.sleep(1);
    store.db.query('UPDATE parent SET password_hash = $password_hash').run({ password_hash });
    expect(await old).toBeNull();
    expect(store.db.query('SELECT * FROM sessions').all()).toEqual([]);
  });

  test('cannot be changed from another website', async () => {
    const session = await login();
    const foreign = { 'sec-fetch-site': 'cross-site' };
    expect((await post('/logout', {}, { ...session, ...foreign })).status).toBe(403);
    expect((await post('/login', { password }, foreign)).status).toBe(403);
    expect((await get('/', session)).status).toBe(200);
  });

  test('checks a few passwords at a time', async () => {
    const answers = await Promise.all(
      Array.from({ length: 12 }, () => post('/login', { password: 'wrong password!' })),
    );
    const statuses = answers.map(response => response.status);
    expect(statuses).toContain(429);
    expect(statuses).toContain(401);
    await login();
  });
});

describe('the page', () => {
  test('compares days and keeps the chosen trend range', async () => {
    const session = await login();
    const page = await (await get('/?range=7', session)).text();
    for (const label of ['last 7 days', 'Yesterday', 'Last 7 days', 'Previous 7 days', 'Synced just now', 'range=7'])
      expect(page).toContain(label);
    expect(page).not.toContain('last 30 days');
    const empty = await (await get('/?child=2&range=14', session)).text();
    expect(empty).toContain('No approved app use recorded in the last 14 days.');
    expect(empty).not.toContain('last 30 days');
    expect((await get('/?range=999', session)).status).toBe(400);
  });

  test('shows the last 24 hours by the hour and what it had to leave out', async () => {
    const page = await (await get('/?range=1', await login())).text();
    for (const text of ['last 24 hours', '14 days', 'Now', 'Sunday 27 December: 20 min has no recorded time of day'])
      expect(page).toContain(text);
    expect(page).toContain('Events, last 24 hours');
    expect(page).not.toContain('last 1 days');
    // Choosing a range leaves a chosen day, or the events would not change.
    const day = await (await get('/?range=7&day=2026-12-28', await login())).text();
    expect(day).toContain('href="/?child=1&amp;range=1"');
    expect(await (await get('/', await login())).text()).toContain('range=1" >24 hours<');
  });

  test('shows today, the trend, apps, the timeline and devices', async () => {
    const page = await (await get('/', await login())).text();
    for (const text of ['Ada', 'Zuri', '6 min', 'Clock', 'Session started • 30 min', 'Tablet', '<svg', '<table'])
      expect(page).toContain(text);
  });

  test('marks days it cannot vouch for', async () => {
    const days = [{ ...request.days[0]!, untracked: 10 * 60_000 }];
    store.sync(1, parseBatch({ ...request, batch: 2, days }));
    const page = await (await get('/', await login())).text();
    expect(page).toContain('Monday 28 December • 6 min • 10 min not measured • Clock changed');
    now += 3 * 24 * 3_600_000;
    const later = await (await get('/', await login())).text();
    expect(later).toContain('Not received yet');
    expect(later).toContain('Nothing received for 3 days');
    expect(later).not.toContain('No use yet');
  });

  test('cannot be scripted by what a device sends', async () => {
    const evil = '"><script>alert(1)</script>';
    const [first] = request.profiles;
    const events = [
      { ...request.events[0]!, id: evil, data: { type: evil } },
      { ...request.events[3]!, id: 'x', data: { type: 'app.used', pkg: evil, time: 1, approved: true } },
    ];
    store.sync(
      1,
      parseBatch({
        ...request,
        batch: 9,
        profiles: [{ ...first, name: evil }],
        apps: [{ pkg: 'com.android.deskclock', label: evil, stamp: 1 }],
        events,
      }),
    );
    const response = await get('/', await login());
    const page = await response.text();
    expect(page).toContain('&lt;script&gt;');
    expect(page).not.toContain('<script');
    expect(response.headers.get('content-security-policy')).toContain("default-src 'none'");
    expect(response.headers.get('cache-control')).toBe('no-store');
  });

  test('works before anything arrived', async () => {
    const empty = new Store(open(':memory:'), () => now);
    const people = new Parents(empty.db, () => now, 0);
    await people.setPassword(password);
    const other = site(empty, people, { port: 0, log: () => {} });
    const cookie = (
      await fetch(new URL('/login', other.url), {
        method: 'POST',
        body: new URLSearchParams({ password }),
        redirect: 'manual',
      })
    ).headers
      .get('set-cookie')!
      .split(';')[0]!;
    const response = await fetch(new URL('/', other.url), { headers: { cookie } });
    expect([response.status, (await response.text()).includes('No devices yet')]).toEqual([200, true]);
    await other.stop(true);
  });
});

describe('the data routes', () => {
  test('give days and events of one child', async () => {
    const session = await login();
    const days = (await (await get('/v1/children/1/days?from=2026-12-27&to=2026-12-28', session)).json()) as {
      date: string;
    }[];
    expect(days.map(day => day.date)).toEqual(['2026-12-27', '2026-12-28']);
    const page = (await (await get('/v1/children/1/events?type=app.used&limit=1', session)).json()) as {
      events: unknown[];
    };
    expect(page.events).toHaveLength(1);
  });

  test.each([
    ['/v1/children/999/days', 404],
    ['/v1/children/x/days', 404],
    ['/v1/children/1/days?from=yesterday', 400],
    ['/v1/children/1/days?from=2026-12-28&to=2026-12-27', 400],
    ['/v1/children/1/days?from=2020-01-01&to=2026-12-27', 400],
    ['/v1/children/1/events?limit=0', 400],
    ['/v1/children/1/events?limit=5000', 400],
    ['/v1/children/1/events?before=x', 400],
    ['/?child=x', 400],
    ['/?day=x', 400],
    ['/elsewhere', 404],
    ['/v1/sync', 404],
  ])('%s answers %i', async (path, status) => {
    expect((await get(path, await login())).status).toBe(status);
  });

  test('the log has no names, passwords or sessions', async () => {
    const session = await login();
    await get('/?child=1&type=Ada', session);
    const log = logged.join('\n');
    expect(log).toContain('GET / 200');
    for (const secret of ['Ada', password, session.cookie.split('=')[1]!]) expect(log).not.toContain(secret);
  });
});
