import { Invalid, parseBatch } from './batch.ts';
import { logged, problem, type Options } from './http.ts';
import type { Store } from './store.ts';

const MOST_BYTES = 1024 * 1024;

async function body(request: Request): Promise<unknown> {
  try {
    return await request.json();
  } catch {
    throw new Invalid('body must be JSON');
  }
}

/** The routes a child's device can use. None of them returns anything a device sent. */
export function serve(store: Store, { port, hostname = '127.0.0.1', log = console.log }: Options) {
  const route = logged(log);
  return Bun.serve({
    port,
    hostname,
    development: false,
    maxRequestBodySize: MOST_BYTES,
    routes: {
      '/health': {
        GET: () => (store.healthy() ? Response.json({ ok: true }) : Response.json({ ok: false }, { status: 503 })),
      },
      '/v1/pair': {
        POST: route('/v1/pair', async request => {
          const input = await body(request);
          const code = (input as { code?: unknown } | null)?.code;
          if (typeof code !== 'string') throw new Invalid('code must be text');
          // No limit on wrong codes. They cannot be guessed in ten minutes, and a limit would let anyone block pairing.
          const paired = store.pair(code);
          return paired ? Response.json(paired) : problem(401, 'This code is wrong or no longer valid.');
        }),
      },
      '/v1/sync': {
        POST: route('/v1/sync', async request => {
          const token = request.headers.get('authorization')?.match(/^Bearer (\S+)$/)?.[1];
          const device = token ? store.authenticate(token) : null;
          if (device === null) return problem(401, 'Pair this device again.');
          const batch = parseBatch(await body(request));
          if (!store.sync(device, batch)) return problem(401, 'Pair this device again.');
          return Response.json({ stored: batch.events.length });
        }),
      },
    },
    fetch: () => problem(404, 'Not found'),
  });
}
