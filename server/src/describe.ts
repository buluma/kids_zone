import type { Json } from './batch.ts';

/** The same words as the app uses. */
export function duration(ms: number): string {
  if (ms < 60_000) return 'under 1 min';
  if (ms < 3_600_000) return `${Math.floor(ms / 60_000)} min`;
  return `${Math.floor(ms / 3_600_000)} h ${Math.floor(ms / 60_000) % 60} min`;
}

export interface Names {
  app: (pkg: string) => string;
  child: (profile: string) => string;
}

const text = (value: unknown) => (typeof value === 'string' ? value : '');
const number = (value: unknown) => (typeof value === 'number' && Number.isFinite(value) ? value : 0);
const object = (value: unknown) =>
  typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as Json) : {};

const REASONS: Record<string, string> = {
  BLOCKED: 'Paused by a parent',
  UNAPPROVED: 'Needs review',
  USAGE_UNKNOWN: 'App time not measured',
  SESSION: 'Time was up',
  APP_BUDGET: 'Daily limit reached',
  CATEGORY_BUDGET: 'Daily limit reached',
  DEVICE_BUDGET: 'Daily limit reached',
};
const ENDINGS: Record<string, string> = { PARENT: 'By a parent', TIME: 'Time was up', REBOOT: 'The device restarted' };
const CREDENTIALS: Record<string, string> = { parent: 'Wrong parent PIN', recovery: 'Wrong recovery code' };
const look = (map: Record<string, string>, key: string) => (Object.hasOwn(map, key) ? map[key]! : undefined);

function because(data: Json): string {
  if (data.reason === 'WINDOW') return text(data.window) || 'Closed at this time';
  return look(REASONS, text(data.reason)) ?? text(data.reason);
}

export function describeExtra(value: unknown, names: Names): string {
  const extra = object(value);
  const parts: [string, unknown][] = [
    ...(extra.device === undefined ? [] : [['All screen time', extra.device] as [string, unknown]]),
    ...Object.entries(object(extra.categories)).map(([name, ms]): [string, unknown] => [`${name} apps`, ms]),
    ...Object.entries(object(extra.apps)).map(([pkg, ms]): [string, unknown] => [names.app(pkg), ms]),
  ];
  return parts.map(([name, ms]) => `${name} ${duration(number(ms))}`).join(', ');
}

/** Tells a parent what happened. An event from a newer app shows its type. */
export function describe(type: string, data: Json, names: Names): string {
  switch (type) {
    case 'session.started':
      return `Session started • ${number(data.minutes)} min`;
    case 'session.switched':
      return `Session moved from ${names.child(text(data.from))} to ${names.child(text(data.to))}`;
    case 'session.ended':
      return `Session ended • ${look(ENDINGS, text(data.how)) ?? text(data.how)}`;
    case 'app.used':
      return `${names.app(text(data.pkg))} • ${duration(number(data.time))}${data.approved === false ? ' • not approved' : ''}`;
    case 'app.refused':
      return `Tried to open ${names.app(text(data.pkg))} • ${because(data)}`;
    case 'app.closed': {
      const apps = Array.isArray(data.apps) ? data.apps.map(pkg => names.app(text(pkg))) : [];
      return `Closed ${apps.join(', ')} • ${because(data)}`;
    }
    case 'extra.given':
      return `Extra time given • ${describeExtra(data.extra, names)}`;
    case 'extra.removed':
      return "Today's extra time removed";
    case 'pin.failed':
      return (
        (look(CREDENTIALS, text(data.credential)) ?? 'Wrong child PIN') +
        (data.locked === true ? ' • Locked for two minutes' : '')
      );
    case 'emergency.opened':
      return 'Emergency dialer opened';
    case 'access.changed':
      return [
        `Usage access ${data.usage === true ? 'on' : 'off'}`,
        `Alerts ${data.alerts === true ? 'on' : 'off'}`,
        data.managed === true ? 'Managed' : 'Supervised',
      ].join(' • ');
    case 'lock.restored':
      return 'Kids Zone locked the device again';
    case 'clock.held':
      return `Clock changed by ${duration(Math.abs(number(data.shift)))} • Day held`;
    case 'clock.settled':
      return data.automatic === true ? 'Automatic time is on again' : 'Date confirmed by a parent';
    case 'device.booted':
      return 'Device started';
    case 'app.exited':
      return `Kids Zone stopped • ${text(data.reason)}`;
    case 'events.dropped':
      return `${number(data.count)} events were deleted before the server got them`;
    case 'error':
      return `Something went wrong • ${text(data.trace).split('\n')[0]!.split('.').at(-1)}`;
    default:
      return type;
  }
}
