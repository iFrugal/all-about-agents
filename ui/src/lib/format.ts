const time = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
const day = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
const whole = new Intl.NumberFormat();

export const pct = (x: number | null | undefined, digits = 1) =>
  x == null || Number.isNaN(x) ? 'n/a' : `${(x * 100).toFixed(digits)}%`;

export const points = (x: number) => `${x > 0 ? '+' : ''}${(x * 100).toFixed(1)} pts`;

export const when = (t: string | null | undefined) => (t ? time.format(new Date(t)) : 'never');

export const dayOf = (t: string) => day.format(new Date(t));

export const count = (n: number) => whole.format(n);

export const plural = (n: number, one: string, many = `${one}s`) => `${count(n)} ${n === 1 ? one : many}`;

export const money = (usd: number) => (usd === 0 ? '$0' : `$${usd.toFixed(usd < 1 ? 4 : 2)}`);

/** A cost that may leave out calls whose model has no price: then the amount is only what is known. */
export const cost = (usd: number, unknown: boolean) =>
  unknown ? (usd > 0 ? `${money(usd)} (partial)` : 'Price unknown') : money(usd);

export function duration(ms: number) {
  if (ms < 1000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`;
  return `${Math.floor(ms / 60_000)} min ${Math.round((ms % 60_000) / 1000)} s`;
}

/** Any JSON value as readable text: strings as they are, everything else indented. */
export const text = (v: unknown) => (v == null ? '' : typeof v === 'string' ? v : JSON.stringify(v, null, 2));

export const lower = (v: string | null | undefined) => (v ?? '').toLowerCase();

/** Alerts stored by older servers can be about a rise. Newer ones are only stored for bad news. */
export const wasRise = (h: string | null | undefined) => (h ?? '').startsWith('DRIFT up');

/** The server's drift headline without the parts the screen already shows as a chip or a title. */
export const headline = (h: string | null | undefined) =>
  (h ?? 'Results changed')
    .replace(/^DRIFT up, [A-Z]+: pass rate/, 'Improved: pass rate')
    .replace(/^(DRIFT down|IMPROVED), [A-Z]+: pass rate/, 'Pass rate')
    .replace('p=0.0000', 'p<0.0001');
