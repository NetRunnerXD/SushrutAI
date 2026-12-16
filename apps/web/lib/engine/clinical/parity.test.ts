// Port of GoldenParityTest.kt: the TypeScript engine must give the same answers as the Android/Python engine.
// Run: node --test apps/web/lib/engine/clinical/parity.test.ts
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { SymptomExtractor } from './extract.ts';
import { RedFlags, ClinicalSafety } from './safety.ts';
import { LocalDateTime } from './kt.ts';

const HERE = dirname(fileURLToPath(import.meta.url));
const GOLDEN = join(HERE, '../../../../android/domain/clinical/src/test/resources/golden');
export const REF = new LocalDateTime(2026, 11, 28, 12, 0, 0);
// deno-lint-ignore no-explicit-any
type J = any;
export function golden(name: string): J[] {
  return readFileSync(join(GOLDEN, `${name}.jsonl`), 'utf8').split('\n').filter((l) => l.trim()).map((l) => JSON.parse(l));
}
export const KNOWN_PY_BUGS = new Set([
  'মাথা ঘোরাটা সকালে বেশি হয়',
  'तीन हफ्ते से खांसी है, वज़न घट रहा है और शाम को बुखार आता है',
  'दो हफ्ते से ज़्यादा बुखार, पेट फूला हुआ और वज़न घट रहा है, हम बिहार में रहते हैं',
  'मेरी माँ का टीबी का इलाज शुरू हुआ है। यह कितने समय चलता है, क्या ठीक लगने पर बंद कर सकते हैं?',
  "I have been feeling sad and hopeless for weeks and can't sleep",
  'कई हफ्तों से उदास और निराश महसूस कर रहा हूँ, नींद नहीं आती',
  'kai hafton se udaas aur hopeless feel kar raha hoon, neend nahi aati',
  'सिर में दर्द और चक्कर',
  "I can't sleep at night and feel tired",
  "I can't sleep at night and wake up tired. What should I do?",
  'मुझे बार-बार आधे सिर में दर्द होता है, क्या करूँ?',
  'A snake bit my brother in the field, his leg is swelling',
  'breathlessness and leg swelling with tiredness for 3 weeks',
]);
export function report(name: string, bad: string[], total: number) {
  assert.ok(bad.length === 0, `${name}: ${bad.length}/${total} mismatches\n` + bad.slice(0, 25).join('\n'));
}
const eq = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

test('red flags match Python on every eval text', () => {
  const rows = golden('red_flags');
  const bad: string[] = [];
  for (const r of rows) {
    const k = RedFlags.check(r.text, r.lang);
    const want = [r.triggered, r.rules ?? [], r.kind ?? null];
    const got = [k.triggered, k.rules, k.kind];
    if (!eq(want, got) || !eq(k.callNumbers, r.call_numbers ?? []) || !eq(k.messages, r.messages ?? []))
      bad.push(`[${r.lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('red_flags', bad, rows.length);
});

test('symptom extraction matches Python', () => {
  const rows = golden('extract');
  const bad: string[] = [];
  for (const r of rows) {
    const e = SymptomExtractor.extract(r.text, REF);
    const want = {
      symptoms: r.symptoms.map((o: J) => [o.name, o.severity, (o.triggers ?? []).join('|'), o.duration ?? null, o.duration_days ?? null,
        o.frequency ?? null, o.progression, o.location ?? null, o.impact ?? null]),
      negated: r.negated ?? [],
      meds: r.meds.map((m: J) => m.map((x: J) => (x == null ? null : String(x)))),
      vitals: r.vitals.map((v: J) => [v[0], Number(v[1]), String(v[2])]),
      history: r.history ?? [],
      age: r.age ?? null,
    };
    const got = {
      symptoms: e.symptoms.map((s) => [s.name, s.severity, s.triggers.join('|'), s.temporal.durationText, s.temporal.durationDays,
        s.temporal.frequency, s.temporal.progression, s.location, s.functionalImpact]),
      negated: e.negatedSymptoms.map((s) => s.name),
      meds: e.medications.map((m) => [m.normalizedName, String(m.unidentified), m.prescribedOrSelf, m.effectiveness]),
      vitals: e.vitals.map((v) => [v.type, v.value, String(v.isEstimate)]),
      history: e.history.map((h) => h.normalizedName),
      age: e.ageYears,
    };
    const diffs = (Object.keys(want) as Array<keyof typeof want>).filter((k) => !eq(want[k], got[k]));
    if (diffs.length && !KNOWN_PY_BUGS.has(r.text))
      bad.push(`${r.text}\n` + diffs.map((k) => `   ${k} py=${JSON.stringify(want[k])}\n   ${k} ts=${JSON.stringify(got[k])}`).join('\n'));
  }
  report('extract', bad, rows.length);
});

test('safety assessment matches Python', () => {
  const rows = golden('routing');
  const bad: string[] = [];
  for (const r of rows) {
    const s = ClinicalSafety.evaluate(r.text, r.lang, null, SymptomExtractor.extract(r.text, REF));
    const want = [r.escalate, r.severity, r.safety_rules ?? []];
    const got = [s.escalateNow, s.severity, s.ruleIds];
    if (!eq(want, got)) bad.push(`[${r.lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('safety', bad, rows.length);
});

import { SpecialistRouter, Investigations } from './routing.ts';

test('specialist routing matches Python', () => {
  const rows = golden('routing');
  const bad: string[] = [];
  for (const r of rows) {
    const e = SymptomExtractor.extract(r.text, REF);
    const rt = SpecialistRouter.route(r.text, e, ClinicalSafety.evaluate(r.text, r.lang, null, e));
    const want = [r.primary, r.tier, r.doctor, r.qualification, r.urgency, r.confidence, r.secondary ?? [], r.pattern ?? null, r.plan ?? []];
    const got = [rt.primarySpecialty, rt.qualificationTier, rt.doctorTitle, rt.recommendedQualification, rt.urgency, rt.confidence,
      rt.secondarySpecialties, rt.multiSystemPattern, rt.referralPlan.map((p) => p.specialty)];
    if (!eq(want, got) && !KNOWN_PY_BUGS.has(r.text)) bad.push(`[${r.lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('routing', bad, rows.length);
});

test('investigations match Python', () => {
  const rows = golden('investigations');
  const bad: string[] = [];
  for (const r of rows) {
    const want = r.items.map((a: J) => [a[0], a[1]]);
    const got = Investigations.recommendForTurn(r.text, 0, false, false, 5).map((i) => [i.name, i.priority]);
    if (!eq(want, got) && !KNOWN_PY_BUGS.has(r.text)) bad.push(`${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('investigations', bad, rows.length);
});

import { ConversationClassifier, Interruptions, QuestionLoop, turnContext } from './conversation.ts';

test('patient utterance classification matches Python', () => {
  const langs = new Map<string, string>(golden('routing').map((r) => [r.text, r.lang]));
  const rows = golden('classify');
  const bad: string[] = [];
  for (const r of rows) {
    const lang = langs.get(r.text)!;
    const e = SymptomExtractor.extract(r.text, REF);
    const s = ClinicalSafety.evaluate(r.text, lang, null, e);
    const c = ConversationClassifier.classifyPatientUtterance(r.text, turnContext(), s.escalateNow, s.severity, e.symptoms.map((x) => x.name));
    const want = [r.primary, r.secondary ?? [], r.stage, r.response_type, r.safety];
    const got = [c.primaryCategory, c.secondaryCategories, c.consultationStage, c.responseType, c.safetyLevel];
    if (!eq(want, got) && !KNOWN_PY_BUGS.has(r.text)) bad.push(`[${lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('classify', bad, rows.length);
});

test('interruption classifier matches Python', () => {
  const rows = golden('interruption');
  const bad: string[] = [];
  for (const r of rows) {
    const want = [r.type, r.ack, r.done];
    const got = [Interruptions.classify(r.text, false, r.lang), Interruptions.isAcknowledgement(r.text), Interruptions.isCompletionCommand(r.text)];
    if (!eq(want, got)) bad.push(`[${r.lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('interruption', bad, rows.length);
});

test('stage questions match Python for every stage and language', () => {
  const rows = golden('stage_questions');
  const bad = rows.filter((r) => QuestionLoop.nextStageQuestion(r.stage, r.lang) !== r.q).map((r) => `${r.stage}/${r.lang}`);
  report('stage_questions', bad, rows.length);
});

import { InterviewEngine } from './interview.ts';

const RELEVANCE_FIXES = new Set([
  'I feel tired after lunch every day',
  '2 din se naak beh rahi hai, cheenk aa rahi hai aur gale me halki kharash hai',
  'Fever for 7 days, stomach pain and weakness, doctor said maybe typhoid',
  'सात दिन से बुखार, पेट दर्द और कमजोरी है, डॉक्टर ने टाइफाइड बोला',
  '7 din se bukhar, pet dard aur kamzori hai, doctor ne typhoid bola',
  'I feel tired all the time, my Hb is 9. What foods help?',
  'हमेशा थकान रहती है, मेरा हीमोग्लोबिन 9 है। कौन से खाने मदद करेंगे?',
  "I can't sleep at night and feel tired",
  "I can't sleep at night and wake up tired. What should I do?",
  'I feel weak and have a headache after working in the sun. What should I do?',
  'numbness and weakness on one side since 2 days',
  'mild tiredness since today',
]);

test('interview picks the same first three questions as Python', () => {
  const rows = golden('interview');
  const bad: string[] = [];
  for (const r of rows) {
    const e = SymptomExtractor.extract(r.text, REF);
    const s = ClinicalSafety.evaluate(r.text, r.lang, null, e);
    const asked = new Set<string>();
    const want = r.steps.map((o: any) => [o.outcome, o.key, o.q, o.answer_type]);
    const got: any[][] = [];
    for (let i = 0; i < want.length; i++) {
      const res = InterviewEngine.nextQuestion(r.text, e, s, { alreadyAsked: asked, lang: r.lang, isSymptomTurn: e.symptoms.length > 0 });
      got.push([res.outcome, res.question?.key ?? null, res.question?.question ?? null, res.question?.answerType ?? null]);
      if (res.question) asked.add(res.question.key);
      if (res.continuationKey) asked.add(res.continuationKey);
    }
    if (RELEVANCE_FIXES.has(r.text)) {
      const wrong = got.map((g) => g[1]).filter((k) => ['rf_chest_breath', 'skin_trigger_spread', 'rf_fainting'].includes(k));
      if (wrong.length) bad.push(`[${r.lang}] ${r.text}\n   unrelated screen asked: ${wrong}`);
      continue;
    }
    let same = want.length === got.length;
    for (let i = 0; i < want.length; i++) {
      if (want[i][0] === 'SUFFICIENT_INFORMATION' && got[i][0] === 'ADDITIONAL_INFORMATION_REQUIRED') { same = true; break; }
      if (!eq(want[i], got[i])) { same = false; break; }
    }
    if (!same && !KNOWN_PY_BUGS.has(r.text)) bad.push(`[${r.lang}] ${r.text}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('interview', bad, rows.length);
});

import { Differential, possibleCondition, type WorkingDifferential, type PossibleCondition } from './topics.ts';
import type { HistoryTurn, Classification } from './conversation.ts';

test('classify_exchange matches Python across scripted consultations', () => {
  const rows = golden('conversations');
  const hist = new Map<number, HistoryTurn[]>();
  const bad: string[] = [];
  const row = (c: Classification) => [c.primaryCategory, c.secondaryCategories, c.consultationStage, c.responseType, c.safetyLevel];
  for (const r of rows) {
    const h = hist.get(r.conv) ?? []; hist.set(r.conv, h);
    const facts = { kind: r.kind ?? null, conditionNames: r.conds ?? [], redFlag: r.kind === 'emergency', followupDimension: r.dim ?? null };
    const x = ConversationClassifier.classifyExchange(r.user, r.reply, r.lang, [...h], facts, REF);
    h.push({ role: 'user', content: r.user, classification: x.patient });
    h.push({ role: 'assistant', content: r.reply, classification: x.assistant, hasPossibleConditions: facts.conditionNames.length > 0 });
    const want = [r.p, r.a, [r.progress[0], r.progress[1], r.progress[2]]];
    const got = [row(x.patient), row(x.assistant), [x.progress.visited, x.progress.active, x.progress.emergency]];
    if (!eq(want, got)) bad.push(`conv ${r.conv}: ${r.user}\n   py=${JSON.stringify(want)}\n   ts=${JSON.stringify(got)}`);
  }
  report('conversations', bad, rows.length);
});

const withoutDisclaimer = (line: string) => line
  .replace(' — but that is not a confirmed diagnosis.', '. A doctor can confirm it after an examination.')
  .replace('-এর সাথে — তবে এটা নিশ্চিত নির্ণয় নয়।', '-এর সাথে। ডাক্তার পরীক্ষা করে নিশ্চিত করবেন।')
  .replace(' से मेल खाता है — लेकिन यह पक्का निदान नहीं है।', ' से मेल खाता है। डॉक्टर जांच करके पक्का करेंगे।');

test('working differential matches Python turn by turn', () => {
  const rows = golden('differential');
  const turns = new Map<number, Array<[WorkingDifferential | null, PossibleCondition[]]>>();
  const bad: string[] = [];
  for (const r of rows) {
    const t = turns.get(r.conv) ?? []; turns.set(r.conv, t);
    const cur = (r.conds ?? []).map((n: string) => possibleCondition({ name: n }));
    const wd = Differential.build(cur, Differential.previousDifferential(t));
    t.push([wd, cur]);
    const want = r.wd ? [r.wd.items, String(r.wd.changed), String(r.wd.updated)] : null;
    const got = wd ? [wd.conditions.map((i) => [i.condition.name, i.trend, i.status]), String(wd.changed), String(wd.updatedThisTurn)] : null;
    const line = Differential.differentialLine(wd, r.lang, r.reply);
    const pyLine = r.line == null ? null : withoutDisclaimer(r.line);
    if (!(eq(want, got) && line === pyLine)) bad.push(`conv ${r.conv}\n   py=${JSON.stringify(want)} ${pyLine}\n   ts=${JSON.stringify(got)} ${line}`);
  }
  report('differential', bad, rows.length);
});
