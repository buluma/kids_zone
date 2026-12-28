/** Markup that is safe to send. Only [html] makes it, so text from a device is always escaped. */
class Markup {
  constructor(readonly text: string) {}
}
export type { Markup };

type Part = Markup | string | number | null | undefined | false | Part[];

function render(part: Part): string {
  if (part === null || part === undefined || part === false) return '';
  if (Array.isArray(part)) return part.map(render).join('');
  return part instanceof Markup ? part.text : Bun.escapeHTML(String(part));
}

export function html(strings: TemplateStringsArray, ...parts: Part[]): Markup {
  return new Markup(strings.reduce((text, string, index) => text + render(parts[index - 1]) + string));
}
