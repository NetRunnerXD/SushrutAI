// Port of ConsultationEngine.kt: the on-device consultation turn. Safety first, extraction across the whole
// consultation, specialist and test routing, the interview's next question, classification and the cards.
import { ClinicalSafety } from '../clinical/safety.ts';
import { SymptomExtractor } from '../clinical/extract.ts';
import { LocalDateTime } from '../clinical/kt.ts';
import { SpecialistRouter, SpecialistKb, Investigations, patientContext } from '../clinical/routing.ts';
import { ConversationClassifier, QuestionLoop, classification, primaryLabel, stageLabel } from '../clinical/conversation.ts';
import { DiagnosticClassifier, DifferentialConvergence } from '../clinical/diagnosticFlow.ts';
import { InterviewEngine, SubjectContext, interviewMemory } from '../clinical/interview.ts';
import { Differential, QuestionTopics, possibleCondition } from '../clinical/topics.ts';
import * as RoutingData from '../clinical/data/routingData.ts';
import * as SpecialistData from '../clinical/data/specialistData.ts';
import { BodyPain } from './bodyPain.ts';
import { EngineText } from './engineText.ts';
import { Languages } from './languages.ts';
import { Opening, TOPIC_DESCRIBED, TOPIC_SLEEP_MOOD, TOPIC_SWEEP, type OpeningStep } from './opening.ts';
import { Persona } from './persona.ts';
import { Prompts, type AiRequest, type ModelAnswer } from './ai.ts';
import { SpokenSpecialist } from './spokenSpecialist.ts';
import {
  turnCards, profileFacts, type ChatTurn, type ClassificationDto, type ConditionDto, type ConsultationPhase, type ConsultationSummary,
  type DoctorCard, type EngineState, type ProfileFacts, type ProfileSuggestion, type QuestionCard, type TurnCards,
} from './models.ts';

/* eslint-disable @typescript-eslint/no-explicit-any */
type Any = any;

export interface TurnInput {
  text: string; lang: string; history: ChatTurn[]; state: EngineState; profile?: ProfileFacts; now?: Any;
  /** The person's chosen question budget (Settings → Diagnose); null keeps the complexity-adaptive window. */
  depth?: Any | null;
}
interface In { text: string; lang: string; history: ChatTurn[]; state: EngineState; profile: ProfileFacts; now: Any; depth: Any | null }
export interface TurnOutput {
  reply: string; cards: TurnCards; patientClassification: ClassificationDto; assistantClassification: ClassificationDto;
  state: EngineState; suggestions: ProfileSuggestion[]; emergency: boolean; routing: Any | null; investigations: Any[];
}

const SPLIT_SENT = /(?<=[.!?।])\s+/u;
const ROUTING_ASK = /\b(which|what|whom|who) (kind of )?(doctor|specialist)|\btests?\b|ডাক্তার|পরীক্ষা|डॉक्टर|जाँच|जांच/i;
const TODAY = /\btoday\b|within 24 hours|আজই|आज ही/i;
const NEGATION_CLAUSE_RX = /\b(?:no|not|without|never|none|neither|nor|don't have|do not have|didn't have|did not have|haven't had|hasn't had|denies|denied)\s+[^.;,!?\n]{1,60}/gi;
const FAMILY_HISTORY_CLAUSE_RX = /\b(?:family history of|my (?:father|mother|dad|mom|brother|sister|grandfather|grandmother|uncle|aunt)\s+(?:has|had|died of|suffers from))\s+[^.;,!?\n]{1,60}/gi;
const distinctByName = <T extends { name: string }>(xs: T[]) => { const s = new Set<string>(); return xs.filter((x) => (s.has(x.name) ? false : (s.add(x.name), true))); };
const eqi = (a: string | null | undefined, b: string | null | undefined) => (a ?? '').toLowerCase() === (b ?? '').toLowerCase();
const dur = (s: Any): string | null => s.temporal?.durationText ?? null;

export class Prepared {
  input!: In; text!: string; ext!: Any; safety!: Any; all!: Any; routing!: Any | null; tests!: Any[];
  history!: Any[]; patient!: Any; closing!: boolean; interview!: Any | null; askedKeys!: Set<string>;
  greetingTurn!: boolean; phaseForTurn!: ConsultationPhase; diagnostic!: Any | null; questionsAskedBefore!: number;
  memoryForConvergence!: Any; opening!: OpeningStep | null; openingAskedNext!: number; openingTopicNext!: string | null;
  thirdParty!: boolean; warnings!: string[]; newWarnings!: string[];

  constructor(f: Record<string, Any>) { Object.assign(this, f); }
  get openingWords(): [string, string | null] | null { return this.opening ? Opening.reply(this.opening, this.input.lang, this.thirdParty) : null; }
  get closerTurn() { return this.closing && !this.emergency; }
  get smallTalk() { return this.closerTurn || this.greetingTurn; }
  get emergency(): boolean { return this.safety.escalateNow; }
  get hasComplaint() { return this.all.symptoms.length > 0; }
  get routingAlreadySaid(): boolean {
    const now = Differential.routingSaidFor(this.routing, this.tests);
    if (!now) return false;
    const s = this.input.state;
    const before = s.routingSaidDoctor != null ? { doctor: s.routingSaidDoctor, tests: s.routingSaidTests, urgency: s.routingSaidUrgency } : null;
    return before != null && !Differential.changed(before as Any, now);
  }
  get asksAboutRouting() { return this.patient.primaryCategory === 'TESTS_INVESTIGATIONS' || ROUTING_ASK.test(this.text); }
  get wantsAi(): boolean {
    return !this.smallTalk && !(this.patient.primaryCategory === 'CONVERSATION' && (this.closing || !this.hasComplaint)) &&
      (this.opening == null || !Languages.hasEngineText(this.input.lang));
  }
  aiRequest(style = 'direct'): AiRequest {
    const window = DifferentialConvergence.complexityWindow(this.all, this.memoryForConvergence, this.safety.escalateNow, this.input.depth);
    const willHitMax = this.phaseForTurn === 'QUESTIONING' && this.questionsAskedBefore + 1 >= window.maxQuestions;
    const ow = this.openingWords;
    return {
      text: this.text, lang: this.input.lang, history: this.input.history, profile: this.input.profile, style,
      facts: {
        symptoms: distinctByName<Any>(this.all.symptoms).map((s) => EngineText.symptom(s.name, 'en') + (dur(s) != null ? ` (${dur(s)})` : '')),
        doctor: this.routing?.recommendedTitle ?? null, timing: this.routing?.consultTiming ?? null,
        tests: this.tests.filter((t) => t.priority !== 'Conditional').map((t) => t.name),
        nextQuestion: this.opening != null ? (ow?.[1] ?? null)
          : this.phaseForTurn === 'QUESTIONING' && !willHitMax ? (this.interview?.question?.question ?? null) : null,
        routingAlreadySaid: this.routingAlreadySaid,
        warning: this.newWarnings.length && !this.safety.escalateNow ? QuestionTopics.warningLine(this.newWarnings, 'en') : null,
        phase: this.phaseForTurn, questionsAsked: this.questionsAskedBefore,
        minQuestions: window.minQuestions, maxQuestions: window.maxQuestions,
        allowDiagnosisAndCards: willHitMax,
        allowFollowUpQuestion: this.opening != null ? ow?.[1] != null : this.phaseForTurn === 'QUESTIONING' && !willHitMax,
      },
      symptomatic: this.hasComplaint || this.phaseForTurn === 'QUESTIONING' || ow?.[1] != null,
    };
  }
}

function memory(all: Any, prior: string[], p: ProfileFacts): Any {
  return interviewMemory({
    answeredTexts: prior, activeSymptomNames: all.symptoms.map((s: Any) => s.name), activeSymptomTriggers: all.symptoms.flatMap((s: Any) => s.triggers),
    activeSymptomsHaveDuration: all.symptoms.some((s: Any) => dur(s) != null),
    activeSymptomsHaveSeverity: all.symptoms.some((s: Any) => s.severity !== 'unknown' || s.functionalImpact != null),
    knownMedications: p.medications, knownConditions: p.conditions,
    profileAge: p.ageYears != null, profileSex: p.sex != null, profileName: p.name != null, profileSmoking: p.smoking != null,
    ageYears: p.ageYears, sex: p.sex,
  } as Any);
}
const toHistory = (turns: ChatTurn[]): Any[] => turns.map((t) => ({
  role: t.role, content: t.text,
  classification: t.classification ? classification({
    speaker: t.role === 'user' ? 'patient' : 'assistant', primaryCategory: t.classification.primaryCategory,
    secondaryCategories: t.classification.secondaryCategories, consultationStage: t.classification.stage, responseType: t.classification.responseType,
    relatedSymptoms: t.classification.relatedSymptoms, safetyLevel: t.classification.safetyLevel, questionDimension: t.classification.questionDimension,
  } as Any) : null,
  hasPossibleConditions: (t.cards?.conditions?.length ?? 0) > 0,
}));
const toDto = (c: Any, lang: string): ClassificationDto => ({
  primaryCategory: c.primaryCategory, secondaryCategories: c.secondaryCategories, stage: c.consultationStage, responseType: c.responseType,
  safetyLevel: c.safetyLevel, relatedSymptoms: c.relatedSymptoms, questionDimension: c.questionDimension,
  primaryLabel: primaryLabel(c, lang), stageLabel: stageLabel(c, lang),
} as Any);
const doctorCard = (r: Any): DoctorCard => ({
  title: r.recommendedTitle, doctorTitle: r.doctorTitle, department: r.department, qualification: r.recommendedQualification,
  tier: r.qualificationTier, tierLabel: r.tierLabel, urgency: r.urgency, timing: r.consultTiming, confidence: r.confidence,
  why: r.whyAppropriate, alternative: r.alternative ? `${r.alternative.doctorTitle} — ${r.alternative.whenText}` : null,
  carry: r.carryToVisit, warningSigns: r.emergencyWarningSigns,
  glossary: r.qualificationGlossary instanceof Map ? Object.fromEntries(r.qualificationGlossary) : (r.qualificationGlossary ?? {}),
} as Any);
const stripNegatedClauses = (signal: string) =>
  signal.replace(NEGATION_CLAUSE_RX, ' ').replace(FAMILY_HISTORY_CLAUSE_RX, ' ').replace(/\s{2,}/g, ' ').trim();

function confirmedWarnings(history: ChatTurn[], text: string): [string[], string[]] {
  const all = new Set<string>();
  let pending: QuestionCard | null = null;
  for (const t of history) {
    if (t.role === 'assistant') pending = t.cards?.question ?? null;
    else if (t.role === 'user') {
      if (pending?.key?.startsWith('rf_')) for (const w of QuestionTopics.confirmed(pending.text, t.text)) all.add(w);
      pending = null;
    }
  }
  const now: string[] = pending?.key?.startsWith('rf_') ? [...QuestionTopics.confirmed(pending.text, text)] : [];
  const fresh = now.filter((w) => !all.has(w));
  return [[...new Set([...all, ...now])], fresh];
}
function warnCare(r: Any | null, warnings: string[], saf: Any): Any | null {
  if (r == null || !warnings.length || saf.escalateNow || r.urgency === 'emergency') return r;
  return { ...r, urgency: 'priority', consultTiming: 'See a doctor today (within 24 hours)' };
}
function feverCare(r: Any | null, tests: Any[], all: Any, saf: Any): [Any, Any[]] | null {
  const names = new Set<string>(all.symptoms.map((s: Any) => s.name));
  const fever = all.symptoms.find((s: Any) => s.name === 'fever');
  if (!fever || saf.escalateNow || r == null) return null;
  if (!['General Medicine', 'Infectious Disease', 'Neurology', 'Internal Medicine', 'ENT'].includes(r.primarySpecialty)) return null;
  const throat = [...names].some((n) => n === 'sore throat' || n === 'difficulty swallowing');
  const systemic = [...names].some((n) => ['vomiting', 'headache', 'body ache', 'weakness', 'diarrhea', 'chills'].includes(n));
  const specialty = throat && !systemic ? 'ENT' : 'General Medicine';
  const temp = all.vitals.find((v: Any) => v.type === 'temp')?.value ?? null;
  const days = fever.temporal?.durationDays ?? 0;
  const severeHeadache = all.symptoms.some((s: Any) => s.name === 'headache' && (s.severity === 'severe' || /sudden|worst|severe|terrible|unbearable/i.test(s.originalStatement)));
  const soon = (temp != null && temp >= 38.9) || fever.severity === 'severe' || names.has('vomiting') || severeHeadache || days >= 3;
  const kb = SpecialistKb.specialistFor(specialty);
  const gm = specialty === 'General Medicine';
  const qual = gm ? 'MBBS / MD General Medicine' : kb.specialistQualification.replace(/\s*\([^()]*\)/g, '').trim();
  const title = gm ? 'General Physician' : kb.doctorTitle;
  const routed = {
    ...r, primarySpecialty: specialty, doctorTitle: title, recommendedTitle: `${title} — ${qual}`,
    department: kb.department, recommendedQualification: qual, qualificationPathway: kb.pathway,
    urgency: soon ? 'priority' : r.urgency,
    consultTiming: soon ? 'See a doctor today (within 24 hours)' : 'See a doctor within 1–2 days',
    superSpecialistNeeded: false, superSpecialistNote: '',
  };
  const signal = ['fever', ...names].join(' ');
  const picked = (Investigations.recommendForTurn(signal, Math.max(days, 2), false, false, 5) as Any[])
    .filter((i) => i.domain !== 'imaging' && !String(i.group).includes('Neuro'));
  return [routed, picked.length ? picked : tests];
}
const FALLBACK: Array<[RegExp, string]> = [
  [/\b(uti|urinary tract|cystitis|pyelonephritis|urethritis|dysuria|prostat|kidney stone|bladder)\b/, 'Urology'],
  [/\b(diabetes|prediabetes|hyperglycemia|hypoglycemia|thyroid|hypothyroid|hyperthyroid|pcos|pcod|endocrine|hormone)\b/, 'Endocrinology'],
  [/\b(nephritis|nephrotic|ckd|chronic kidney|renal failure|glomerul)\b/, 'Nephrology'],
  [/\b(migraine|tension headache|vertigo|neuropath|stroke|seizure|epilepsy|parkinson|bell's palsy)\b/, 'Neurology'],
  [/\b(gastritis|gerd|acid reflux|ulcer|gastroenteritis|ibs|colitis|celiac|gallstone|pancreat)\b/, 'Gastroenterology'],
  [/\b(hepatitis|fatty liver|cirrhosis|jaundice|liver)\b/, 'Hepatology'],
  [/\b(bronchitis|asthma|pneumonia|copd|pleur|tuberculosis|respiratory)\b/, 'Pulmonology'],
  [/\b(angina|arrhythmia|heart|coronary|pericard|cardiomyopathy|hypertension)\b/, 'Cardiology'],
  [/\b(eczema|dermatitis|psoriasis|fungal|ringworm|tinea|urticaria|acne|scabies)\b/, 'Dermatology'],
  [/\b(tonsillitis|pharyngitis|otitis|sinusitis|rhinitis|ear infection|laryngitis)\b/, 'ENT'],
  [/\b(conjunctivitis|glaucoma|cataract|uveitis|stye|retinal|corneal|ocular)\b/, 'Ophthalmology'],
  [/\b(arthritis|gout|lupus|rheumatoid|spondylitis|fibromyalgia)\b/, 'Rheumatology'],
  [/\b(fracture|sprain|dislocation|sciatica|slipped disc|disc herniation|tendinitis|osteoarthritis)\b/, 'Orthopaedics'],
  [/\b(endometriosis|fibroid|menorrhagia|vaginitis|pelvic inflammatory|ovarian|menstrual)\b/, 'Gynaecology'],
  [/\b(pregnancy|gestational|preeclampsia|ectopic|antenatal)\b/, 'Obstetrics'],
  [/\b(anaemia|anemia|thalassemia|leukemia|thrombocytopenia|hemophilia)\b/, 'Haematology'],
  [/\b(dengue|malaria|typhoid|viral fever|chikungunya|leptospirosis|sepsis)\b/, 'Infectious Disease'],
  [/\b(anxiety|depression|insomnia|panic|bipolar|ocd|ptsd)\b/, 'Psychiatry'],
  [/\b(tooth|dental|gingivitis|periodontitis|caries|pulpitis)\b/, 'Dentistry'],
  [/\b(appendicitis|hernia|hemorrhoid|piles|fissure|abscess|cholecystitis)\b/, 'General Surgery'],
];
const conditionSpecialtyFallback = (c: string) => FALLBACK.find(([r]) => r.test(c))?.[1] ?? null;

function refineRoutingForConclusion(current: Any | null, currentTests: Any[], conditions: ConditionDto[], modelSpecialist: string | null,
  all: Any, safety: Any, profile: ProfileFacts): [Any | null, Any[]] {
  let condCorpus = conditions.filter((c) => c.status === 'active').map((c) => `${c.nameEn} ${c.name} ${(c.supporting ?? []).join(' ')}`).join(' ');
  if (!condCorpus.trim()) condCorpus = conditions.map((c) => `${c.nameEn} ${c.name}`).join(' ');
  condCorpus = condCorpus.toLowerCase();
  const specNorm = (modelSpecialist ?? '').trim().toLowerCase();
  let modelSpecialtyKey: string | null = null;
  if (specNorm) {
    const legacy = [...(RoutingData as Any).LEGACY_SPECIALIST.entries()] as Array<[string, string]>;
    modelSpecialtyKey = legacy.find(([k]) => eqi(k, specNorm))?.[0]
      ?? legacy.find(([k, v]) => eqi(v, specNorm) ||
        specNorm.includes(v.toLowerCase().replace(/ist$/, '').replace(/ian$/, '')) || specNorm.includes(k.toLowerCase().slice(0, 6)))?.[0]
      ?? ([...(SpecialistData as Any).SPECIALISTS.keys()] as string[]).find((k) => eqi(k, specNorm)) ?? null;
  }
  let best: Any = null; let bestHits = 0;
  for (const prof of (RoutingData as Any).PROFILES as Any[]) {
    if (['General Medicine', 'Emergency Medicine', 'Paediatrics'].includes(prof.specialty)) continue;
    const hits = prof.primaryCues.filter((c: string) => condCorpus.includes(c)).length * 2 + prof.dmMchCues.filter((c: string) => condCorpus.includes(c)).length * 3;
    if (hits > 0 && hits > bestHits) { best = prof; bestHits = hits; }
  }
  const resolved = (modelSpecialtyKey && modelSpecialtyKey !== 'General Medicine' ? modelSpecialtyKey : null) ?? best?.specialty ?? conditionSpecialtyFallback(condCorpus);
  if (!resolved) return [current, currentTests];
  const prof = ((RoutingData as Any).PROFILES as Any[]).find((p) => p.specialty === resolved);
  const cueForRouter: string = prof ? (prof.comboCues[0]?.join(' ') ?? prof.primaryCues.slice(0, 2).join(' ')) : condCorpus;
  const pctx = patientContext({
    ageYears: profile.ageYears ?? all.ageYears,
    conditions: [...profile.conditions, ...all.history.map((h: Any) => h.normalizedName)],
    medications: [...profile.medications, ...all.medications.map((m: Any) => m.normalizedName).filter((x: Any) => x != null)],
    activeSymptomNames: [...new Set<string>(all.symptoms.map((s: Any) => s.name))],
  } as Any);
  const rerouted: Any = SpecialistRouter.route(cueForRouter, all, safety, pctx);
  let finalRouting: Any;
  if (rerouted.primarySpecialty === resolved) finalRouting = rerouted;
  else {
    const kb = SpecialistKb.specialistFor(resolved);
    const qual = kb.specialistQualification.replace(/\s*\([^()]*\)/g, '').trim();
    finalRouting = { ...rerouted, primarySpecialty: resolved, recommendedTitle: qual ? `${kb.doctorTitle} — ${qual}` : kb.doctorTitle,
      doctorTitle: kb.doctorTitle, department: kb.department, recommendedQualification: kb.specialistQualification, qualificationPathway: kb.pathway };
  }
  const shouldReplace = current == null || current.primarySpecialty === 'General Medicine' || current.primarySpecialty !== finalRouting.primarySpecialty;
  if (!shouldReplace) return [current, currentTests];
  const newTests = Investigations.recommendForTurn(`${condCorpus} ${cueForRouter}`, 0, safety.escalateNow, false, 5);
  return [finalRouting, newTests.length ? newTests : currentTests];
}

function suggestions(ext: Any, text: string, p: ProfileFacts, lastQuestion: QuestionCard | null): ProfileSuggestion[] {
  const out: Any[] = [];
  if (SubjectContext.detect(text).isThirdParty) return out;
  const askedAge = lastQuestion?.key === 'profile_gap_age' || lastQuestion?.key === 'profile_gap_age_gender';
  const age = ext.ageYears != null ? Math.trunc(ext.ageYears) : askedAge ? SubjectContext.parseAge(text) : null;
  if (age != null && p.ageYears == null) out.push({ kind: 'age', value: String(age) });
  if ((lastQuestion?.key === 'profile_gap_gender' || lastQuestion?.key === 'profile_gap_age_gender') && p.sex == null) {
    const g = SubjectContext.parseGender(text); if (g) out.push({ kind: 'sex', value: g });
  }
  for (const c of ext.history.map((h: Any) => h.normalizedName)) if (!p.conditions.some((x) => eqi(x, c))) out.push({ kind: 'condition', value: c });
  for (const m of ext.medications.map((x: Any) => x.normalizedName).filter((x: Any) => x != null)) if (!p.medications.some((x) => eqi(x, m))) out.push({ kind: 'medication', value: m });
  for (const a of ext.allergies) if (!p.allergies.some((x) => eqi(x, a))) out.push({ kind: 'allergy', value: a });
  const seen = new Set<string>();
  return out.filter((s) => { const k = `${s.kind}\u0000${s.value}`; return seen.has(k) ? false : (seen.add(k), true); });
}

function emergencyCard(saf: Any): Any {
  if (saf.escalateNow) return { kind: saf.severity, messages: saf.messages, callNumbers: saf.callNumbers?.length ? saf.callNumbers : ['108', '112'] };
  if (saf.severity === 'mental_health') return { kind: 'mental_health', messages: saf.messages, callNumbers: saf.callNumbers?.length ? saf.callNumbers : ['14416'] };
  return null;
}

export const ConsultationEngine = {
  turn: (input: TurnInput): TurnOutput => ConsultationEngine.compose(ConsultationEngine.prepare(input), null),

  prepare(raw: TurnInput): Prepared {
    const input: In = { text: raw.text, lang: raw.lang, history: raw.history, state: raw.state,
      profile: raw.profile ?? profileFacts(), now: raw.now ?? (LocalDateTime as Any).now(), depth: raw.depth ?? null };
    const lang = input.lang;
    const text = input.text.trim();
    const priorPatient = input.history.filter((t) => t.role === 'user').map((t) => BodyPain.normalise(t.text));
    const norm = BodyPain.normalise(text);
    const ext: Any = SymptomExtractor.extract(norm, input.now);
    const age = input.profile.ageYears ?? ext.ageYears;
    const saf: Any = (ClinicalSafety as Any).evaluate(text, lang, age, ext);

    const signal = [...priorPatient, norm].join('. ');
    const all: Any = SymptomExtractor.extract(signal, input.now);
    const symptomNames = [...new Set<string>(all.symptoms.map((s: Any) => s.name))];
    const hasComplaint = symptomNames.length > 0;

    const routingSignal = stripNegatedClauses(signal);
    const pctx = patientContext({
      ageYears: age ?? all.ageYears,
      conditions: [...input.profile.conditions, ...all.history.map((h: Any) => h.normalizedName)],
      medications: [...input.profile.medications, ...all.medications.map((m: Any) => m.normalizedName).filter((x: Any) => x != null)],
      activeSymptomNames: symptomNames,
    } as Any);
    const routed: Any = hasComplaint || saf.escalateNow ? SpecialistRouter.route(routingSignal, all, saf, pctx) : null;
    const routedTests: Any[] = routed ? Investigations.recommendForTurn(routingSignal, 0, saf.escalateNow, false, 5) : [];
    const fever = feverCare(routed, routedTests, all, saf);
    const [answered, answeredNow] = confirmedWarnings(input.history, text);
    const hot = (ext.vitals.find((v: Any) => v.type === 'temp')?.value ?? -1) >= 38.9;
    const wasHot = priorPatient.some((t) => (SymptomExtractor.extract(t, input.now) as Any).vitals.some((v: Any) => v.type === 'temp' && v.value >= 38.9));
    const warnings = [...answered, ...((hot || (wasHot && !answered.includes('high fever'))) ? ['high fever'] : [])];
    const newWarnings = [...answeredNow, ...(hot && !wasHot ? ['high fever'] : [])];
    const routing = warnCare(fever?.[0] ?? routed, warnings, saf);
    const tests = fever?.[1] ?? routedTests;

    const history = toHistory(input.history);
    const patient: Any = ConversationClassifier.classifyPatientUtterance(text, ConversationClassifier.contextFromHistory(history),
      saf.escalateNow, saf.severity, ext.symptoms.map((s: Any) => s.name));

    const noNewSymptom = ext.symptoms.length === 0 && !saf.escalateNow;
    const lowTrim = text.toLowerCase().trim();
    const isNoThanks = lowTrim === 'no' || lowTrim.startsWith('no,') || lowTrim.startsWith('no ') || lowTrim.startsWith('nah') ||
      lowTrim.startsWith('না') || lowTrim.startsWith('नहीं');
    const closing = noNewSymptom && !isNoThanks &&
      ((patient.primaryCategory === 'CONVERSATION' && patient.consultationStage === 'CONSULTATION_COMPLETED') || Persona.isCloser(text));
    const greetingTurn = noNewSymptom && !closing && input.state.phase !== 'QUESTIONING' && Persona.isGreeting(text);

    const earlier = priorPatient.length
      ? new Set<string>((SymptomExtractor.extract(priorPatient.join('. '), input.now) as Any).symptoms.map((s: Any) => s.name)) : new Set<string>();
    const afterConclusion = input.state.phase === 'CONCLUDED' || input.state.phase === 'POST_CONCLUSION';
    const diagnostic: Any = DiagnosticClassifier.classify(text, patient, ext, [...earlier], input.state.phase === 'QUESTIONING',
      afterConclusion, closing || greetingTurn);
    const retriggered = afterConclusion && diagnostic.triggersQuestioning;

    const concreteEver = all.symptoms.some((s: Any) => s.name !== 'malaise');
    const openingAsked = input.state.openingAsked;
    const openable = input.state.phase === 'IDLE' && !saf.escalateNow && !closing && !greetingTurn && !concreteEver;
    let chosenTopic: string | null = null;
    let openingStep: OpeningStep | null = null;
    if (!openable) openingStep = null;
    else if (openingAsked >= 1 && Opening.isPainChip(text)) openingStep = 'PAIN_WHERE';
    else if (openingAsked >= 1 && Opening.isOtherChip(text)) openingStep = 'DESCRIBE';
    else if (openingAsked >= 1 && Opening.isNothing(text)) openingStep = openingAsked === 1 ? 'RETRY' : 'REST';
    else if (openingAsked >= 1) chosenTopic = Opening.isSleepMood(text) ? TOPIC_SLEEP_MOOD : Opening.isStillVague(text) ? TOPIC_SWEEP : TOPIC_DESCRIBED;
    else if (Opening.isVague(text)) openingStep = 'TOPIC';
    else if (Opening.isNothing(text) && input.history.some((t) => t.role === 'assistant')) openingStep = 'REST';

    const handOver = openingStep == null && openingAsked >= 1 && input.state.phase === 'IDLE' && !saf.escalateNow && !closing && !greetingTurn;
    const openingAskedNext = openingStep === 'TOPIC' ? 1
      : openingStep === 'RETRY' || openingStep === 'PAIN_WHERE' || openingStep === 'DESCRIBE' ? openingAsked + 1
      : openingStep === 'REST' ? 0 : handOver ? 0 : openingAsked;
    const openingTopicNext = chosenTopic ?? input.state.openingTopic;

    const phaseForTurn: ConsultationPhase = openingStep != null ? 'IDLE' : handOver ? 'QUESTIONING'
      : input.state.phase === 'QUESTIONING' ? 'QUESTIONING' : diagnostic.triggersQuestioning ? 'QUESTIONING'
      : afterConclusion ? 'POST_CONCLUSION' : 'IDLE';
    const questionsAskedBefore = retriggered ? 0 : input.state.questionsAsked;
    const priorAskedKeys = new Set<string>(retriggered
      ? input.state.askedKeys.filter((k) => k.startsWith('profile_gap_') || k.startsWith('subject_gap_'))
      : input.state.askedKeys);

    const newComplaint = earlier.size > 0 && ext.symptoms.some((s: Any) => !earlier.has(s.name));
    const askedTexts = input.history.filter((t) => t.role === 'assistant').map((t) => t.cards?.question?.text).filter((x): x is string => x != null);
    const interviewMem: Any = { ...(newComplaint ? memory(ext, [], input.profile) : memory(all, priorPatient, input.profile)), askedTexts };
    const shouldAskInterview = phaseForTurn === 'QUESTIONING' && !closing && !greetingTurn;
    const rawInterview: Any = shouldAskInterview ? InterviewEngine.nextQuestion(norm, ext, saf, {
      memory: interviewMem, alreadyAsked: new Set([...priorAskedKeys, 'clarify_unidentified_med', 'profile_gap_name']), lang,
      isSymptomTurn: ext.symptoms.length > 0 || handOver, allowEmergencyInterrupt: false,
      budget: input.depth?.questions ?? null, openingTopic: openingTopicNext,
    } as Any) : null;
    const askedKeys = new Set(priorAskedKeys);
    let interview: Any;
    const qk = rawInterview?.question?.key;
    if ((qk === 'profile_gap_age' || qk === 'profile_gap_gender') && input.profile.ageYears == null && input.profile.sex == null &&
      !priorAskedKeys.has('profile_gap_age') && !priorAskedKeys.has('profile_gap_gender')) {
      askedKeys.add('profile_gap_age'); askedKeys.add('profile_gap_gender');
      const combined = lang === 'bn' ? 'সঠিক পরামর্শের জন্য আপনার বয়স ও লিঙ্গ (পুরুষ/মহিলা) জানাবেন?'
        : lang === 'hi' ? 'सही सलाह देने के लिए, आपकी उम्र और जेंडर (पुरुष/महिला) क्या है?'
        : 'To tailor this accurately, what is your age and gender?';
      interview = { ...rawInterview, question: { ...rawInterview.question, key: 'profile_gap_age_gender', question: combined, answerType: 'free_text' } };
    } else {
      if (rawInterview?.question) askedKeys.add(rawInterview.question.key);
      if (rawInterview?.continuationKey) askedKeys.add(rawInterview.continuationKey);
      interview = rawInterview;
    }
    return new Prepared({
      input, text, ext, safety: saf, all, routing, tests, history, patient, closing, interview, askedKeys,
      greetingTurn, phaseForTurn, diagnostic, questionsAskedBefore, memoryForConvergence: interviewMem,
      opening: openingStep, openingAskedNext, openingTopicNext, thirdParty: SubjectContext.detect(signal).isThirdParty,
      warnings, newWarnings,
    });
  },

  compose(p: Prepared, model: ModelAnswer | null, aiNote: string | null = null, concise = false): TurnOutput {
    const input = p.input; const lang = input.lang; const text = p.text; const saf = p.safety;
    let routing = p.routing; let tests = p.tests;
    const patient = p.patient; const interview = p.interview;
    const small = p.smallTalk;
    const isQuestioning = p.phaseForTurn === 'QUESTIONING' && !small;
    const isPostConclusion = p.phaseForTurn === 'POST_CONCLUSION' && !small;
    const generalQuestion = !isQuestioning && !p.hasComplaint && !saf.escalateNow &&
      ['GENERAL_HEALTH_QUERY', 'PATIENT_EDUCATION', 'TREATMENT_MEDICATION'].includes(patient.primaryCategory);
    let composed: string;
    let question: QuestionCard | null = null;
    let conditions: ConditionDto[] = [];
    let routingSaid: Any = input.state.routingSaidDoctor != null
      ? { doctor: input.state.routingSaidDoctor, tests: input.state.routingSaidTests, urgency: input.state.routingSaidUrgency } : null;
    const repeatSaid = p.routingAlreadySaid && !p.asksAboutRouting && model?.provider !== 'live';
    let guarded: string | null = model?.reply != null ? Prompts.guard(model.reply)[0] : null;
    if (guarded != null && repeatSaid) guarded = Prompts.dropRepeatedRouting(guarded, routing?.doctorTitle, tests.map((t) => t.name));
    if (guarded != null && !guarded.trim()) guarded = null;
    const [modelReply, overflow] = concise && guarded != null ? Prompts.shorten(guarded) : [guarded, null];

    const toPC = (c: ConditionDto): Any => possibleCondition({ name: c.name, nameEn: c.nameEn, likelihood: c.likelihood, supporting: c.supporting } as Any);
    const previousHidden = input.state.lastConditions.filter((c) => c.status === 'active').map(toPC);
    const currentHidden = model?.conditions?.map(toPC) ?? [];
    const userTexts = [...input.history.filter((t) => t.role === 'user').map((t) => t.text), text];

    const convergence: Any = isQuestioning ? DifferentialConvergence.evaluate({
      questionsAsked: p.questionsAskedBefore + 1, all: p.all, memory: p.memoryForConvergence, askedKeys: p.askedKeys,
      profileAge: input.profile.ageYears != null, profileSex: input.profile.sex != null, userTexts,
      hiddenConditions: currentHidden.length ? currentHidden : previousHidden,
      lastTopCondition: input.state.lastTopCondition, lastStreak: input.state.topConditionStreak,
      modelReadyToConclude: model?.readyToConclude ?? false, patientDeclined: interview?.outcome === 'PATIENT_DECLINED',
      emergency: saf.escalateNow, depth: input.depth,
    } as Any) : null;

    const liveConcluded = model?.provider === 'live' && model.readyToConclude &&
      p.questionsAskedBefore + 1 >= (convergence?.window?.minQuestions ?? DifferentialConvergence.MIN_QUESTIONS);
    const isConcludingTurn = isQuestioning && (convergence?.shouldConclude === true || liveConcluded);
    const showActionCards = isConcludingTurn;
    const nextPhase: ConsultationPhase = isConcludingTurn ? 'CONCLUDED' : isQuestioning ? 'QUESTIONING' : isPostConclusion ? 'POST_CONCLUSION' : 'IDLE';

    let hiddenConditionsDto: ConditionDto[] = input.state.lastConditions;
    let wd: Any = null;
    if (modelReply != null && (isQuestioning || isConcludingTurn)) {
      wd = Differential.build(currentHidden, previousHidden, patient.consultationStage);
      if (wd) hiddenConditionsDto = wd.conditions.map((it: Any) => ({ name: it.condition.name, nameEn: it.condition.nameEn,
        likelihood: it.condition.likelihood, trend: it.trend, status: it.status, supporting: it.condition.supporting } as Any));
    }

    const openingWords = p.openingWords;
    if (openingWords != null) {
      const [ack, q] = openingWords;
      if (modelReply != null && !Languages.hasEngineText(lang)) composed = modelReply;
      else {
        composed = [ack, q].filter((x) => x != null).join(' ');
        if (q != null) question = { key: 'opening_' + p.opening!.toLowerCase(), text: q, answerType: 'topic', reason: null, quickReplies: Opening.chips(p.opening!, lang) } as Any;
      }
    } else if (small) {
      composed = (model?.provider === 'live' ? modelReply : null) ?? (p.closerTurn ? Persona.closingReply(lang) : Persona.greetingReply(lang));
    } else {
      const parts: string[] = [];
      if (modelReply != null) {
        let clean = modelReply;
        if (isQuestioning && !isConcludingTurn) clean = Prompts.dropRepeatedRouting(clean, routing?.doctorTitle, tests.map((t) => t.name));
        parts.push(clean);
        if (showActionCards && wd != null) {
          conditions = hiddenConditionsDto;
          if (!concise) { const line = Differential.differentialLine(wd, lang, clean); if (line != null) parts[0] = Differential.weaveIntoReply(clean, line); }
        }
      } else {
        const newLabels = p.ext.symptoms.map((s: Any) => EngineText.symptom(s.name, lang) + (dur(s) != null ? ` (${dur(s)})` : ''));
        if (patient.primaryCategory === 'CONVERSATION' && !p.hasComplaint) parts.push(EngineText.greeting(lang));
        else if (isConcludingTurn && patient.primaryCategory === 'TESTS_INVESTIGATIONS')
          parts.push(tests.length ? EngineText.testsIntro(tests.map((t) => t.name).slice(0, 4), lang) : EngineText.noTestsYet(lang));
        else if (generalQuestion || isPostConclusion) parts.push(EngineText.generalNeedsAi(lang));
        else if (['POSSIBLE_CONDITIONS', 'TREATMENT_MEDICATION', 'PATIENT_EDUCATION', 'GENERAL_HEALTH_QUERY'].includes(patient.primaryCategory)) parts.push(EngineText.needsAi(lang));
        else if (newLabels.length) parts.push(EngineText.noted(newLabels, lang));
      }
      if (p.closing) {
        if (modelReply == null) parts.push(EngineText.closing(lang));
        composed = parts.join(' ');
      } else if (isConcludingTurn || isPostConclusion || generalQuestion) {
        let body = isConcludingTurn && guarded != null ? guarded : parts.join(' ').trim();
        if (isConcludingTurn && !conditions.length && hiddenConditionsDto.length) conditions = hiddenConditionsDto;
        if (isConcludingTurn) {
          const namedRaw = model?.reply != null ? SpokenSpecialist.find(model.reply) : null;
          const named = namedRaw !== 'General Medicine' ? namedRaw : null;
          [routing, tests] = refineRoutingForConclusion(routing, tests, conditions, named ?? model?.specialist ?? null, p.all, saf, input.profile);
          if (named == null) { const f = feverCare(routing, tests, p.all, saf); if (f) [routing, tests] = f; }
          routing = warnCare(routing, p.warnings, saf);
        }
        if (isConcludingTurn && (!concise || modelReply == null ||
          (routing != null && !eqi(routing.doctorTitle, 'General Physician') && !body.toLowerCase().includes(String(routing.doctorTitle).toLowerCase())))) {
          const [line, said] = Differential.routingLine(routing, tests, lang, body, routingSaid);
          routingSaid = said ?? routingSaid;
          body = Differential.weaveIntoReply(body, line).trim();
        }
        if (isConcludingTurn && routing != null && routingSaid?.doctor !== routing.doctorTitle)
          routingSaid = { doctor: routing.doctorTitle, tests: tests.map((t) => t.name), urgency: routing.urgency };
        composed = isConcludingTurn || isPostConclusion ? QuestionLoop.dropTrailingQuestions(body) : body;
      } else if (modelReply != null && !Languages.hasEngineText(lang)) {
        composed = parts.join(' ').trim();
        const q = interview?.question;
        if (q) question = { key: q.key, text: q.question, answerType: q.answerType, reason: q.reason, quickReplies: EngineText.quickReplies(q.answerType, lang) } as Any;
      } else {
        const body = parts.join(' ').trim();
        const priority = interview?.question?.question ?? null;
        const [final, asked] = QuestionLoop.ensureQuestionTurn(body, lang, patient.consultationStage, priority, false,
          input.history.filter((t) => t.role === 'assistant').map((t) => t.text)) as [string, string | null];
        composed = final;
        const q = interview?.question ?? null;
        let qText: string | null = asked ?? q?.question ?? null;
        if (qText == null && QuestionLoop.endsWithQuestion(final.trimEnd())) { const ss = final.trimEnd().split(SPLIT_SENT); qText = ss[ss.length - 1] ?? null; }
        if (qText != null) {
          const same = q != null && qText === q.question;
          const type = same ? q.answerType : InterviewEngine.answerType(qText, '');
          question = { key: same ? q.key : null, text: qText, answerType: type, reason: same ? q.reason : null, quickReplies: EngineText.quickReplies(type, lang) } as Any;
        }
      }
    }

    const tidied = small || p.openingWords != null ? composed
      : Persona.tidy(composed, question != null && !isConcludingTurn && !isPostConclusion, routing?.doctorTitle ?? null);
    let reply = tidied;
    if (p.newWarnings.length && !saf.escalateNow && !small && Languages.hasEngineText(lang) && !TODAY.test(tidied)) {
      const line = QuestionTopics.warningLine(p.newWarnings, lang);
      if (question != null && !isConcludingTurn) { const ss = tidied.split(SPLIT_SENT); reply = `${line} ${ss[ss.length - 1]}`; }
      else reply = `${line} ${tidied}`.trim();
    }

    const facts: Any = {
      kind: saf.escalateNow ? 'emergency' : p.closerTurn ? 'thanks_bye'
        : p.greetingTurn || patient.primaryCategory === 'CONVERSATION' ? (p.closing ? 'thanks_bye' : 'greeting')
        : p.ext.symptoms.length ? 'symptoms' : null,
      conditionNames: conditions.filter((c) => c.status === 'active').map((c) => c.nameEn),
      redFlag: saf.escalateNow,
      followupDimension: question != null && !isConcludingTurn ? (interview?.question?.dimension ?? null) : null,
      routingTier: routing?.qualificationTier ?? null, routingUrgency: routing?.urgency ?? null,
      routingHasTitle: routing != null, hasInvestigations: tests.length > 0,
    };
    const after = ConversationClassifier.contextFromHistory([...p.history, { role: 'user', content: text, classification: patient }]);
    const assistant: Any = ConversationClassifier.classifyAssistantReply(reply, patient, facts, after);
    const progress: Any = ConversationClassifier.progress([...p.history.map((h: Any) => h.classification ?? null), patient, assistant]);

    const hide = !showActionCards || small;
    const cards = turnCards({
      emergency: emergencyCard(saf),
      symptoms: hide ? [] : distinctByName<Any>(p.all.symptoms).map((s) => ({ name: s.name, label: EngineText.symptom(s.name, lang),
        detail: dur(s), severity: s.severity !== 'unknown' ? s.severity : null })),
      question,
      conditions: hide ? [] : conditions,
      doctor: hide || routing == null ? null : doctorCard(routing),
      tests: hide ? [] : tests.map((t) => ({ name: t.name, priority: t.priority, why: t.whyRelevant, interpretedBy: t.interpretedBy, note: t.safetyNote })),
      carePlan: hide || routing == null ? [] : [routing.consultTiming, ...(routing.nextSteps ?? [])],
      selfCare: hide ? [] : (model?.selfCare ?? []).map((s) => Prompts.guard(s)[0]).filter((s) => s.trim()).slice(0, 6),
      watchFor: hide ? [] : (model?.watchFor ?? []).slice(0, 5),
      prohibitedFood: hide ? [] : (model?.prohibitedFood ?? []).map((s) => Prompts.guard(s)[0]).filter((s) => s.trim()).slice(0, 8),
      stagesVisited: progress.visited, activeStage: progress.active,
      answeredBy: modelReply != null ? model!.provider : 'device',
      aiNote,
      more: modelReply != null ? (() => {
        const m = model!.more != null ? Prompts.guard(model!.more)[0] : null;
        const mm = m && m.trim() ? m : null;
        return mm != null ? (overflow != null ? `${overflow}\n\n${mm}` : mm) : overflow;
      })() : null,
      sources: modelReply != null ? model!.sources.map((s: Any) => ({ ...s, url: s.url && /^https?:\/\//.test(s.url) ? s.url : null })).slice(0, 6) : [],
    } as Any);
    const lastQ = [...input.history].reverse().find((t) => t.role === 'assistant')?.cards?.question ?? null;
    const askedOut = question == null && interview?.question?.key ? [...p.askedKeys].filter((k) => k !== interview.question.key) : [...p.askedKeys];
    return {
      reply, cards, patientClassification: toDto(patient, lang), assistantClassification: toDto(assistant, lang),
      state: {
        ...input.state,
        askedKeys: askedOut,
        routingSaidDoctor: routingSaid?.doctor ?? null, routingSaidTests: routingSaid?.tests ?? [], routingSaidUrgency: routingSaid?.urgency ?? null,
        lastConditions: isConcludingTurn ? [] : hiddenConditionsDto,
        phase: nextPhase,
        questionsAsked: isQuestioning ? p.questionsAskedBefore + 1 : 0,
        lastTopCondition: isConcludingTurn ? null : (convergence?.nextTopCondition ?? input.state.lastTopCondition),
        topConditionStreak: isConcludingTurn ? 0 : (convergence?.streak ?? input.state.topConditionStreak),
        openingAsked: p.openingAskedNext,
        openingTopic: isConcludingTurn ? null : p.openingTopicNext,
      },
      suggestions: suggestions(p.ext, text, input.profile, lastQ),
      emergency: saf.escalateNow, routing, investigations: tests,
    };
  },

  early(p: Prepared, previous: TurnCards | null = null): TurnCards {
    return turnCards({ emergency: emergencyCard(p.safety), stagesVisited: previous?.stagesVisited ?? [], activeStage: previous?.activeStage ?? null } as Any);
  },

  summarize(history: ChatTurn[], lang: string): ConsultationSummary {
    const symptoms = distinctByName<Any>(history.flatMap((t) => t.cards?.symptoms ?? []));
    const doctor = history.map((t) => t.cards?.doctor).filter((d): d is DoctorCard => d != null).pop() ?? null;
    const tests = ([...history].reverse().find((t) => (t.cards?.tests?.length ?? 0) > 0)?.cards?.tests ?? []).map((t: Any) => t.name);
    const emergency = history.some((t) => t.cards?.emergency?.kind === 'emergency');
    const answered = history.filter((t) => t.role === 'assistant' && t.cards?.question != null).length;
    return {
      symptoms, doctor: doctor?.title ?? null, qualification: doctor?.qualification ?? null, timing: doctor?.timing ?? null, tests, emergency,
      questionsAnswered: answered,
      text: EngineText.summary(symptoms.map((s: Any) => s.label + (s.detail != null ? ` (${s.detail})` : '')), doctor?.title ?? null, doctor?.timing ?? null, tests, emergency, lang),
    } as Any;
  },
};
