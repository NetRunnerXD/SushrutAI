// Port of LiveTriage.kt: the phone's own cards and next question for a live (voice) talk, plus CardDiff, which
// decides which cards are news on a turn.
import { ConsultationEngine, type Prepared } from './consultationEngine.ts';
import { Prompts, type DeviceFacts } from './ai.ts';
import type { DoctorCard, TestDto, TurnCards } from './models.ts';

export interface Lists { conditions: string[]; selfCare: string[]; watchFor: string[] }
export interface LiveTurn { question: string | null; cards: TurnCards; note: string; emergency: boolean }

const KNOWN = [
  'tension headache', 'migraine', 'sinusitis', 'common cold', 'viral fever', 'flu', 'influenza', 'dengue', 'malaria',
  'typhoid', 'covid-19', 'throat infection', 'tonsillitis', 'pharyngitis', 'bronchitis', 'pneumonia', 'asthma',
  'allergic rhinitis', 'allergy', 'acid reflux', 'gastritis', 'acidity', 'gerd', 'indigestion', 'food poisoning',
  'gastroenteritis', 'irritable bowel syndrome', 'constipation', 'urinary tract infection', 'uti', 'kidney stone',
  'dehydration', 'anaemia', 'anemia', 'low blood pressure', 'high blood pressure', 'hypertension', 'diabetes',
  'low blood sugar', 'thyroid', 'hypothyroidism', 'vitamin d deficiency', 'vitamin b12 deficiency', 'vertigo',
  'inner ear problem', 'muscle strain', 'sprain', 'arthritis', 'osteoarthritis', 'gout', 'sciatica', 'slipped disc',
  'eye strain', 'conjunctivitis', 'ear infection', 'skin allergy', 'eczema', 'fungal infection', 'anxiety', 'stress',
  'depression', 'insomnia', 'heat exhaustion', 'jaundice', 'hepatitis', 'piles', 'period pain', 'pcos', 'pcod',
];
const LINKED = /\b(?:linked to|caused by|due to|could be|may be|might be|can be|sounds like|suggests?|such as|like)\s+(?:an?\s+|the\s+)?([^.!?;:]{3,80})/gi;
const CARE = /\b(rest|drink|fluids?|water|ors|warm|cold compress|ice|steam|gargle|salt water|sleep|avoid|elevate|light meals?|small meals?|hydrated|stretch|posture|screen|dark room|wash|keep (?:it|the area) clean)\b|বিশ্রাম|জল|পানি|आराम|पानी/i;
const WATCH = /\b(if (?:you|it|the|there|your)[^.!?]{0,60}(?:worse|severe|faint|vomit|blood|confus|stiff neck|high fever|doesn'?t (?:go|get|improve)|persist|spread|numb|weak)|warning signs?|go to (?:a |the )?hospital|emergency|call 10[28]|call 112)/i;
const DOCTORISH = /\b(doctor|specialist|physician|neurologist|cardiologist|test|scan|x-ray|mri)\b/i;
const esc = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
const sentences = (t: string) => t.split(/(?<=[.!?।])\s+|\n+/u).map((s) => s.trim()).filter(Boolean);
const norm = (s: string) => s.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
const title = (s: string) => (s.length <= 4 ? s.toUpperCase() : s[0].toUpperCase() + s.slice(1));
const trimEnd = (s: string) => s.replace(/[. ]+$/, '');

export const LiveTriage = {
  fromTranscript(spoken: string): Lists {
    const text = spoken.trim();
    if (!text) return { conditions: [], selfCare: [], watchFor: [] };
    const low = text.toLowerCase();
    const found = new Set<string>();
    for (const k of KNOWN) if (new RegExp(`(?<![\\p{L}])${esc(k)}(?![\\p{L}])`, 'u').test(low)) found.add(k);
    for (const m of text.matchAll(LINKED)) {
      for (const item of LiveTriage.splitItems(m[1].replace(/\s+(?:or|and|,)\s+/g, ', '))) {
        const k = item.toLowerCase().trim();
        const hit = KNOWN.find((it) => it === k || (k.endsWith(it) && k.length - it.length <= 6));
        if (hit) found.add(hit);
      }
    }
    const f = [...found];
    const conditions = f.filter((c) => !f.some((o) => o !== c && o.includes(c)))
      .filter((c) => !(c === 'anemia' && found.has('anaemia')))
      .sort((a, b) => { const ia = low.indexOf(a), ib = low.indexOf(b); return (ia < 0 ? 1e9 : ia) - (ib < 0 ? 1e9 : ib); })
      .slice(0, 4).map(title);
    const all = sentences(text).filter((s) => !s.endsWith('?') && !s.endsWith('？'));
    const watchFor = all.filter((s) => WATCH.test(s)).slice(0, 3).map((s) => trimEnd(s).slice(0, 140));
    const selfCare = all.filter((s) => CARE.test(s) && !WATCH.test(s) && !DOCTORISH.test(s)).slice(0, 4).map((s) => trimEnd(s).slice(0, 140));
    return { conditions, selfCare, watchFor };
  },
  merge: (tool: Lists | null, fb: Lists): Lists => ({
    conditions: tool?.conditions?.length ? tool.conditions : fb.conditions,
    selfCare: tool?.selfCare?.length ? tool.selfCare : fb.selfCare,
    watchFor: tool?.watchFor?.length ? tool.watchFor : fb.watchFor,
  }),
  splitItems: (raw: string): string[] => [...new Set(raw.split(/\n|;|•|·|,(?![^()]*\))|\s+-\s+/u)
    .map((it) => it.trim().replace(/^-/, '').replace(/^\d+[.)]\s*/, '').trim().replace(/^["'. ]+|["'. ]+$/g, ''))
    .filter((it) => it.length >= 2))],
  turn(p: Prepared, previous: TurnCards | null, style = 'direct'): LiveTurn {
    const cards = ConsultationEngine.early(p, previous);
    const req = p.aiRequest(style);
    const asked = [...new Set(p.input.history.filter((t) => t.role === 'assistant').map((t) => t.cards?.question?.text).filter((x): x is string => x != null))].slice(-8);
    const n = req.facts.nextQuestion;
    const q = req.facts.allowFollowUpQuestion && n != null && !asked.some((a) => norm(a) === norm(n)) ? n : null;
    return { question: q, cards, note: LiveTriage.contextNote({ ...req.facts, nextQuestion: q }, asked, req.symptomatic), emergency: p.safety.escalateNow };
  },
  contextNote(f: DeviceFacts, asked: string[], symptomatic: boolean): string {
    const l: string[] = ['APP CONTEXT — a silent update from the app. Do not reply to this message and do not read it aloud.'];
    if (f.symptoms.length) l.push(`Current complaint (stay on it): ${f.symptoms.join(', ')}.`);
    if (asked.length) l.push(`Already asked and answered — never ask these again: ${asked.map((a) => `"${a}"`).join(' | ')}.`);
    if (f.allowDiagnosisAndCards && (f.doctor != null || f.tests.length)) {
      if (f.routingAlreadySaid) l.push('The doctor and tests were already told; do not mention them again unless asked.');
      else l.push(`Doctor to tell, exactly as given: ${f.doctor ?? '-'}${f.timing != null ? ` (${f.timing})` : ''}` + (f.tests.length ? `; tests: ${f.tests.join(', ')}` : '') + '.');
    } else if (f.phase === 'QUESTIONING') {
      l.push(`DIAGNOSTIC QUESTIONING PHASE (question ${f.questionsAsked + 1} of at most ${f.maxQuestions - 1}): Do NOT mention possible diseases, doctors, tests, or prohibited foods yet.`);
      l.push(Prompts.RELEVANCE_RULE.replace(/^- /, ''));
    }
    if (f.warning != null) l.push(`WARNING SIGN just confirmed: start by telling the person plainly, in one sentence: "${f.warning}"`);
    if (f.phase === 'CONCLUDED' || f.phase === 'POST_CONCLUSION') l.push('Diagnostic conclusion already reached: answer directly and ask NO questions.');
    else if (!symptomatic) l.push('This is a general question: answer it and ask nothing about symptoms.');
    else if (f.nextQuestion != null) l.push(`End your answer with exactly this one question, in natural words, and ask no other: "${f.nextQuestion}"`);
    else if (f.phase === 'QUESTIONING') l.push("Ask ONE focused, high-value question strictly relevant to the patient's symptoms to rule out competing causes. Never ask generic filler questions, and do NOT mention diseases, doctors, tests, or foods yet.");
    else l.push('Ask no new symptom question; offer one helpful next step instead.');
    return l.join('\n') + '\n';
  },
};

const RANK: Record<string, number> = { routine: 0, soon: 1, priority: 2, urgent: 3, emergency: 4 };
export const CardDiff = {
  board(prev: TurnCards | null, next: TurnCards | null): TurnCards | null {
    if (next == null) return prev;
    if (prev == null) return next;
    const sym = [...prev.symptoms, ...next.symptoms].reverse();
    const seen = new Set<string>();
    const or = <T>(a: T[], b: T[]) => (a.length ? a : b);
    return {
      ...prev, emergency: next.emergency,
      symptoms: sym.filter((s) => (seen.has(s.name) ? false : (seen.add(s.name), true))).reverse(),
      conditions: or(next.conditions, prev.conditions), doctor: next.doctor ?? prev.doctor, tests: or(next.tests, prev.tests),
      carePlan: or(next.carePlan, prev.carePlan), selfCare: or(next.selfCare, prev.selfCare), watchFor: or(next.watchFor, prev.watchFor),
      prohibitedFood: or(next.prohibitedFood, prev.prohibitedFood),
    };
  },
  doctorNews(now: DoctorCard | null, before: DoctorCard | null): boolean {
    if (now == null) return false;
    if (before == null) return true;
    if ((now.doctorTitle?.trim() ? now.doctorTitle : now.title) !== (before.doctorTitle?.trim() ? before.doctorTitle : before.title) || now.tier !== before.tier) return true;
    return (RANK[now.urgency] ?? 0) > (RANK[before.urgency] ?? 0);
  },
  testsNews: (now: TestDto[], before: TestDto[]) => { const b = new Set(before.map((t) => t.name)); return now.length > 0 && !now.every((t) => b.has(t.name)); },
  isUpdate: (now: TurnCards, before: TurnCards | null, doctor: boolean) => doctor
    ? before?.doctor != null && CardDiff.doctorNews(now.doctor, before.doctor)
    : (before?.tests?.length ?? 0) > 0 && CardDiff.testsNews(now.tests, before!.tests),
};
