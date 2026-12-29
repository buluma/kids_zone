import type { BunRequest } from 'bun';
import { Invalid } from './batch.ts';
import { logged, problem, type Options } from './http.ts';
import { loginPage, reportPage, style } from './page.ts';
import type { Parents } from './parents.ts';
import { childDays, childEvents, deviceReports, localDate, report, shiftDate, type EventQuery } from './reports.ts';
import type { Store } from './store.ts';

const COOKIE = '__Host-kidszone';
const SESSION_SECONDS = 30 * 24 * 3600;
const MOST_DAYS = 366;

const HEADERS = {
  'cache-control': 'no-store',
  'content-security-policy':
    "default-src 'none'; style-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
  'referrer-policy': 'no-referrer',
  'x-content-type-options': 'nosniff',
};

const page = (text: string, status = 200) =>
  new Response(text, { status, headers: { ...HEADERS, 'content-type': 'text/html; charset=utf-8' } });
const json = (value: unknown) => Response.json(value, { headers: HEADERS });
const redirect = (location: string) => new Response(null, { status: 303, headers: { ...HEADERS, location } });

function date(query: URLSearchParams, name: string): string | undefined {
  const value = query.get(name);
  if (!value) return undefined;
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || Number.isNaN(Date.parse(value)) || shiftDate(value, 0) !== value) {
    throw new Invalid(`${name} must be a date`);
  }
  return value;
}

function events(query: URLSearchParams): EventQuery {
  const before = query.get('before') || undefined;
  if (before && !/^\d{1,15}:\d{1,15}$/.test(before)) throw new Invalid('before must come from an earlier answer');
  return { day: date(query, 'day'), type: query.get('type') || undefined, before };
}

function whole(value: string, name: string): number {
  if (!/^\d{1,9}$/.test(value)) throw new Invalid(`${name} must be a whole number`);
  return Number(value);
}

/** The reports for parents. It has its own port, and a device token opens nothing here. */
export function site(store: Store, parents: Parents, { port, hostname = '127.0.0.1', log = console.log }: Options) {
  const route = logged(log);
  const session = (request: Pick<BunRequest, 'cookies'>) => request.cookies.get(COOKIE);
  // The cookie is not sent from other websites either. This also covers logging in.
  const foreign = (request: Request) => !['same-origin', 'none', null].includes(request.headers.get('sec-fetch-site'));

  function data<Path extends string>(
    path: Path,
    answer: (request: BunRequest<Path>, query: URLSearchParams) => unknown,
  ) {
    return {
      GET: route(path, (request: BunRequest<Path>) => {
        if (!parents.check(session(request))) return problem(401, 'Log in first.');
        const value = answer(request, new URL(request.url).searchParams);
        return value === undefined ? problem(404, 'Not found') : json(value);
      }),
    };
  }

  function child(id: string): number | undefined {
    return /^\d{1,9}$/.test(id) ? store.children().find(row => row.id === Number(id))?.id : undefined;
  }

  return Bun.serve({
    port,
    hostname,
    development: false,
    maxRequestBodySize: 16 * 1024,
    routes: {
      '/health': {
        GET: () => (store.healthy() ? Response.json({ ok: true }) : Response.json({ ok: false }, { status: 503 })),
      },
      '/style.css': { GET: () => new Response(style, { headers: { 'content-type': 'text/css; charset=utf-8' } }) },
      '/login': {
        GET: route('/login', () => page(loginPage())),
        POST: route('/login', async (request: BunRequest) => {
          if (foreign(request)) return problem(403, 'Log in on this website.');
          const password = new URLSearchParams(await request.text()).get('password') ?? '';
          const token = await parents.login(password);
          if (token === 'busy') return page(loginPage('Too many attempts. Wait a moment.'), 429);
          if (token === null) return page(loginPage('Wrong password.'), 401);
          request.cookies.set(COOKIE, token, {
            httpOnly: true,
            secure: true,
            sameSite: 'strict',
            path: '/',
            maxAge: SESSION_SECONDS,
          });
          return redirect('/');
        }),
      },
      '/logout': {
        POST: route('/logout', (request: BunRequest) => {
          if (foreign(request)) return problem(403, 'Log out on this website.');
          parents.logout(session(request));
          return redirect('/login');
        }),
      },
      '/': {
        GET: route('/', (request: BunRequest) => {
          if (!parents.check(session(request))) return redirect('/login');
          const query = new URL(request.url).searchParams;
          const id = query.get('child');
          const chosen = events(query);
          const range = query.get('range') ?? '30';
          if (!['1', '7', '14', '30'].includes(range)) throw new Invalid('Choose 24 hours or 7, 14 or 30 days');
          const result = report(store, { ...chosen, range: Number(range), child: id ? whole(id, 'child') : undefined });
          return page(reportPage(result, chosen), id && !result.chosen ? 404 : 200);
        }),
      },
      '/v1/devices': data('/v1/devices', () => deviceReports(store)),
      '/v1/children': data('/v1/children', () => store.children()),
      '/v1/children/:id/days': data('/v1/children/:id/days', (request, query) => {
        const id = child(request.params.id);
        if (id === undefined) return undefined;
        const to = date(query, 'to') ?? localDate(store.time());
        const from = date(query, 'from') ?? shiftDate(to, -29);
        if (from > to) throw new Invalid('from must not be after to');
        if (shiftDate(from, MOST_DAYS) <= to) throw new Invalid(`Ask for at most ${MOST_DAYS} days`);
        return childDays(store, id, from, to);
      }),
      '/v1/children/:id/events': data('/v1/children/:id/events', (request, query) => {
        const id = child(request.params.id);
        if (id === undefined) return undefined;
        const limit = whole(query.get('limit') || '100', 'limit');
        if (limit < 1 || limit > 500) throw new Invalid('limit must be from 1 to 500');
        return childEvents(store, id, { ...events(query), limit });
      }),
    },
    fetch: () => problem(404, 'Not found'),
  });
}
