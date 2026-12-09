"use client";

import { useI18n } from "@/lib/i18n";
import { AlertTriangle, Check, CircleDot } from "lucide-react";

/** Backend classification of one conversation turn (app/conversation/classification.py). */
export type TurnClassification = {
  speaker: "patient" | "assistant";
  primary_category: string;
  secondary_categories: string[];
  consultation_stage: string;
  response_type: string;
  related_symptoms?: string[];
  safety_level?: "ROUTINE" | "PRIORITY" | "URGENT" | "EMERGENCY" | string;
  confidence?: "high" | "medium" | "low" | string;
  requires_clarification?: boolean;
  classification_timestamp?: string;
  labels?: { primary_category: string; secondary_categories: string[]; consultation_stage: string; response_type: string };
};

export type ExchangeClassification = {
  patient?: TurnClassification | null;
  assistant?: TurnClassification | null;
};

const CATEGORY_TONE: Record<string, string> = {
  EMERGENCY_ASSESSMENT: "border-danger/40 bg-danger-soft text-danger",
  SYMPTOM_REPORTING: "border-brand/30 bg-brand-soft/60 text-brand",
  SYMPTOM_ANALYSIS: "border-brand/30 bg-brand-soft/60 text-brand",
  CLINICAL_QUESTIONING: "border-info/30 bg-info-soft/60 text-info",
  FURTHER_QUESTIONING: "border-info/30 bg-info-soft/60 text-info",
  INITIAL_ASSESSMENT: "border-accent/40 bg-accent-soft text-text",
  POSSIBLE_CONDITIONS: "border-accent/40 bg-accent-soft text-text",
  TESTS_INVESTIGATIONS: "border-info/30 bg-info-soft/60 text-info",
  TREATMENT_MEDICATION: "border-warn/30 bg-warn-soft/60 text-warn",
  MEDICAL_GUIDANCE: "border-ok/30 bg-ok-soft/60 text-ok",
  PATIENT_HISTORY: "border-border bg-surface-2 text-text",
  PATIENT_EDUCATION: "border-ok/30 bg-ok-soft/60 text-ok",
  CONSULTATION_SUMMARY: "border-brand/30 bg-brand-soft/60 text-brand",
  CORRECTION: "border-warn/30 bg-warn-soft/60 text-warn",
};

/** Category · stage · response type chips for one message. Renders nothing for an unclassified (old) message. */
export function ClassificationChips({ c, align = "start" }: { c?: TurnClassification | null; align?: "start" | "end" }) {
  const { t } = useI18n();
  if (!c?.primary_category) return null;
  const tone = CATEGORY_TONE[c.primary_category] ?? "border-border bg-surface-2 text-muted";
  const emergency = c.safety_level === "EMERGENCY";
  return (
    <div className={`flex flex-wrap items-center gap-1.5 text-[0.6875rem] font-semibold ${align === "end" ? "justify-end" : ""}`}
      aria-label={t.ansConversationClassification}>
      <span className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 ${tone}`} title={t.ansConversationCategory}>
        {emergency && <AlertTriangle aria-hidden className="h-3 w-3" />}
        {c.labels?.primary_category ?? c.primary_category}
      </span>
      {c.labels?.secondary_categories?.map((s) => (
        <span key={s} className="rounded-full border border-border/70 px-2 py-0.5 text-muted" title={t.ansAlsoInvolves}>+ {s}</span>
      ))}
      <span className="rounded-full bg-surface-2 px-2 py-0.5 text-muted" title={t.ansConsultationStage}>
        {c.labels?.consultation_stage ?? c.consultation_stage}
      </span>
      <span className="rounded-full px-1.5 py-0.5 text-muted/90" title={t.ansResponseType}>· {c.labels?.response_type ?? c.response_type}</span>
    </div>
  );
}

/** Stages visited in this consultation, in first-visit order, with the active one highlighted.
 *  Stages can be revisited (a correction returns to Assessment Review); the active one is always the latest. */
export function ConsultationProgress({ items, pending }: { items: (TurnClassification | null | undefined)[]; pending?: string | null }) {
  const { t } = useI18n();
  const seen: { stage: string; label: string }[] = [];
  let active: string | null = null;
  let emergency = false;
  for (const c of items) {
    if (!c?.consultation_stage) continue;
    active = c.consultation_stage;
    if (c.consultation_stage === "EMERGENCY_ESCALATION") emergency = true;
    if (!seen.some((s) => s.stage === c.consultation_stage)) {
      seen.push({ stage: c.consultation_stage, label: c.labels?.consultation_stage ?? c.consultation_stage });
    }
  }
  if (!seen.length) return null;
  return (
    <nav aria-label={t.ansConsultationProgress}
      className={`rounded-[14px] border px-3 py-2 ${emergency ? "border-danger/40 bg-danger-soft/40" : "border-border/70 bg-surface-2/50"}`}>
      <ol className="flex flex-wrap items-center gap-x-1 gap-y-1.5 text-[0.75rem]">
        {seen.map((s, i) => {
          const isActive = s.stage === active;
          return (
            <li key={s.stage} className="flex items-center gap-1">
              {i > 0 && <span aria-hidden className="text-muted/60">›</span>}
              <span aria-current={isActive ? "step" : undefined}
                className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 font-semibold ${
                  isActive
                    ? s.stage === "EMERGENCY_ESCALATION" ? "bg-danger text-on-tone" : "bg-brand text-brand-ink"
                    : "text-muted"
                }`}>
                {isActive ? <CircleDot aria-hidden className="h-3 w-3" /> : <Check aria-hidden className="h-3 w-3 text-ok" />}
                {s.label}
              </span>
            </li>
          );
        })}
      </ol>
      {pending && (
        <p className="mt-1.5 text-[0.75rem] text-muted"><span className="font-semibold text-text">{t.ansStillNeeded} </span>{pending}</p>
      )}
    </nav>
  );
}
