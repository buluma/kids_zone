import { duration } from './describe.ts';
import { html, type Markup } from './html.ts';
import { type Day, type EventQuery, localDate, type report } from './reports.ts';

type Report = ReturnType<typeof report>;
type Chosen = NonNullable<Report['chosen']>;

const HOUR = 3_600_000;
const MINUTE = 60_000;

const longDate = (date: string) =>
  new Date(`${date}T00:00:00Z`).toLocaleDateString('en-GB', {
    timeZone: 'UTC',
    weekday: 'long',
    day: 'numeric',
    month: 'long',
  });
const shortDate = (date: string) =>
  new Date(`${date}T00:00:00Z`).toLocaleDateString('en-GB', { timeZone: 'UTC', day: 'numeric', month: 'short' });
const moment = (time: number) =>
  new Date(time).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });

/** The time the device showed. */
function clock(time: number, zone: string | null): string {
  const format = { hour: '2-digit', minute: '2-digit' } as const;
  try {
    return new Date(time).toLocaleTimeString('en-GB', { ...format, timeZone: zone ?? undefined });
  } catch {
    return new Date(time).toLocaleTimeString('en-GB', format);
  }
}

function link(query: EventQuery & { child?: number; range?: number }): string {
  const entries = Object.entries(query).filter(([, value]) => value !== undefined && value !== '');
  return `/?${new URLSearchParams(entries.map(([key, value]) => [key, String(value)]))}`;
}

const used = (day: Day) => {
  if (day.used > 0) return duration(day.used);
  if (day.untracked > 0) return 'No measured use';
  if (day.state === 'partial') return 'Incomplete data';
  if (day.state === 'missing') return 'Not received yet';
  if (day.state === 'before') return 'No record';
  return day.state === 'today' ? 'No use yet' : 'No use';
};

/** What a reader has to know before comparing this day with another. */
function notes(day: Day): string[] {
  return [
    day.state === 'partial' && 'Not everything received',
    day.state === 'missing' && day.used > 0 && 'Not received yet',
    day.untracked >= MINUTE && `${duration(day.untracked)} not measured`,
    day.held && 'Clock changed',
  ].filter(note => note !== false);
}

function layout(title: string, body: Markup): string {
  return html`<!doctype html>
    <html lang="en">
      <head>
        <meta charset="utf-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1" />
        <meta name="color-scheme" content="light dark" />
        <title>${title}</title>
        <link rel="stylesheet" href="/style.css" />
      </head>
      <body>
        ${body}
      </body>
    </html>`.text;
}

export function loginPage(message = ''): string {
  return layout(
    'Kids Zone',
    html`<main class="login">
      <h1>Kids Zone</h1>
      <form method="post" action="/login">
        <label for="password">Parent password</label>
        <input id="password" name="password" type="password" autocomplete="current-password" required autofocus />
        <button>Log in</button>
        ${message && html`<p role="alert">${message}</p>`}
      </form>
    </main>`,
  );
}

export function reportPage(data: Report, query: EventQuery): string {
  const { children, chosen, devices } = data;
  return layout(
    'Kids Zone reports',
    html`<header>
        <h1>Kids Zone</h1>
        <form method="post" action="/logout"><button class="plain">Log out</button></form>
      </header>
      <main>
        ${devices
          .filter(device => device.problems.length > 0)
          .map(device => html`<p class="problem"><b>${device.name}</b> ${device.problems.join(' • ')}</p>`)}
        <h2>Today</h2>
        ${
          children.length === 0 &&
          html`<p>
            ${
              devices.length === 0
                ? 'No devices yet. Make a code with “bun run admin pair NAME” and enter it in Kids Zone.'
                : 'No children yet. They appear after a device has sent something.'
            }
          </p>`
        }
        <nav class="children">${children.map(child => card(child, child.id === chosen?.id, chosen?.days.length))}</nav>
        ${chosen && details(chosen, query)}
        <h2>Devices</h2>
        ${table(
          ['Device', 'Last received', 'State'],
          devices.map(device => [
            device.name,
            device.seen === null
              ? 'Never'
              : html`${freshness(data.now - device.seen)}<br /><small>${moment(device.seen)}</small>`,
            device.revoked ? 'Revoked' : device.problems.join(' • ') || 'Fine',
          ]),
        )}
      </main>`,
  );
}

function card({ id, name, today }: Report['children'][number], current: boolean, range?: number): Markup {
  return html`<a class="card" href="${link({ child: id, range })}" ${current && html`aria-current="true"`}>
    <span>${name}</span>
    <strong>${used(today)}</strong>
    ${today.apps.slice(0, 3).map(app => html`<small>${app.label} • ${duration(app.ms)}</small>`)}
    ${today.extra.map(extra => html`<small>Extra time • ${extra}</small>`)}
    ${notes(today).map(note => html`<small class="note">${note}</small>`)}
  </a>`;
}

function freshness(age: number) {
  if (age < MINUTE) return 'Synced just now';
  if (age < HOUR) return `Synced ${Math.floor(age / MINUTE)} min ago`;
  if (age < 24 * HOUR) return `Synced ${Math.floor(age / HOUR)} h ago`;
  return `Synced ${Math.floor(age / (24 * HOUR))} d ago`;
}

function week(days: Day[]) {
  const total = days.reduce((sum, day) => sum + day.used, 0);
  const incomplete = days.some(d => d.held || d.untracked > 0 || !['complete', 'today'].includes(d.state));
  if (!total && incomplete) return 'Incomplete data';
  return (total ? duration(total) : 'No use') + (incomplete ? ' • partial' : '');
}

const span = (days: number) => (days === 1 ? '24 hours' : `${days} days`);

function details(child: Chosen, query: EventQuery): Markup {
  const most = child.apps[0]?.ms ?? 1;
  return html`<h2>${child.name}, last ${span(child.days.length)}</h2>
    <nav class="ranges" aria-label="Usage range">
      ${[1, 7, 14, 30].map(range => html`<a href="${link({ child: child.id, range, type: query.type })}" ${range === child.days.length && html`aria-current="true"`}>${span(range)}</a>`)}
    </nav>
    <div class="summary">
      <div>
        Today<strong>${used(child.today)}</strong>${child.allowance !== null && html`<small>Daily allowance • ${child.allowance === 0 ? '0 min' : duration(child.allowance)}</small>`}
      </div>
      <div>
        Yesterday<strong>${used(child.recent.at(-2)!)}</strong>${notes(child.recent.at(-2)!).map(note => html`<small>${note}</small>`)}
      </div>
      <div>Last 7 days<strong>${week(child.recent.slice(-7))}</strong></div>
      <div>Previous 7 days<strong>${week(child.recent.slice(-14, -7))}</strong></div>
    </div>
    ${child.hours ? hourChart(child, child.hours) : dayChart(child, query.day)}
    <details>
      <summary>Show as a table</summary>
      ${
        child.hours
          ? table(['From', 'Used'], child.hours.bars.map(bar => [moment(bar.from), usedHour(bar.used)]).reverse())
          : table(
              ['Day', 'Used', 'Notes'],
              child.days
                .filter(day => day.state !== 'before')
                .map(day => [
                  html`<a href="${link({ child: child.id, range: child.days.length, day: day.date })}#events"
                    >${shortDate(day.date)}</a
                  >`,
                  used(day),
                  [...notes(day), ...day.extra.map(extra => `Extra time: ${extra}`)].join(' • '),
                ])
                .reverse(),
            )
      }
    </details>
    <h2>Most used apps</h2>
    ${
      child.apps.length === 0
        ? html`<p>No approved app use recorded in the last ${span(child.days.length)}.</p>`
        : html`<table class="apps">
            ${child.apps.slice(0, 10).map(
              app =>
                html`<tr>
                  <th scope="row">${app.label}</th>
                  <td>
                    <svg height="12" width="100%" aria-hidden="true">
                      <rect class="used" width="${((app.ms / most) * 100).toFixed(1)}%" height="12" rx="4" />
                    </svg>
                  </td>
                  <td>${duration(app.ms)}</td>
                </tr>`,
            )}
          </table>`
    }
    <h2 id="events">${query.day ? longDate(query.day) : `Events, last ${span(child.days.length)}`}</h2>
    ${timeline(child, query)}`;
}

const STEPS = [5, 10, 15, 30, 60, 120, 180, 240, 360].map(minutes => minutes * MINUTE);
const TOP = 24;
const HEIGHT = 140;

interface Bar {
  href: string;
  text: string;
  used: number;
  untracked: number;
  mark: string;
  selected: boolean;
  /** What stands under the bar, if anything. */
  label: string | null;
}

const mark = (day: Day) => (day.state === 'partial' || day.state === 'missing' ? '?' : '') + (day.held ? '!' : '');

/** One bar a day. Time that was not measured is stacked on top, so a gap never looks like less use. */
function dayChart(child: Chosen, selected: string | undefined): Markup {
  const { days } = child;
  const bars = days.map((day, index) => {
    const left = days.length - 1 - index;
    const labelled = left % (days.length === 7 ? 3 : 7) === 0 || (days.length === 14 && index === 0);
    return {
      href: `${link({ child: child.id, range: days.length, day: day.date })}#events`,
      text: [longDate(day.date), used(day), ...notes(day)].join(' • '),
      used: day.used,
      untracked: day.untracked,
      mark: mark(day),
      selected: day.date === selected,
      label: labelled ? (left === 0 ? 'Today' : shortDate(day.date)) : null,
    };
  });
  return chart(bars, `Screen time of ${child.name} for each of the last ${days.length} days`, [
    days.some(day => mark(day).includes('?')) && html`<span><b>?</b> Not everything received</span>`,
    days.some(day => day.held) && html`<span><b>!</b> Clock changed, so the day may be longer or shorter</span>`,
  ]);
}

const usedHour = (ms: number) => (ms > 0 ? duration(ms) : 'No recorded use');

/** One bar an hour. Whatever cannot be placed in an hour is named below, so an empty hour is not taken for no use. */
function hourChart(child: Chosen, { bars, untimed }: NonNullable<Chosen['hours']>): Markup {
  const missing = [
    ...untimed.map(
      ({ date, ms }) => `${longDate(date)}: ${duration(ms)} has no recorded time of day and is not shown.`,
    ),
    ...child.recent.slice(-2).flatMap(day => notes(day).map(note => `${longDate(day.date)}: ${note}.`)),
  ];
  return html`${chart(
    bars.map((bar, index) => ({
      href: `${link({ child: child.id, range: 1, day: localDate(bar.from) })}#events`,
      text: `${clock(bar.from, null)}–${clock(bar.from + HOUR, null)} • ${usedHour(bar.used)}`,
      used: bar.used,
      untracked: 0,
      mark: '',
      selected: false,
      label: index === bars.length - 1 ? 'Now' : index % 6 === 0 ? clock(bar.from, null) : null,
    })),
    `Screen time of ${child.name} for each of the last 24 hours`,
  )}
  ${missing.map(text => html`<p class="problem">${text}</p>`)}`;
}

function chart(bars: Bar[], title: string, warnings: (Markup | false)[] = []): Markup {
  const most = Math.max(...bars.map(bar => bar.used + bar.untracked), 20 * MINUTE);
  const step = STEPS.find(size => most / size <= 4) ?? Math.ceil(most / 4 / HOUR) * HOUR;
  const top = Math.ceil(most / step) * step;
  const y = (ms: number) => (ms / top) * HEIGHT;
  const ticks = Array.from({ length: top / step + 1 }, (_, i) => i * step);
  const slot = 100 / bars.length;
  const legend = [
    html`<span
      ><svg width="12" height="12"><rect class="used" width="12" height="12" rx="3" /></svg> Used</span
    >`,
    bars.some(bar => bar.untracked >= MINUTE) &&
      html`<span
        ><svg width="12" height="12"><rect fill="url(#hatch)" width="12" height="12" rx="3" /></svg> Not measured</span
      >`,
    ...warnings,
  ];
  return html`<figure>
    <div class="chart">
      <svg class="axis" width="44" height="200" aria-hidden="true">
        ${ticks.map(
          tick =>
            html`<text x="38" y="${TOP + HEIGHT - y(tick) + 4}" text-anchor="end">
              ${tick === 0 ? '0' : tick % HOUR === 0 ? `${tick / HOUR} h` : tick > HOUR ? `${tick / HOUR} h` : `${tick / MINUTE} m`}
            </text>`,
        )}
      </svg>
      <svg width="100%" height="200" role="group" aria-label="${title}">
        <defs>
          <pattern id="hatch" width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
            <rect class="gap" width="6" height="6" />
            <rect class="line" width="2" height="6" />
          </pattern>
        </defs>
        ${ticks.map(tick => {
          const at = TOP + HEIGHT - y(tick);
          return html`<line class="grid" x1="0" x2="100%" y1="${at}" y2="${at}" />`;
        })}
        ${bars.map((bar, index) => {
          const x = `${(index * slot).toFixed(3)}%`;
          const middle = `${((index + 0.5) * slot).toFixed(3)}%`;
          const height = y(bar.used);
          const gap = bar.untracked >= MINUTE ? y(bar.untracked) : 0;
          return html`<a href="${bar.href}" aria-label="${bar.text}" ${bar.selected && html`aria-current="date"`}>
            <rect class="hit" x="${x}" y="${TOP}" width="${slot.toFixed(3)}%" height="${HEIGHT + 20}" />
            <svg x="${x}" y="${TOP}" width="${slot.toFixed(3)}%" height="${HEIGHT}">
              ${
                height > 0 &&
                html`<rect
                  class="used"
                  x="15%"
                  width="70%"
                  y="${HEIGHT - height}"
                  height="${gap > 0 ? height : height + 4}"
                  rx="${gap > 0 ? 0 : 4}"
                />`
              }
              ${
                gap > 0 &&
                html`<rect
                  fill="url(#hatch)"
                  x="15%"
                  width="70%"
                  y="${HEIGHT - height - gap}"
                  height="${Math.max(gap - 2, 1)}"
                />`
              }
            </svg>
            <text class="mark" x="${middle}" y="${TOP + HEIGHT + 14}" text-anchor="middle">${bar.mark}</text>
            <text class="tip" x="100%" y="14" text-anchor="end">${bar.text}</text>
          </a>`;
        })}
        ${bars.map(({ label }, index) => {
          if (label === null) return null;
          const last = index === bars.length - 1;
          // The outer labels would be cut off if they were centered.
          const anchor = last ? 'end' : index < 2 ? 'start' : 'middle';
          const at = last ? '100%' : index < 2 ? '0' : `${((index + 0.5) * slot).toFixed(3)}%`;
          return html`<text x="${at}" y="${TOP + HEIGHT + 32}" text-anchor="${anchor}"> ${label} </text>`;
        })}
      </svg>
    </div>
    <figcaption>${legend}</figcaption>
  </figure>`;
}

const TYPES: Record<string, string> = {
  'app.used': 'Apps used',
  'app.refused': 'Apps refused',
  'app.closed': 'Apps closed',
  'session.started': 'Sessions started',
  'session.ended': 'Sessions ended',
  'extra.given': 'Extra time',
  'pin.failed': 'Wrong PINs',
  'clock.held': 'Clock changes',
  'emergency.opened': 'Emergency dialer',
};

function timeline(child: Chosen, { day, type }: EventQuery): Markup {
  return html`<form class="filter" method="get" action="/#events">
      <input type="hidden" name="range" value="${child.days.length}" />
      <input type="hidden" name="child" value="${child.id}" />
      ${day && html`<input type="hidden" name="day" value="${day}" />`}
      <label for="type">Show</label>
      <select id="type" name="type">
        <option value="">Everything</option>
        ${Object.entries(TYPES).map(
          ([value, label]) => html`<option value="${value}" ${value === type && html`selected`}>${label}</option>`,
        )}
      </select>
      <button>Apply</button>
      ${day && html`<a href="${link({ child: child.id, range: child.days.length, type })}#events">All days</a>`}
    </form>
    ${
      child.events.length === 0
        ? html`<p>Nothing recorded.</p>`
        : html`<ol class="events">
            ${child.events.map(
              (event, index) =>
                html`${!day && event.day !== child.events[index - 1]?.day && html`<li class="date">${longDate(event.day)}</li>`}
                  <li><time>${clock(event.wall, event.zone)}</time> <span>${event.text}</span></li>`,
            )}
          </ol>`
    }
    ${child.next && html`<p><a href="${link({ child: child.id, range: child.days.length, day, type, before: child.next })}#events">Older</a></p>`}`;
}

function table(head: string[], rows: (string | Markup)[][]): Markup {
  return html`<div class="scroll">
    <table>
      <thead>
        <tr>
          ${head.map(name => html`<th scope="col">${name}</th>`)}
        </tr>
      </thead>
      <tbody>
        ${rows.map(
          row =>
            html`<tr>
              ${row.map(cell => html`<td>${cell}</td>`)}
            </tr>`,
        )}
      </tbody>
    </table>
  </div>`;
}

export const style = `
:root { --page: #f3f6ef; --surface: #ffffff; --ink: #172e31; --soft: #566668; --line: #dde3dc; --used: #00836b; --gap: #dcebe6; --warn: #ffe9bd; }
@media (prefers-color-scheme: dark) {
  :root { --page: #101716; --surface: #18211f; --ink: #edf2ef; --soft: #a3b0ac; --line: #2c3835; --used: #1fab8c; --gap: #24403a; --warn: #4a3a15; }
}
* { box-sizing: border-box; }
body { margin: 0; background: var(--page); color: var(--ink); font: 16px/1.5 system-ui, sans-serif; }
header, main { max-width: 960px; margin: 0 auto; padding: 16px; }
header { display: flex; justify-content: space-between; align-items: center; padding-bottom: 0; }
h1 { font-size: 20px; margin: 0; }
h2 { font-size: 18px; margin: 32px 0 12px; }
a { color: inherit; }
button, select, input { font: inherit; color: inherit; min-height: 44px; padding: 8px 14px; border: 1px solid var(--line); border-radius: 12px; background: var(--surface); }
button { cursor: pointer; }
button.plain { border: 0; background: none; text-decoration: underline; }
:focus-visible { outline: 3px solid var(--used); outline-offset: 2px; }
.login { max-width: 360px; padding-top: 15vh; }
.login form { display: grid; gap: 12px; margin-top: 20px; }
.problem { background: var(--warn); padding: 10px 14px; border-radius: 12px; margin: 8px 0; }
.ranges { display:flex; gap:8px; flex-wrap:wrap; }
.ranges a { padding:10px 16px; border-radius:22px; text-decoration:none; }
.ranges a[aria-current] { background:var(--ink); color:var(--surface); }
.summary { display:grid; grid-template-columns: repeat(auto-fit,minmax(145px,1fr)); gap:10px; margin:16px 0; }
.summary div { background:var(--gap); border-radius:16px; padding:14px; }
.summary strong, .summary small { display:block; }
.summary strong { font-size:20px; }
.children { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 12px; }
.card { display: grid; align-content: start; background: var(--surface); padding: 16px; border-radius: 18px; border: 2px solid transparent; text-decoration: none; overflow-wrap: anywhere; }
.card[aria-current] { border-color: var(--used); }
.card strong { font-size: 28px; line-height: 1.3; }
small { color: var(--soft); font-size: 14px; }
.note { color: var(--ink); font-weight: 600; }
figure { margin: 0; padding: 16px; background: var(--surface); border-radius: 18px; }
.chart { display: grid; grid-template-columns: 44px minmax(0, 1fr); }
.chart text { fill: var(--soft); font-size: 12px; }
.chart .mark { fill: var(--ink); font-weight: 700; }
.grid { stroke: var(--line); }
.used { fill: var(--used); }
.gap { fill: var(--gap); }
.line { fill: var(--used); }
.hit { fill: transparent; }
.chart a:hover .hit, .chart a:focus-visible .hit, .chart a[aria-current] .hit { fill: var(--line); }
.chart .tip { visibility: hidden; fill: var(--ink); font-size: 13px; }
.chart a:hover .tip, .chart a:focus-visible .tip { visibility: visible; }
.chart a:focus-visible { outline: none; }
figcaption { display: flex; flex-wrap: wrap; gap: 4px 18px; color: var(--soft); font-size: 14px; }
figcaption svg { vertical-align: -1px; }
details { margin-top: 12px; }
summary { cursor: pointer; padding: 10px 0; }
.scroll { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; background: var(--surface); border-radius: 18px; }
th, td { text-align: left; padding: 10px 14px; font-weight: 400; vertical-align: top; }
thead th { color: var(--soft); font-size: 14px; }
tr + tr > * { border-top: 1px solid var(--line); }
.scroll td:not(:last-child) { white-space: nowrap; }
.apps th { width: 35%; overflow-wrap: anywhere; }
.apps td:last-child { white-space: nowrap; width: 1%; text-align: right; }
.filter { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-bottom: 12px; }
.events { list-style: none; margin: 0; padding: 8px 16px; background: var(--surface); border-radius: 18px; }
.events li { display: flex; gap: 14px; padding: 7px 0; overflow-wrap: anywhere; }
.events .date { font-weight: 600; padding-top: 14px; }
.events time { color: var(--soft); font-variant-numeric: tabular-nums; }
.events span { min-width: 0; }
`;
