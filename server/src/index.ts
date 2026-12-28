import { databasePath } from './config.ts';
import { open } from './db.ts';
import { Parents } from './parents.ts';
import { serve } from './server.ts';
import { site } from './site.ts';
import { Store } from './store.ts';

function port(name: string, fallback: number): number {
  const value = Number(process.env[name] || fallback);
  if (!Number.isInteger(value) || value < 0 || value > 65535) throw new Error(`${name} must be a port number.`);
  return value;
}

const store = new Store(open(databasePath));
const hostname = process.env.HOST;
// Two ports, so a proxy that serves the devices' one can never show a report.
const devices = serve(store, { port: port('PORT', 8790), hostname });
const reports = site(store, new Parents(store.db), { port: port('REPORTS_PORT', 8791), hostname });
console.log(`Devices ${devices.url}\nReports ${reports.url}`);

store.prune();
const pruning = setInterval(() => store.prune(), 24 * 3_600_000);

for (const signal of ['SIGINT', 'SIGTERM'] as const) {
  process.once(signal, async () => {
    clearInterval(pruning);
    await Promise.all([devices.stop(), reports.stop()]);
    store.db.close();
  });
}
