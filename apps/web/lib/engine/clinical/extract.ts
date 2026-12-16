// Port of Numbers.kt, Spelling.kt and Extract.kt (apps/android/domain/clinical): temporal.py, parse_vitals and
// extract_deterministic as they run on the phone.
import * as X from './data/extractData.ts';
import * as T from './data/temporalData.ts';
import * as V from './data/vitalsData.ts';
import type { LexiconEntry } from './data/model.ts';
import { rx, Rx, RxMatch } from './rx.ts';
import { LocalDateTime, digitValue, distinct, lastOrNull, maxBy, sortedBy, take, toDoubleOrNull, toIntOrNull } from './kt.ts';

// ---------------------------------------------------------------- Numbers.kt
export function asciiDigits(s: string): string {
  let out = '';
  for (const c of s) { const d = c.length === 1 ? digitValue(c) : -1; out += d >= 0 ? String(d) : c; }
  return out;
}
const THOUSANDS = rx('(?<=\\d),(?=\\d{3}(\\D|$))');
export function asNumberOrNull(s: string | null | undefined): number | null {
  if (s == null) return null;
  const t = THOUSANDS.replace(asciiDigits(s.trim()), '').replace(/,/g, '.');
  return toDoubleOrNull(t);
}
export function asNumber(s: string | null | undefined): number { return asNumberOrNull(s) ?? 0; }
export function asIntOrNull(s: string | null | undefined): number | null { return s == null ? null : toIntOrNull(asciiDigits(s.trim())); }

// ---------------------------------------------------------------- Spelling.kt
const Y = '(?:য়|য়)';
const SPELL_RULES: Array<[Rx, string]> = [
  [rx('ব্যাথ্যা|ব্যাথা|ব্যথ্যা|বেথা'), 'ব্যথা'],
  [rx('যন্ত্রনা'), 'যন্ত্রণা'],
  [rx(`মাথা${Y}?\\s*(?:ব্যথা|যন্ত্রণা|ধরা|ধরেছে|ধরছে|ধরে\\s*আছে)`), 'মাথাব্যথা'],
  [rx('(?:सर|सिर)\\s*(?:में\\s*)?(?:बहुत\\s*)?दर्द'), 'सिरदर्द'],
  [rx('(?i)\\b(?:sar|sir)\\s+(?:me\\s+|mein\\s+)?(?:bahut\\s+)?dard\\b'), 'sir dard'],
];
export const Spelling = {
  normalize(text: string): string { return SPELL_RULES.reduce((t, [r, to]) => r.replace(t, to), text); },
  EXTRA_SYMPTOMS: [
    { name: 'loss of appetite', location: 'generalized', pattern: rx(
      "(?i)\\b(?:loss\\s+of\\s+appetite|no\\s+appetite|poor\\s+appetite|(?:don'?t|do\\s+not)\\s+feel\\s+like\\s+eating|not\\s+feeling\\s+like\\s+eating)\\b|" +
        'খিদে\\s*(?:নেই|পাচ্ছে\\s*না|কমে)|খিদা\\s*(?:নেই|লাগছে\\s*না)|(?:খেতে|খাওয়ার)\\s*(?:একদম\\s*)?(?:ইচ্ছা|ইচ্ছে|রুচি)\\s*(?:করছে|হচ্ছে|লাগছে)?\\s*না|রুচি\\s*নেই|অরুচি|' +
        'भूख\\s*(?:नहीं|कम)|खाने\\s*का\\s*मन\\s*नहीं|bhook\\s+nahi|bhukh\\s+nahi', true) },
    { name: 'insomnia', location: 'generalized', pattern: rx(
      "(?i)\\b(?:insomnia|(?:can'?t|cannot|unable\\s+to)\\s+sleep|not\\s+(?:able\\s+to\\s+)?sleep(?:ing)?\\s+(?:well|at\\s+night)|trouble\\s+sleeping|no\\s+sleep)\\b|" +
        'ঘুম\\s*(?:আসছে|হচ্ছে|আসে|হয়)\\s*না|ঘুমাতে\\s*পারছি\\s*না|ঘুমোতে\\s*পারছি\\s*না|অনিদ্রা|' +
        'नींद\\s*(?:नहीं|कम)|सो\\s*नहीं\\s*पा|neend\\s+nahi', true) },
    { name: 'difficulty urinating', location: 'generalized', pattern: rx(
      '(?i)\\b(?:difficult(?:y)?\\s+(?:while\\s+|in\\s+|with\\s+)?(?:urinating|passing\\s+urine|peeing|doing\\s+urine)|trouble\\s+(?:urinating|peeing|passing\\s+urine)|' +
        "(?:weak|slow|poor)\\s+(?:urine\\s+)?stream|straining\\s+to\\s+(?:urinate|pee)|can'?t\\s+(?:urinate|pee)\\s+properly)\\b|" +
        'প্রস্রাব\\s*(?:করতে\\s*)?(?:কষ্ট|অসুবিধা)|পেচ্ছাপ\\s*(?:করতে\\s*)?(?:কষ্ট|অসুবিধা)|पेशाब\\s*(?:करने\\s*में\\s*)?(?:दिक्कत|तकलीफ|परेशानी)', true) },
    { name: 'foamy urine', location: 'generalized', pattern: rx(
      '(?i)\\b(?:foam(?:y|ing)?|froth(?:y)?|bubbl(?:y|es))\\b[^.?!]{0,25}\\b(?:urine|pee)\\b|\\b(?:urine|pee)\\b[^.?!]{0,25}\\b(?:foam(?:y|ing)?|froth(?:y)?|bubbl(?:y|es))\\b|' +
        'প্রস্রাবে\\s*ফেনা|ফেনা\\s*(?:যুক্ত\\s*)?প্রস্রাব|पेशाब\\s*में\\s*झाग|झागदार\\s*पेशाब', true) },
    { name: 'frequent urination', location: 'generalized', pattern: rx(
      '(?i)\\b(?:frequent(?:ly)?\\s+(?:urination|urinating|peeing)|(?:urinat(?:e|ing)|pee(?:ing)?)\\s+(?:very\\s+)?(?:often|frequently|a\\s+lot)|passing\\s+urine\\s+(?:often|frequently))\\b|' +
        'বারবার\\s*প্রস্রাব|ঘন\\s*ঘন\\s*প্রস্রাব|बार\\s*बार\\s*पेशाब', true) },
    { name: 'blood in urine', location: 'generalized', pattern: rx(
      '(?i)\\b(?:blood\\s+in\\s+(?:my\\s+|the\\s+)?(?:urine|pee)|(?:red|bloody|pink)\\s+urine|hematuria|haematuria)\\b|প্রস্রাবে\\s*রক্ত|पेशाब\\s*में\\s*खून', true) },
    { name: 'swelling', location: 'generalized', pattern: rx(
      '(?i)\\b(?:swelling|swollen|puffy|puffiness|oedema|edema)\\b[^.?!]{0,30}\\b(?:feet|foot|ankles?|legs?|face|eyes?|hands?)\\b|' +
        '\\b(?:feet|foot|ankles?|legs?|face|eyes?|hands?)\\b[^.?!]{0,20}\\b(?:swelling|swollen|puffy)\\b|(?:পা|মুখ|গোড়ালি)\\s*(?:ফুলে|ফোলা)|(?:पैर|पैरों|चेहरे?)\\s*(?:में\\s*)?सूजन', true) },
  ] as LexiconEntry[],
};

// ---------------------------------------------------------------- Extract.kt
export interface Temporal {
  reportedOnset: string | null;
  durationText: string | null;
  durationDays: number | null;
  frequency: string | null;
  progression: string;
  isApproximate: boolean;
  isTemporalUncertain: boolean;
}
function temporal(reportedOnset: string | null, durationText: string | null, durationDays: number | null, frequency: string | null,
  progression: string, isApproximate: boolean, isTemporalUncertain: boolean): Temporal {
  return { reportedOnset, durationText, durationDays, frequency, progression, isApproximate, isTemporalUncertain };
}

export interface Symptom {
  name: string;
  originalStatement: string;
  location: string | null;
  severity: string;
  triggers: string[];
  relievingFactors: string[];
  functionalImpact: string | null;
  temporal: Temporal;
  present: boolean;
}
export const symptomDuration = (s: Symptom) => s.temporal.durationText;
export const symptomFrequency = (s: Symptom) => s.temporal.frequency;
export const symptomProgression = (s: Symptom) => s.temporal.progression;

export interface Vital { type: string; value: number; unit: string; isEstimate: boolean }
export interface Medication { reportedName: string; normalizedName: string | null; unidentified: boolean; prescribedOrSelf: string; effectiveness: string }
export interface HistoryItem { category: string; normalizedName: string }

export interface Extraction {
  normalizedText: string;
  symptoms: Symptom[];
  negatedSymptoms: Symptom[];
  medications: Medication[];
  allergies: string[];
  history: HistoryItem[];
  vitals: Vital[];
  ageYears: number | null;
  occupation: string | null;
  hydration: string | null;
}

/** Python round(): banker's rounding at the given digit. */
export function pyRound(x: number, digits: number): number {
  const f = Math.pow(10, digits);
  const v = x * f;
  // Kotlin kotlin.math.round is round-half-to-even, as Python's round
  const r = Math.round(v);
  const half = Math.abs(v % 1) === 0.5;
  const even = half ? (r % 2 === 0 ? r : r - Math.sign(v) * 1) : r;
  return (half ? even : r) / f;
}

export function translateChars(s: string, from: string, to: string): string {
  let out = '';
  for (const ch of s) { const i = from.indexOf(ch); out += i >= 0 ? to[i] : ch; }
  return out;
}

const T_BN = '০১২৩৪৫৬৭৮৯';
const T_HI = '०१२३४৫६७८९';
const ASCII = '0123456789';
const normDigits = (t: string) => translateChars(translateChars(t, T_BN, ASCII), T_HI, ASCII);

/** Shared with temporal.py: an age statement, removed before durations are read. */
export const AGE_SOURCE = "(?i)\\b(?:(?:i\\s*am|i'?m|im)\\s*\\d{1,3}\\s*(?:years?|yrs?)(?:\\s*old)?|(?:age[ds]?|aged)\\s*:?\\s*\\d{1,3}(?:\\s*(?:years?|yrs?))?(?:\\s*old)?|\\d{1,3}\\s*(?:years?|yrs?)[\\s-]*old)\\b|(?:আমার\\s*)?বয়স\\s*\\d{1,3}(?:\\s*বছর)?|उम्र\\s*\\d{1,3}(?:\\s*(?:साल|वर्ष))?|\\d{1,3}\\s*(?:साल|বছর)\\s*(?:का|की|के)";
const AGE_PHRASE = rx(AGE_SOURCE);
const VAGUE_EN = rx('(?i)(?:(?:for|over|since)\\s+)?(?:the\\s+)?(?:past\\s+|last\\s+)?(a\\s+few|few|several|some|couple(?:\\s+of)?|many)\\s+(hours?|days?|weeks?|months?|years?)');
const VAGUE_AMOUNT = new Map<string, number>([['a', 3.0], ['few', 3.0], ['several', 4.0], ['some', 3.0], ['couple', 2.0], ['many', 6.0]]);
const CORRECTION = rx('(?i)\\b(?:likely|actually|rather|probably|maybe|i mean|more like|or so|no wait|sorry)\\b|আসলে|बल्कि|असल में', true);
const WS = rx('\\s+');
const LEAD_PREP = rx('(?i)^(?:for|since|over)\\s+(?:the\\s+)?');

/** A match, or a vague span (group 1 null). */
interface Picked { start: number; end: number; text: string; g1: string | null; g2: string | null }
const pickedOf = (m: RxMatch): Picked => ({ start: m.start(), end: m.end(), text: m.value, g1: m.group(1), g2: m.group(2) });

function unitDays(amount: number, unit: string): number {
  switch (unit) { case 'hours': return amount / 24; case 'weeks': return amount * 7; case 'months': return amount * 30; case 'years': return amount * 365; default: return amount; }
}

export const TemporalExtractor = {
  progression(text: string): string {
    if (T.RESOLVED.containsMatchIn(text)) return 'resolved';
    if (T.WORSENING.containsMatchIn(text)) return 'worsening';
    if (T.IMPROVING.containsMatchIn(text)) return 'improving';
    if (T.STABLE.containsMatchIn(text)) return 'stable';
    return 'unknown';
  },
  frequency(text: string): string | null {
    const l = T.FREQUENCY.filter((f) => f.pattern.containsMatchIn(text)).map((f) => f.label);
    return l.length ? l.join(', ') : null;
  },
  toDays(amount: number, unit: string): number {
    switch (unit) {
      case 'minutes': return amount / (24 * 60); case 'hours': return amount / 24.0; case 'weeks': return amount * 7.0;
      case 'months': return amount * 30.0; case 'years': return amount * 365.0; default: return amount;
    }
  },
  daysBetween(from: LocalDateTime, to: LocalDateTime): number {
    return pyRound(Math.max(0, (to.epochSeconds() - from.epochSeconds()) / 86400.0), 2);
  },
  extract(text: string, ref: LocalDateTime): Temporal {
    const t = AGE_PHRASE.replace(normDigits(text), ' ');
    const prog = TemporalExtractor.progression(t);
    const freq = TemporalExtractor.frequency(t);
    if (T.YESTERDAY_MORNING.containsMatchIn(t)) {
      const d = TemporalExtractor.daysBetween(ref.minusDays(1).withTime(8), ref);
      return temporal('yesterday morning', `since yesterday morning (~${dbl(d)} days)`, d, freq, prog, true, false);
    }
    if (T.YESTERDAY_NIGHT.containsMatchIn(t)) {
      return temporal('last night', 'since last night', TemporalExtractor.daysBetween(ref.minusDays(1).withTime(21), ref), freq, prog, true, false);
    }
    if (T.THIS_MORNING.containsMatchIn(t)) {
      return temporal('this morning', 'since this morning', TemporalExtractor.daysBetween(ref.withTime(8), ref), freq, prog, true, false);
    }
    const picked = pickDuration(t);
    if (picked && picked.g1 == null) {
      const vm = VAGUE_EN.find(picked.text)!;
      const unit = T.UNIT_MAP.get(vm.group(2)!.toLowerCase()) ?? 'days';
      const days = pyRound(TemporalExtractor.toDays(VAGUE_AMOUNT.get(vm.group(1)!.toLowerCase().split(/\s+/)[0])!, unit), 2);
      return temporal(picked.text.trim(), LEAD_PREP.replace(picked.text.trim(), ''), days, freq, prog, true, false);
    }
    const m = picked ?? (() => { const f = T.DURATION_EXACT.find(t); return f ? pickedOf(f) : null; })();
    if (m) {
      const rawNum = (m.g1 ?? '').toLowerCase();
      const unit = T.UNIT_MAP.get((m.g2 ?? '').toLowerCase()) ?? 'days';
      const amount = asNumberOrNull(rawNum) ?? T.NUM_WORDS.get(rawNum) ?? 0.0;
      if (amount > 0 && amount <= 3650) {
        const days = pyRound(TemporalExtractor.toDays(amount, unit), 2);
        const tooBroad = unit === 'years' && amount >= 1;
        const amtText = amount % 1.0 === 0.0 ? String(Math.trunc(amount)) : dbl(amount);
        return temporal(m.text.trim(), `${amtText} ${unit}`, days, freq, prog,
          tooBroad || unit === 'weeks' || unit === 'months', tooBroad);
      }
    }
    if (T.YESTERDAY.containsMatchIn(t)) return temporal('yesterday', '1 day', 1.0, freq, prog, true, false);
    if (T.TODAY.containsMatchIn(t)) return temporal('today', 'today', 0.25, freq, prog, true, false);
    const vd = T.VAGUE_DURATION.find(t);
    if (vd) { const g = vd.value.trim(); return temporal(g, g, null, freq, prog, true, true); }
    return temporal(null, null, null, freq, prog, false, true);
  },
};

/** Kotlin Double.toString: 1.0, 0.54, 2.5 */
function dbl(x: number): string { return Number.isInteger(x) ? x.toFixed(1) : String(x); }

/** Which stated duration counts when a message gives more than one (see Extract.kt pickDuration). */
export function pickDuration(t: string): Picked | null {
  interface C { m: Picked; days: number }
  const exact: C[] = [];
  for (const m of T.DURATION_EXACT.findAll(t)) {
    const raw = m.group(1)?.toLowerCase();
    if (raw == null) continue;
    const unit = T.UNIT_MAP.get(m.group(2)?.toLowerCase() ?? '') ?? 'days';
    const amount = toDoubleOrNull(raw) ?? T.NUM_WORDS.get(raw) ?? 0.0;
    if (amount > 0 && amount <= 3650) exact.push({ m: pickedOf(m), days: unitDays(amount, unit) });
  }
  if (!exact.length) return null;
  const vague: C[] = VAGUE_EN.findAll(t).map((vm) => ({
    m: { start: vm.start(), end: vm.end(), text: vm.value, g1: null, g2: null },
    days: unitDays(VAGUE_AMOUNT.get(vm.group(1)!.toLowerCase().split(/\s+/)[0])!, T.UNIT_MAP.get(vm.group(2)!.toLowerCase()) ?? 'days'),
  }));
  const all = sortedBy([...exact, ...vague], (c) => c.m.start);
  if (all.length < 2) return null;
  const lastFix = lastOrNull(CORRECTION.findAll(t), (f) => all.some((c) => c.m.end <= f.start()) && all.some((c) => c.m.start >= f.end()));
  const chosen = lastFix != null ? all.find((c) => c.m.start >= lastFix.end())! : maxBy(exact, (c) => c.days);
  return chosen.m;
}

/** A correction word after [pos] followed by a duration ("…for 3 days. Actually it's been 2 weeks"). */
export function correctedAfter(t: string, pos: number): boolean {
  return CORRECTION.findAll(t).some((f) => {
    if (f.start() < pos) return false;
    const rest = t.substring(f.end());
    return T.DURATION_EXACT.containsMatchIn(rest) || VAGUE_EN.containsMatchIn(rest);
  });
}

const inRange = (v: number, a: number, b: number) => v >= a && v <= b;

export const Vitals = {
  parse(text: string): Array<[string, number]> {
    const out: Array<[string, number]> = [];
    const bp = V.BP.find(text);
    if (bp) {
      const s = asIntOrNull(bp.group(1)) ?? 0; const d = asIntOrNull(bp.group(2)) ?? 0;
      if (inRange(s, 60, 260) && inRange(d, 30, 160) && s > d) { out.push(['bp_sys', s]); out.push(['bp_dia', d]); }
    }
    const sg = V.SUGAR.find(text);
    if (sg) {
      const v = asNumber(sg.group(1) ?? sg.group(2));
      if (inRange(v, 20.0, 900.0)) {
        const kind = V.FASTING.containsMatchIn(text) ? 'glucose_f' : V.AFTER_MEAL.containsMatchIn(text) ? 'glucose_pp' : 'glucose_r';
        out.push([kind, v]);
      }
    }
    const w = V.WEIGHT.find(text);
    if (w) { const v = asNumber(w.group(1) ?? w.group(2)); if (inRange(v, 2.0, 300.0)) out.push(['weight', v]); }
    const p = V.PULSE.find(text);
    if (p) { const v = asNumber(p.group(1)); if (inRange(v, 25.0, 250.0)) out.push(['hr', v]); }
    const o = V.SPO2.find(text);
    if (o) { const v = asNumber(o.group(1)); if (inRange(v, 50.0, 100.0)) out.push(['spo2', v]); }
    const tm = V.TEMP.find(text);
    if (tm) {
      let v = asNumber(tm.group(1));
      if (inRange(v, 93.0, 110.0)) v = pyRound((v - 32) * 5 / 9, 1);
      if (inRange(v, 30.0, 44.0)) out.push(['temp', v]);
    }
    return out;
  },
};

const E_BN = '০১২৩৪৫৬৭৮৯';
const E_HI = '०१२३४৫৬৭৮৯'; // as in extract.py: only Devanagari 0–4 are converted

function sentenceFor(text: string, start: number, end: number): string {
  const sents = X.SENT_SPLIT.split(text.trim());
  let pos = 0;
  for (const s of sents) {
    const idx = text.indexOf(s, pos);
    if (idx >= 0 && start >= idx && start <= idx + s.length) return take(s.trim(), 500);
    if (idx >= 0) pos = idx + s.length;
  }
  return take(text.substring(Math.max(0, start - 80), Math.min(text.length, end + 80)).trim(), 500);
}

function isNegated(text: string, start: number, end: number): boolean {
  const after = X.CLAUSE_STOP.split(text.substring(end, Math.min(text.length, end + 30)))[0];
  if (X.NEG_SUFFIX.containsMatchIn(after)) return true;
  const parts = X.CLAUSE_STOP.split(text.substring(Math.max(0, start - 70), start));
  const clause = parts[parts.length - 1];
  const cue = lastOrNull(X.NEG_CUE.findAll(clause), (c) => !X.NEG_EXEMPT.containsMatchIn(clause.substring(c.start())));
  if (!cue) return false;
  const tail = clause.substring(cue.end());
  if (X.POS_VERB.containsMatchIn(tail) || X.NEG_CAUSE.containsMatchIn(tail)) return false;
  return WS.ksplit(tail.trim()).filter((w) => w.length > 0).length <= 6 || X.LIST_SEP.containsMatchIn(tail);
}

export const SymptomExtractor = {
  knownNames(): string[] { return distinct([...X.SYMPTOM_LEXICON, ...Spelling.EXTRA_SYMPTOMS].map((e) => e.name)); },

  extract(text: string | null | undefined, ref: LocalDateTime = LocalDateTime.now()): Extraction {
    const norm = Spelling.normalize(translateChars(translateChars(text ?? '', E_BN, ASCII), E_HI, ASCII)).trim();
    const global = TemporalExtractor.extract(norm, ref);
    const globalTriggers = X.TRIGGERS.filter((t) => t.pattern.containsMatchIn(norm)).map((t) => t.label);
    const globalImpacts = X.IMPACT.filter((t) => t.pattern.containsMatchIn(norm)).map((t) => t.label);
    const sentCount = X.SENT_SPLIT.split(norm).length;

    const symptoms: Symptom[] = [];
    const negated: Symptom[] = [];
    const seen = new Set<string>();
    const lexicon = [...X.SYMPTOM_LEXICON, ...Spelling.EXTRA_SYMPTOMS];
    const spans: Array<[string, number, number]> = lexicon.flatMap((e) => e.pattern.findAll(norm).map((m) => [e.name, m.start(), m.end()] as [string, number, number]));
    for (const entry of lexicon) {
      if (seen.has(entry.name)) continue;
      const mentions = entry.pattern.findAll(norm).filter((m) =>
        !spans.some(([n, a, b]) => n !== entry.name && a <= m.start() && m.end() <= b && (b - a) > (m.end() - m.start())));
      if (!mentions.length) continue;
      seen.add(entry.name);
      const kept = mentions.find((m) => !isNegated(norm, m.start(), m.end())) ?? null;
      const neg = kept == null;
      const m = kept ?? mentions[0];
      const sent = sentenceFor(norm, m.start(), m.end());
      const st = global.durationDays != null && correctedAfter(norm, m.end()) ? global : TemporalExtractor.extract(sent, ref);
      const tmp: Temporal = {
        reportedOnset: st.reportedOnset ?? global.reportedOnset,
        durationText: st.durationText ?? global.durationText,
        durationDays: st.durationDays ?? global.durationDays,
        frequency: st.frequency ?? TemporalExtractor.frequency(sent) ?? global.frequency,
        progression: st.progression !== 'unknown' ? st.progression : TemporalExtractor.progression(norm),
        isApproximate: st.isApproximate || global.isApproximate,
        isTemporalUncertain: st.durationDays == null && global.durationDays == null ? st.isTemporalUncertain && global.isTemporalUncertain : false,
      };
      const sev = X.SEV_SEVERE.containsMatchIn(sent) ? 'severe' : X.SEV_MODERATE.containsMatchIn(sent) ? 'moderate'
        : X.SEV_MILD.containsMatchIn(sent) ? 'mild' : 'unknown';
      let triggers = X.TRIGGERS.filter((t) => t.pattern.containsMatchIn(sent)).map((t) => t.label);
      if (!triggers.length && sentCount <= 3 && ['dizziness', 'head heaviness', 'weakness'].includes(entry.name)) triggers = globalTriggers;
      const relief = X.RELIEF.filter((t) => t.pattern.containsMatchIn(sent)).map((t) => t.label);
      let impact = X.IMPACT.find((t) => t.pattern.containsMatchIn(sent))?.label ?? null;
      if (impact == null && ['weakness', 'dizziness', 'malaise'].includes(entry.name) && globalImpacts.length) impact = globalImpacts[0];
      const sx: Symptom = {
        name: entry.name, originalStatement: sent, location: entry.location,
        severity: neg ? 'not_assessed' : sev,
        triggers: neg ? [] : triggers,
        relievingFactors: neg ? [] : relief,
        functionalImpact: neg ? null : impact,
        temporal: tmp, present: !neg,
      };
      (neg ? negated : symptoms).push(sx);
    }

    const vitals: Vital[] = [];
    const estimate = X.ESTIMATE_CUE.containsMatchIn(norm) && !X.MEASURED_CUE.containsMatchIn(norm);
    for (const [type, value] of Vitals.parse(norm)) vitals.push({ type, value, unit: X.VITAL_UNITS.get(type) ?? '', isEstimate: estimate });
    if (!vitals.some((v) => v.type === 'temp')) {
      const fm = X.FEVER_NUM.find(norm);
      if (fm) {
        const v = asNumber(fm.group(1));
        const unit = (fm.group(2) ?? '').toLowerCase();
        const c = unit === 'f' || (unit === '' && inRange(v, 93.0, 110.0)) ? pyRound((v - 32) * 5 / 9, 1) : v;
        if (inRange(c, 34.0, 44.0)) {
          const sent = sentenceFor(norm, fm.start(), fm.end());
          vitals.push({ type: 'temp', value: c, unit: '°C', isEstimate: X.ESTIMATE_CUE.containsMatchIn(sent) && !X.MEASURED_CUE.containsMatchIn(sent) });
        }
      }
    }

    const presc = X.PRESCRIBED_CUE.containsMatchIn(norm) ? 'prescribed' : X.SELF_ADMIN_CUE.containsMatchIn(norm) ? 'self_administered' : 'unknown';
    const eff = X.MED_EFF_BETTER.containsMatchIn(norm) ? 'better' : X.MED_EFF_WORSE.containsMatchIn(norm) ? 'worse'
      : X.MED_EFF_SAME.containsMatchIn(norm) ? 'same' : 'not_assessed';
    const meds: Medication[] = [];
    const seenMeds = new Set<string>();
    for (const mm of X.KNOWN_MED_CUES.findAll(norm)) {
      const raw = mm.group(1)!.trim();
      const k = raw.toLowerCase();
      if (!seenMeds.has(k)) { seenMeds.add(k); meds.push({ reportedName: raw, normalizedName: k, unidentified: false, prescribedOrSelf: presc, effectiveness: eff }); }
    }
    if (!meds.length) {
      const m = X.UNREADABLE_MED.find(norm) ?? X.VAGUE_MED.find(norm);
      if (m) meds.push({ reportedName: m.value.trim(), normalizedName: null, unidentified: true, prescribedOrSelf: presc, effectiveness: eff });
    }
    const allergies = X.ALLERGY_CUE.findAll(norm).map((am) => (am.group(1) ?? am.group(2) ?? '').trim()).filter((a) => a.length >= 2).map((a) => take(a, 80));
    const history: HistoryItem[] = [];
    X.HISTORY_CHRONIC.findAll(norm).forEach((h) => history.push({ category: 'chronic_condition', normalizedName: h.group(1)!.trim().toLowerCase() }));
    X.SURGERY_CUE.findAll(norm).forEach((h) => history.push({ category: 'surgery', normalizedName: (h.group(1) ?? 'surgery').trim().toLowerCase() }));

    const am = X.AGE_CUE.find(norm);
    const ai = am ? asIntOrNull(am.group(1) ?? am.group(2)) : null;
    const age = ai != null && inRange(ai, 0, 120) ? ai : null;
    const om = X.OCCUPATION_CUE.find(norm);
    const occ = om ? (['field', 'farm', 'মাঠে', 'খেতে', 'চাষ', 'কৃষক'].some((k) => om.value.toLowerCase().includes(k)) ? 'agricultural / field worker' : om.value.trim()) : null;
    const hydration = X.HYDRATION_LOW.containsMatchIn(norm) ? 'reduced oral intake' : X.HYDRATION_OK.containsMatchIn(norm) ? 'normal intake reported' : null;
    return { normalizedText: norm, symptoms, negatedSymptoms: negated, medications: meds, allergies, history, vitals, ageYears: age, occupation: occ, hydration };
  },
};
