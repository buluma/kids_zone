import { databasePath } from './config.ts';
import { open } from './db.ts';
import { serve } from './server.ts';
import { Store } from './store.ts';

const port = Number(process.env.PORT || 8790);
if (!Number.isInteger(port) || port < 0 || port > 65535) throw new Error('PORT must be a port number.');

const store = new Store(open(databasePath));
const server = serve(store, { port, hostname: process.env.HOST });
console.log(`Listening on ${server.url}`);

store.prune();
const pruning = setInterval(() => store.prune(), 24 * 3_600_000);

for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.once(signal, async () => {
    clearInterval(pruning);
    await server.stop();
    store.db.close();
  });
}
