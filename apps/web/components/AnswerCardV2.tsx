"use client";

import {
  Check, ChevronDown, ClipboardList, FileText, FlaskConical, Pill, Share2,
  Stethoscope, ThumbsDown, ThumbsUp, Utensils, Video,
} from "lucide-react";
import Link from "next/link";
import { useState } from "react";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { speak } from "@/lib/voice";
import { ActionLinks, confidenceOf, plainText } from "./AnswerCard";
import { CheckInline } from "./answer/CheckInline";
import { AnswerSection } from "./answer/Section";
import { Causes } from "./answer/Causes";
import { DoNow } from "./answer/DoNow";
import { matchLabs, type ClinicalInvestigationItem, type SpecialistRouting } from "./answer/NextSteps";
import { ClassificationChips, type TurnClassification } from "./answer/Classification";
import { WorkingDifferential, type WorkingDifferentialData } from "./answer/WorkingDifferential";
import { StageSpotlight, stageTone } from "./answer/StageSpotlight";
import { ReplyText, tidyReply } from "./answer/ReplyText";
import { SavedFacts } from "./answer/SavedFacts";
import { Storylines } from "./answer/Storylines";
import {
  Banner, ConfidencePill, DisclaimerChip, PrivacyBadge, SourceList, UrgencyBanner, type Urgency,
} from "./ui/Trust";
import { ListenButton } from "./Voice";

const ORDER: Urgency[] = ["emergency", "see_doctor_24h", "see_doctor_week", "self_care"];
const CONVERSATIONAL = new Set(["greeting", "thanks_bye", "about_app", "off_topic", "attachment", "medicine_photo"]);

type Lab = { id: string; test_name: string; value: number | null; unit?: string; flag?: string; observed_at: string };

export function AnswerCardV2({ a, onFollowUp, onAsk, question, answered }: {
  a: any;
  onFollowUp?: (text: string) => void;
  onAsk?: (text: string) => void;
  question?: string;
  answered?: boolean;
}) {
  const { t, lang } = useI18n();
  const [vote, setVote] = useState<"up" | "down" | null>(null);
  const [activeBox, setActiveBox] = useState<"doctor" | "tests" | null>(null);
  const [addedTests, setAddedTests] = useState(false);
  const [labs, setLabs] = useState<Lab[] | null | undefined>(undefined);
  const [savedDoc, setSavedDoc] = useState(false);

  const s = a?.structured;
  // Running differential (specific conditions the symptoms match), carried and updated at every stage
  const wdiff = (a?.working_differential ?? s?.working_differential ?? null) as WorkingDifferentialData | null;
  const conditions: any[] = s?.possible_conditions ?? [];
  const top = conditions.map((c) => c.urgency as Urgency).sort((x, y) => ORDER.indexOf(x) - ORDER.indexOf(y))[0];
  const clean = plainText(a.reply, t);
  const rich = tidyReply(a.reply, t);
  const terms = conditions.flatMap((c) => [c.name, c.name_en]).filter(Boolean);
  const kind: string = s?.kind ?? (conditions.length ? "symptoms" : "general_health");

  const sendVote = (v: "up" | "down") => {
    const topic = (s?.possible_conditions?.[0]?.name_en || s?.kind || "answer").slice(0, 80);
    api("/me/memory/feedback", { method: "POST", body: JSON.stringify({ kind: "answer", name: topic, value: v }) }).catch(() => {});
  };

  if (kind === "clarify" && s?.clarify) {
    const c = s.clarify;
    const stepLabel = c.mode === "negotiate"
      ? t.yourChoice
      : lang === "hi"
        ? `परामर्श · सवाल ${c.step}`
        : lang === "bn"
          ? `পরামর্শ · প্রশ্ন ${c.step}`
          : `Consultation · Question ${c.step}`;
    return (
      <article className="v2-stagger space-y-3" aria-label="SushrutAI question">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span className="inline-flex items-center gap-1.5 rounded-full border border-brand/25 bg-brand-soft/50 px-3 py-1 text-[0.75rem] font-bold text-brand">
            <Stethoscope aria-hidden className="h-3.5 w-3.5" />
            {stepLabel}
          </span>
          <ListenButton label={t.readAloud} onClick={() => speak(clean, lang, bcp47(lang))} />
        </div>
        <ClassificationChips c={a?.classification?.assistant} />
        <div className="rounded-[16px] border border-border/80 bg-surface-2/50 p-4">
          <p className="display w-full text-[1.2rem] font-bold leading-snug whitespace-pre-line">
            {c.question.replace(/ • /g, "\n• ")}
          </p>
        </div>
        <SavedFacts facts={a.saved_facts} />
        <WorkingDifferential wd={wdiff} lang={lang} />
        {!answered && (
          <div className="space-y-2">
            <div className="flex flex-wrap gap-2">
              {c.options.map((o: any) => (
                <button key={o.value} type="button" onClick={() => onAsk?.(o.label)}
                  className={`btn v2-tile min-h-12 px-4 text-[0.95rem] ${o.value === "yes" || o.value === "more" ? "btn-primary" : "btn-outline"}`}>
                  {o.label}
                </button>
              ))}
            </div>
            <p className="text-[0.875rem] text-muted">{t.orJustSay}</p>
          </div>
        )}
      </article>
    );
  }

  if (CONVERSATIONAL.has(kind)) {
    return (
      <article className="v2-stagger space-y-3" aria-label="SushrutAI answer">
        <ClassificationChips c={a?.classification?.assistant} />
        <div className="w-full space-y-2 rounded-[14px] bg-surface-2/40 p-3.5 text-[1.0625rem] leading-[1.7]">
          {clean.split(/\n{2,}/).map((x, i) => <p key={i} className="whitespace-pre-wrap">{x}</p>)}
        </div>
        {kind === "medicine_photo" && <Storylines items={s?.storylines} />}
        <ActionLinks actions={s?.actions} />
        <div className="flex flex-wrap gap-2">
          <ListenButton label={t.readAloud} onClick={() => speak(clean, lang, bcp47(lang))} />
        </div>
      </article>
    );
  }

  const routing = (a.clinical?.specialist_routing ?? null) as SpecialistRouting | null;
  const invList = (a.clinical?.investigations?.length ? a.clinical.investigations : null) as ClinicalInvestigationItem[] | null;
  const fallbackTests = (s?.suggested_tests ?? []) as string[];
  const testNames = invList ? invList.map((x) => x.investigation_name) : fallbackTests;
  const doctorTitle = routing?.recommended_title || s?.specialist || "";
  // The server classifies every reply (category · stage · response type). Only genuine general-health education
  // gets the education layout — never a keyword match on words like "food" or "sleep" inside clinical advice.
  const cls = (a?.classification?.assistant ?? null) as TurnClassification | null;
  const isGeneralInfo = cls
    ? ["PATIENT_EDUCATION", "GENERAL_HEALTH_QUERY"].includes(cls.primary_category) && conditions.length === 0
    : conditions.length === 0 && !a.clinical?.followup_question && (kind === "general_health" || kind === "nutrition");
  const showDoctorOrTests = !isGeneralInfo && Boolean(doctorTitle || testNames.length);
  const responseStyle =
    typeof window !== "undefined" && window.localStorage.getItem("sushrut.responseStyle") === "detailed"
      ? "detailed"
      : "direct";

  const stage = a.clinical?.consultation_stage as string | undefined;
  const stageLabel =
    stage === "urgent_care" ? (lang === "hi" ? "तुरंत देखभाल सलाह" : lang === "bn" ? "জরুরি পরামর্শ" : "Urgent Care Guidance")
    : stage === "gathering_history" ? (lang === "hi" ? "परामर्श · लक्षण समझ रहे हैं" : lang === "bn" ? "পরামর্শ · লক্ষণ বোঝা হচ্ছে" : "Consultation · Understanding Symptoms")
    : stage === "evaluating" ? (lang === "hi" ? "आकलन और संभावित कारण" : lang === "bn" ? "মূল্যায়ন ও সম্ভাব্য কারণ" : "Assessment & Possibilities")
    : stage === "care_plan" ? (lang === "hi" ? "देखभाल और अगले कदम" : lang === "bn" ? "যত্ন ও পরবর্তী ধাপ" : "Care Plan & Next Steps")
    : null;

  const addTests = () => Promise.all(testNames.slice(0, 5).map((x) =>
    api("/me/visit-questions", { method: "POST", body: JSON.stringify({ text: fill(t.shouldIGetTest, { test: x }).slice(0, 300), source: "chat" }) })))
    .then(() => setAddedTests(true)).catch(() => {});
  const showLabs = () => api<Lab[]>("/reports/labs").then((l) => setLabs(matchLabs(testNames, l))).catch(() => setLabs(null));

  const priorityLabel = (p?: string) => {
    if (p === "urgent_evaluation") return lang === "hi" ? "तुरंत" : lang === "bn" ? "জরুরি" : "Urgent";
    if (p === "considered_later") return lang === "hi" ? "ज़रूरत पड़ने पर" : lang === "bn" ? "প্রয়োজনে" : "Conditional";
    return lang === "hi" ? "नियमित" : lang === "bn" ? "নিয়মিত" : "Routine";
  };

  return (
    <article className="ans-shell v2-stagger space-y-4" data-tone={stageTone(cls?.consultation_stage).tone}
      data-stage={cls?.consultation_stage ?? undefined} aria-label="SushrutAI answer">
      {/* 1. Clinical Summary & Main Doctor Reply (or General Health / Nutrition Guide) */}
      <div className="space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            {cls ? (
              <ClassificationChips c={cls} />
            ) : isGeneralInfo ? (
              <span className="inline-flex items-center gap-1.5 rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2.5 py-0.5 text-[0.75rem] font-bold text-emerald-700">
                <Utensils aria-hidden className="h-3.5 w-3.5" />
                {lang === "hi" ? "स्वास्थ्य जानकारी" : lang === "bn" ? "স্বাস্থ্য শিক্ষা" : "Patient Education"}
              </span>
            ) : (
              stageLabel && (
                <span className="inline-flex items-center gap-1.5 rounded-full border border-brand/25 bg-brand-soft/50 px-2.5 py-0.5 text-[0.75rem] font-bold text-brand">
                  <Stethoscope aria-hidden className="h-3.5 w-3.5" />
                  {stageLabel}
                </span>
              )
            )}
            {!isGeneralInfo && top && <UrgencyBanner urgency={top} specialist={doctorTitle || undefined} />}
          </div>
          <ListenButton label={t.readAloud} onClick={() => speak(clean, lang, bcp47(lang))} />
        </div>

        {a.clinical?.returning_patient && (
          <Banner tone="info" title={t.returningPatientNote}>
            {a.clinical.prior_encounter_summary && <p>{a.clinical.prior_encounter_summary}</p>}
          </Banner>
        )}
        {a.clinical?.needs_clarification && a.clinical?.clarification_prompt && (
          <Banner tone="warning">{a.clinical.clarification_prompt}</Banner>
        )}
        {s?.clinical_recap && (
          <p className="rounded-[10px] border border-border/60 bg-surface/80 px-3 py-2 text-[0.875rem] text-muted">
            <span className="font-semibold text-text">{lang === "hi" ? "अभी तक समझा: " : lang === "bn" ? "এখন পর্যন্ত যা বোঝা গেছে: " : "What I've understood: "}</span>
            {s.clinical_recap}
          </p>
        )}
        <ReplyText text={rich} terms={terms} label={t.whenToSeeDoctor} />
        <SavedFacts facts={a.saved_facts} />
        <Storylines items={s?.storylines} />
      </div>

      {/* 1b. Stage spotlight: a visual card that changes with the consultation stage */}
      {!isGeneralInfo && <StageSpotlight a={a} lang={lang} />}

      {/* 2. Separate Clickable Cards: Doctor to Visit & Specific Tests (only for clinical/disease turns) */}
      {!isGeneralInfo && (Boolean(doctorTitle) || testNames.length > 0 || showDoctorOrTests) && (
        <div className="space-y-2.5">
          <div className="ans-bento">
            {Boolean(doctorTitle) && (
              <button
                type="button"
                onClick={() => setActiveBox((cur) => cur === "doctor" ? null : "doctor")}
                aria-expanded={activeBox === "doctor"}
                className={`v2-tile flex w-full min-w-0 flex-col justify-between gap-2 rounded-[16px] border p-3.5 text-start shadow-[var(--e1)] ${
                  activeBox === "doctor"
                    ? "border-brand bg-brand-soft/35"
                    : "border-border/75 bg-surface hover:border-brand/50"
                }`}
              >
                <div className="flex w-full items-center justify-between gap-2">
                  <span className="grid h-9 w-9 shrink-0 place-items-center rounded-[10px] bg-brand-soft text-brand">
                    <Stethoscope aria-hidden className="h-4 w-4" />
                  </span>
                  <span className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-surface-2 px-2.5 py-0.5 text-[0.72rem] font-bold text-brand">
                    {routing?.tier_label?.split(" ")[0] || (lang === "hi" ? "डॉक्टर" : lang === "bn" ? "ডাক্তার" : "Doctor")}
                    <ChevronDown aria-hidden className={`h-3.5 w-3.5 transition-transform duration-200 ${activeBox === "doctor" ? "rotate-180" : ""}`} />
                  </span>
                </div>
                <div className="min-w-0 space-y-0.5 break-words">
                  <p className="text-[0.7rem] font-bold uppercase tracking-wider text-muted">
                    {lang === "hi" ? "किस डॉक्टर को दिखाएं" : lang === "bn" ? "কোন ডাক্তার দেখাবেন" : "Doctor to Visit"}
                  </p>
                  <p className="text-[0.95rem] font-bold leading-snug text-text">
                    {doctorTitle || "General Physician"}
                  </p>
                  {routing?.recommended_qualification ? (
                    <p className="text-[0.78rem] leading-snug text-muted">{routing.recommended_qualification}</p>
                  ) : routing?.primary_specialty && (
                    <p className="text-[0.78rem] leading-snug text-muted">
                      {routing.primary_specialty}
                      {routing.secondary_specialties?.length ? ` · ${routing.secondary_specialties[0]}` : ""}
                    </p>
                  )}
                  {routing?.confidence === "best_guess" && (
                    <p className="text-[0.72rem] font-semibold text-muted">
                      {lang === "hi" ? "सबसे उपयुक्त विभाग" : lang === "bn" ? "সবচেয়ে উপযুক্ত বিভাগ" : "Most likely department"}
                    </p>
                  )}
                </div>
              </button>
            )}

            {(testNames.length > 0 || showDoctorOrTests) && (
              <button
                type="button"
                onClick={() => setActiveBox((cur) => cur === "tests" ? null : "tests")}
                aria-expanded={activeBox === "tests"}
                className={`v2-tile flex w-full min-w-0 flex-col justify-between gap-2 rounded-[16px] border p-3.5 text-start shadow-[var(--e1)] ${
                  activeBox === "tests"
                    ? "border-info bg-info-soft/35"
                    : "border-border/75 bg-surface hover:border-info/50"
                }`}
              >
                <div className="flex w-full items-center justify-between gap-2">
                  <span className="grid h-9 w-9 shrink-0 place-items-center rounded-[10px] bg-info-soft text-info">
                    <FlaskConical aria-hidden className="h-4 w-4" />
                  </span>
                  <span className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-surface-2 px-2.5 py-0.5 text-[0.72rem] font-bold text-info">
                    {testNames.length ? `${testNames.length} ${lang === "hi" ? "जांच" : lang === "bn" ? "পরীক্ষা" : testNames.length === 1 ? "test" : "tests"}` : "Optional"}
                    <ChevronDown aria-hidden className={`h-3.5 w-3.5 transition-transform duration-200 ${activeBox === "tests" ? "rotate-180" : ""}`} />
                  </span>
                </div>
                <div className="min-w-0 space-y-0.5 break-words">
                  <p className="text-[0.7rem] font-bold uppercase tracking-wider text-muted">
                    {lang === "hi" ? "संभावित जांच" : lang === "bn" ? "সম্ভাব্য পরীক্ষা" : "Specific Tests"}
                  </p>
                  {testNames.length ? (
                    <p className="text-[0.95rem] font-bold leading-snug text-text">
                      {testNames.slice(0, 2).join(" · ")}{testNames.length > 2 ? ` +${testNames.length - 2}` : ""}
                    </p>
                  ) : (
                    <p className="text-[0.875rem] font-semibold text-muted">
                      {lang === "hi" ? "डॉक्टर तय करेंगे" : lang === "bn" ? "চিকিৎসক নির্ধারণ করবেন" : "Decided after exam"}
                    </p>
                  )}
                  <p className="text-[0.78rem] leading-snug text-muted">
                    {lang === "hi" ? "विवरण के लिए टैप करें" : lang === "bn" ? "বিস্তারিত দেখতে ট্যাপ করুন" : "Tap for details & rationale"}
                  </p>
                </div>
              </button>
            )}
          </div>

          {activeBox === "doctor" && (
            <div className="v2-panel-in space-y-3 rounded-[16px] border border-brand/35 bg-brand-soft/25 p-3.5 text-[0.9375rem]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="font-bold text-text">{routing?.doctor_title || doctorTitle || "General Physician"}</p>
                {routing?.tier_label && (
                  <span className="rounded-full bg-surface px-2.5 py-0.5 text-[0.75rem] font-bold text-brand shadow-[var(--rim)]">
                    {routing.tier_label}
                  </span>
                )}
              </div>
              {(routing?.department || routing?.recommended_qualification) && (
                <dl className="grid grid-cols-1 gap-x-3 gap-y-1.5 rounded-[12px] border border-border/70 bg-surface p-2.5 text-[0.875rem] sm:grid-cols-[auto_1fr]">
                  {routing?.department && (<><dt className="font-semibold text-muted">Department</dt><dd className="min-w-0 break-words">{routing.department}</dd></>)}
                  {routing?.recommended_qualification && (<><dt className="font-semibold text-muted">Qualification</dt><dd className="min-w-0 break-words font-semibold text-text">{routing.recommended_qualification}</dd></>)}
                  {routing?.qualification_pathway && (<><dt className="font-semibold text-muted">Training path</dt><dd className="min-w-0 break-words text-text/85">{routing.qualification_pathway}</dd></>)}
                  {routing?.consult_timing && (<><dt className="font-semibold text-muted">When</dt><dd className={`min-w-0 break-words ${routing.urgency === "emergency" ? "font-bold text-danger" : routing.urgency === "priority" ? "font-semibold text-warn" : ""}`}>{routing.consult_timing}</dd></>)}
                </dl>
              )}
              {routing?.why_appropriate && <p className="text-[0.875rem] leading-relaxed text-text/90">{routing.why_appropriate}</p>}
              {(routing?.gp_first || routing?.super_specialist) && (
                <ul className="space-y-1.5 text-[0.8125rem]">
                  {routing?.gp_first?.note && (
                    <li className="flex gap-2">
                      <span className={`mt-0.5 shrink-0 rounded-full px-2 py-0.5 text-[0.6875rem] font-bold ${routing.gp_first.appropriate ? "bg-ok-soft text-ok" : "bg-surface-2 text-muted"}`}>
                        {routing.gp_first.appropriate ? "GP first: OK" : "GP first: not ideal"}
                      </span>
                      <span className="text-text/85">{routing.gp_first.note}</span>
                    </li>
                  )}
                  {routing?.super_specialist?.note && (
                    <li className="flex gap-2">
                      <span className={`mt-0.5 shrink-0 rounded-full px-2 py-0.5 text-[0.6875rem] font-bold ${routing.super_specialist.needed ? "bg-brand-soft text-brand" : "bg-surface-2 text-muted"}`}>
                        {routing.super_specialist.needed ? "Super-specialist: yes" : "Super-specialist: not now"}
                      </span>
                      <span className="text-text/85">{routing.super_specialist.note}</span>
                    </li>
                  )}
                </ul>
              )}
              {routing?.referral_plan?.length ? (
                <div className="space-y-1.5">
                  <p className="text-[0.75rem] font-bold uppercase tracking-wider text-muted">
                    {routing.qualification_tier === "emergency" ? "After emergency care" : "Second specialist — only if"}
                  </p>
                  <ul className="space-y-1.5">
                    {routing.referral_plan.map((r, i) => (
                      <li key={i} className="rounded-[10px] border border-border/70 bg-surface px-2.5 py-2 text-[0.8125rem]">
                        <span className="font-semibold text-text">{r.doctor_title}</span>
                        <span className="text-muted"> · {r.qualification}</span>
                        <p className="mt-0.5 text-text/85">{r.when}</p>
                      </li>
                    ))}
                  </ul>
                </div>
              ) : routing?.alternative ? (
                <p className="text-[0.8125rem] text-text/85">
                  <strong className="text-text">Alternative:</strong> {routing.alternative.doctor_title} ({routing.alternative.qualification}) — {routing.alternative.when}
                </p>
              ) : null}
              {routing?.possible_considerations?.length ? (
                <p className="text-[0.8125rem] text-text/85">
                  <strong className="text-text">Conditions to rule out:</strong> {routing.possible_considerations.join(" · ")}
                </p>
              ) : null}
              {routing?.carry_to_visit?.length ? (
                <div>
                  <p className="text-[0.75rem] font-bold uppercase tracking-wider text-muted">Carry to your visit</p>
                  <ul className="mt-1 list-disc space-y-0.5 ps-5 text-[0.8125rem]">
                    {routing.carry_to_visit.map((c, i) => <li key={i}>{c}</li>)}
                  </ul>
                </div>
              ) : null}
              {routing?.emergency_warning_signs?.length && routing.qualification_tier !== "emergency" ? (
                <div className="rounded-[10px] border border-danger/30 bg-danger-soft/40 px-2.5 py-2">
                  <p className="text-[0.75rem] font-bold uppercase tracking-wider text-danger">Go to emergency / call 108 if</p>
                  <ul className="mt-1 list-disc space-y-0.5 ps-5 text-[0.8125rem] text-text">
                    {routing.emergency_warning_signs.map((c, i) => <li key={i}>{c}</li>)}
                  </ul>
                </div>
              ) : null}
              {routing?.qualification_glossary && Object.keys(routing.qualification_glossary).length > 0 && (
                <details className="text-[0.8125rem]">
                  <summary className="cursor-pointer font-semibold text-brand">What do these degrees mean?</summary>
                  <dl className="mt-1.5 space-y-1">
                    {Object.entries(routing.qualification_glossary).map(([k, v]) => (
                      <div key={k}><dt className="inline font-bold">{k}: </dt><dd className="inline text-text/85">{v}</dd></div>
                    ))}
                  </dl>
                </details>
              )}
              {(routing?.credential_notice || routing?.verify_note) && (
                <p className="text-[0.75rem] text-muted">{routing.credential_notice || routing.verify_note}</p>
              )}
              <div className="flex flex-wrap gap-2 pt-1">
                <a href="https://esanjeevani.mohfw.gov.in" target="_blank" rel="noreferrer"
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-full bg-brand px-3.5 text-[0.8125rem] font-semibold text-brand-ink">
                  <Video aria-hidden className="h-4 w-4" />{t.findDoctor}
                </a>
                <Link href="/me/visit"
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-full border border-border-input bg-surface px-3.5 text-[0.8125rem] font-semibold hover:bg-surface-2">
                  <Stethoscope aria-hidden className="h-4 w-4" />{t.prepareVisit}
                </Link>
              </div>
            </div>
          )}

          {activeBox === "tests" && (
            <div className="v2-panel-in space-y-2.5 rounded-[16px] border border-info/35 bg-info-soft/25 p-3.5 text-[0.9375rem]">
              {invList ? (
                <ul className="space-y-2">
                  {invList.map((inv, idx) => (
                    <li key={idx} className="rounded-[12px] border border-border/70 bg-surface p-2.5">
                      <div className="flex flex-wrap items-center justify-between gap-1.5">
                        <span className="font-bold text-text">{inv.investigation_name}</span>
                        <span className={`rounded-full px-2 py-0.5 text-[0.72rem] font-semibold ${
                          inv.priority_context === "urgent_evaluation" ? "bg-danger-soft text-danger"
                          : inv.priority_context === "considered_later" ? "bg-surface-2 text-muted"
                          : "bg-brand-soft/60 text-brand"
                        }`}>{priorityLabel(inv.priority_context)}</span>
                      </div>
                      {inv.what_it_evaluates && <p className="mt-1 text-[0.8125rem] text-muted"><strong className="text-text/80">What it checks:</strong> {inv.what_it_evaluates}</p>}
                      {inv.why_relevant && <p className="mt-0.5 text-[0.875rem] text-text/90"><strong className="text-text/80">Why: </strong>{inv.why_relevant}</p>}
                      {inv.interpreted_by && <p className="mt-0.5 text-[0.8125rem] text-muted"><strong className="text-text/80">Read by:</strong> {inv.interpreted_by}</p>}
                      {inv.safety_considerations && <p className="mt-0.5 text-[0.8125rem] font-medium text-warn">{inv.safety_considerations}</p>}
                    </li>
                  ))}
                </ul>
              ) : fallbackTests.length ? (
                <ul className="list-disc space-y-1 ps-5 text-[0.9375rem]">
                  {fallbackTests.map((x, i) => <li key={i}>{x}</li>)}
                </ul>
              ) : (
                <p className="text-[0.875rem] text-muted">No specific tests are required right now; your doctor will advise after examination.</p>
              )}
              {!!testNames.length && (
                <div className="flex flex-wrap gap-2 pt-1">
                  <button type="button" onClick={addTests} disabled={addedTests}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-full bg-surface px-3 text-[0.8125rem] font-semibold shadow-[var(--rim)] hover:bg-surface-2 disabled:opacity-70">
                    <ClipboardList aria-hidden className="h-4 w-4" />{addedTests ? t.testsAdded : t.addTestsToList}
                  </button>
                  <button type="button" onClick={showLabs} disabled={labs !== undefined}
                    className="inline-flex min-h-10 items-center gap-1.5 rounded-full bg-surface px-3 text-[0.8125rem] font-semibold shadow-[var(--rim)] hover:bg-surface-2 disabled:opacity-70">
                    <FileText aria-hidden className="h-4 w-4" />{t.showMyResults}
                  </button>
                </div>
              )}
              {labs !== undefined && (
                labs?.length ? (
                  <ul className="space-y-1 rounded-[12px] border border-border bg-surface p-2.5 text-[0.875rem]">
                    {labs.map((l) => (
                      <li key={l.id} className="flex justify-between gap-2">
                        <span>{l.test_name}</span>
                        <span className={l.flag === "H" || l.flag === "L" ? "font-semibold text-danger" : ""}>
                          {l.value ?? "—"} {l.unit ?? ""}
                        </span>
                      </li>
                    ))}
                  </ul>
                ) : <p className="text-[0.8125rem] text-muted">{t.noMatchingResults}</p>
              )}
            </div>
          )}
        </div>
      )}

      {/* 3. Possible Causes (only for clinical/disease turns) */}
      {!isGeneralInfo && (wdiff?.conditions?.length
        ? <WorkingDifferential wd={wdiff} lang={lang} />
        : <Causes conditions={conditions} onAsk={onAsk} defaultOpen={responseStyle === "detailed"} />)}

      {/* 4. Space-Optimized What to Do Now & Food / Lifestyle */}
      <div className="ans-bento">
        <div className="min-w-0">
          <DoNow care={kind === "symptoms" ? s?.self_care : s?.tips} watch={s?.watch_for} question={question}
            symptomatic={kind === "symptoms"} defaultOpen />
        </div>
        {s?.nutrition?.length > 0 && (
          <div className="min-w-0">
            <AnswerSection id="food" icon={Utensils} title={t.nutrition} defaultOpen={isGeneralInfo} summary={s.nutrition.length}>
              <ul className="list-disc space-y-1 ps-5 text-[0.9375rem] leading-snug">
                {s.nutrition.map((x: string, i: number) => <li key={i}>{x}</li>)}
              </ul>
            </AnswerSection>
          </div>
        )}
      </div>

      {/* Inline symptom checker (from the earlier layout): step through the complaint with taps */}
      {kind === "symptoms" && s?.suggest_check !== false && question && !answered && (
        <AnswerSection id="check-inline" icon={Stethoscope}
          title={lang === "hi" ? "लक्षण जाँच — कदम दर कदम" : lang === "bn" ? "উপসর্গ যাচাই — ধাপে ধাপে" : "Check this symptom step by step"}
          defaultOpen={false}>
          <CheckInline complaint={question} />
        </AnswerSection>
      )}

      {/* 5. Medicine links, Follow-up Question & Doctor Note */}
      {s?.medicine_links?.length > 0 && (
        <div className="flex flex-wrap gap-2">
          {s.medicine_links.map((m: any) => (
            <Link key={m.id} href={`/medicines/${m.id}`} className="inline-flex min-h-11 items-center gap-1.5 rounded-full bg-surface-2 px-3 text-[0.875rem] font-semibold">
              <Pill aria-hidden className="h-4 w-4 text-muted" />{t.aboutMedicine}: {m.name}
            </Link>
          ))}
        </div>
      )}

      {a.clinical?.followup_question && (
        <section className={`rounded-[16px] p-3.5 ${answered ? "border border-border bg-surface-2/60" : "border-2 border-brand/40 bg-brand-soft/30"}`}>
          <div className="mb-1 flex flex-wrap items-center justify-between gap-2">
            <h3 className={`flex items-center gap-1.5 font-bold ${answered ? "text-muted" : "text-brand"}`}>
              <ClipboardList aria-hidden className="h-5 w-5" />{t.prioritizedQuestion}
            </h3>
            {answered && (
              <span className="inline-flex items-center gap-1 rounded-full bg-ok-soft px-2.5 py-0.5 text-[0.75rem] font-semibold text-ok">
                <Check aria-hidden className="h-3.5 w-3.5" />Answered
              </span>
            )}
          </div>
          <p className="text-[1.0625rem] font-semibold leading-snug">{a.clinical.followup_question.question}</p>
          {a.clinical.followup_question.why_asking && (
            <p className="mt-1 text-[0.8125rem] text-muted">{a.clinical.followup_question.why_asking}</p>
          )}
          {!answered && (() => {
            // Tap-to-answer chips matched to the kind of question (restored from the earlier layout)
            const fq = a.clinical.followup_question;
            const ansType = fq.answer_type as string | undefined;
            const chips = ansType === "duration"
              ? (lang === "hi" ? ["आज से", "2–3 दिन से", "1 हफ़्ते से ज़्यादा"] : lang === "bn" ? ["আজ থেকে", "২–৩ দিন", "এক সপ্তাহের বেশি"] : ["Since today", "2–3 days", "More than a week"])
              : ansType === "severity"
                ? (lang === "hi" ? ["हल्का", "मध्यम", "तेज़ / गंभीर"] : lang === "bn" ? ["হালকা", "মাঝারি", "তীব্র"] : ["Mild", "Moderate", "Severe"])
                : ansType === "free_text" ? [] : [t.yes, t.no, t.unsure];
            return (
              <div className="mt-2.5 flex flex-wrap gap-2">
                {chips.map((lbl, i) => (
                  <button key={lbl} type="button" onClick={() => onAsk?.(lbl)}
                    className={`btn ${i === 0 && ansType !== "duration" && ansType !== "severity" ? "btn-primary" : "btn-outline"} min-h-11 px-4`}>{lbl}</button>
                ))}
                <button type="button" onClick={() => onFollowUp?.("")} className="btn btn-outline min-h-11">{t.replyToQuestion}</button>
              </div>
            );
          })()}
        </section>
      )}

      {!a.clinical?.followup_question && !answered && s?.follow_up_questions?.length > 0 && onAsk && (
        <section className="rounded-[16px] border border-brand/25 bg-brand-soft/20 p-3.5">
          <p className="mb-2 text-[0.8125rem] font-bold text-brand">
            {lang === "hi" ? "बातचीत जारी रखें" : lang === "bn" ? "পরামর্শ চালিয়ে যান" : "Continue the consultation"}
          </p>
          <div className="flex flex-wrap gap-2">
            {s.follow_up_questions.slice(0, 3).map((qText: string, idx: number) => (
              <button
                key={idx}
                type="button"
                onClick={() => onAsk(qText)}
                className="rounded-full border border-border-input bg-surface px-3.5 py-2 text-left text-[0.875rem] font-medium text-text transition-colors hover:border-brand/50 hover:bg-brand-soft/30"
              >
                {qText}
              </button>
            ))}
          </div>
        </section>
      )}

      {s?.doctor_note && (
        <section className="rounded-[14px] border border-info/30 bg-info-soft/40 p-3 text-[0.875rem]">
          <p className="font-semibold text-info">{lang === "hi" ? "डॉक्टर को दिखाते समय यह बताएं" : lang === "bn" ? "ডাক্তারকে দেখানোর সময় এটি বলুন" : "What to mention to your doctor"}</p>
          <p className="mt-0.5 text-text">{s.doctor_note}</p>
        </section>
      )}

      {/* 6. Footer Trust & Actions */}
      <div className="flex flex-wrap items-center gap-2">
        {kind === "symptoms" && <ConfidencePill level={confidenceOf(a)} />}
        {a.tier && <PrivacyBadge local={a.tier === "L"} />}
        {a.clinical?.encounter_id && (
          <Link href="/context" className="rounded-full bg-surface-2 px-3 py-1 text-[0.8125rem] font-semibold hover:bg-border">
            {t.navContext} →
          </Link>
        )}
      </div>
      <SourceList sources={a.citations ?? []} consulted={s?.consulted ?? []} />
      <DisclaimerChip />

      <div className="flex flex-wrap gap-2 border-t border-border pt-3">
        {question && (
          <button disabled={savedDoc} aria-pressed={savedDoc}
            onClick={() => api("/me/visit-questions", { method: "POST", body: JSON.stringify({ text: question.slice(0, 300), source: "chat" }) })
              .then(() => setSavedDoc(true)).catch(() => {})}
            className="inline-flex min-h-11 items-center gap-1.5 rounded-full bg-surface-2 px-3 text-[0.875rem] font-semibold">
            {savedDoc ? <Check aria-hidden className="h-4 w-4 text-ok" /> : <Stethoscope aria-hidden className="h-4 w-4" />}
            {savedDoc ? t.savedForDoctor : t.saveForDoctor}
          </button>
        )}
        <button onClick={() => { setVote("up"); sendVote("up"); }} aria-pressed={vote === "up"} aria-label={t.helpful}
          className={`grid h-11 w-11 place-items-center rounded-full ${vote === "up" ? "bg-ok-soft text-ok" : "bg-surface-2"}`}>
          <ThumbsUp aria-hidden className="h-4 w-4" />
        </button>
        <button onClick={() => { setVote("down"); sendVote("down"); }} aria-pressed={vote === "down"} aria-label={t.notHelpful}
          className={`grid h-11 w-11 place-items-center rounded-full ${vote === "down" ? "bg-danger-soft text-danger" : "bg-surface-2"}`}>
          <ThumbsDown aria-hidden className="h-4 w-4" />
        </button>
        {typeof navigator !== "undefined" && "share" in navigator && (
          <button onClick={() => navigator.share({ title: "SushrutAI", text: `${a.reply}\n\n${t.disclaimerShort}` }).catch(() => {})}
            className="inline-flex min-h-11 items-center gap-1.5 rounded-full bg-surface-2 px-3 text-[0.875rem] font-semibold">
            <Share2 aria-hidden className="h-4 w-4" />{t.share}
          </button>
        )}
      </div>
    </article>
  );
}
