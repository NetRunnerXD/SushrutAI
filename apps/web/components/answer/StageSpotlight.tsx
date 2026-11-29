"use client";

import {
  Activity, AlertTriangle, CalendarClock, ClipboardCheck, FlaskConical, HeartPulse, History, Lightbulb,
  ListChecks, MessageCircleQuestion, Phone, RefreshCcw, Stethoscope,
} from "lucide-react";
import type { ReactNode } from "react";

/** Visual "spotlight" for the current consultation stage — a different card for each kind of reply. */

type Sym = { name: string; duration?: string | null; severity?: string | null; anatomical_location?: string | null; triggers?: string[] };
type Inv = { investigation_name: string; priority?: string; why_relevant?: string; interpreted_by?: string };

const L = (lang: string, en: string, bn: string, hi: string) => (lang === "bn" ? bn : lang === "hi" ? hi : en);

/** Stage → accent tone + icon (drives the card band colour and the response box accent). */
export function stageTone(stage?: string | null): { tone: string; Icon: any } {
  switch (stage) {
    case "EMERGENCY_ESCALATION": return { tone: "danger", Icon: AlertTriangle };
    case "SYMPTOM_COLLECTION": case "CHIEF_COMPLAINT_IDENTIFICATION": case "SYMPTOM_CHARACTERIZATION": return { tone: "brand", Icon: Activity };
    case "MEDICAL_HISTORY_COLLECTION": return { tone: "info", Icon: History };
    case "TARGETED_FOLLOW_UP": return { tone: "info", Icon: MessageCircleQuestion };
    case "INITIAL_SYMPTOM_ANALYSIS": case "INITIAL_CLINICAL_ASSESSMENT": case "DIFFERENTIAL_ASSESSMENT": return { tone: "accent", Icon: Lightbulb };
    case "INVESTIGATION_PLANNING": return { tone: "info", Icon: FlaskConical };
    case "GUIDANCE_AND_RECOMMENDATIONS": case "FOLLOW_UP_AND_MONITORING": return { tone: "ok", Icon: HeartPulse };
    case "ASSESSMENT_REVIEW": return { tone: "warn", Icon: RefreshCcw };
    case "CONSULTATION_SUMMARY": case "CONSULTATION_COMPLETED": return { tone: "brand", Icon: ClipboardCheck };
    default: return { tone: "brand", Icon: Stethoscope };
  }
}

function Shell({ tone, icon: Icon, title, kicker, children }: { tone: string; icon: any; title: string; kicker?: string; children: ReactNode }) {
  return (
    <section className={`ans-spot ans-tone-${tone} relative overflow-hidden rounded-[18px] border p-4`} aria-label={title}>
      <div className="mb-3 flex items-center gap-2.5">
        <span className="ans-spot-icon grid h-9 w-9 shrink-0 place-items-center rounded-[12px]"><Icon aria-hidden className="h-[18px] w-[18px]" /></span>
        <div className="min-w-0">
          {kicker && <p className="text-[0.6875rem] font-bold uppercase tracking-[0.08em] opacity-75">{kicker}</p>}
          <h3 className="font-bold leading-tight text-text">{title}</h3>
        </div>
      </div>
      {children}
    </section>
  );
}

const SEV: Record<string, number> = { mild: 1, moderate: 2, severe: 3 };

function SymptomSnapshot({ syms, lang, dimension }: { syms: Sym[]; lang: string; dimension?: string }) {
  const facets: { key: string; label: string; done: boolean }[] = [
    { key: "onset", label: L(lang, "When it started", "কবে শুরু", "कब शुरू"), done: syms.some((s) => s.duration) },
    { key: "severity", label: L(lang, "How bad", "কতটা তীব্র", "कितना तेज़"), done: syms.some((s) => s.severity && s.severity !== "unknown") },
    { key: "location", label: L(lang, "Where", "কোথায়", "कहाँ"), done: syms.some((s) => s.anatomical_location) },
    { key: "triggers", label: L(lang, "What triggers it", "কী করলে বাড়ে", "किससे बढ़ता है"), done: syms.some((s) => s.triggers?.length) },
  ];
  const done = facets.filter((f) => f.done).length;
  return (
    <Shell tone="brand" icon={Activity} kicker={L(lang, "Symptom snapshot", "উপসর্গের ছবি", "लक्षणों की झलक")}
      title={L(lang, "What you've told me so far", "এখন পর্যন্ত যা বলেছেন", "अब तक आपने जो बताया")}>
      <ul className="flex flex-wrap gap-2">
        {syms.map((s, i) => {
          const lv = SEV[s.severity ?? ""] ?? 0;
          return (
            <li key={`${s.name}-${i}`} className="ans-chip-rise inline-flex items-center gap-2 rounded-full border border-border bg-surface px-3 py-1.5 text-[0.875rem]"
              style={{ animationDelay: `${i * 60}ms` }}>
              <span className="font-semibold capitalize">{s.name}</span>
              {s.duration && <span className="text-muted">· {s.duration}</span>}
              {lv > 0 && (
                <span className="flex gap-0.5" aria-label={`severity ${s.severity}`}>
                  {[1, 2, 3].map((n) => <span key={n} className={`h-1.5 w-2.5 rounded-sm ${n <= lv ? "bg-danger/80" : "bg-border"}`} />)}
                </span>
              )}
            </li>
          );
        })}
      </ul>
      <div className="mt-3.5">
        <div className="mb-1.5 flex items-center justify-between text-[0.75rem] font-semibold text-muted">
          <span>{L(lang, "Picture of the problem", "সমস্যার চিত্র", "समस्या की तस्वीर")}</span>
          <span>{done}/{facets.length}</span>
        </div>
        <div className="ans-meter h-1.5 overflow-hidden rounded-full bg-border/70">
          <span className="block h-full rounded-full bg-brand" style={{ width: `${(done / facets.length) * 100}%` }} />
        </div>
        <ul className="mt-2 flex flex-wrap gap-1.5 text-[0.75rem]">
          {facets.map((f) => (
            <li key={f.key} className={`rounded-full px-2 py-0.5 ${f.done ? "bg-ok-soft text-ok" : f.key === dimension ? "bg-brand text-brand-ink" : "bg-surface-2 text-muted"}`}>
              {f.done ? "✓ " : f.key === dimension ? "• " : ""}{f.label}
            </li>
          ))}
        </ul>
      </div>
    </Shell>
  );
}

function WhyAsking({ fq, lang, answered }: { fq: any; lang: string; answered: number }) {
  return (
    <Shell tone="info" icon={MessageCircleQuestion} kicker={L(lang, "Doctor's next question", "ডাক্তারের পরের প্রশ্ন", "डॉक्टर का अगला सवाल")}
      title={L(lang, "Why I'm asking this", "কেন জিজ্ঞাসা করছি", "मैं यह क्यों पूछ रहा हूँ")}>
      <p className="text-[0.9375rem] leading-relaxed text-text/90">{fq.why_asking || fq.reason}</p>
      <div className="mt-3 flex items-center gap-1.5" aria-label={`${answered} questions answered`}>
        {Array.from({ length: Math.max(4, answered + 1) }).map((_, i) => (
          <span key={i} className={`h-2 flex-1 rounded-full transition-colors ${i < answered ? "bg-info" : i === answered ? "ans-pulse bg-info/60" : "bg-border/70"}`} />
        ))}
      </div>
      <p className="mt-1.5 text-[0.75rem] text-muted">{L(lang, "Each answer sharpens the possible causes and the right tests.", "প্রতিটি উত্তর সম্ভাব্য কারণ ও সঠিক পরীক্ষা আরও স্পষ্ট করে।", "हर जवाब से संभावित कारण और सही जाँचें साफ़ होती हैं।")}</p>
    </Shell>
  );
}

function HistoryCard({ lang, extraction, fq }: { lang: string; extraction: any; fq?: any }) {
  const items = [
    { key: "conditions", label: L(lang, "Long-term conditions", "দীর্ঘমেয়াদি অসুখ", "पुरानी बीमारियाँ"), val: (extraction?.conditions ?? []).map((c: any) => c.name).join(", ") },
    { key: "meds", label: L(lang, "Current medicines", "বর্তমান ওষুধ", "चल रही दवाएँ"), val: (extraction?.medications ?? []).map((m: any) => m.name || m.raw_name).filter(Boolean).join(", ") },
    { key: "allergies", label: L(lang, "Allergies", "অ্যালার্জি", "एलर्जी"), val: (extraction?.allergies ?? []).map((a: any) => a.substance || a.name).filter(Boolean).join(", ") },
  ];
  return (
    <Shell tone="info" icon={History} kicker={L(lang, "Medical history", "চিকিৎসার ইতিহাস", "चिकित्सा इतिहास")}
      title={L(lang, "Your health background", "আপনার স্বাস্থ্যের পটভূমি", "आपकी सेहत की पृष्ठभूमि")}>
      <ul className="grid gap-2 sm:grid-cols-3">
        {items.map((it) => (
          <li key={it.key} className="rounded-[12px] border border-border/70 bg-surface p-2.5">
            <p className="text-[0.75rem] font-semibold text-muted">{it.label}</p>
            <p className={`mt-0.5 text-[0.875rem] ${it.val ? "font-semibold text-text" : "text-muted"}`}>
              {it.val || (fq?.dimension === "meds" && it.key === "meds" || fq?.dimension === "pmh" && it.key === "conditions"
                ? L(lang, "Asking now…", "এখন জিজ্ঞাসা করছি…", "अभी पूछ रहे हैं…") : "—")}
            </p>
          </li>
        ))}
      </ul>
    </Shell>
  );
}

function TestPlan({ invs, lang }: { invs: Inv[]; lang: string }) {
  const groups: { key: string; label: string; cls: string }[] = [
    { key: "Urgent", label: L(lang, "Urgent", "জরুরি", "तुरंत"), cls: "border-danger/40 bg-danger-soft/50" },
    { key: "Routine", label: L(lang, "First tests", "প্রথম পরীক্ষা", "पहली जाँचें"), cls: "border-info/30 bg-info-soft/40" },
    { key: "Conditional", label: L(lang, "Only if needed", "প্রয়োজন হলে", "ज़रूरत पड़ने पर"), cls: "border-border bg-surface-2/60" },
  ];
  return (
    <Shell tone="info" icon={FlaskConical} kicker={L(lang, "Test plan", "পরীক্ষার পরিকল্পনা", "जाँच योजना")}
      title={L(lang, "Which tests, in what order", "কোন পরীক্ষা, কোন ক্রমে", "कौन-सी जाँच, किस क्रम में")}>
      <div className="grid gap-2 sm:grid-cols-[repeat(auto-fit,minmax(12rem,1fr))]">
        {groups.map((g) => {
          const list = invs.filter((i) => (i.priority ?? "Routine") === g.key);
          if (!list.length) return null;
          return (
            <div key={g.key} className={`rounded-[14px] border p-2.5 ${g.cls}`}>
              <p className="mb-1.5 text-[0.75rem] font-bold uppercase tracking-wide text-muted">{g.label}</p>
              <ol className="space-y-1.5">
                {list.map((i, n) => (
                  <li key={i.investigation_name} className="ans-chip-rise flex gap-2 text-[0.875rem]" style={{ animationDelay: `${n * 70}ms` }}>
                    <span className="mt-0.5 grid h-5 w-5 shrink-0 place-items-center rounded-full bg-surface text-[0.6875rem] font-bold">{n + 1}</span>
                    <span><span className="font-semibold">{i.investigation_name}</span>
                      {i.interpreted_by && <span className="block text-[0.75rem] text-muted">{i.interpreted_by}</span>}</span>
                  </li>
                ))}
              </ol>
            </div>
          );
        })}
      </div>
    </Shell>
  );
}

function CarePlan({ lang, routing, care, watch }: { lang: string; routing: any; care: string[]; watch: string[] }) {
  const steps = [
    { icon: HeartPulse, label: L(lang, "Now, at home", "এখন, বাড়িতে", "अभी, घर पर"), body: care.slice(0, 2).join(" · ") },
    { icon: CalendarClock, label: routing?.doctor_title ? L(lang, `See a ${routing.doctor_title}`, `${routing.doctor_title} দেখান`, `${routing.doctor_title} को दिखाएँ`) : L(lang, "See a doctor", "ডাক্তার দেখান", "डॉक्टर को दिखाएँ"), body: routing?.consult_timing ?? "" },
    { icon: AlertTriangle, label: L(lang, "Go urgently if", "জরুরি যান যদি", "तुरंत जाएँ अगर"), body: watch.slice(0, 2).join(" · ") },
  ].filter((s) => s.body);
  if (!steps.length) return null;
  return (
    <Shell tone="ok" icon={HeartPulse} kicker={L(lang, "Care plan", "যত্নের পরিকল্পনা", "देखभाल योजना")}
      title={L(lang, "What to do, step by step", "ধাপে ধাপে কী করবেন", "क्या करें, कदम दर कदम")}>
      <ol className="ans-timeline relative space-y-3 ps-7">
        {steps.map((s, i) => (
          <li key={i} className="ans-chip-rise relative" style={{ animationDelay: `${i * 90}ms` }}>
            <span className="absolute -start-7 top-0 grid h-5 w-5 place-items-center rounded-full bg-ok text-on-tone"><s.icon aria-hidden className="h-3 w-3" /></span>
            <p className="font-semibold leading-tight">{s.label}</p>
            <p className="text-[0.875rem] text-text/85">{s.body}</p>
          </li>
        ))}
      </ol>
    </Shell>
  );
}

function EmergencyCard({ lang, routing }: { lang: string; routing: any }) {
  return (
    <section className="ans-emergency relative overflow-hidden rounded-[18px] border-2 border-danger bg-danger-soft p-4" role="alert">
      <div className="flex flex-wrap items-center gap-3">
        <span className="ans-pulse grid h-11 w-11 place-items-center rounded-full bg-danger text-on-tone"><AlertTriangle aria-hidden className="h-6 w-6" /></span>
        <div className="min-w-0 flex-1">
          <p className="text-[1.0625rem] font-bold text-danger">{L(lang, "This needs emergency care now", "এখনই জরুরি চিকিৎসা দরকার", "अभी आपातकालीन इलाज चाहिए")}</p>
          <p className="text-[0.875rem] text-text/90">{routing?.consult_timing}</p>
        </div>
        <a href="tel:108" className="inline-flex min-h-12 items-center gap-2 rounded-full bg-danger px-5 font-bold text-on-tone shadow-[var(--e2)]">
          <Phone aria-hidden className="h-5 w-5" />108</a>
      </div>
    </section>
  );
}

function ReviewCard({ lang, wd }: { lang: string; wd: any }) {
  const moved = (wd?.conditions ?? []).filter((c: any) => c.trend && c.trend !== "same");
  return (
    <Shell tone="warn" icon={RefreshCcw} kicker={L(lang, "Assessment updated", "মূল্যায়ন হালনাগাদ", "आकलन अपडेट")}
      title={L(lang, "What changed after your correction", "সংশোধনের পর কী বদলাল", "आपके सुधार के बाद क्या बदला")}>
      {moved.length ? (
        <ul className="space-y-1.5 text-[0.9375rem]">
          {moved.map((c: any) => (
            <li key={c.name_en} className="flex items-center justify-between gap-2 rounded-[10px] bg-surface px-3 py-1.5">
              <span className="font-semibold">{c.name}</span>
              <span className={`text-[0.75rem] font-bold ${c.trend === "up" || c.trend === "new" ? "text-warn" : "text-muted"}`}>
                {c.trend === "new" ? L(lang, "new", "নতুন", "नया") : c.trend === "up" ? "↑" : "↓"}
              </span>
            </li>
          ))}
        </ul>
      ) : <p className="text-[0.9375rem] text-text/85">{L(lang, "Noted — the overall picture stays the same.", "লক্ষ্য করা হয়েছে — সামগ্রিক চিত্র একই আছে।", "नोट किया — कुल मिलाकर तस्वीर वही है।")}</p>}
    </Shell>
  );
}

function SummaryCard({ lang, syms, wd, routing, invs }: { lang: string; syms: Sym[]; wd: any; routing: any; invs: Inv[] }) {
  const rows = [
    { icon: Activity, k: L(lang, "Symptoms", "উপসর্গ", "लक्षण"), v: syms.map((s) => s.name).join(", ") },
    { icon: Lightbulb, k: L(lang, "Possible conditions", "সম্ভাব্য রোগ", "संभावित बीमारियाँ"), v: (wd?.conditions ?? []).filter((c: any) => c.status !== "less_likely").map((c: any) => c.name).join(", ") },
    { icon: Stethoscope, k: L(lang, "Doctor", "ডাক্তার", "डॉक्टर"), v: routing?.doctor_title },
    { icon: FlaskConical, k: L(lang, "Tests", "পরীক্ষা", "जाँचें"), v: invs.slice(0, 3).map((i) => i.investigation_name).join(", ") },
  ].filter((r) => r.v);
  return (
    <Shell tone="brand" icon={ListChecks} kicker={L(lang, "Consultation summary", "পরামর্শের সারাংশ", "परामर्श सारांश")}
      title={L(lang, "Your visit at a glance", "এক নজরে আপনার পরামর্শ", "एक नज़र में आपका परामर्श")}>
      <dl className="grid gap-2 sm:grid-cols-2">
        {rows.map((r) => (
          <div key={r.k} className="flex gap-2.5 rounded-[12px] border border-border/70 bg-surface p-2.5">
            <r.icon aria-hidden className="mt-0.5 h-4 w-4 shrink-0 text-brand" />
            <div className="min-w-0"><dt className="text-[0.75rem] font-semibold text-muted">{r.k}</dt><dd className="text-[0.875rem] font-semibold">{r.v}</dd></div>
          </div>
        ))}
      </dl>
    </Shell>
  );
}

/** Picks the visual card for this reply's stage (falls back to what the reply actually contains). */
export function StageSpotlight({ a, lang }: { a: any; lang: string }) {
  const cls = a?.classification?.assistant;
  const stage: string | undefined = cls?.consultation_stage;
  const s = a?.structured ?? {};
  const clin = a?.clinical ?? {};
  const routing = clin.specialist_routing;
  const invs: Inv[] = clin.investigations ?? [];
  const wd = a?.working_differential ?? s.working_differential;
  const fq = clin.followup_question;
  const syms: Sym[] = (clin.extraction?.symptoms ?? clin.symptoms_summary ?? []).filter((x: Sym) => x?.name);
  const answered = Number(routing?.followups_answered ?? 0) || 0;

  if (stage === "EMERGENCY_ESCALATION" || routing?.qualification_tier === "emergency") return <EmergencyCard lang={lang} routing={routing} />;
  if (stage === "CONSULTATION_SUMMARY") return <SummaryCard lang={lang} syms={syms} wd={wd} routing={routing} invs={invs} />;
  if (stage === "ASSESSMENT_REVIEW") return <ReviewCard lang={lang} wd={wd} />;
  if (stage === "INVESTIGATION_PLANNING" && invs.length) return <TestPlan invs={invs} lang={lang} />;
  if (stage === "GUIDANCE_AND_RECOMMENDATIONS") {
    return <CarePlan lang={lang} routing={routing} care={s.self_care ?? s.tips ?? []} watch={s.watch_for ?? []} />;
  }
  if (stage === "MEDICAL_HISTORY_COLLECTION") return <HistoryCard lang={lang} extraction={clin.extraction} fq={fq} />;
  if ((stage === "SYMPTOM_COLLECTION" || stage === "SYMPTOM_CHARACTERIZATION" || stage === "CHIEF_COMPLAINT_IDENTIFICATION") && syms.length) {
    return <SymptomSnapshot syms={syms} lang={lang} dimension={fq?.dimension} />;
  }
  if (stage === "TARGETED_FOLLOW_UP" && fq && (fq.why_asking || fq.reason)) return <WhyAsking fq={fq} lang={lang} answered={answered} />;
  if (syms.length) return <SymptomSnapshot syms={syms} lang={lang} dimension={fq?.dimension} />;
  return null;
}
