import { Invalid, parseBatch } from './batch.ts';
import type { Store } from './store.ts';

const MOST_BYTES = 1024 * 1024;
const WRONG_CODES = 10;
const WRONG_CODE_WAIT = 10 * 60_000;

interface Options {
  port: number;
  hostname?: string;
  log?: (line: string) => void;
}

const problem = (status: number, error: string) => Response.json({ error }, { status });

async function body(request: Request): Promise<unknown> {
  try {
    return await request.json();
  } catch {
    throw new Invalid('body must be JSON');
  }
}

/** Leaves out the message, because it can quote what a device sent. */
function trace(error: unknown): string {
  if (!(error instanceof Error)) return 'Unknown error';
  const frames = (error.stack ?? '').split('\n').filter(line => /^\s+at /.test(line));
  return [error.name, ...frames].join('\n');
}

/** The routes a child's device can use. None of them returns anything a device sent. */
export function serve(store: Store, { port, hostname = '127.0.0.1', log = console.log }: Options) {
  // Shared by every address, because the server only sees the proxy's.
  let wrongCodes: number[] = [];

  function route(path: string, handle: (request: Request) => Response | Promise<Response>) {
    return async (request: Request) => {
      const start = performance.now();
      let response: Response;
      try {
        response = await handle(request);
      } catch (error) {
        if (error instanceof Invalid) response = problem(400, error.message);
        else {
          log(trace(error));
          response = problem(500, 'Something went wrong');
        }
      }
      log(`${request.method} ${path} ${response.status} ${Math.round(performance.now() - start)}ms`);
      return response;
    };
  }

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
          const now = store.time();
          wrongCodes = wrongCodes.filter(time => time > now - WRONG_CODE_WAIT);
          if (wrongCodes.length >= WRONG_CODES) return problem(429, 'Too many wrong codes. Wait ten minutes.');
          const paired = store.pair(code);
          if (paired) return Response.json(paired);
          wrongCodes.push(now);
          return problem(401, 'This code is wrong or no longer valid.');
        }),
      },
      '/v1/sync': {
        POST: route('/v1/sync', async request => {
          const token = request.headers.get('authorization')?.match(/^Bearer (\S+)$/)?.[1];
          const device = token ? store.authenticate(token) : null;
          if (device === null) return problem(401, 'Pair this device again.');
          const batch = parseBatch(await body(request));
          store.sync(device, batch);
          return Response.json({ stored: batch.events.length });
        }),
      },
    },
    fetch: () => problem(404, 'Not found'),
  });
}
