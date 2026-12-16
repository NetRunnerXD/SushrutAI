// Port of DiagnosticFlow.kt: whether a turn needs diagnostic questioning, the Diagnose depth, and when to conclude.
import * as D from './data/classificationData.ts';
import type { Extraction } from './extract.ts';
import type { Classification } from './conversation.ts';
import type { InterviewMemory } from './interview.ts';
import type { PossibleCondition } from './topics.ts';

const f = Math.fround; // Kotlin Float arithmetic
const clamp = (x: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, x));

export type DiagnosticIntent = 'SYMPTOMS_DIAGNOSTIC_NEEDED' | 'GENERAL_HEALTH_QUERY' | 'CONVERSATION';
export interface DiagnosticClassification {
  intent: DiagnosticIntent; score: number; threshold: number; triggersQuestioning: boolean; hasNewSymptoms: boolean;
}

const BROAD_SYMPTOM_RX = new RegExp(
  '\\b(?:thirst\\w*|urinat\\w*|urine|peeing|uti|polyuria|polydipsia|dysuria|fatigue|tired\\w*|weak\\w*|dizz\\w*|' +
  'nausea|vomit\\w*|diarrh\\w*|constipat\\w*|bloat\\w*|heartburn|reflux|jaundice|' +
  'itch\\w*|burn\\w*|swell\\w*|blur\\w*|numb\\w*|tingl\\w*|tremor\\w*|seizure\\w*|faint\\w*|' +
  'weight\\s+(?:loss|gain)|appetite|sweat\\w*|palpitation\\w*|breathless\\w*|wheez\\w*|' +
  'rash|hives|bleed\\w*|bruis\\w*|discharge|period\\w*|cramp\\w*|cough|fever|chills|' +
  'pain|ache|aching|sore|stiff\\w*|lump|ulcer\\w*|insomnia|anxiet\\w*|depress\\w*)\\b', 'gi');
const PERSONAL_COMPLAINT_RX = new RegExp(
  "\\b(?:i(?:'ve| have| am|'m)?\\s+(?:been|having|feeling|experiencing|noticing|getting|suffering)|" +
  'feeling\\s+(?:unusually|very|quite|really|so|weak|sick|unwell)|' +
  "is\\s+something\\s+wrong\\s+with\\s+me|what(?:'s|\\s+is)\\s+wrong\\s+with\\s+me|" +
  'for\\s+the\\s+past\\s+(?:few\\s+)?(?:days?|weeks?|months?)|unusually|frequently|constantly)\\b', 'i');

export const DiagnosticClassifier = {
  BASE_THRESHOLD: f(0.35),
  POST_CONCLUSION_THRESHOLD: f(0.78),

  classify(text: string, patient: Classification, extraction: Extraction, knownSymptoms: string[],
    currentlyQuestioning: boolean, afterConclusion: boolean, isSmallTalk: boolean): DiagnosticClassification {
    const threshold = afterConclusion ? DiagnosticClassifier.POST_CONCLUSION_THRESHOLD : DiagnosticClassifier.BASE_THRESHOLD;
    if (isSmallTalk && !currentlyQuestioning)
      return { intent: 'CONVERSATION', score: 0, threshold, triggersQuestioning: false, hasNewSymptoms: false };
    const t = text.trim();
    const low = t.toLowerCase();
    const knownSet = new Set(knownSymptoms.map((s) => s.toLowerCase()));
    const extractedNames = [...new Set(extraction.symptoms.map((s) => s.name.toLowerCase()))];
    const newSymptoms = extractedNames.filter((n) => !knownSet.has(n));
    const hasNew = newSymptoms.length > 0;
    if (currentlyQuestioning && !isSmallTalk)
      return { intent: 'SYMPTOMS_DIAGNOSTIC_NEEDED', score: 1, threshold: DiagnosticClassifier.BASE_THRESHOLD, triggersQuestioning: true, hasNewSymptoms: hasNew };

    const broadMatches = new Set([...low.matchAll(BROAD_SYMPTOM_RX)].map((m) => m[0].toLowerCase())).size;
    const hasSymptomCue = D.SYMPTOM_RX.containsMatchIn(low) || broadMatches > 0;
    const hasPersonalFrame = D.FIRST_PERSON_RX.containsMatchIn(t) && PERSONAL_COMPLAINT_RX.test(low);

    let score = 0;
    if (newSymptoms.length) score += Math.min(f(0.65), f(0.45) + f(0.15) * (newSymptoms.length - 1));
    else if (extractedNames.length) score += f(0.30);
    if (broadMatches >= 2) score += f(0.50);
    else if (hasSymptomCue) score += f(0.35);
    else if (hasPersonalFrame) score += f(0.40);
    if (D.CHARACTERIZATION_RX.containsMatchIn(t)) score += f(0.15);
    if (D.EMERGENCY_RX.containsMatchIn(low)) score += f(0.20);
    const bare = !hasSymptomCue && !hasPersonalFrame && extractedNames.length === 0;
    switch (patient.primaryCategory) {
      case 'SYMPTOM_REPORTING': case 'EMERGENCY_ASSESSMENT': score += f(0.25); break;
      case 'CLINICAL_QUESTIONING': case 'POSSIBLE_CONDITIONS': if (D.FIRST_PERSON_RX.containsMatchIn(t) || hasSymptomCue) score += f(0.20); break;
      case 'GENERAL_HEALTH_QUERY': case 'PATIENT_EDUCATION': case 'TREATMENT_MEDICATION': if (bare) score -= f(0.30); break;
      case 'CONVERSATION': if (bare) score -= f(0.40); break;
    }
    if (afterConclusion && !hasNew) score -= f(0.25);
    const clamped = f(clamp(score, 0, 1));
    const triggers = clamped >= threshold;
    const intent: DiagnosticIntent = triggers ? 'SYMPTOMS_DIAGNOSTIC_NEEDED' : patient.primaryCategory === 'CONVERSATION' ? 'CONVERSATION' : 'GENERAL_HEALTH_QUERY';
    return { intent, score: clamped, threshold, triggersQuestioning: triggers, hasNewSymptoms: hasNew };
  },
};

export interface DiagnoseDepth { code: string; questions: number }
export const DIAGNOSE_DEPTHS: DiagnoseDepth[] = [{ code: 'short', questions: 5 }, { code: 'medium', questions: 10 }, { code: 'long', questions: 15 }];
export const DEFAULT_DEPTH = DIAGNOSE_DEPTHS[1];
export const diagnoseDepthOf = (code: string | null | undefined): DiagnoseDepth => DIAGNOSE_DEPTHS.find((d) => d.code === code) ?? DEFAULT_DEPTH;

export interface ComplexityWindow { minQuestions: number; maxQuestions: number; level: string }
export interface ConvergenceDecision {
  shouldConclude: boolean; readiness: number; slotCoverage: number; margin: number; streak: number;
  nextTopCondition: string | null; window: ComplexityWindow;
}

const SYSTEMIC = new Set(['fever', 'dizziness', 'chest pain', 'shortness of breath', 'fatigue', 'headache', 'abdominal pain']);
const likelihoodWeight = (l: string | null | undefined) =>
  ({ high: f(0.85), moderate: f(0.50), low: f(0.20) } as Record<string, number>)[l?.toLowerCase() ?? ''] ?? f(0.40);

export const DifferentialConvergence = {
  MIN_QUESTIONS: 3,
  MAX_QUESTIONS: 14,
  READINESS_THRESHOLD: f(0.72),

  complexityWindow(all: Extraction, memory: InterviewMemory, emergency: boolean, depth: DiagnoseDepth | null = null): ComplexityWindow {
    const adaptive = DifferentialConvergence.adaptiveWindow(all, memory, emergency);
    if (!depth) return adaptive;
    const max = depth.questions;
    const slack = adaptive.level === 'simple' ? Math.trunc(max / 5) : adaptive.level === 'moderate' ? 1 : 0;
    return { minQuestions: Math.max(max - slack, 1) + 1, maxQuestions: max + 1, level: adaptive.level };
  },

  adaptiveWindow(all: Extraction, memory: InterviewMemory, emergency: boolean): ComplexityWindow {
    const symCount = new Set(all.symptoms.map((s) => s.name)).size;
    const comorb = memory.knownConditions.length > 0 || memory.knownMedications.length > 0 || all.history.length > 0 || all.medications.length > 0;
    const systemic = all.symptoms.some((s) => SYSTEMIC.has(s.name));
    if (emergency || symCount >= 3 || (symCount >= 2 && comorb)) return { minQuestions: 7, maxQuestions: 14, level: 'complex' };
    if (symCount >= 2 || systemic || comorb) return { minQuestions: 5, maxQuestions: 11, level: 'moderate' };
    return { minQuestions: 3, maxQuestions: 8, level: 'simple' };
  },

  slotCoverage(all: Extraction, memory: InterviewMemory, askedKeys: Set<string>, profileAge: boolean, profileSex: boolean): number {
    const k = [...askedKeys];
    const anyKey = (...parts: string[]) => k.some((key) => parts.some((p) => key.includes(p)));
    const slots = [
      memory.activeSymptomsHaveDuration || all.symptoms.some((s) => s.temporal.durationText != null) || anyKey('duration', 'onset'),
      memory.activeSymptomsHaveSeverity || all.symptoms.some((s) => s.severity !== 'unknown' || !!s.functionalImpact) || anyKey('severity'),
      memory.activeSymptomTriggers.length > 0 || anyKey('trigger', 'location', 'character', 'pattern'),
      all.symptoms.length >= 2 || anyKey('assoc', 'red_flag'),
      memory.knownConditions.length > 0 || all.history.length > 0 || anyKey('pmh', 'chronic', 'previous'),
      memory.knownMedications.length > 0 || all.medications.length > 0 || anyKey('med'),
      profileAge || profileSex || anyKey('age', 'gender'),
    ];
    return f(slots.filter(Boolean).length / slots.length);
  },

  groundedMargin(conditions: PossibleCondition[], all: Extraction, userTexts: string[]): number {
    if (!conditions.length) return 0;
    const corpus = [...userTexts, ...all.symptoms.map((s) => s.name), ...all.history.map((h) => h.normalizedName)].join(' ').toLowerCase();
    const scored = conditions.map((c) => {
      const base = likelihoodWeight(c.likelihood);
      const ratio = c.supporting.length === 0 ? f(0.7) : f(c.supporting.filter((claim) => {
        const tokens = claim.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((w) => w.length >= 4);
        return tokens.length === 0 || tokens.some((w) => corpus.includes(w));
      }).length / c.supporting.length);
      const penalty = Math.min(f(c.against.length * f(0.08)), f(0.25));
      return f(clamp(base * (f(0.4) + f(0.6) * ratio) - penalty, 0, 1));
    }).sort((a, b) => b - a);
    return f(clamp(scored[0] - (scored[1] ?? 0), 0, 1));
  },

  evaluate(p: {
    questionsAsked: number; all: Extraction; memory: InterviewMemory; askedKeys: Set<string>; profileAge: boolean; profileSex: boolean;
    userTexts: string[]; hiddenConditions: PossibleCondition[]; lastTopCondition: string | null; lastStreak: number;
    modelReadyToConclude: boolean; patientDeclined: boolean; emergency?: boolean; depth?: DiagnoseDepth | null;
  }): ConvergenceDecision {
    const window = DifferentialConvergence.complexityWindow(p.all, p.memory, p.emergency ?? false, p.depth ?? null);
    const cSlots = DifferentialConvergence.slotCoverage(p.all, p.memory, p.askedKeys, p.profileAge, p.profileSex);
    const margin = DifferentialConvergence.groundedMargin(p.hiddenConditions, p.all, p.userTexts);
    const topName = p.hiddenConditions[0]?.nameEn?.trim().toLowerCase() || null;
    const streak = topName == null ? 0 : topName === p.lastTopCondition ? p.lastStreak + 1 : 1;
    const stability = Math.min(1, streak / 2);
    const readiness = f(clamp(f(0.40) * cSlots + f(0.35) * margin + f(0.25) * stability, 0, 1));
    const shouldConclude = p.patientDeclined ? true
      : p.questionsAsked >= window.maxQuestions ? true
        : p.questionsAsked < window.minQuestions ? false
          : readiness >= DifferentialConvergence.READINESS_THRESHOLD && p.modelReadyToConclude;
    return { shouldConclude, readiness, slotCoverage: cSlots, margin, streak, nextTopCondition: topName, window };
  },
};
