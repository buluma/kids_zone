import { beforeEach, describe, expect, test } from 'bun:test';
import request from '../../contract/sync-request.json';
import { parseBatch } from '../src/batch.ts';
import { open } from '../src/db.ts';
import { childDays, childEvents, deviceReports, report } from '../src/reports.ts';
import { Store } from '../src/store.ts';

const [ada, zuri] = request.profiles.map(profile => profile.id) as [string, string];
const hour = 3_600_000;
const minute = 60_000;

let now: number;
let store: Store;
let device: number;
let batch: number;

beforeEach(() => {
  now = Date.UTC(2026, 11, 28, 16);
  store = new Store(open(':memory:'), () => now);
  device = store.pair(store.createCode('Tablet'))!.device;
  batch = 0;
});

function send(changes: Record<string, unknown> = {}, to = device) {
  store.sync(
    to,
    parseBatch({
      ...request,
      device: { usageAccess: true, alerts: true },
      days: [],
      events: [],
      batch: ++batch,
      ...changes,
    }),
  );
}
const child = (name = 'Ada') => store.children().find(row => row.name === name)!.id;
const day = (date: string, more: Record<string, unknown> = {}) => ({
  profile: ada,
  date,
  device: 30 * minute,
  ...more,
});
const one = (date: string) => childDays(store, child(), date, date)[0]!;

describe('days', () => {
  test('cover every date in the range, with app names', () => {
    send({ days: request.days });
    const days = childDays(store, child(), '2026-12-26', '2026-12-28');
    expect(days.map(row => [row.date, row.state, row.used])).toEqual([
      ['2026-12-26', 'before', 0],
      ['2026-12-27', 'complete', 20 * minute],
      ['2026-12-28', 'today', 6 * minute],
    ]);
    expect(days[2]!.apps).toEqual([{ pkg: 'com.android.deskclock', label: 'Clock', ms: 5 * minute }]);
    expect(days[2]!.untracked).toBe(15_000);
  });

  test('a day without use is only empty once the device reported later', () => {
    send({ days: [day('2026-12-25')] });
    expect(one('2026-12-26').state).toBe('complete');
    now += 72 * hour;
    expect([one('2026-12-28').state, one('2026-12-29').state]).toEqual(['partial', 'missing']);
    expect(one('2026-12-31').state).toBe('missing');
    send();
    expect([one('2026-12-29').state, one('2026-12-31').state]).toEqual(['complete', 'today']);
  });

  test('a day the device stopped reporting in is partial, not low', () => {
    send({ days: [day('2026-12-28')] });
    now += 24 * hour;
    expect(one('2026-12-28')).toMatchObject({ state: 'partial', used: 30 * minute });
  });

  test('a changed clock marks the day it held', () => {
    const held = { ...request.events[0]!, id: 'held', day: '2026-12-27', data: { type: 'clock.held', shift: 5 } };
    send({ days: [day('2026-12-27'), day('2026-12-28')], events: [held], device: { heldDay: '2026-12-28' } });
    expect([one('2026-12-27').held, one('2026-12-28').held]).toEqual([true, true]);
    send({ device: {} });
    expect([one('2026-12-27').held, one('2026-12-28').held]).toEqual([true, false]);
  });

  test('add up over the devices a child uses, and wait for all of them', () => {
    send({ days: [day('2026-12-27')] });
    const phone = store.pair(store.createCode('Phone'))!.device;
    send({ days: [day('2026-12-27', { device: 10 * minute, apps: { 'com.android.deskclock': minute } })] }, phone);
    const [first, second] = store
      .children()
      .filter(row => row.name === 'Ada')
      .map(row => row.id);
    store.merge(second!, first!);
    expect(childDays(store, first!, '2026-12-27', '2026-12-27')[0]).toMatchObject({
      used: 40 * minute,
      state: 'complete',
    });
    now += 48 * hour;
    send({}, phone);
    expect(childDays(store, first!, '2026-12-29', '2026-12-29')[0]!.state).toBe('missing');
    store.revoke(device);
    expect(childDays(store, first!, '2026-12-29', '2026-12-29')[0]!.state).toBe('complete');
  });
});

describe('events', () => {
  test('are the child’s and the whole device’s, newest first', () => {
    send({ events: request.events });
    const types = childEvents(store, child(), {}).events.map(event => event.type);
    expect(types[0]).toBe('session.ended');
    expect(types).toContain('device.booted');
    expect(types).toContain('session.switched');
    const other = childEvents(store, child('Zuri'), {}).events.map(event => event.type);
    expect(other).toContain('session.switched');
    expect(other).not.toContain('app.used');
  });

  test('never include another device', () => {
    send({ events: request.events });
    const phone = store.pair(store.createCode('Phone'))!.device;
    send({ profiles: [{ id: zuri, name: 'Kofi' }], events: [{ ...request.events[0]!, id: 'other' }] }, phone);
    expect(childEvents(store, child('Kofi'), {}).events).toHaveLength(1);
    expect(childEvents(store, child(), {}).events).toHaveLength(request.events.length);
  });

  test('can be filtered and read page by page without gaps', () => {
    const at = request.events[0]!.at;
    const many = Array.from({ length: 25 }, (_, i) => ({
      ...request.events[4]!,
      id: `e${i}`,
      at: { ...at, wall: at.wall + Math.floor(i / 5) },
    }));
    send({ events: [...many, request.events[0]] });
    const seen: string[] = [];
    let before: string | undefined;
    do {
      const page = childEvents(store, child(), { type: 'app.refused', limit: 7, before });
      seen.push(...page.events.map(event => event.id));
      before = page.next;
    } while (before);
    expect(seen.toSorted()).toEqual(many.map(event => event.id).toSorted());
    expect(childEvents(store, child(), { day: '2026-12-27' }).events).toEqual([]);
  });

  test('are described like in the app', () => {
    send({ events: request.events });
    const texts = childEvents(store, child(), {}).events.map(event => event.text);
    for (const text of [
      'Session started • 30 min',
      'Session moved from Ada to Zuri',
      'Session ended • Time was up',
      'Clock • 5 min',
      'Tried to open Calendar • Bedtime',
      'Closed Clock • Daily limit reached',
      'Extra time given • Clock 15 min',
      "Today's extra time removed",
      'Wrong parent PIN',
      'Emergency dialer opened',
      'Usage access on • Alerts on • Managed',
      'Kids Zone locked the device again',
      'Clock changed by 24 h 0 min • Day held',
      'Automatic time is on again',
      'Device started',
      'Kids Zone stopped • It crashed',
      '3 events were deleted before the server got them',
      'Something went wrong • IOException',
    ])
      expect(texts).toContain(text);
    expect(texts).toHaveLength(18);
  });

  test('of an unknown type or shape are still listed', () => {
    const odd = [
      { type: 'later.version' },
      { type: 'app.used', pkg: 5, time: 'long' },
      { type: 'app.closed', apps: 'x' },
      { type: 'extra.given' },
    ];
    send({
      events: odd.map((data, i) => ({
        ...request.events[0]!,
        id: `odd${i}`,
        at: { wall: 1, zone: 'Not/AZone' },
        data,
      })),
    });
    expect(childEvents(store, child(), {}).events.map(event => event.text)).toContain('later.version');
    expect(childEvents(store, child(), {}).events).toHaveLength(4);
  });
});

describe('devices', () => {
  const problems = () => deviceReports(store)[0]!.problems;

  test('say what stops them from reporting well', () => {
    expect(problems()).toEqual(['Nothing received yet']);
    send();
    expect(problems()).toEqual([]);
    send({ device: { usageAccess: false, alerts: false, heldDay: '2026-12-28' } });
    expect(problems()).toEqual([
      'Usage access is off, so app time is not measured',
      'Timer alerts are off',
      'The clock was changed by hand',
    ]);
    send();
    now += 49 * hour;
    expect(problems()).toEqual(['Nothing received for 2 days']);
    store.revoke(device);
    expect(deviceReports(store)[0]).toMatchObject({ revoked: true, problems: [] });
  });
});

test('a report has today for every child and 30 days for the chosen one', () => {
  send({ days: request.days, events: request.events });
  const all = report(store, {});
  expect(all.children.map(row => [row.name, row.today.used])).toEqual([
    ['Ada', 6 * minute],
    ['Zuri', 0],
  ]);
  expect(all.chosen!.days).toHaveLength(30);
  expect(all.chosen!.apps).toEqual([{ pkg: 'com.android.deskclock', label: 'Clock', ms: 5 * minute }]);
  expect(report(store, { child: child('Zuri') }).chosen!.name).toBe('Zuri');
  expect(report(store, { child: 999 }).chosen).toBeNull();
});

test('only shows a reliable current device allowance and includes granted time', () => {
  const date = '2026-12-28';
  send({ days: [day(date, { extra: { device: 15 * minute } })] });
  const allowance = () => report(store, { child: child() }).chosen?.allowance;
  expect(allowance()).toBe(75 * minute);
  const profile = request.profiles[0]!;
  send({
    profiles: [{ ...profile, rules: { ...profile.rules, dates: [{ first: date, last: date, unrestricted: true }] } }],
  });
  expect(allowance()).toBeNull();
  send({ device: { heldDay: date } });
  expect(allowance()).toBeNull();
  send();
  now += 24 * hour;
  expect(allowance()).toBeNull();
});

describe('the last 24 hours', () => {
  const use = (wall: number, time: number, date: string, more: Record<string, unknown> = {}) => ({
    id: `used:${wall}`,
    profile: ada,
    day: date,
    at: { wall, zone: 'Africa/Nairobi', elapsed: 0, boot: 1, automatic: true },
    data: { type: 'app.used', pkg: 'com.android.deskclock', time, approved: true, ...more },
  });
  const hours = () => report(store, { child: child(), range: 1 }).chosen!.hours!;

  test('place each use in the hours it covered and leave out what is older', () => {
    const start = now - 24 * hour;
    send({
      apps: request.apps,
      events: [
        use(start - 10 * minute, 15 * minute, '2026-12-27'),
        use(now - 70 * minute, 30 * minute, '2026-12-28'),
        use(now - 5 * minute, 2 * minute, '2026-12-28', { pkg: 'launcher', approved: false }),
        use(start - 3 * hour, 20 * minute, '2026-12-27'),
      ],
    });
    const { bars, apps } = hours();
    expect(bars).toHaveLength(24);
    expect(bars[0]).toEqual({ from: start, used: 5 * minute });
    expect(bars.slice(-2).map(bar => bar.used)).toEqual([10 * minute, 22 * minute]);
    expect(bars.reduce((sum, bar) => sum + bar.used, 0)).toBe(37 * minute);
    expect(apps).toEqual([{ pkg: 'com.android.deskclock', label: 'Clock', ms: 35 * minute }]);
  });

  test('say how much of a day has no time of day', () => {
    send({
      days: [day('2026-12-27'), day('2026-12-28')],
      events: [use(now - hour, 30 * minute, '2026-12-28')],
    });
    expect(hours().untimed).toEqual([{ date: '2026-12-27', ms: 30 * minute }]);
  });

  test('are only worked out when asked for', () => {
    send();
    expect(report(store, { child: child(), range: 7 }).chosen!.hours).toBeNull();
  });
});

test('events stay within the chosen range, unless a day is chosen', () => {
  const wall = (ago: number) => now - ago * hour;
  const event = (id: string, at: number, date: string, type = 'session.started') => ({
    id,
    profile: ada,
    day: date,
    at: { wall: at, zone: 'Africa/Nairobi', elapsed: 0, boot: 1, automatic: true },
    data: { type, minutes: 30, managed: false },
  });
  send({
    events: [
      event('now', wall(1), '2026-12-28'),
      event('refused', wall(2), '2026-12-28', 'app.refused'),
      event('yesterday', wall(23), '2026-12-27'),
      event('earlier yesterday', wall(25), '2026-12-27'),
      event('first of 7', wall(6 * 24), '2026-12-22'),
      event('too old', wall(7 * 24), '2026-12-21'),
    ],
  });
  const ids = (query: Parameters<typeof report>[1]) =>
    report(store, { child: child(), ...query }).chosen!.events.map(row => row.id);
  expect(ids({ range: 1 })).toEqual(['now', 'refused', 'yesterday']);
  expect(ids({ range: 7 })).toEqual(['now', 'refused', 'yesterday', 'earlier yesterday', 'first of 7']);
  expect(ids({ range: 14 })).toContain('too old');
  expect(ids({ range: 1, type: 'app.refused' })).toEqual(['refused']);
  expect(ids({ range: 1, day: '2026-12-27' })).toEqual(['yesterday', 'earlier yesterday']);
  expect(ids({ range: 7, limit: 2 })).toEqual(['now', 'refused']);
  const { next } = report(store, { child: child(), range: 7, limit: 4 }).chosen!;
  expect(ids({ range: 7, before: next })).toEqual(['first of 7']);
});
