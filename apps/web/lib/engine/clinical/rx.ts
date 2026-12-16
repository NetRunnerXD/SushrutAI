/**
 * Port of `Rx` (apps/android/.../clinical/data/Model.kt): a regex written in Python `re` syntax that behaves the way it
 * does on the phone (ICU / Java with Unicode character classes), so `\w`, `\b`, `\d` and `(?i)` work on Bengali and
 * Devanagari text. JavaScript's `\b` and `\w` are ASCII-only even with the `u` flag, so the source is rewritten:
 *   \w → letters, marks, digits, connector punctuation (Java UNICODE_CHARACTER_CLASS)
 *   \b → a lookaround boundary on that class, \d → \p{Nd}
 *   (?i) → the i flag, (?P<n>…) → (?<n>…), (?P=n) → \k<n>
 *   $ → end or before a final newline (Java / Python), stray { } ] and identity escapes made legal for the u flag.
 * Patterns and text are NFC-normalised like the Kotlin class (nukta letters arrive precomposed or decomposed).
 * Every Kotlin `Regex(...)` in the ported code goes through here too (Android's regex engine is ICU: Unicode-aware).
 */

const W = '\\p{Alphabetic}\\p{M}\\p{Nd}\\p{Pc}\\u200c\\u200d';
const WORD = `[${W}]`;
const NONWORD = `[^${W}]`;
const BOUND = `(?:(?<=${WORD})(?!${WORD})|(?<!${WORD})(?=${WORD}))`;
const NBOUND = `(?:(?<=${WORD})(?=${WORD})|(?<!${WORD})(?!${WORD}))`;
const SYNTAX = new Set('^$\\.*+?()[]{}|/'.split(''));
const QUANT = /^\{\d+(?:,\d*)?\}/;

export function nfc(s: string): string { return s.normalize('NFC'); }

/** Python / Java regex source → [JavaScript source, ignore-case found inline]. */
export function translate(src: string): [string, boolean] {
  let s = nfc(src);
  let ic = false;
  // Global inline flags: (?i), (?u), (?s) … anywhere (Python only allows them at the start; Java anywhere).
  s = s.replace(/\(\?([aiLmsux]+)\)/g, (_m, f: string) => { if (f.includes('i')) ic = true; return ''; });
  let out = '';
  let inClass = false;
  let classStart = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '\\') {
      const n = s[i + 1];
      i++;
      if (n === undefined) { out += '\\\\'; break; }
      if (!inClass && n === 'b') { out += BOUND; continue; }
      if (!inClass && n === 'B') { out += NBOUND; continue; }
      if (n === 'w') { out += inClass ? W : WORD; classStart = false; continue; }
      if (n === 'W') {
        if (inClass) throw new Error(`\\W inside a class is not supported: ${src}`);
        out += NONWORD; continue;
      }
      if (n === 'd') { out += '\\p{Nd}'; classStart = false; continue; }
      if (n === 'D') { out += '\\P{Nd}'; classStart = false; continue; }
      if (n === 'Z' || n === 'z') { out += '$'; continue; }
      if (n === 'A') { out += '^'; continue; }
      if (/[A-Za-z0-9]/.test(n)) {
        if (n === 'x') { out += '\\x' + s.slice(i + 1, i + 3); i += 2; continue; }
        if (n === 'u') { out += '\\u' + s.slice(i + 1, i + 5); i += 4; continue; }
        out += '\\' + n; classStart = false; continue;
      }
      if (SYNTAX.has(n) || (inClass && n === '-')) { out += '\\' + n; classStart = false; continue; }
      // identity escape the u flag rejects (\ , \', \-, \", \#, \&, \~, \%, \<, …): emit the character itself
      out += n;
      classStart = false;
      continue;
    }
    if (inClass) {
      if (c === ']' && !classStart) { inClass = false; out += c; continue; }
      if (c === '[') { out += '\\['; classStart = false; continue; }
      if (c === '^' && classStart && out.endsWith('[')) { out += c; continue; }
      out += c; classStart = false; continue;
    }
    if (c === '[') { inClass = true; classStart = true; out += c; if (s[i + 1] === '^') { out += '^'; i++; } continue; }
    if (c === '(' && s.startsWith('(?P<', i)) { out += '(?<'; i += 3; continue; }
    if (c === '(' && s.startsWith('(?P=', i)) {
      const close = s.indexOf(')', i);
      out += `\\k<${s.slice(i + 4, close)}>`; i = close; continue;
    }
    if (c === '{') {
      const q = QUANT.exec(s.slice(i));
      if (q && out.length) { out += q[0]; i += q[0].length - 1; continue; }
      out += '\\{'; continue;
    }
    if (c === '}') { out += '\\}'; continue; }
    if (c === ']') { out += '\\]'; continue; }
    if (c === '$') { out += '(?=\\n?$)'; continue; }
    out += c;
  }
  return [out, ic];
}

/** One match, shaped like java.util.regex.MatchResult (start / end / group). */
export class RxMatch {
  private readonly m: RegExpExecArray;
  constructor(m: RegExpExecArray) { this.m = m; }
  get value(): string { return this.m[0]; }
  start(g = 0): number { return g === 0 ? this.m.index : this.groupStart(g); }
  end(g = 0): number { return g === 0 ? this.m.index + this.m[0].length : this.groupEnd(g); }
  group(g: number | string = 0): string | null {
    if (typeof g === 'string') return this.m.groups?.[g] ?? null;
    const v = this.m[g];
    return v === undefined ? null : v;
  }
  groupCount(): number { return this.m.length - 1; }
  /** Kotlin MatchResult.groupValues: unmatched groups are "". */
  get groupValues(): string[] { return Array.from(this.m, (x) => x ?? ''); }
  get range(): [number, number] { return [this.start(), this.end() - 1]; }
  private groupStart(g: number): number {
    const ind = (this.m as RegExpExecArray & { indices?: Array<[number, number] | undefined> }).indices;
    return ind?.[g]?.[0] ?? -1;
  }
  private groupEnd(g: number): number {
    const ind = (this.m as RegExpExecArray & { indices?: Array<[number, number] | undefined> }).indices;
    return ind?.[g]?.[1] ?? -1;
  }
}

/** java.util.regex.Matcher subset: repeated find(), then group() / start() / end() of the last match. */
export class RxMatcher {
  private last: RxMatch | null = null;
  private readonly re: RegExp;
  private readonly text: string;
  constructor(re: RegExp, text: string) { this.re = re; this.text = text; this.re.lastIndex = 0; }
  find(from?: number): boolean {
    if (from !== undefined) this.re.lastIndex = from;
    const before = this.re.lastIndex;
    const m = this.re.exec(this.text);
    if (!m) { this.last = null; return false; }
    if (m[0] === '' && this.re.lastIndex === before) this.re.lastIndex++;
    this.last = new RxMatch(m);
    return true;
  }
  group(g: number | string = 0): string | null { return this.must().group(g); }
  start(g = 0): number { return this.must().start(g); }
  end(g = 0): number { return this.must().end(g); }
  groupCount(): number { return this.must().groupCount(); }
  toMatchResult(): RxMatch { return this.must(); }
  private must(): RxMatch { if (!this.last) throw new Error('No match available'); return this.last; }
}

export class Rx {
  readonly source: string;
  readonly ignoreCase: boolean;
  private readonly js: string;
  private readonly flags: string;

  constructor(source: string, ignoreCase = false) {
    this.source = source;
    const [js, inlineI] = translate(source);
    this.ignoreCase = ignoreCase || inlineI;
    this.js = js;
    this.flags = 'gud' + (this.ignoreCase ? 'i' : '');
    new RegExp(this.js, this.flags); // fail fast on a bad translation
  }

  /** A fresh RegExp (global, so it carries lastIndex: never share one across callers). */
  regex(): RegExp { return new RegExp(this.js, this.flags); }

  matcher(text: string): RxMatcher { return new RxMatcher(this.regex(), text); }
  containsMatchIn(text: string): boolean { const r = this.regex(); return r.test(text); }
  find(text: string, from = 0): RxMatch | null {
    const r = this.regex(); r.lastIndex = from;
    const m = r.exec(text);
    return m ? new RxMatch(m) : null;
  }
  findAll(text: string): RxMatch[] {
    const out: RxMatch[] = [];
    const m = this.matcher(text);
    while (m.find()) out.push(m.toMatchResult());
    return out;
  }
  /** Whole-string match (Kotlin `matches`, Java `Matcher.matches`). */
  matches(text: string): boolean { return this.matchEntire(text) !== null; }
  matchEntire(text: string): RxMatch | null {
    const r = new RegExp(`^(?:${this.js})$`, this.flags);
    const m = r.exec(text);
    return m ? new RxMatch(m) : null;
  }
  /** Python `re.split` semantics for patterns without groups (the Kotlin Rx.split). */
  split(text: string): string[] {
    const out: string[] = [];
    const m = this.matcher(text);
    let last = 0;
    while (m.find()) {
      if (m.end() === m.start() && m.start() === last && m.start() !== 0) continue;
      out.push(text.substring(last, m.start()));
      last = m.end();
    }
    out.push(text.substring(last));
    return out;
  }
  /** Kotlin `CharSequence.split(Regex)`: every piece, empty ones included. */
  ksplit(text: string, limit = 0): string[] {
    const out: string[] = [];
    const m = this.matcher(text);
    let last = 0;
    while (m.find()) {
      if (limit > 0 && out.length === limit - 1) break;
      out.push(text.substring(last, m.start()));
      last = m.end();
    }
    out.push(text.substring(last));
    return out;
  }
  /** Kotlin `Regex.replace`: a Java replacement string ($1, \$) or a function of the match. */
  replace(text: string, repl: string | ((m: RxMatch) => string)): string {
    const r = this.regex();
    if (typeof repl === 'function') return text.replace(r, (...a) => repl(new RxMatch(execShape(a))));
    return text.replace(r, javaReplacement(repl));
  }
  replaceFirst(text: string, repl: string | ((m: RxMatch) => string)): string {
    const r = new RegExp(this.js, this.flags.replace('g', ''));
    if (typeof repl === 'function') return text.replace(r, (...a) => repl(new RxMatch(execShape(a))));
    return text.replace(r, javaReplacement(repl));
  }
  toString(): string { return this.source; }
}

/** Rebuild an exec-like array from String.replace callback arguments. */
function execShape(a: unknown[]): RegExpExecArray {
  const hasGroups = typeof a[a.length - 1] === 'object' && a[a.length - 1] !== null;
  const strIdx = hasGroups ? a.length - 2 : a.length - 1;
  const idxIdx = strIdx - 1;
  const arr = a.slice(0, idxIdx) as unknown as RegExpExecArray;
  arr.index = a[idxIdx] as number;
  arr.input = a[strIdx] as string;
  if (hasGroups) arr.groups = a[a.length - 1] as Record<string, string>;
  return arr;
}

/** Java replacement syntax → JavaScript: `\x` is a literal x, `$n` / `${name}` stay groups, a literal $ becomes $$. */
function javaReplacement(r: string): string {
  let out = '';
  for (let i = 0; i < r.length; i++) {
    const c = r[i];
    if (c === '\\') { const n = r[++i] ?? ''; out += n === '$' ? '$$' : n; continue; }
    if (c === '$' && r[i + 1] === '{') { const e = r.indexOf('}', i); out += `$<${r.slice(i + 2, e)}>`; i = e; continue; }
    out += c;
  }
  return out;
}

export function rx(source: string, ignoreCase = false): Rx { return new Rx(source, ignoreCase); }

/** Kotlin `Regex(src)` / `Regex(src, RegexOption.IGNORE_CASE)` / `src.toRegex()`. */
export const kre = rx;

/** Kotlin `Regex.escape` / Python `re.escape` for building patterns. */
export function escapeRx(s: string): string { return s.replace(/[\\^$.*+?()[\]{}|\/\-]/g, '\\$&'); }
