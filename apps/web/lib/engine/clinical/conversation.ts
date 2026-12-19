// Port of Stages.kt and Conversation.kt: classification.py, question_loop.py and state.py::classify_interruption.
import * as D from './data/classificationData.ts';
import * as CD from './data/conversationData.ts';
import { rx } from './rx.ts';
import { distinct, LocalDateTime } from './kt.ts';
import { SymptomExtractor } from './extract.ts';
import { ClinicalSafety, RedFlags } from './safety.ts';

// ---------------------------------------------------------------- Stages.kt
export const CONSULTATION_STAGES = [
  'GREETING_AND_ONBOARDING', 'CHIEF_COMPLAINT_IDENTIFICATION', 'SYMPTOM_COLLECTION', 'SYMPTOM_CHARACTERIZATION',
  'MEDICAL_HISTORY_COLLECTION', 'INITIAL_SYMPTOM_ANALYSIS', 'INITIAL_CLINICAL_ASSESSMENT', 'TARGETED_FOLLOW_UP',
  'DIFFERENTIAL_ASSESSMENT', 'INVESTIGATION_PLANNING', 'GUIDANCE_AND_RECOMMENDATIONS', 'ASSESSMENT_REVIEW',
  'CONSULTATION_SUMMARY', 'FOLLOW_UP_AND_MONITORING', 'EMERGENCY_ESCALATION', 'CONSULTATION_COMPLETED',
] as const;
export type ConsultationStage = typeof CONSULTATION_STAGES[number];
export const parseStage = (v: string | null | undefined): ConsultationStage =>
  (CONSULTATION_STAGES as readonly string[]).includes(v ?? '') ? v as ConsultationStage : 'SYMPTOM_COLLECTION';

export const CONVERSATION_CATEGORIES = [
  'PATIENT_HISTORY', 'SYMPTOM_REPORTING', 'SYMPTOM_ANALYSIS', 'CLINICAL_QUESTIONING', 'INITIAL_ASSESSMENT',
  'POSSIBLE_CONDITIONS', 'FURTHER_QUESTIONING', 'MEDICAL_GUIDANCE', 'TESTS_INVESTIGATIONS', 'TREATMENT_MEDICATION',
  'EMERGENCY_ASSESSMENT', 'PATIENT_EDUCATION', 'CONSULTATION_SUMMARY', 'CORRECTION', 'CONVERSATION',
  'GENERAL_HEALTH_QUERY', 'CLARIFICATION_REQUIRED',
] as const;
export type ConversationCategory = typeof CONVERSATION_CATEGORIES[number];
export const parseCategory = (v: string | null | undefined): ConversationCategory =>
  (CONVERSATION_CATEGORIES as readonly string[]).includes(v ?? '') ? v as ConversationCategory : 'CLARIFICATION_REQUIRED';

// ---------------------------------------------------------------- Conversation.kt
export interface TurnContext {
  previousStage: string | null;
  previousCategories: string[];
  hasActiveComplaint: boolean;
  assessmentGiven: boolean;
  lastAiQuestion: string | null;
  lastAiQuestionDimension: string | null;
  knownSymptoms: string[];
}
export const turnContext = (p: Partial<TurnContext> = {}): TurnContext => ({
  previousStage: null, previousCategories: [], hasActiveComplaint: false, assessmentGiven: false,
  lastAiQuestion: null, lastAiQuestionDimension: null, knownSymptoms: [], ...p,
});

export interface Classification {
  speaker: string;
  primaryCategory: string;
  secondaryCategories: string[];
  consultationStage: string;
  responseType: string;
  relatedSymptoms: string[];
  clinicalContextReference: string[];
  safetyLevel: string;
  confidence: string;
  requiresClarification: boolean;
  questionDimension: string | null;
  reasons: string[];
  version: string;
}
const labelLang = (l: string) => (['en', 'bn', 'hi'].includes(l) ? l : 'en');
export const primaryLabel = (c: Classification, lang: string) => D.CATEGORY_LABELS.get(c.primaryCategory)?.get(labelLang(lang)) ?? c.primaryCategory;
export const stageLabel = (c: Classification, lang: string) => D.STAGE_LABELS.get(c.consultationStage)?.get(labelLang(lang)) ?? c.consultationStage;
export const responseTypeLabel = (c: Classification) => D.RESPONSE_TYPE_LABELS.get(c.responseType) ?? c.responseType;

export interface HistoryTurn {
  role: string; // user | assistant
  content: string;
  classification?: Classification | null;
  hasPossibleConditions?: boolean;
}
export interface StageProgress { visited: string[]; active: string | null; emergency: boolean }

export interface ReplyFacts {
  kind?: string | null;
  conditionNames?: string[];
  hasSuggestedTests?: boolean;
  redFlag?: boolean;
  followupDimension?: string | null;
  hasFollowup?: boolean;
  routingTier?: string | null;
  routingUrgency?: string | null;
  routingHasTitle?: boolean;
  hasInvestigations?: boolean;
}

const CATEGORIES = new Set<string>(CONVERSATION_CATEGORIES);
const STAGES = new Set<string>(CONSULTATION_STAGES);
const HOSPITAL_RX = rx('hospital|হাসপাতাল|अस्पताल|emergency|জরুরি');
const WS = rx('\\s+');

export function classification(p: Partial<Classification> & Pick<Classification, 'speaker' | 'primaryCategory' | 'secondaryCategories' | 'consultationStage' | 'responseType'>): Classification {
  return { relatedSymptoms: [], clinicalContextReference: [], safetyLevel: 'ROUTINE', confidence: 'medium', requiresClarification: false,
    questionDimension: null, reasons: [], version: D.VERSION, ...p };
}

function validate(c: Classification): Classification {
  let primary = c.primaryCategory;
  let clar = c.requiresClarification;
  if (!CATEGORIES.has(primary)) { primary = 'CLARIFICATION_REQUIRED'; clar = true; }
  return {
    ...c, primaryCategory: primary, requiresClarification: clar,
    secondaryCategories: distinct(c.secondaryCategories.filter((s) => CATEGORIES.has(s) && s !== primary)).slice(0, 3),
    consultationStage: STAGES.has(c.consultationStage) ? c.consultationStage : 'SYMPTOM_COLLECTION',
    confidence: ['high', 'medium', 'low'].includes(c.confidence) ? c.confidence : 'medium',
  };
}

function safetyLevel(emergency: boolean, severity: string | null = null, urgency: string | null = null): string {
  if (emergency) return 'EMERGENCY';
  if (['urgent', 'mental_health'].includes(severity ?? '') || urgency === 'emergency') return 'URGENT';
  if (['priority', 'see_doctor_24h'].includes(urgency ?? '')) return 'PRIORITY';
  return 'ROUTINE';
}

const ORDER = ['EMERGENCY_ASSESSMENT', 'CORRECTION', 'CONSULTATION_SUMMARY', 'TESTS_INVESTIGATIONS',
  'TREATMENT_MEDICATION', 'POSSIBLE_CONDITIONS', 'MEDICAL_GUIDANCE', 'CLINICAL_QUESTIONING', 'SYMPTOM_REPORTING',
  'PATIENT_HISTORY', 'PATIENT_EDUCATION', 'CONVERSATION', 'GENERAL_HEALTH_QUERY', 'CLARIFICATION_REQUIRED'];

export interface Exchange { patient: Classification; assistant: Classification; progress: StageProgress }

export const ConversationClassifier = {
  classifyPatientUtterance(text: string, ctx: TurnContext = turnContext(), emergency = false, safetySeverity: string | null = null,
    symptoms: string[] = [], symptomIds: string[] = []): Classification {
    const t = text.trim();
    const low = t.toLowerCase();
    const syms = symptoms.filter((s) => s.length > 0);
    const isQ = D.QUESTION_RX.containsMatchIn(t);
    const hits: string[] = [];
    const reasons: string[] = [];
    const emergencyRx = D.EMERGENCY_RX.containsMatchIn(low);

    const hasSymptom = syms.length > 0 || D.SYMPTOM_RX.containsMatchIn(low);
    if (emergency || (emergencyRx && !isQ)) { hits.push('EMERGENCY_ASSESSMENT'); reasons.push('emergency warning sign'); }
    if (D.CORRECTION_RX.containsMatchIn(t)) { hits.push('CORRECTION'); reasons.push('patient corrects earlier information'); }
    if (D.SUMMARY_RX.containsMatchIn(t) && isQ) { hits.push('CONSULTATION_SUMMARY'); reasons.push('asks for a summary'); }
    if (isQ) {
      if (D.TEST_RX.containsMatchIn(t)) { hits.push('TESTS_INVESTIGATIONS'); reasons.push('asks about tests'); }
      if (D.MEDICATION_RX.containsMatchIn(t)) { hits.push('TREATMENT_MEDICATION'); reasons.push('asks about medicine / treatment'); }
      if (D.CAUSE_RX.containsMatchIn(t)) { hits.push('POSSIBLE_CONDITIONS'); reasons.push('asks what could explain it'); }
      if (D.GUIDANCE_RX.containsMatchIn(t)) {
        hits.push('MEDICAL_GUIDANCE'); reasons.push('asks what to do next');
        if (HOSPITAL_RX.containsMatchIn(low)) { hits.push('EMERGENCY_ASSESSMENT'); reasons.push('asks whether urgent care is needed'); }
      }
      if (D.MORE_INFO_RX.containsMatchIn(t)) { hits.push('CLINICAL_QUESTIONING'); reasons.push('asks what else is needed'); }
      if (D.EDUCATION_RX.containsMatchIn(t) && !hits.some((h) => ['TESTS_INVESTIGATIONS', 'TREATMENT_MEDICATION', 'MEDICAL_GUIDANCE'].includes(h))) {
        const personal = D.FIRST_PERSON_RX.containsMatchIn(t) && ctx.hasActiveComplaint;
        if (!personal && !D.CAUSE_RX.containsMatchIn(t)) { hits.push('PATIENT_EDUCATION'); reasons.push('general health question'); }
        else if (ctx.hasActiveComplaint) { hits.push('MEDICAL_GUIDANCE'); reasons.push('lifestyle question about the ongoing problem'); }
      }
    }
    if (D.HISTORY_RX.containsMatchIn(t)) { hits.push('PATIENT_HISTORY'); reasons.push('medical history / medicines / habits'); }
    if (hasSymptom && !(isQ && !syms.length && hits.includes('PATIENT_EDUCATION'))) {
      if (ctx.assessmentGiven) { // after a conclusion only a clearly new problem starts symptom collection again
        const low = new Set(ctx.knownSymptoms.map((x) => x.toLowerCase()));
        if (syms.filter((x) => !low.has(x.toLowerCase())).length >= 2 || /\b(?:new symptom|another problem|also started|now i have)\b/i.test(t)) {
          hits.push('SYMPTOM_REPORTING'); reasons.push('heavy new symptom signal after conclusion');
        } else if (isQ) { hits.push('MEDICAL_GUIDANCE'); reasons.push('post-conclusion follow-up question'); }
      } else { hits.push('SYMPTOM_REPORTING'); reasons.push('describes a symptom'); }
    }
    const answering = ctx.lastAiQuestion != null && ctx.lastAiQuestion.length > 0 && !isQ;
    if (!hits.length && !isQ && ctx.hasActiveComplaint && D.CHARACTERIZATION_RX.containsMatchIn(t)) {
      hits.push('SYMPTOM_REPORTING'); reasons.push('adds timing / trigger detail to the current complaint');
    }
    const wordCount = WS.ksplit(t).filter((w) => w.length > 0).length;
    if (answering && !hits.length && (D.SHORT_ANSWER_RX.containsMatchIn(t) || D.CHARACTERIZATION_RX.containsMatchIn(t) || wordCount <= 12)) {
      hits.push(D.HISTORY_DIMENSIONS.has(ctx.lastAiQuestionDimension ?? '') ? 'PATIENT_HISTORY' : 'SYMPTOM_REPORTING');
      reasons.push("answers the doctor's question");
    }
    if (!hits.length && (D.GREETING_RX.containsMatchIn(t) || D.THANKS_RX.containsMatchIn(t))) { hits.push('CONVERSATION'); reasons.push('greeting / closing'); }
    if (!hits.length) {
      if (isQ && ctx.hasActiveComplaint) { hits.push('MEDICAL_GUIDANCE'); reasons.push('question within an ongoing consultation'); }
      else if (isQ) { hits.push('GENERAL_HEALTH_QUERY'); reasons.push('unclear health question'); }
      else { hits.push('CLARIFICATION_REQUIRED'); reasons.push('intent unclear'); }
    }

    const hitSet = distinct(hits);
    let primary: string;
    if (hitSet.includes('EMERGENCY_ASSESSMENT') && !(emergency || emergencyRx)) primary = 'MEDICAL_GUIDANCE';
    else if (hitSet.includes('SYMPTOM_REPORTING') && !isQ && hitSet.some((h) => h === 'TESTS_INVESTIGATIONS' || h === 'TREATMENT_MEDICATION')) primary = 'SYMPTOM_REPORTING';
    else primary = ORDER.find((o) => hitSet.includes(o))!;
    const secondary = hitSet.filter((h) => h !== primary);

    const prev = ctx.previousStage;
    let stage: string;
    switch (primary) {
      case 'EMERGENCY_ASSESSMENT': stage = 'EMERGENCY_ESCALATION'; break;
      case 'CORRECTION': stage = 'ASSESSMENT_REVIEW'; break;
      case 'CONSULTATION_SUMMARY': stage = 'CONSULTATION_SUMMARY'; break;
      case 'TESTS_INVESTIGATIONS': stage = 'INVESTIGATION_PLANNING'; break;
      case 'POSSIBLE_CONDITIONS': stage = 'DIFFERENTIAL_ASSESSMENT'; break;
      case 'MEDICAL_GUIDANCE': case 'TREATMENT_MEDICATION': stage = 'GUIDANCE_AND_RECOMMENDATIONS'; break;
      case 'CLINICAL_QUESTIONING': stage = 'TARGETED_FOLLOW_UP'; break;
      case 'PATIENT_HISTORY': stage = 'MEDICAL_HISTORY_COLLECTION'; break;
      case 'SYMPTOM_REPORTING': {
        const known = new Set(ctx.knownSymptoms.map((s) => s.toLowerCase()));
        const newSymptom = syms.length > 0 && syms.some((s) => !known.has(s.toLowerCase()));
        if (!ctx.hasActiveComplaint) stage = 'SYMPTOM_COLLECTION';
        else if (newSymptom && ctx.assessmentGiven) stage = 'SYMPTOM_COLLECTION';
        else if (answering && ['TARGETED_FOLLOW_UP', 'SYMPTOM_CHARACTERIZATION', 'MEDICAL_HISTORY_COLLECTION'].includes(prev ?? '')) stage = prev!;
        else if (D.CHARACTERIZATION_RX.containsMatchIn(t) || answering) stage = 'SYMPTOM_CHARACTERIZATION';
        else stage = 'SYMPTOM_COLLECTION';
        break;
      }
      case 'CONVERSATION':
        if (D.THANKS_RX.containsMatchIn(t) && ctx.hasActiveComplaint) stage = 'CONSULTATION_COMPLETED';
        else if (!ctx.hasActiveComplaint) stage = 'GREETING_AND_ONBOARDING';
        else stage = prev ?? 'GREETING_AND_ONBOARDING';
        break;
      default: stage = prev ?? 'GREETING_AND_ONBOARDING';
    }
    const rtype = primary === 'CORRECTION' ? 'PATIENT_CORRECTION' : primary === 'CONVERSATION' ? 'PATIENT_GREETING' : isQ ? 'PATIENT_QUESTION'
      : primary === 'PATIENT_HISTORY' ? 'PATIENT_HISTORY_STATEMENT' : ctx.hasActiveComplaint || answering ? 'ADDITIONAL_SYMPTOM_INFORMATION'
        : 'PATIENT_SYMPTOM_REPORT';
    const strong = primary !== 'GENERAL_HEALTH_QUERY' && primary !== 'CLARIFICATION_REQUIRED';
    return validate(classification({
      speaker: 'patient', primaryCategory: primary, secondaryCategories: secondary, consultationStage: stage,
      responseType: rtype, relatedSymptoms: syms.slice(0, 6), clinicalContextReference: symptomIds.filter((s) => s.length > 0).slice(0, 6),
      safetyLevel: safetyLevel(primary === 'EMERGENCY_ASSESSMENT' && (emergency || emergencyRx), safetySeverity),
      confidence: strong && reasons.length <= 2 ? 'high' : strong ? 'medium' : 'low',
      requiresClarification: primary === 'CLARIFICATION_REQUIRED', reasons: reasons.slice(0, 4),
    }));
  },

  classifyAssistantReply(reply: string, patient: Classification | null = null, facts: ReplyFacts = {}, ctx: TurnContext = turnContext()): Classification {
    const followupDimension = facts.followupDimension ?? null;
    const hasFollowup = facts.hasFollowup ?? followupDimension != null;
    const k = (facts.kind ?? '').trim();
    const text = reply.trim();
    const conds = facts.conditionNames ?? [];
    const mentionsCondition = conds.some((c) => c.length > 0 && text.toLowerCase().includes(c.toLowerCase().slice(0, 12))) ||
      D.EXPLAINS_CAUSE_RX.containsMatchIn(text) || D.CAUSE_RX.containsMatchIn(text);
    const hasTests = !!facts.hasInvestigations || !!facts.hasSuggestedTests;
    const te = text.trimEnd();
    const asks = te.endsWith('?') || te.endsWith('？') || te.endsWith('؟') || hasFollowup;
    const pCat = patient?.primaryCategory ?? null;
    const secondary: string[] = [];
    const reasons: string[] = [];
    const prevOr = ctx.previousStage ?? 'GREETING_AND_ONBOARDING';

    let cat: string; let stage: string; let rtype: string;
    if (facts.redFlag || facts.routingTier === 'emergency' || k === 'emergency') {
      cat = 'EMERGENCY_ASSESSMENT'; stage = 'EMERGENCY_ESCALATION'; rtype = 'EMERGENCY_INSTRUCTION'; reasons.push('emergency instructions');
    } else if (D.CONVERSATION_KINDS.has(k)) {
      const closing = k === 'thanks_bye';
      cat = 'CONVERSATION';
      stage = closing && ctx.hasActiveComplaint ? 'CONSULTATION_COMPLETED'
        : ctx.previousStage != null && ctx.hasActiveComplaint ? ctx.previousStage : 'GREETING_AND_ONBOARDING';
      rtype = !closing ? 'GREETING' : 'ACKNOWLEDGEMENT';
    } else if (k === 'clarify') { cat = 'CLINICAL_QUESTIONING'; stage = 'CHIEF_COMPLAINT_IDENTIFICATION'; rtype = 'CLARIFYING_QUESTION'; }
    else if (k === 'medicine' || pCat === 'TREATMENT_MEDICATION') { cat = 'TREATMENT_MEDICATION'; stage = 'GUIDANCE_AND_RECOMMENDATIONS'; rtype = 'MEDICATION_EXPLANATION'; }
    else if (k === 'lab_report' || pCat === 'TESTS_INVESTIGATIONS') { cat = 'TESTS_INVESTIGATIONS'; stage = 'INVESTIGATION_PLANNING'; rtype = 'TEST_EXPLANATION'; }
    else if (pCat === 'CONSULTATION_SUMMARY') { cat = 'CONSULTATION_SUMMARY'; stage = 'CONSULTATION_SUMMARY'; rtype = 'CONSULTATION_SUMMARY'; }
    else if (pCat === 'CORRECTION') {
      cat = 'CORRECTION'; stage = 'ASSESSMENT_REVIEW'; rtype = asks ? 'FOLLOW_UP_QUESTION' : 'PRELIMINARY_ASSESSMENT';
      if (conds.length) secondary.push('POSSIBLE_CONDITIONS');
      reasons.push('updates the assessment after a correction');
    } else if (pCat === 'POSSIBLE_CONDITIONS') { cat = 'POSSIBLE_CONDITIONS'; stage = 'DIFFERENTIAL_ASSESSMENT'; rtype = 'POSSIBLE_CONDITION_EXPLANATION'; }
    else if (pCat === 'MEDICAL_GUIDANCE') { cat = 'MEDICAL_GUIDANCE'; stage = 'GUIDANCE_AND_RECOMMENDATIONS'; rtype = 'MEDICAL_RECOMMENDATION'; }
    else if ((D.EDUCATION_KINDS.has(k) || pCat === 'PATIENT_EDUCATION') && !(hasFollowup && ctx.hasActiveComplaint && pCat !== 'PATIENT_EDUCATION')) {
      if (ctx.hasActiveComplaint && pCat !== 'PATIENT_EDUCATION') { cat = 'MEDICAL_GUIDANCE'; stage = 'GUIDANCE_AND_RECOMMENDATIONS'; rtype = 'MEDICAL_RECOMMENDATION'; }
      else { cat = 'PATIENT_EDUCATION'; stage = prevOr; rtype = 'PATIENT_EDUCATION'; }
    } else if (hasFollowup) {
      const dim = followupDimension ?? '';
      stage = D.HISTORY_DIMENSIONS.has(dim) ? 'MEDICAL_HISTORY_COLLECTION' : D.CHARACTERIZATION_DIMENSIONS.has(dim) ? 'SYMPTOM_CHARACTERIZATION' : 'TARGETED_FOLLOW_UP';
      cat = ctx.assessmentGiven ? 'FURTHER_QUESTIONING' : 'CLINICAL_QUESTIONING';
      rtype = D.CHARACTERIZATION_DIMENSIONS.has(dim) ? 'CLARIFYING_QUESTION' : 'FOLLOW_UP_QUESTION';
      if (mentionsCondition && conds.length) secondary.push('POSSIBLE_CONDITIONS');
      reasons.push(`asks a ${dim || 'follow-up'} question`);
    } else if (conds.length || k === 'symptoms') {
      const first = !ctx.assessmentGiven;
      cat = first ? 'INITIAL_ASSESSMENT' : 'POSSIBLE_CONDITIONS';
      stage = first ? 'INITIAL_CLINICAL_ASSESSMENT' : 'DIFFERENTIAL_ASSESSMENT';
      rtype = first ? 'PRELIMINARY_ASSESSMENT' : 'POSSIBLE_CONDITION_EXPLANATION';
      if (conds.length && first) secondary.push('POSSIBLE_CONDITIONS');
      if (asks) secondary.push('FURTHER_QUESTIONING');
    } else if (asks && ctx.hasActiveComplaint) { cat = 'CLINICAL_QUESTIONING'; stage = 'TARGETED_FOLLOW_UP'; rtype = 'FOLLOW_UP_QUESTION'; }
    else if (ctx.hasActiveComplaint) { cat = 'MEDICAL_GUIDANCE'; stage = 'GUIDANCE_AND_RECOMMENDATIONS'; rtype = 'CLINICAL_EXPLANATION'; }
    else { cat = 'GENERAL_HEALTH_QUERY'; stage = prevOr; rtype = 'PATIENT_EDUCATION'; }

    if (!['EMERGENCY_ASSESSMENT', 'CONVERSATION', 'PATIENT_EDUCATION'].includes(cat)) {
      if (hasTests && cat !== 'TESTS_INVESTIGATIONS') secondary.push('TESTS_INVESTIGATIONS');
      if (facts.routingHasTitle && cat !== 'MEDICAL_GUIDANCE') secondary.push('MEDICAL_GUIDANCE');
      if (asks && !['CLINICAL_QUESTIONING', 'FURTHER_QUESTIONING'].includes(cat))
        secondary.push(ctx.assessmentGiven ? 'FURTHER_QUESTIONING' : 'CLINICAL_QUESTIONING');
    }
    if (['priority', 'emergency'].includes(facts.routingUrgency ?? '') && cat !== 'EMERGENCY_ASSESSMENT') reasons.push('time-sensitive advice');
    return validate(classification({
      speaker: 'assistant', primaryCategory: cat, secondaryCategories: secondary, consultationStage: stage, responseType: rtype,
      relatedSymptoms: patient?.relatedSymptoms ?? [], clinicalContextReference: patient?.clinicalContextReference ?? [],
      safetyLevel: safetyLevel(cat === 'EMERGENCY_ASSESSMENT', null, facts.routingUrgency ?? null),
      confidence: k || hasFollowup || facts.redFlag ? 'high' : 'medium',
      questionDimension: followupDimension || null, reasons: reasons.slice(0, 4),
    }));
  },

  contextFromHistory(history: HistoryTurn[], symptoms: string[] = []): TurnContext {
    let prevStage: string | null = null;
    const prevCats: string[] = [];
    let active = false;
    let assessed = false;
    let lastQ: string | null = null;
    let lastDim: string | null = null;
    const known = symptoms.filter((s) => s.length > 0);
    for (const h of history) {
      const cl = h.classification ?? null;
      if (cl) {
        prevStage = cl.consultationStage || prevStage;
        const pc = cl.primaryCategory;
        prevCats.push(pc);
        if (pc === 'SYMPTOM_REPORTING' || pc === 'EMERGENCY_ASSESSMENT' || cl.relatedSymptoms.length) active = true;
        cl.relatedSymptoms.forEach((s) => { if (!known.includes(s)) known.push(s); });
        if (h.role === 'assistant' && (['PRELIMINARY_ASSESSMENT', 'POSSIBLE_CONDITION_EXPLANATION'].includes(cl.responseType) ||
          cl.secondaryCategories.includes('POSSIBLE_CONDITIONS') || ['INITIAL_ASSESSMENT', 'POSSIBLE_CONDITIONS'].includes(pc))) assessed = true;
      } else {
        if (h.role === 'user' && D.SYMPTOM_RX.containsMatchIn(h.content.toLowerCase())) active = true;
        if (h.role === 'assistant' && h.hasPossibleConditions) assessed = true;
      }
      if (h.role === 'assistant') {
        const q = h.content.trim();
        const asked = q.endsWith('?') || q.endsWith('？') || q.endsWith('؟') || ['FOLLOW_UP_QUESTION', 'CLARIFYING_QUESTION'].includes(cl?.responseType ?? '');
        lastQ = asked ? (q || 'follow-up question') : null;
        lastDim = cl?.questionDimension ?? null;
      } else if (h.role === 'user') lastQ = null;
    }
    if (known.length) active = true;
    return { previousStage: prevStage, previousCategories: prevCats, hasActiveComplaint: active, assessmentGiven: assessed,
      lastAiQuestion: lastQ, lastAiQuestionDimension: lastDim, knownSymptoms: known };
  },

  classifyExchange(userText: string, reply: string, lang: string, history: HistoryTurn[], facts: ReplyFacts,
    ref: LocalDateTime = LocalDateTime.now()): Exchange {
    const ext = SymptomExtractor.extract(userText, ref);
    const saf = ClinicalSafety.evaluate(userText, lang, null, ext);
    const patient = ConversationClassifier.classifyPatientUtterance(userText, ConversationClassifier.contextFromHistory(history),
      saf.escalateNow || !!facts.redFlag, saf.severity, ext.symptoms.map((s) => s.name));
    const after = ConversationClassifier.contextFromHistory([...history, { role: 'user', content: userText, classification: patient }]);
    const assistant = ConversationClassifier.classifyAssistantReply(reply, patient, facts, after);
    return { patient, assistant, progress: ConversationClassifier.progress([...history.map((h) => h.classification ?? null), patient, assistant]) };
  },

  progress(classifications: Array<Classification | null | undefined>): StageProgress {
    const visited: string[] = [];
    let active: string | null = null;
    for (const c of classifications) {
      const st = c?.consultationStage || null;
      if (!st) continue;
      active = st;
      if (!visited.includes(st)) visited.push(st);
    }
    return { visited, active, emergency: visited.includes('EMERGENCY_ESCALATION') };
  },
};

// ---------------------------------------------------------------- QuestionLoop
const trimEndChars = (s: string, chars: string) => { let e = s.length; while (e > 0 && chars.includes(s[e - 1])) e--; return s.slice(0, e); };
const trimChars = (s: string, chars: string) => { let b = 0; while (b < s.length && chars.includes(s[b])) b++; return trimEndChars(s.slice(b), chars); };
const FRAGMENT_END = rx('[.!?।？\\n]');
const NON_WORD = rx('[^\\p{L}\\p{N}\\p{M}]+');
const qnorm = (s: string) => NON_WORD.replace(s.toLowerCase(), ' ').trim();
const pickLang = (lang: string, item: string[]) => (lang === 'bn' ? item[2] : lang === 'hi' ? item[3] : item[1]);
const isQEnd = (s: string) => s.endsWith('?') || s.endsWith('？') || s.endsWith('؟');

export const QuestionLoop = {
  endsWithQuestion(text: string): boolean { return isQEnd(trimEndChars(text.trimEnd(), '"\'”)')); },

  dropTrailingQuestions(reply: string): string {
    const text = reply.trimEnd();
    const paras = text.split('\n');
    while (paras.length) {
      const sents = CD.SENT_SPLIT.split(paras[paras.length - 1].trim());
      while (sents.length && isQEnd(sents[sents.length - 1].trim())) sents.pop();
      if (sents.length && sents.some((s) => s.trim() !== '')) { paras[paras.length - 1] = sents.join(' '); break; }
      paras.pop();
    }
    return paras.join('\n').trimEnd() || text;
  },

  nextStageQuestion(stage: string | null, lang = 'en', askedTexts: string[] = []): string {
    const asked = askedTexts.join(' ').toLowerCase();
    const order = [stage ?? 'GREETING_AND_ONBOARDING', ...CD.FALLBACK_PATH.filter((s) => s !== stage)];
    for (const st of order) for (const item of CD.STAGE_QUESTIONS.get(st) ?? []) {
      if (['en', 'bn', 'hi'].every((l) => !asked.includes(pickLang(l, item).toLowerCase().slice(0, 40)))) return pickLang(lang, item);
    }
    return pickLang(lang, CD.ANYTHING_ELSE);
  },

  danglingFragment(reply: string): string {
    const t = reply.trimEnd();
    const all = FRAGMENT_END.findAll(t);
    const i = all.length ? all[all.length - 1].end() - 1 : -1;
    return t.substring(i + 1).trim();
  },

  dropDanglingStart(reply: string, question: string): string {
    const frag = QuestionLoop.danglingFragment(reply);
    const f = qnorm(frag);
    if (f.split(' ').length < 2 || !qnorm(question).startsWith(f)) return reply;
    const r = reply.trimEnd();
    return (r.endsWith(frag) ? r.slice(0, r.length - frag.length) : r).trimEnd();
  },

  replyAsks(reply: string, question: string | null | undefined): boolean {
    if (QuestionLoop.endsWithQuestion(reply)) return true;
    if (!question || !question.trim()) return false;
    const q = qnorm(question);
    if (q && qnorm(reply).includes(q)) return true;
    const words = qnorm(QuestionLoop.danglingFragment(reply)).split(' ').filter((w) => w.length > 0);
    if (words.length < 2) return false;
    if (q.startsWith(words.join(' '))) return true;
    const qWords = new Set(q.split(' '));
    return words.filter((w) => qWords.has(w)).length * 2 >= words.length;
  },

  ensureQuestionTurn(reply: string, lang = 'en', stage: string | null = null, priorityQuestion: string | null = null,
    patientClosing = false, askedTexts: string[] = []): [string, string | null] {
    const text = reply.trim();
    if (patientClosing) return [text, null];
    if (priorityQuestion && priorityQuestion.trim()) {
      const q = priorityQuestion.trim();
      if (text.includes(q)) return [text, q];
      return [`${QuestionLoop.dropTrailingQuestions(QuestionLoop.dropDanglingStart(text, q))}\n\n${q}`.trim(), q];
    }
    if (QuestionLoop.endsWithQuestion(text)) return [text, null];
    const q = QuestionLoop.nextStageQuestion(stage, lang, [...askedTexts, text]);
    return [`${text}\n\n${q}`.trim(), q];
  },
};

// ---------------------------------------------------------------- Interruptions
export type InterruptionType = 'CORRECTION' | 'ADDED_SYMPTOM' | 'ACKNOWLEDGEMENT' | 'THINKING_PAUSE' | 'EMERGENCY' | 'GENERAL_BARGE_IN';
const COMPLETION = ["i'm finished speaking", 'i am finished speaking', 'finished speaking', 'done speaking',
  "that's all", 'thats all', 'আমি বলা শেষ করেছি', 'বলা শেষ করেছি', 'এইটুকুই', 'ব্যস এইটুকু',
  'मेरी बात पूरी हो गई है', 'बात पूरी हो गई', 'बस इतना ही'];

export const Interruptions = {
  isCompletionCommand(text: string): boolean {
    const t = text.trim().toLowerCase();
    return t.length > 0 && COMPLETION.some((c) => t.includes(c));
  },
  isAcknowledgement(text: string): boolean {
    const cleaned = trimChars(text.trim().toLowerCase(), '.,!?।');
    if (!cleaned) return false;
    if (CD.ACK_PHRASES.has(cleaned)) return true;
    const words = WS.ksplit(cleaned).filter((w) => w.length > 0);
    return words.length <= 2 && words.every((w) => CD.ACK_PHRASES.has(w));
  },
  classify(text: string, aiIsAskingQuestion = false, lang = 'en'): InterruptionType {
    const t = text.trim();
    if (!t) return 'GENERAL_BARGE_IN';
    if (RedFlags.check(t, lang).triggered) return 'EMERGENCY';
    const low = t.toLowerCase();
    if (CD.CORRECTION_PHRASES.some((p) => low.includes(p))) return 'CORRECTION';
    if (CD.THINKING_PHRASES.some((p) => low.includes(p))) return 'THINKING_PAUSE';
    if (!aiIsAskingQuestion && Interruptions.isAcknowledgement(t)) return 'ACKNOWLEDGEMENT';
    if (CD.ADDED_SYMPTOM_PHRASES.some((p) => low.includes(p))) return 'ADDED_SYMPTOM';
    return 'GENERAL_BARGE_IN';
  },
};
