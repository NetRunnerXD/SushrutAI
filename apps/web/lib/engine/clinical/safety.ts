// Port of Safety.kt: red_flags.py and clinical_safety.py::evaluate_safety. Runs before any model call.
import * as S from './data/safetyData.ts';
import type { Rule } from './data/model.ts';
import { Rx, rx, nfc } from './rx.ts';
import { distinct, lastOrNull, maxBy, sortedBy } from './kt.ts';
import type { Extraction } from './extract.ts';

export interface RedFlagResult {
  triggered: boolean;
  rules: string[];
  kind: string | null;
  messages: string[];
  callNumbers: string[];
}

const TELE_MANAS = '14416';
const SEVERITY = new Map<string, number>([['emergency', 3], ['mental_health', 3], ['urgent', 2]]);
const sev = (k: string) => SEVERITY.get(k)!;

const CLAUSE_END = rx('(?i)[.!?;।]|\\bbut\\b|\\bhowever\\b');
const DENY_CUE = rx("(?i)(?:\\b(?:no|not|never|without|neither|nor|denies|denied|(?:do|does|did|have|has|had|am|is|are|was|were)n'?t|do\\s+not|did\\s+not|have\\s+not)\\b|নেই|নাই|नहीं)");
const DENY_BLOCK = rx("(?i)\\b(?:i|i'?m|me|my|but|yes|though|however|except|although|still|now|sure|only|just|stop|stopping|relief|better|worse|anymore|until|because|so)\\b");
const NOT_DENIAL_AFTER = rx('(?i)^[^.!?;]{0,25}\\b(?:like\\s+this|this\\s+bad|so\\s+bad|before|until)\\b');

export function deniedInClause(text: string, start: number, end: number = start): boolean {
  if (NOT_DENIAL_AFTER.containsMatchIn(text.substring(end))) return false;
  const before = text.substring(0, start);
  const lastEnd = lastOrNull(CLAUSE_END.findAll(before));
  const clause = lastEnd ? before.substring(lastEnd.end()) : before;
  const cue = lastOrNull(DENY_CUE.findAll(clause));
  if (!cue) return false;
  const between = clause.substring(cue.end());
  return between.length <= 80 && !DENY_BLOCK.containsMatchIn(between);
}

function hasPositiveMatch(text: string, pats: Rx[]): boolean {
  for (const p of pats) {
    for (const m of p.findAll(text)) {
      const pre = text.substring(Math.max(0, m.start() - 32), m.start());
      const post = text.substring(m.end(), Math.min(text.length, m.end() + 20));
      if (S.NEG_PRE.containsMatchIn(pre) || S.NEG_POST.find(post)?.start() === 0 || deniedInClause(text, m.start(), m.end())) continue;
      return true;
    }
  }
  return false;
}

export const RedFlags = {
  TELE_MANAS,
  deniedInClause,
  check(text: string | null | undefined, lang = 'en', ageYears: number | null = null): RedFlagResult {
    const t = nfc(text ?? '');
    const hits: Rule[] = S.RULES.filter((r) => hasPositiveMatch(t, r.patterns));
    if (ageYears != null && ageYears < 0.25 && S.INFANT_FEVER.containsMatchIn(t)) {
      hits.push({ id: 'infant_fever', kind: 'emergency', patterns: [], requiresAll: [],
        messageEn: 'Any fever in a baby under 3 months needs a doctor immediately. Go to the nearest hospital or call 108.',
        messageHi: '3 महीने से छोटे शिशु में कोई भी बुखार — तुरंत अस्पताल जाएँ या 108 पर कॉल करें।' });
    }
    if (!hits.length) return { triggered: false, rules: [], kind: null, messages: [], callNumbers: [] };
    const numbers: string[] = [];
    for (const r of hits) {
      const nums = r.kind === 'mental_health' ? [TELE_MANAS, '112'] : ['108', '112'];
      for (const n of nums) if (!numbers.includes(n)) numbers.push(n);
    }
    const kind = maxBy(hits, (h) => sev(h.kind)).kind;
    let messages = hits.map((r) => (lang === 'hi' ? r.messageHi : r.messageEn));
    const lead = S.LEAD.get(lang);
    if (lead) {
      const kinds = distinct(sortedBy(hits, (h) => -sev(h.kind)).map((h) => h.kind));
      messages = [...kinds.map((k) => lead.get(k)!), ...messages];
    }
    return { triggered: true, rules: hits.map((h) => h.id), kind, messages, callNumbers: numbers };
  },
};

export interface SafetyAssessment {
  escalateNow: boolean;
  severity: string; // emergency | mental_health | urgent | routine_uncertain
  interruptQuestioning: boolean;
  ruleIds: string[];
  messages: string[];
  callNumbers: string[];
  positiveFindings: string[];
  negativeFindings: string[];
  unknownFindings: string[];
  notAssessed: string[];
}

const EMERGENCY_SYMPTOM_TAG = new Map<string, string>([
  ['chest pain', 'cardiac_chest_pain'], ['shortness of breath', 'breathing'], ['fainting', 'unconscious_seizure'],
]);

export const ClinicalSafety = {
  evaluate(text: string, lang = 'en', ageYears: number | null = null, extraction: Extraction | null = null,
    answeredNegatives: string[] = []): SafetyAssessment {
    const rf = RedFlags.check(text, lang, ageYears);
    const rules = [...rf.rules];
    const messages = [...rf.messages];
    let numbers = [...rf.callNumbers];
    let severity = rf.kind && ['emergency', 'mental_health', 'urgent'].includes(rf.kind) ? rf.kind : 'routine_uncertain';
    const positives: string[] = [];
    const negatives = [...answeredNegatives];
    const unknowns: string[] = [];

    if (extraction) {
      for (const sx of extraction.symptoms) {
        positives.push(sx.name);
        const tag = EMERGENCY_SYMPTOM_TAG.get(sx.name);
        if (tag && !rules.includes(tag)) {
          rules.push(tag);
          if (rf.kind !== 'urgent' || sx.name === 'fainting') {
            severity = 'emergency';
            if (!numbers.length) numbers = ['108', '112'];
            if (!messages.length) {
              messages.push(S.LEAD.get(lang)?.get('emergency')
                ?? 'Possible emergency warning sign detected. Please call 108 / 112 or seek emergency care immediately.');
            }
          }
        }
        if (sx.severity === 'unknown') unknowns.push(`${sx.name} severity`);
        if (sx.temporal.isTemporalUncertain) unknowns.push(`${sx.name} onset/duration`);
      }
      extraction.negatedSymptoms.forEach((s) => negatives.push(s.name));
      for (const vm of extraction.vitals) {
        if (vm.type === 'spo2' && vm.value < 90) {
          rules.push('critical_hypoxia'); severity = 'emergency'; numbers = ['108', '112'];
          messages.push(lang === 'bn' ? 'এটি জরুরি অবস্থা হতে পারে — অক্সিজেন খুব কম। এখনই 108 বা 112 নম্বরে ফোন করুন।'
            : 'Very low oxygen reading (<90%). Call 108 / 112 or go to emergency care immediately.');
        } else if (vm.type === 'temp' && vm.value >= 40.0) {
          rules.push('hyperpyrexia'); if (severity !== 'emergency') severity = 'urgent';
          if (!numbers.length) numbers = ['108', '112'];
          messages.push(lang === 'bn' ? 'খুব বেশি জ্বর (≥40°C / 104°F) — আজই জরুরি ডাক্তার দেখান।'
            : 'Very high fever (≥40°C / 104°F) needs urgent medical evaluation today.');
        } else if (vm.type === 'bp_sys' && vm.value >= 180) {
          rules.push('hypertensive_crisis'); severity = 'emergency'; numbers = ['108', '112'];
          messages.push(lang === 'bn' ? 'রক্তচাপ অত্যন্ত বেশি (≥180 mmHg) — এখনই জরুরি চিকিৎসা নিন বা 108/112-এ কল করুন।'
            : 'Dangerously high blood pressure (≥180 systolic). Seek emergency care immediately or call 108 / 112.');
        }
      }
    }
    const negSet = new Set(negatives.map((n) => n.toLowerCase()));
    const notAssessed = S.CORE_EMERGENCY_DOMAINS
      .filter(([id, desc]) => !rules.includes(id) && !desc.toLowerCase().split(' ').some((w) => negSet.has(w)))
      .map(([, desc]) => desc);
    const escalate = severity === 'emergency' || severity === 'mental_health';
    return {
      escalateNow: escalate, severity, interruptQuestioning: escalate,
      ruleIds: distinct(rules), messages: distinct(messages), callNumbers: distinct(numbers),
      positiveFindings: distinct(positives), negativeFindings: distinct(negatives),
      unknownFindings: distinct(unknowns), notAssessed,
    };
  },
};
