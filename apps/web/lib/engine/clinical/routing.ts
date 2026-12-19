// Port of Routing.kt and Investigations.kt: specialist_kb.py, routing.py and investigations.py.
import * as R from './data/routingData.ts';
import * as SD from './data/specialistData.ts';
import * as ID from './data/investigationData.ts';
import type { InvestigationTemplate, MultiSystemPattern, Specialist, SpecialtyProfile } from './data/model.ts';
import { rx, escapeRx } from './rx.ts';
import { distinct, sortedBy, sortedByDescending } from './kt.ts';
import { asNumber, type Extraction } from './extract.ts';
import type { SafetyAssessment } from './safety.ts';

/** What the app knows about the patient (replaces the backend's DB-backed MemoryContext). */
export interface PatientContext {
  ageYears: number | null;
  pregnant: boolean;
  conditions: string[];
  medications: string[];
  activeSymptomNames: string[];
  activeSymptomDurations: string[];
}
export function patientContext(p: Partial<PatientContext> = {}): PatientContext {
  return { ageYears: null, pregnant: false, conditions: [], medications: [], activeSymptomNames: [], activeSymptomDurations: [], ...p };
}

const has = (s: string, cue: string) => s.includes(cue);

export const SpecialistKb = {
  specialistFor(key: string | null | undefined): Specialist {
    return SD.SPECIALISTS.get(key ?? '') ?? SD.SPECIALISTS.get('General Medicine')!;
  },
  glossaryFor(...quals: string[]): Map<string, string> {
    const text = quals.filter((q) => q.length > 0).join(' ');
    const out = new Map<string, string>();
    for (const [abbr, v] of SD.GLOSSARY) if (rx('(?<![A-Za-z])' + escapeRx(abbr) + '(?![A-Za-z])').containsMatchIn(text)) out.set(abbr, v);
    return out;
  },
  matchMultiSystem(signal: string): MultiSystemPattern | null {
    const low = signal.toLowerCase();
    return SD.MULTI_SYSTEM_PATTERNS.find((p) => p.cueGroups.every((g) => g.some((c) => has(low, c)))) ?? null;
  },
  vagueComplaintSpecialty(signal: string): string | null {
    const low = signal.toLowerCase();
    const hit = (SD.VAGUE_COMPLAINT_SPECIALTY as unknown as Array<[string[], string]>).find(([cues]) => cues.some((c) => has(low, c)));
    return hit ? hit[1] : null;
  },
  /** 'one month' -> '1 month', 'a couple of weeks' -> '2 weeks' (only before a time unit). */
  numberWordsToDigits(text: string): string {
    return SD.NUM_WORD_RE.replace(text, (m) => `${SD.NUMBER_WORDS.get(m.group(1)!.toLowerCase())} `);
  },
};

export interface Referral { specialty: string; doctorTitle: string; qualification: string; whenText: string }

export interface Routing {
  primarySpecialty: string;
  secondarySpecialties: string[];
  qualificationTier: string; // emergency | dm_mch | md_ms_dnb | mbbs
  everyday?: boolean;        // new, mild and common: home care, a General Physician only if it does not settle
  tierLabel: string;
  recommendedTitle: string;
  doctorTitle: string;
  department: string;
  recommendedQualification: string;
  qualificationPathway: string;
  urgency: string; // emergency | priority | routine
  consultTiming: string;
  confidence: string; // strong | best_guess
  whyAppropriate: string;
  firstConsultReason: string;
  gpFirstAppropriate: boolean;
  gpFirstNote: string;
  superSpecialistNeeded: boolean;
  superSpecialistNote: string;
  alternative: Referral | null;
  referralPlan: Referral[];
  nextSteps: string[];
  carryToVisit: string[];
  emergencyWarningSigns: string[];
  possibleConsiderations: string[];
  qualificationGlossary: Map<string, string>;
  multiSystemPattern: string | null;
  credentialNotice: string | null;
  reasoningFactors: string[];
  durationDays: number | null;
}

interface SpecialtyClassification {
  primary: string; secondary: string[]; maxDays: number; reasons: string[]; pattern: string | null;
  signal: string; topScore: number; ranked: string[];
}

const PROFILE_BY_NAME = new Map<string, SpecialtyProfile>(R.PROFILES.map((p) => [p.specialty, p]));
const DUR_EXACT = rx('(\\d+(?:\\.\\d+)?)\\s*(day|days|week|weeks|month|months|দিন|সপ্তাহ|মাস|दिन|हफ़्ते|महीने)', true);
const DUR_MEM = rx('(\\d+(?:\\.\\d+)?)\\s*(day|week|month|year)', true);
const GP_FALLBACK_NOTE = 'Go directly to the specialist named above. A General Physician is only a fallback if no ' +
  'specialist appointment is available soon.';
const PSYCH_CORE = rx('(?i)(?:depress|anxi|panic|suicid|self.?harm|hallucin|obsess|low mood|hopeless|worthless|voices|উদ্বেগ|বিষণ্ণ|অবসাদ|आत्महत्या|अवसाद|चिंता|घबराहट)');
const PHYSICAL = rx('(?i)(?:pain|ache|weak|fever|vomit|diarr|breath|cough|bleed|blood|weight loss|swell|numb|walk|dizz|faint|rash|burning|nausea|stool|urine|জ্বর|ব্যথা|দুর্বল|বমি|बुखार|दर्द|कमज़ोर|कमजोर|उल्टी)');
const PAREN = rx('\\s*\\([^()]*\\)');
const MULTISPACE = rx('\\s{2,}');

function maxDays(ex: Extraction, ctx: PatientContext, text: string): number {
  let best = 0.0;
  for (const s of ex.symptoms) { const d = s.temporal.durationDays; if (d != null && d !== 0) best = Math.max(best, d); }
  for (const d of ctx.activeSymptomDurations) {
    const m = DUR_MEM.find(d);
    if (m) {
      const u = m.group(2)!.toLowerCase();
      const mult = u.startsWith('y') ? 365 : u.startsWith('m') ? 30 : u.startsWith('w') ? 7 : 1;
      best = Math.max(best, asNumber(m.group(1)) * mult);
    }
  }
  const m = DUR_EXACT.find(SpecialistKb.numberWordsToDigits(text));
  if (m) {
    const u = m.group(2)!.toLowerCase();
    const mult = ['month', 'months', 'মাস', 'महीने'].includes(u) ? 30 : ['week', 'weeks', 'সপ্তাহ', 'हफ़्ते'].includes(u) ? 7 : 1;
    best = Math.max(best, asNumber(m.group(1)) * mult);
  }
  return best;
}

function classify(text: string, ex: Extraction, ctx: PatientContext, safety: SafetyAssessment): SpecialtyClassification {
  const symNames = [...ex.symptoms.map((s) => s.name), ...ctx.activeSymptomNames];
  const triggers = ex.symptoms.flatMap((s) => s.triggers);
  const pregnant = ctx.pregnant || ['pregnant', 'pregnancy', 'trimester', 'গর্ভবতী', 'गर्भवती'].some((c) => text.toLowerCase().includes(c));
  const signal = [text, symNames.join(' '), triggers.join(' '), ctx.conditions.join(' '), ctx.medications.join(' '),
    safety.positiveFindings.join(' '), ''].join(' ').toLowerCase();
  const days = maxDays(ex, ctx, text);
  const scores: Array<[number, SpecialtyProfile, string[]]> = [];
  for (const prof of R.PROFILES) {
    let score = 0;
    const reasons: string[] = [];
    const matched = prof.primaryCues.filter((c) => has(signal, c));
    if (matched.length) { score += matched.length * 2; reasons.push(`Clinical cues: ${matched.slice(0, 3).join(', ')}`); }
    for (const combo of prof.comboCues) if (combo.every((c) => has(signal, c))) { score += 4; reasons.push(`Symptom/history combination: ${combo.join(' + ')}`); }
    if (prof.specialty === 'Paediatrics' && ctx.ageYears != null && ctx.ageYears < 18) { score += 6; reasons.push(`Patient age (${Math.trunc(ctx.ageYears)} yrs)`); }
    if (prof.specialty === 'Obstetrics' && pregnant) { score += 7; reasons.push('Pregnancy context'); }
    if (prof.specialty === 'Emergency Medicine' && safety.escalateNow) { score += 8; reasons.push('Emergency red-flag criteria triggered'); }
    if (prof.specialty === 'Psychiatry' && safety.severity === 'mental_health') { score += 6; reasons.push('Mental-health safety concern'); }
    if (score > 0) {
      if (days >= 14 && prof.specialty !== 'Emergency Medicine') score += 1;
      scores.push([score, prof, reasons]);
    }
  }
  const sorted = sortedByDescending(scores, (s) => s[0]);
  if (!sorted.length) {
    return { primary: 'General Medicine', secondary: [], maxDays: days,
      reasons: ['Undifferentiated initial complaint without organ-specific red flags'], pattern: null, signal, topScore: 0, ranked: [] };
  }
  const top = sorted[0];
  let primary = top[1].specialty;
  let reasons = top[2].slice(0, 4);
  const baseTop = top[0] - (primary === 'Emergency Medicine' && safety.escalateNow ? 8 : 0);
  const threshold = Math.max(4, Math.floor(baseTop / 2));
  let secondary = sorted.slice(1, 4).filter((s) => s[1].specialty !== primary && s[0] >= threshold).map((s) => s[1].specialty);
  const pattern = SpecialistKb.matchMultiSystem(signal);
  if (pattern && primary !== 'Emergency Medicine') {
    primary = pattern.primary;
    secondary = pattern.secondary.map((s) => s.specialty);
    reasons = [`Multi-system pattern: ${pattern.whyFirst}`, ...reasons.slice(0, 2)];
  }
  const physicalFirst = primary === 'Psychiatry' && safety.severity !== 'mental_health' && !PSYCH_CORE.containsMatchIn(signal) &&
    PHYSICAL.containsMatchIn(signal);
  if (physicalFirst) {
    primary = 'General Medicine';
    secondary = distinct(['Psychiatry', ...secondary].filter((s) => s !== 'General Medicine')).slice(0, 3);
    reasons = ["Physical symptoms are checked first; sleep trouble alone doesn't point to a mental-health cause", ...reasons.slice(0, 2)];
  }
  const ranked = sorted.map((s) => s[1].specialty).filter((s) => !physicalFirst || s !== 'Psychiatry');
  return { primary, secondary, maxDays: days, reasons, pattern: pattern?.key ?? null, signal, topScore: top[0], ranked };
}

const shortQual = (q: string | null | undefined) => MULTISPACE.replace(PAREN.replace(q ?? '', '').trim(), ' ');
const priorityFloor = (signal: string) =>
  (R.PRIORITY_FLOOR as unknown as Array<[string[], string[]]>).some(([a, b]) => a.some((c) => has(signal, c)) && b.some((c) => has(signal, c)));
function ref(key: string, whenText: string): Referral {
  const kb = SpecialistKb.specialistFor(key);
  return { specialty: key, doctorTitle: kb.doctorTitle, qualification: kb.superQualification ?? kb.specialistQualification, whenText };
}

export const SpecialistRouter = {
  classify,
  route(text: string, ex: Extraction, safety: SafetyAssessment, ctx: PatientContext = patientContext()): Routing {
    const c = classify(text, ex, ctx, safety);
    let primary = c.primary;
    let secondary = c.secondary;
    const signal = c.signal.toLowerCase();
    let prof = PROFILE_BY_NAME.get(primary) ?? null;
    let kb = SpecialistKb.specialistFor(primary);
    const pattern = SD.MULTI_SYSTEM_PATTERNS.find((p) => p.key === c.pattern) ?? null;
    const credential = R.DOCTOR_QUERY.containsMatchIn(text) ? R.CREDENTIAL_NOTICE : null;
    const urgency = ['urgent', 'mental_health'].includes(safety.severity) || priorityFloor(signal) ? 'priority' : 'routine';
    let bestGuess = false;

    const build = (organ: string | null, tier: string, tierLabel: string, title: string, doc: Specialist, qual: string, urg: string,
      why: string, first: string, gpOk: boolean, gpNote: string, superNeeded: boolean, superNote: string,
      alternative: Referral | null, plan: Referral[], next: string[]): Routing => {
      const o = SpecialistKb.specialistFor(organ ?? primary);
      const emergency = tier === 'emergency';
      return {
        primarySpecialty: primary, secondarySpecialties: secondary, qualificationTier: tier, tierLabel,
        recommendedTitle: title, doctorTitle: doc.doctorTitle, department: doc.department,
        recommendedQualification: qual, qualificationPathway: doc.pathway, urgency: urg,
        consultTiming: R.CONSULT_TIMING.get(urg) ?? R.CONSULT_TIMING.get('routine')!,
        confidence: bestGuess ? 'best_guess' : 'strong', whyAppropriate: why, firstConsultReason: first,
        gpFirstAppropriate: emergency ? gpOk : false, gpFirstNote: emergency ? gpNote : GP_FALLBACK_NOTE,
        superSpecialistNeeded: superNeeded, superSpecialistNote: superNote, alternative, referralPlan: plan, nextSteps: next,
        carryToVisit: distinct([...o.carry, 'A list of all current medicines (or the strips)', 'Any previous reports related to this problem']).slice(0, 6),
        emergencyWarningSigns: o.emergencySigns.length ? o.emergencySigns : R.GENERAL_EMERGENCY_SIGNS,
        possibleConsiderations: pattern?.considerations ?? [],
        qualificationGlossary: SpecialistKb.glossaryFor(qual, ...plan.map((p) => p.qualification), alternative?.qualification ?? ''),
        multiSystemPattern: pattern?.key ?? null, credentialNotice: credential, reasoningFactors: c.reasons,
        durationDays: c.maxDays !== 0 ? c.maxDays : null,
      };
    };

    // 1. Emergency overrides everything
    if (safety.escalateNow || primary === 'Emergency Medicine') {
      const organKey = pattern?.primary ?? [primary, ...secondary].find((s) => s !== 'Emergency Medicine' && s !== 'General Medicine') ?? null;
      const em = SpecialistKb.specialistFor('Emergency Medicine');
      const plan = organKey ? [ref(organKey, 'After emergency assessment and stabilisation, for ongoing care.')] : [];
      return build(organKey ?? 'Emergency Medicine', 'emergency', 'Emergency Care', em.doctorTitle, em, em.specialistQualification, 'emergency',
        'Warning signs in what you described need immediate in-person emergency evaluation rather than an outpatient specialist appointment.',
        'Emergency departments can check vital signs, run urgent tests (ECG, blood tests, scans) and start treatment immediately.',
        false, em.gpFirstNote, false, 'The emergency team will call the right specialist (e.g. a Cardiologist or Neurologist) if needed.',
        null, plan, ['Call 108 / 112 or go to the nearest emergency department now.',
          'Do not drive yourself if you feel faint, breathless or have chest pain.',
          'Carry your medicine list if it is at hand — do not delay to collect reports.']);
    }

    // 2. A new, mild, everyday complaint: home care first, then a General Physician (routing.py is_everyday_complaint)
    if (urgency === 'routine' && !pattern && primary !== 'Paediatrics' && primary !== 'Obstetrics' && !ctx.conditions.length && !ctx.pregnant
      && (ctx.ageYears == null || ctx.ageYears >= 5) && c.maxDays <= 7 && R.EVERYDAY.containsMatchIn(signal) && !R.NOT_EVERYDAY.containsMatchIn(signal)) {
      primary = 'General Medicine'; secondary = [];
      const gp = SpecialistKb.specialistFor('General Medicine');
      const why = 'This is a common, mild problem that is new and has no warning signs. It usually settles at home within a few days.';
      return { ...build(null, 'mbbs', 'General Physician', gp.doctorTitle, gp, 'MBBS or MD General Medicine', urgency, why, why, true, gp.gpFirstNote,
        false, 'Not needed for this problem.', null, [], ['Rest, drink enough water and watch how it changes.',
          'See a General Physician if it is not better in 3 days, or sooner if it gets worse.']),
      gpFirstAppropriate: true, gpFirstNote: gp.gpFirstNote, everyday: true,
      consultTiming: 'Only if it is not better in 3 days, or sooner if it gets worse or a warning sign appears.' };
    }

    // 3. Targeted care: always a specialist (best guess when the evidence is weak)
    if (primary === 'General Medicine' || primary === 'Internal Medicine') {
      const ranked = c.ranked.filter((s) => !['General Medicine', 'Internal Medicine', 'Emergency Medicine'].includes(s));
      const guess = ranked[0] ?? SpecialistKb.vagueComplaintSpecialty(signal);
      if (guess != null) { primary = guess; secondary = secondary.filter((s) => s !== guess); }
      bestGuess = true;
      prof = PROFILE_BY_NAME.get(primary) ?? null;
      kb = SpecialistKb.specialistFor(primary);
    } else if (c.topScore < 4 && pattern == null) {
      bestGuess = true;
    }

    // 4. Specialist: broad vs super-speciality
    const hasDmTrigger = prof?.dmMchCues.some((cue) => has(signal, cue)) === true;
    let secPlan = (pattern?.secondary ?? []).map((s) => ref(s.specialty, s.whenText));
    if (!secPlan.length) secPlan = secondary.slice(0, 2).map((s) => ref(s, 'If your doctor finds features that involve this system as well.'));
    const reasons2 = c.reasons.slice(0, 2).join('; ') || 'Your symptom pattern';

    if (R.SUPER_BY_DEFINITION.has(primary)) {
      const why = `${reasons2} points clearly to ${kb.department.toLowerCase()}. A ${kb.doctorTitle} (${kb.superQualification}) is trained to evaluate exactly this.`;
      return build(null, 'dm_mch', 'DM / MCh / DrNB Super-Specialist', `${kb.doctorTitle} — ${shortQual(kb.superQualification)}`, kb,
        kb.superQualification ?? kb.specialistQualification, urgency, why,
        pattern?.whyFirst ?? (kb.superWhen || why), false, kb.gpFirstNote, true,
        kb.superWhen || 'This organ system is managed by a super-specialist.',
        ref('Internal Medicine', 'If a specialist appointment is not available within the advised time, an MD physician can start the evaluation and tests.'),
        secPlan, [`Book an appointment with a ${kb.doctorTitle} in the ${kb.department} department.`,
          'Carry the reports and medicine list below — they save repeat tests.',
          'Ask the specialist which of the suggested tests are needed before or after the examination.']);
    }
    const needsSuper = kb.superQualification != null && hasDmTrigger;
    const qual = needsSuper ? kb.superQualification! : kb.specialistQualification;
    const why = `${reasons2} — this fits ${kb.department.toLowerCase()}, so a ${kb.doctorTitle} — ${shortQual(qual)} — is the appropriate doctor.`;
    const alt = secPlan[0] ?? ref('Internal Medicine', 'Only if this specialist is not available soon — an MD physician can start the evaluation.');
    const superNote = needsSuper ? kb.superWhen
      : kb.superQualification != null && kb.superWhen ? `Not needed now. ${kb.superQualification} is considered only if: ${kb.superWhen}`
        : 'Not needed for this problem.';
    return build(null, needsSuper ? 'dm_mch' : 'md_ms_dnb',
      needsSuper ? 'DM / MCh / DrNB Super-Specialist' : 'MD / MS / DNB Specialist',
      `${kb.doctorTitle} — ${shortQual(qual)}`, kb, qual, urgency, why, why,
      kb.gpFirstOk && !R.DIRECT_ACCESS.has(primary), kb.gpFirstNote, needsSuper, superNote, alt, secPlan,
      [`Book an appointment with a ${kb.doctorTitle} in the ${kb.department} department.`,
        'Carry the reports and medicine list below.', 'Ask which of the suggested tests are needed after the examination.']);
  },
};

// ---------------------------------------------------------------- Investigations.kt
export interface Investigation {
  name: string;
  group: string;
  domain: string;
  whatItEvaluates: string;
  whyRelevant: string;
  priority: string; // Routine | Conditional | Urgent
  interpretedBy: string;
  supportingFindings: string[];
  safetyNote: string | null;
  limitations: string;
}

function daysIn(text: string): number {
  let best = 0.0;
  for (const m of ID.DUR_RE.findAll(SpecialistKb.numberWordsToDigits(text))) {
    const u = m.group(2)!.toLowerCase();
    const mult = u.startsWith('year') ? 365 : ['month', 'months', 'মাস', 'महीने'].includes(u) ? 30
      : ['week', 'weeks', 'সপ্তাহ', 'हफ़्ते', 'हफ्ते'].includes(u) ? 7 : 1;
    best = Math.max(best, asNumber(m.group(1)) * mult);
  }
  return best;
}

interface Pick { score: number; tpl: InvestigationTemplate; matched: string[]; priority: string; note: string | null }

function select(signal: string, durationDays: number, emergency: boolean, pregnant: boolean, renalRisk: boolean,
  contrastAllergy: boolean, maxItems: number): Pick[] {
  const low = signal.toLowerCase();
  if (!low.trim()) return [];
  const picked: Pick[] = [];
  for (const tpl of ID.CATALOGUE) {
    if (tpl.minDurationDays > 0 && durationDays < tpl.minDurationDays && !tpl.urgentCues.some((c) => has(low, c))) continue;
    const matched = tpl.triggerCues.filter((c) => has(low, c));
    if (!matched.length) continue;
    if (tpl.requiresAll.length && !tpl.requiresAll.some((c) => has(low, c))) continue;
    const urgent = tpl.urgentCues.some((c) => has(low, c)) || (emergency && tpl.urgentCues.length > 0 && tpl.triggerCues.some((c) => has(low, c)));
    if (emergency && !urgent) continue;
    const priority = urgent ? 'Urgent' : tpl.laterOnly || tpl.invasive || tpl.contrastRisk ? 'Conditional' : 'Routine';
    const notes: string[] = [];
    if (pregnant && tpl.radiation) notes.push('Pregnancy caution: avoid ionizing radiation unless essential; ask about ultrasound or MRI instead.');
    if (tpl.contrastRisk && (renalRisk || contrastAllergy)) notes.push('Kidney/allergy caution: tell your doctor about kidney disease or a contrast/iodine allergy before any contrast scan.');
    if (tpl.invasive) notes.push('Invasive test: considered only after a specialist examination and your consent.');
    const score = matched.length * 2 + (urgent ? 6 : 0) - (priority === 'Conditional' ? 3 : 0);
    picked.push({ score, tpl, matched, priority, note: notes.length ? notes.join(' ') : null });
  }
  const sorted = sortedByDescending(picked, (p) => p.score);
  const first = sorted.filter((p) => p.priority !== 'Conditional');
  const cond = sorted.filter((p) => p.priority === 'Conditional');
  let nCond = Math.min(cond.length, first.length ? Math.max(1, first.length) : 1, Math.max(0, maxItems - Math.min(first.length, maxItems - 1)));
  if (!first.length) nCond = Math.min(cond.length, 1);
  const out = [...first.slice(0, Math.max(0, maxItems - nCond)), ...cond.slice(0, nCond)];
  return sortedBy(out, (p) => (p.priority === 'Conditional' ? 1 : 0) * 1e6 - p.score);
}

export const Investigations = {
  recommendForTurn(signalText: string, durationDays = 0.0, emergency = false, pregnant = false, maxItems = 4): Investigation[] {
    const days = durationDays !== 0 ? durationDays : daysIn(signalText);
    const low = signalText.toLowerCase();
    const renal = ['kidney', 'ckd', 'renal', 'creatinine'].some((c) => low.includes(c));
    return select(signalText, days, emergency, pregnant, renal, false, maxItems).map((p) => {
      const t = p.tpl;
      return {
        name: t.name, group: t.group, domain: ID.DOMAIN.get(t.group) ?? 'other',
        whatItEvaluates: t.whatItEvaluates, whyRelevant: t.whyRelevant, priority: p.priority,
        interpretedBy: t.interpretedBy !== ID.DEFAULT_INTERPRETER ? t.interpretedBy : ID.INTERPRETER.get(t.name) ?? t.interpretedBy,
        supportingFindings: p.matched, safetyNote: p.note,
        limitations: p.note != null ? `${t.limitations} ${p.note}`.trim() : t.limitations,
      };
    });
  },
};


