import { readFileSync } from 'node:fs';
import { databasePath } from './config.ts';
import { open } from './db.ts';
import { Parents } from './parents.ts';
import { Store } from './store.ts';

const usage = `Usage: bun run admin COMMAND
  password                  set the parent password for the reports, and end every login
  pair NAME                 make a code that pairs one device, valid for ten minutes
  devices                   list devices
  revoke DEVICE             stop accepting a device, keeping what it sent
  children                  list children
  merge FROM INTO           move everything of one child to another, after a restored backup
  delete-child CHILD --yes  delete a child and everything recorded about them`;

function fail(message: string): never {
  console.error(message);
  process.exit(1);
}

function id(value: string | undefined): number {
  if (!value || !/^\d+$/.test(value)) fail(usage);
  return Number(value);
}

/** Names can come from a device, so they must not reach the terminal as commands. */
const shown = (name: string | null, missing: string) => name?.replace(/[\p{Cc}\p{Cf}]/gu, '\uFFFD') ?? missing;
const when = (time: number | null) => (time === null ? 'never' : new Date(time).toLocaleString('sv'));

const [command, ...args] = process.argv.slice(2);

/** Reads a line without showing it when a person types it. */
function secret(question: string): string {
  if (!process.stdin.isTTY) return readFileSync(0, 'utf8').split('\n')[0]!;
  Bun.spawnSync(['stty', '-echo'], { stdin: 'inherit' });
  try {
    return prompt(question) ?? '';
  } finally {
    Bun.spawnSync(['stty', 'echo'], { stdin: 'inherit' });
    console.log();
  }
}

const commands: Record<string, (store: Store) => void | Promise<void>> = {
  password: async store => {
    const password = secret('New parent password, at least 12 characters:');
    if (password.length < 12 || password.length > 200) fail('Use 12 to 200 characters.');
    if (process.stdin.isTTY && secret('Again:') !== password) fail('The two are different.');
    await new Parents(store.db).setPassword(password);
    console.log('Set. Every parent has to log in again.');
  },
  pair: store => {
    const name = args.join(' ').trim();
    if (!name) fail(usage);
    console.log(`Code for ${name}: ${store.createCode(name)}\nEnter it in Kids Zone within ten minutes.`);
  },
  devices: store => {
    for (const device of store.devices()) {
      const state = device.revoked_at === null ? '' : ` • revoked ${when(device.revoked_at)}`;
      console.log(`${device.id}  ${shown(device.name, '')} • last sync ${when(device.seen_at)}${state}`);
    }
  },
  revoke: store => {
    if (!store.revoke(id(args[0]))) fail('No such device.');
    console.log('Revoked. What it sent is kept.');
  },
  children: store => {
    for (const child of store.children()) {
      console.log(
        `${child.id}  ${shown(child.name, 'Unnamed')} • ${child.profiles} profile${child.profiles === 1 ? '' : 's'}`,
      );
    }
  },
  merge: store => {
    if (!store.merge(id(args[0]), id(args[1]))) fail('Choose two different children from the list.');
    console.log('Merged.');
  },
  'delete-child': store => {
    const child = store.children().find(row => row.id === id(args[0]));
    if (!child) fail('No such child.');
    if (args[1] !== '--yes') {
      fail(
        `This deletes everything recorded about ${shown(child.name, 'this child')}. Delete the profile on the device or ` +
          'revoke the device first, or it will send the profile again. Add --yes to continue.',
      );
    }
    store.deleteChild(child.id);
    console.log('Deleted. Backups keep a copy until they expire.');
  },
};

const run = command && Object.hasOwn(commands, command) ? commands[command] : undefined;
if (!run) fail(usage);
const store = new Store(open(databasePath));
await run(store);
store.db.close();
