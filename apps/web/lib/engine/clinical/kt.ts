// Small Kotlin stdlib equivalents used by the ported engine, so the TypeScript reads line-for-line like the Kotlin.

export function distinct<T>(xs: Iterable<T>): T[] { return [...new Set(xs)]; }

export function distinctBy<T, K>(xs: T[], key: (x: T) => K): T[] {
  const seen = new Set<K>();
  const out: T[] = [];
  for (const x of xs) { const k = key(x); if (!seen.has(k)) { seen.add(k); out.push(x); } }
  return out;
}

/** Kotlin maxBy: the first element with the largest key. Throws on empty. */
export function maxBy<T>(xs: T[], key: (x: T) => number): T {
  if (!xs.length) throw new Error('maxBy on empty');
  let best = xs[0]; let bk = key(best);
  for (let i = 1; i < xs.length; i++) { const k = key(xs[i]); if (k > bk) { best = xs[i]; bk = k; } }
  return best;
}
export function maxByOrNull<T>(xs: T[], key: (x: T) => number): T | null { return xs.length ? maxBy(xs, key) : null; }
export function minBy<T>(xs: T[], key: (x: T) => number): T {
  if (!xs.length) throw new Error('minBy on empty');
  let best = xs[0]; let bk = key(best);
  for (let i = 1; i < xs.length; i++) { const k = key(xs[i]); if (k < bk) { best = xs[i]; bk = k; } }
  return best;
}
export function minByOrNull<T>(xs: T[], key: (x: T) => number): T | null { return xs.length ? minBy(xs, key) : null; }

/** Kotlin sortedBy / sortedByDescending: stable. */
export function sortedBy<T>(xs: T[], key: (x: T) => number | string): T[] {
  return xs.map((x, i) => [x, key(x), i] as const)
    .sort((a, b) => (a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : a[2] - b[2])).map((t) => t[0]);
}
export function sortedByDescending<T>(xs: T[], key: (x: T) => number | string): T[] {
  return xs.map((x, i) => [x, key(x), i] as const)
    .sort((a, b) => (a[1] > b[1] ? -1 : a[1] < b[1] ? 1 : a[2] - b[2])).map((t) => t[0]);
}

export function lastOrNull<T>(xs: T[], pred?: (x: T) => boolean): T | null {
  for (let i = xs.length - 1; i >= 0; i--) if (!pred || pred(xs[i])) return xs[i];
  return null;
}
export function firstOrNull<T>(xs: T[], pred?: (x: T) => boolean): T | null {
  for (const x of xs) if (!pred || pred(x)) return x;
  return null;
}
export function sumOf<T>(xs: T[], f: (x: T) => number): number { let s = 0; for (const x of xs) s += f(x); return s; }
export function count<T>(xs: T[], f: (x: T) => boolean): number { let n = 0; for (const x of xs) if (f(x)) n++; return n; }
export function groupBy<T, K>(xs: T[], key: (x: T) => K): Map<K, T[]> {
  const m = new Map<K, T[]>();
  for (const x of xs) { const k = key(x); const l = m.get(k); if (l) l.push(x); else m.set(k, [x]); }
  return m;
}
export function chunked<T>(xs: T[], n: number): T[][] { const o: T[][] = []; for (let i = 0; i < xs.length; i += n) o.push(xs.slice(i, i + n)); return o; }

/** Kotlin String.take / takeLast. */
export function take(s: string, n: number): string { return s.slice(0, Math.max(0, n)); }
export function takeLast(s: string, n: number): string { return n <= 0 ? '' : s.slice(Math.max(0, s.length - n)); }
export function capitalize(s: string): string { return s ? s[0].toUpperCase() + s.slice(1) : s; }
/** Kotlin String.isBlank. */
export function isBlank(s: string | null | undefined): boolean { return !s || s.trim() === ''; }

/** Kotlin String.toDoubleOrNull (strict: no "", no trailing junk; Java's Double.parseDouble grammar, decimal only). */
export function toDoubleOrNull(s: string | null | undefined): number | null {
  if (s == null) return null;
  const t = s.trim();
  if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?[dDfF]?$/.test(t)) {
    if (/^[+-]?(?:NaN|Infinity)$/.test(t)) return Number(t);
    return null;
  }
  return Number(t.replace(/[dDfF]$/, ''));
}
export function toIntOrNull(s: string | null | undefined): number | null {
  if (s == null) return null;
  if (!/^[+-]?\d+$/.test(s)) return null;
  const v = Number(s);
  return v > 2147483647 || v < -2147483648 ? null : v;
}

/** Kotlin Double.toString for whole and simple values ("3.0", "0.25"). */
export function dstr(x: number): string {
  if (Number.isInteger(x) && Math.abs(x) < 1e7) return x.toFixed(1);
  return String(x);
}

/** A local date-time like java.time.LocalDateTime (no zone), enough for the temporal rules. */
export class LocalDateTime {
  readonly y: number; readonly mo: number; readonly d: number; readonly h: number; readonly mi: number; readonly s: number;
  constructor(y: number, mo: number, d: number, h = 0, mi = 0, s = 0) { this.y = y; this.mo = mo; this.d = d; this.h = h; this.mi = mi; this.s = s; }
  static now(): LocalDateTime {
    const n = new Date();
    return new LocalDateTime(n.getFullYear(), n.getMonth() + 1, n.getDate(), n.getHours(), n.getMinutes(), n.getSeconds());
  }
  static parse(iso: string): LocalDateTime {
    const m = /^(\d{4})-(\d{2})-(\d{2})(?:T(\d{2}):(\d{2})(?::(\d{2}))?)?/.exec(iso);
    if (!m) throw new Error(`bad date ${iso}`);
    return new LocalDateTime(+m[1], +m[2], +m[3], +(m[4] ?? 0), +(m[5] ?? 0), +(m[6] ?? 0));
  }
  /** Seconds since an arbitrary epoch, treating the fields as UTC (no DST jumps, like LocalDateTime arithmetic). */
  epochSeconds(): number { return Date.UTC(this.y, this.mo - 1, this.d, this.h, this.mi, this.s) / 1000; }
  minusDays(n: number): LocalDateTime {
    const t = new Date(Date.UTC(this.y, this.mo - 1, this.d - n, this.h, this.mi, this.s));
    return new LocalDateTime(t.getUTCFullYear(), t.getUTCMonth() + 1, t.getUTCDate(), this.h, this.mi, this.s);
  }
  withTime(h: number, mi = 0, s = 0): LocalDateTime { return new LocalDateTime(this.y, this.mo, this.d, h, mi, s); }
}

/** Unicode decimal digit → its value, like Character.digit(c, 10); -1 when c is not a digit. */
export function digitValue(c: string): number {
  if (!/\p{Nd}/u.test(c)) return -1;
  let cp = c.codePointAt(0)!;
  let start = cp;
  while (start > 0 && /\p{Nd}/u.test(String.fromCodePoint(start - 1))) start--;
  return (cp - start) % 10;
}
