"use client";

import { useI18n } from "@/lib/i18n";
import { ChevronDown, Pill, Sparkles } from "lucide-react";
import { useState } from "react";

export type BornCard = {
  kind: "dose" | "fact" | "follow";
  title: string;
  detail?: string;
  when?: string;
};

/** A tool card that appears as if it left the orb, then can collapse to a chip. */
export function ToolBorn({ card, onMore }: { card: BornCard; onMore?: () => void }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(true);
  if (!open) {
    return (
      <button type="button" onClick={() => setOpen(true)}
        className="chip inline-flex min-h-10 items-center gap-1.5 rounded-full bg-brand-soft px-3 text-[0.82rem] font-bold text-brand">
        <Sparkles aria-hidden className="h-3.5 w-3.5" />{card.title}
      </button>
    );
  }
  return (
    <article className="tool-card mt-3 grid grid-cols-[auto_1fr_auto] items-center gap-3 rounded-[20px] border border-border bg-brand-soft px-4 py-3.5">
      <div className="grid h-11 w-11 place-items-center rounded-[14px] bg-surface text-brand">
        <Pill aria-hidden className="h-5 w-5" />
      </div>
      <div className="min-w-0">
        <h3 className="m-0 text-[0.95rem] font-extrabold leading-tight">{card.title}</h3>
        {card.detail && <p className="m-0 mt-0.5 text-[0.85rem] text-muted">{card.detail}</p>}
      </div>
      <div className="flex flex-col items-end gap-1">
        {card.when && <span className="font-mono text-[0.95rem] font-extrabold text-brand">{card.when}</span>}
        <button type="button" onClick={() => setOpen(false)} className="grid h-8 w-8 place-items-center rounded-full text-muted hover:bg-surface" aria-label={t.askCollapse}>
          <ChevronDown aria-hidden className="h-4 w-4" />
        </button>
      </div>
      {onMore && (
        <button type="button" onClick={onMore} className="col-span-3 mt-1 text-start text-[0.85rem] font-semibold text-brand underline">
          {t.askTellMeMore}
        </button>
      )}
    </article>
  );
}

export function NextDock({ question, onAsk }: { question: string; onAsk: () => void }) {
  const { t } = useI18n();
  if (!question) return null;
  return (
    <div className="dock-next mb-2 flex min-h-12 items-center gap-2.5 rounded-[18px] border border-border bg-surface px-3 py-1.5">
      <p className="m-0 flex-1 text-[0.92rem] font-semibold">{question}</p>
      <button type="button" onClick={onAsk} aria-label={t.askAskThisNext}
        className="grid h-11 w-11 shrink-0 place-items-center rounded-[14px] bg-brand text-brand-ink">
        <svg viewBox="0 0 24 24" className="h-4 w-4" fill="none" stroke="currentColor" strokeWidth="2.2" aria-hidden>
          <path d="M5 12h12M13 6l6 6-6 6" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </button>
    </div>
  );
}

/** Pull a born card out of a structured answer when one is present. */
export function cardFromAnswer(answer: any, fallbackDose?: { name: string; time?: string | null; timing?: string | null }): BornCard | null {
  const dose = answer?.actions?.find?.((a: any) => a.type === "dose" || a.kind === "dose")
    || answer?.structured?.medicines?.[0]
    || (fallbackDose ? { name: fallbackDose.name, time: fallbackDose.time, timing: fallbackDose.timing } : null);
  if (dose && (dose.name || dose.title)) {
    return {
      kind: "dose",
      title: dose.title || dose.name,
      detail: [dose.dose || dose.strength, dose.timing || dose.when, dose.instruction].filter(Boolean).join(" · ") || undefined,
      when: dose.time || dose.when || undefined,
    };
  }
  const fact = answer?.structured?.saved_facts?.[0] || answer?.facts?.[0];
  if (fact) return { kind: "fact", title: typeof fact === "string" ? fact : fact.text || fact.title, detail: fact.detail };
  return null;
}
