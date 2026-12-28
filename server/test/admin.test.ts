import { afterEach, beforeEach, expect, test } from 'bun:test';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import request from '../../contract/sync-request.json';
import { parseBatch } from '../src/batch.ts';
import { open } from '../src/db.ts';
import { Parents } from '../src/parents.ts';
import { Store } from '../src/store.ts';

let folder: string;
beforeEach(() => {
  folder = mkdtempSync(join(tmpdir(), 'kids-zone-'));
});
afterEach(() => rmSync(folder, { recursive: true }));

function admin(...args: string[]) {
  const run = Bun.spawnSync(['bun', join(import.meta.dir, '../src/admin.ts'), ...args], {
    env: { ...process.env, KIDSZONE_DB: join(folder, 'test.db') },
  });
  return { code: run.exitCode, out: run.stdout.toString(), err: run.stderr.toString() };
}

test('pairs, lists and revokes a device', () => {
  const code = admin('pair', 'Living room tablet').out.match(/[0-9A-Z]{5}-[0-9A-Z]{5}/)![0];
  const store = new Store(open(join(folder, 'test.db')));
  const { device, token } = store.pair(code)!;
  store.sync(device, parseBatch(request));
  expect(admin('devices').out).toContain('Living room tablet');
  expect(admin('children').out).toContain('Ada');
  expect(admin('revoke', String(device)).code).toBe(0);
  expect(store.authenticate(token)).toBeNull();
  store.db.close();
});

test('asks before deleting a child', () => {
  const store = new Store(open(join(folder, 'test.db')));
  store.sync(store.pair(store.createCode('Tablet'))!.device, parseBatch(request));
  const id = String(store.children()[0]!.id);
  expect(admin('delete-child', id)).toMatchObject({ code: 1, err: expect.stringContaining('--yes') });
  expect(store.children()).toHaveLength(2);
  expect(admin('delete-child', id, '--yes').code).toBe(0);
  expect(store.children()).toHaveLength(1);
  store.db.close();
});

test('a name cannot send commands to the terminal', () => {
  const store = new Store(open(join(folder, 'test.db')));
  const profiles = [{ ...request.profiles[0]!, name: 'Ada\x1b[2J\x07\u202e\nBob' }];
  store.sync(
    store.pair(store.createCode('Tablet'))!.device,
    parseBatch({ ...request, profiles, days: [], events: [] }),
  );
  const id = String(store.children()[0]!.id);
  store.db.close();
  for (const text of [admin('children').out, admin('delete-child', id).err]) {
    expect(text).toContain('Ada');
    expect(text.trimEnd()).not.toMatch(/[\p{Cc}\p{Cf}]/u);
  }
});

test('sets the parent password from standard input', async () => {
  const set = (input: string) =>
    Bun.spawnSync(['bun', join(import.meta.dir, '../src/admin.ts'), 'password'], {
      env: { ...process.env, KIDSZONE_DB: join(folder, 'test.db') },
      stdin: Buffer.from(input),
    });
  expect(set('too short\n').exitCode).toBe(1);
  expect(set('correct horse battery\n').exitCode).toBe(0);
  const parents = new Parents(open(join(folder, 'test.db')), Date.now, 0);
  expect(await parents.login('correct horse battery')).toBeString();
  expect(await parents.login('too short')).toBeNull();
});

test('explains wrong commands and ids', () => {
  expect(admin()).toMatchObject({ code: 1, err: expect.stringContaining('pair NAME') });
  expect(admin('pair').code).toBe(1);
  expect(admin('revoke', '1abc').code).toBe(1);
  expect(admin('revoke', '7')).toMatchObject({ code: 1, err: 'No such device.\n' });
});
