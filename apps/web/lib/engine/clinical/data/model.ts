// Port of apps/android/domain/clinical/.../data/Model.kt (types only; Rx lives in ../rx.ts).
import type { Rx } from '../rx.ts';

/** `red_flags.Rule` */
export interface Rule {
  id: string;
  kind: string;
  patterns: Rx[];
  messageEn: string;
  messageHi: string;
  requiresAll: string[][];
}
export type RedFlagRule = Rule;

/** `extract._SYMPTOM_LEXICON` row. */
export interface LexiconEntry { name: string; pattern: Rx; location: string | null }

export interface LabeledRx { pattern: Rx; label: string }

/** `specialist_kb.Specialist` */
export interface Specialist {
  key: string;
  doctorTitle: string;
  department: string;
  specialistQualification: string;
  superQualification: string | null;
  pathway: string;
  conditions: string[];
  gpFirstOk: boolean;
  gpFirstNote: string;
  superWhen: string;
  carry: string[];
  emergencySigns: string[];
}

export interface SecondaryReferral { specialty: string; whenText: string }

export interface MultiSystemPattern {
  key: string;
  cueGroups: string[][];
  primary: string;
  whyFirst: string;
  secondary: SecondaryReferral[];
  considerations: string[];
}

/** `routing.SpecialtyProfile` */
export interface SpecialtyProfile {
  specialty: string;
  primaryCues: string[];
  comboCues: string[][];
  dmMchCues: string[];
  minDaysForSpecialist: number;
}

/** `investigations.InvestigationTemplate` */
export interface InvestigationTemplate {
  name: string;
  group: string;
  aliases: string[];
  purposeCategory: string;
  whyRelevant: string;
  whatItEvaluates: string;
  triggerCues: string[];
  minDurationDays: number;
  urgentCues: string[];
  laterOnly: boolean;
  invasive: boolean;
  radiation: boolean;
  contrastRisk: boolean;
  limitations: string;
  interpretedBy: string;
  requiresAll: string[];
}
