import { Invalid } from './batch.ts';

export interface Options {
  port: number;
  hostname?: string;
  log?: (line: string) => void;
}

export const problem = (status: number, error: string) => Response.json({ error }, { status });

/** Leaves out the message, because it can quote what a device sent. */
function trace(error: unknown): string {
  if (!(error instanceof Error)) return 'Unknown error';
  const frames = (error.stack ?? '').split('\n').filter(line => /^\s+at /.test(line));
  return [error.name, ...frames].join('\n');
}

/** Answers errors and logs each request by its route, never by its address, body or answer. */
export function logged(log: (line: string) => void) {
  return <R extends Request>(path: string, handle: (request: R) => Response | Promise<Response>) =>
    async (request: R) => {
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
