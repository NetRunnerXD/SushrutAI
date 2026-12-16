// Port of Ai.kt: the AI "answer writer" contract and the prompts. The model only writes the reply and conditions;
// safety, doctor, tests, the question and every card come from the device engine.
import * as PromptData from '../clinical/data/promptData.ts';
import { Languages } from './languages.ts';
import { Persona } from './persona.ts';
import type { ChatTurn, ConditionDto, ConsultationPhase, ProfileFacts, SourceDto } from './models.ts';

export interface DeviceFacts {
  symptoms: string[]; doctor: string | null; timing: string | null; tests: string[]; nextQuestion: string | null;
  routingAlreadySaid: boolean; warning: string | null; phase: ConsultationPhase; questionsAsked: number;
  minQuestions: number; maxQuestions: number; allowDiagnosisAndCards: boolean; allowFollowUpQuestion: boolean;
}
export interface AiRequest {
  text: string; lang: string; history: ChatTurn[]; profile: ProfileFacts; facts: DeviceFacts; symptomatic: boolean;
  /** direct (short, doctor-like) or detailed (fuller explanation). */
  style: string;
}
export interface ModelAnswer {
  reply: string; conditions: ConditionDto[]; selfCare: string[]; watchFor: string[]; provider: string; model: string | null;
  sources: SourceDto[]; more: string | null; prohibitedFood: string[]; readyToConclude: boolean; specialist: string | null;
}
export const modelAnswer = (p: Partial<ModelAnswer> & { reply: string }): ModelAnswer => ({
  conditions: [], selfCare: [], watchFor: [], provider: '', model: null, sources: [], more: null, prohibitedFood: [],
  readyToConclude: false, specialist: null, ...p,
});
export type AiFailure = 'NOT_CONFIGURED' | 'NO_CONSENT' | 'OFFLINE' | 'SERVER_ERROR' | 'BAD_RESPONSE' | 'UNTRUSTED_CERTIFICATE';
export type AiEvent =
  | { type: 'draft'; text: string }
  | { type: 'partial'; conditions?: ConditionDto[]; selfCare?: string[]; watchFor?: string[] }
  | { type: 'answer'; answer: ModelAnswer }
  | { type: 'failed'; reason: AiFailure; detail: string };

const SENT = /(?<=[.!?।])\s+/u;
const BREVITY = "LENGTH (overrides any earlier length rule): no fillers — never open with 'I'm sorry', 'I understand', " +
  "'Thank you', 'Okay' or 'That's reassuring', no empty opener such as 'That helps narrow things down', and never repeat back what the person said. While asking follow-up questions, " +
  '`reply` is at most TWO short sentences: one useful point if there is one, then the question. For a general question, advice ' +
  'or the conclusion, `reply` is ONE paragraph of up to 5 sentences, at most 90 words: the single most useful takeaway ' +
  '(put the key phrase in **bold**) and the practical next steps. ' +
  'Do NOT list conditions, tests, self-care steps or warning signs in `reply` — the app shows them as cards from ' +
  '`possible_conditions`, `suggested_tests`, `self_care` and `watch_for`, so fill those fields fully instead. ' +
  'Put any longer explanation in `more` (optional, at most 90 words, plain sentences). No headings, no bullet lists in `reply`.';
const RELEVANCE_RULE = '- Ask only about things that fit the symptoms the person described. Do NOT screen for chest pain, ' +
  'palpitations or breathlessness unless they mentioned chest, heart, breathing, dizziness or fainting; never repeat a ' +
  "question already asked, and never ask about a symptom they already said they don't have.";
const REPEAT_RULE = '- The doctor and tests above were ALREADY TOLD to the person in an earlier turn and have not changed. ' +
  "Do NOT mention the doctor, the specialist or the tests again (the app's cards show them) unless the person asks about them.";

export const Prompts = {
  BREVITY, RELEVANCE_RULE, REPEAT_RULE,
  language(lang: string): string {
    const name = Languages.name(lang);
    return Languages.hasEngineText(lang) ? `LANGUAGE: write the reply ONLY in ${name}, even if the person mixes in other languages.`
      : `LANGUAGE: write the whole reply ONLY in ${name} (never mix in English sentences), even if the person mixes languages. ` +
        `Include, in ${name}, the doctor and tests from the app's facts exactly as given, and end with the app's next question ` +
        `translated into ${name}.`;
  },
  style: (style: string) => (style === 'detailed'
    ? 'ANSWER STYLE: detailed — `reply` is still short (at most 4 sentences, about 70 words); put the fuller explanation of the likely causes, ' +
      'what each would mean and how they are told apart in `more` (at most 120 words).'
    : 'ANSWER STYLE: direct — like a warm family doctor: the takeaway first.') + '\n' + BREVITY,
  system(lang: string, symptomatic: boolean, phase: ConsultationPhase = 'IDLE', allowDiagnosisAndCards = true): string {
    const m = symptomatic ? PromptData.SYSTEM_PROMPT : PromptData.GENERAL_PROMPT;
    const base = m.get(lang) ?? m.get('en')!;
    let phaseRule = '';
    if (phase === 'QUESTIONING' && !allowDiagnosisAndCards) phaseRule = '\n\nSTAGE OVERRIDE — DIAGNOSTIC QUESTIONING PHASE:\n' +
      '- You are still gathering clinical history to rule out unrelated diseases.\n' +
      '- Do NOT mention any possible diseases/conditions, specialist/doctor recommendations, diagnostic tests, or prohibited foods in `reply` yet.\n' +
      '- Set `ready_to_conclude` to `false` until you have enough clarity across duration, severity, triggers, associated symptoms, and medical history.\n' +
      '- Populate `possible_conditions` internally for clinical tracking only (it will NOT be shown to the patient yet).\n' +
      '- End `reply` with exactly ONE focused, high-value diagnostic question.';
    else if (phase === 'QUESTIONING' && allowDiagnosisAndCards) phaseRule = '\n\nSTAGE OVERRIDE — DIAGNOSTIC CONCLUSION REACHED:\n' +
      '- You now have enough information. Deliver the complete end result clearly.\n' +
      '- Include: (1) `possible_conditions` (ranked), (2) `specialist`, (3) `suggested_tests`, and (4) `prohibited_food` (specific foods/drinks to avoid).\n' +
      '- Set `ready_to_conclude` to `true`.\n' +
      '- Do NOT ask the patient any follow-up questions in `reply` or `follow_up_questions`.';
    else if (phase === 'CONCLUDED' || phase === 'POST_CONCLUSION') phaseRule = '\n\nSTAGE OVERRIDE — POST-CONCLUSION FOLLOW-UP:\n' +
      '- The diagnostic conclusion has already been delivered.\n' +
      "- Answer the patient's follow-up or general question directly and helpfully.\n" +
      '- Do NOT ask any questions to the patient (end with a clear statement, not a question).';
    return base + phaseRule + '\n\n' + Persona.RULES;
  },
  context(p: ProfileFacts, f: DeviceFacts): string {
    const l: string[] = ['PATIENT CONTEXT'];
    if (p.ageYears != null) l.push(`- Age: ${p.ageYears}`);
    if (p.sex != null) l.push(`- Sex: ${p.sex}`);
    if (p.conditions.length) l.push(`- Long-term conditions: ${p.conditions.join(', ')}`);
    if (p.medications.length) l.push(`- Current medicines: ${p.medications.join(', ')}`);
    if (p.allergies.length) l.push(`- Allergies: ${p.allergies.join(', ')}`);
    l.push("CLINICAL REASONING STATE (from the app's checked rules — keep your answer consistent with it)");
    if (f.symptoms.length) l.push(`- Symptoms so far: ${f.symptoms.join(', ')}`);
    if (f.phase === 'QUESTIONING' && !f.allowDiagnosisAndCards) {
      const budget = f.maxQuestions - 1;
      l.push(`- Consultation phase: QUESTIONING — this reply asks question ${f.questionsAsked + 1} of at most ${budget} ` +
        `(the conclusion comes after question ${budget}, or earlier from question ${f.minQuestions - 1} if the picture is already clear). ` +
        'Spend each remaining question on what best separates the likely causes.');
    } else l.push(`- Consultation phase: ${f.phase}`);
    if (f.allowDiagnosisAndCards) {
      if (f.doctor != null) l.push(`- Doctor the app recommends: ${f.doctor}${f.timing != null ? ` (${f.timing})` : ''}`);
      if (f.tests.length) l.push(`- Tests the app suggests: ${f.tests.join(', ')}`);
      if (f.routingAlreadySaid && (f.doctor != null || f.tests.length)) l.push(REPEAT_RULE);
    } else if (f.phase === 'QUESTIONING') {
      l.push("- DO NOT suggest any doctor, specialist, tests, or possible diseases in `reply` yet — still in diagnostic questioning.");
      l.push(RELEVANCE_RULE);
    }
    if (f.warning != null) l.push(`- WARNING SIGN just confirmed in the person's answer. Your FIRST sentence must tell them so plainly, in their language: "${f.warning}" Then continue.`);
    if (f.allowFollowUpQuestion) { if (f.nextQuestion != null) l.push(`- The app will ask this next, so do NOT end with a different question: "${f.nextQuestion}"`); }
    else l.push('- Do NOT ask any follow-up questions in your reply.');
    return l.join('\n') + '\n';
  },
  dropRepeatedRouting(reply: string, doctor: string | null | undefined, tests: string[]): string {
    const names: string[] = [];
    const d = doctor ? (doctor.includes(' — ') ? doctor.slice(0, doctor.indexOf(' — ')) : doctor).trim() : null;
    if (d && d.length >= 4) { names.push(d.toLowerCase()); const w = d.split(' ').find((x) => x.length >= 6); if (w) names.push(w.toLowerCase()); }
    for (const t of tests) { const n = t.replace(/\s*\([^()]*\)/g, '').trim().toLowerCase(); if (n.length >= 3) names.push(n); }
    if (!names.length) return reply;
    let dropped = false;
    const out = reply.split('\n').map((para) => para.split(SENT).filter((s) => {
      const low = s.toLowerCase();
      const repeat = !s.trimEnd().endsWith('?') && names.some((n) => low.includes(n));
      if (repeat) dropped = true;
      return !repeat;
    }).join(' ')).join('\n').replace(/\n{3,}/g, '\n\n').trim();
    return !dropped || !out.trim() ? reply : out;
  },
  guard(reply: string): [string, boolean] {
    let removed = false;
    const out = Persona.stripDisclaimers(reply).split('\n').map((para) => para.split(SENT).filter((s) => {
      const bad = PromptData.BANNED_OUTPUT.some((r) => r.containsMatchIn(s));
      if (bad) removed = true;
      return !bad;
    }).join(' ')).join('\n').replace(/\n{3,}/g, '\n\n').trim();
    return [out, removed];
  },
  completedArray(partialJson: string, key: string): string | null {
    const re = new RegExp(`"${key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}"\\s*:\\s*\\[`);
    const m = re.exec(partialJson);
    if (!m) return null;
    const startAt = m.index + m[0].length - 1;
    let i = startAt, depth = 0, inStr = false, esc = false;
    while (i < partialJson.length) {
      const ch = partialJson[i];
      if (inStr) { if (esc) esc = false; else if (ch === '\\') esc = true; else if (ch === '"') inStr = false; }
      else if (ch === '"') inStr = true;
      else if (ch === '[' || ch === '{') depth++;
      else if (ch === ']' || ch === '}') { depth--; if (depth === 0) return partialJson.slice(startAt, i + 1); }
      i++;
    }
    return null;
  },
  shorten(reply: string, maxWords = 60): [string, string | null] {
    const words = reply.trim().split(/\s+/u);
    if (words.length <= maxWords + 12) return [reply, null];
    const sentences = reply.trim().split(SENT);
    let kept = ''; let n = 0; let i = 0;
    while (i < sentences.length) {
      const w = sentences[i].split(/\s+/u).length;
      if (i > 0 && n + w > maxWords) break;
      if (kept) kept += ' ';
      kept += sentences[i].trim(); n += w; i++;
    }
    const rest = sentences.slice(i).join(' ').trim();
    return [kept, rest || null];
  },
  draftReply(partialJson: string): string | null {
    const m = /"reply"\s*:\s*"/.exec(partialJson);
    if (!m) return null;
    let sb = ''; let i = m.index + m[0].length;
    while (i < partialJson.length) {
      const ch = partialJson[i];
      if (ch === '"') break;
      if (ch === '\\' && i + 1 < partialJson.length) {
        const n = partialJson[i + 1];
        if (n === 'n') sb += '\n'; else if (n === 't') sb += '\t'; else if (n === '"') sb += '"'; else if (n === '\\') sb += '\\';
        else if (n === 'u') { if (i + 5 < partialJson.length) { const c = parseInt(partialJson.slice(i + 2, i + 6), 16); if (!Number.isNaN(c)) sb += String.fromCharCode(c); i += 4; } }
        else sb += n;
        i += 2; continue;
      }
      sb += ch; i++;
    }
    return sb.trim() ? sb : null;
  },
};
