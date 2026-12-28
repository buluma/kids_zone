import { afterEach, beforeEach, describe, expect, test } from 'bun:test';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import request from '../../contract/sync-request.json';
import { parseBatch } from '../src/batch.ts';
import { migrations, open } from '../src/db.ts';
import { Store } from '../src/store.ts';

const [ada, zuri] = request.profiles.map(profile => profile.id) as [string, string];
const day = 24 * 3_600_000;

let folder: string;
let path: string;
beforeEach(() => {
  folder = mkdtempSync(join(tmpdir(), 'kids-zone-'));
  path = join(folder, 'data', 'test.db');
});
afterEach(() => rmSync(folder, { recursive: true }));

function paired(store: Store) {
  return store.pair(store.createCode('Tablet'))!.device;
}

describe('the database', () => {
  test('is created, kept private and reopened with its data', async () => {
    const first = new Store(open(path));
    first.sync(paired(first), parseBatch(request));
    first.db.close();
    expect((await Bun.file(path).stat()).mode & 0o077).toBe(0);
    const again = new Store(open(path));
    expect(again.devices()).toHaveLength(1);
    expect(again.db.query('PRAGMA user_version').get()).toEqual({ user_version: migrations.length });
    again.db.close();
  });

  test('from a newer server is refused', () => {
    const db = open(path);
    db.run(`PRAGMA user_version = ${migrations.length + 1}`);
    db.close();
    expect(() => open(path)).toThrow('newer');
  });
});

describe('children', () => {
  let store: Store;
  let now: number;
  let device: number;
  const count = (table: string) => (store.db.query(`SELECT count(*) AS n FROM ${table}`).get() as { n: number }).n;
  beforeEach(() => {
    now = Date.UTC(2026, 11, 28);
    store = new Store(open(':memory:'), () => now);
    device = paired(store);
    store.sync(device, parseBatch(request));
  });
  const child = (name: string) => store.children().find(row => row.name === name)!.id;

  test('are listed with their latest name', () => {
    expect(store.children().map(row => [row.name, row.profiles])).toEqual([
      ['Ada', 1],
      ['Zuri', 1],
    ]);
  });

  test('a restored profile can join the child it belonged to', () => {
    const restored = '55555555-5555-4555-8555-555555555555';
    const second = paired(store);
    now += 1000;
    store.sync(second, parseBatch({ ...request, profiles: [{ id: restored, name: 'Ada' }], days: [], events: [] }));
    const [kept, extra] = store
      .children()
      .filter(row => row.name === 'Ada')
      .map(row => row.id);
    expect(store.merge(extra!, kept!)).toBe(true);
    expect(store.children().find(row => row.id === kept)!.profiles).toBe(2);
    expect(store.children()).toHaveLength(2);
    store.sync(
      second,
      parseBatch({ ...request, batch: 2, profiles: [{ id: restored, name: 'Ada' }], days: [], events: [] }),
    );
    expect(store.children()).toHaveLength(2);
    expect(store.merge(kept!, kept!)).toBe(false);
    expect(store.merge(999, kept!)).toBe(false);
    expect(store.merge(kept!, 999)).toBe(false);
  });

  test('deleting one leaves nothing of theirs and keeps the others', () => {
    expect(store.deleteChild(child('Ada'))).toBe(true);
    const everything = ['children', 'profiles', 'profile_versions', 'days', 'day_apps', 'events']
      .map(table => JSON.stringify(store.db.query(`SELECT * FROM ${table}`).all()))
      .join();
    expect(everything).not.toContain(ada);
    expect(everything).not.toContain('Ada');
    expect(everything).toContain(zuri);
    expect(count('days')).toBe(0);
    expect(store.deleteChild(999)).toBe(false);
  });

  test('events go after 400 days on the server and totals stay', () => {
    const events = count('events');
    now += 400 * day;
    expect(store.prune()).toBe(0);
    now += 1;
    expect(store.prune()).toBe(events);
    expect(count('days')).toBe(2);
  });
});
