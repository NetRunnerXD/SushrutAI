"use client";

import { useI18n } from "@/lib/i18n";
import { ArrowDown, ArrowUp, Minus, Sparkles } from "lucide-react";
import { useState } from "react";

type Cond = {
  name?: string; name_en?: string; likelihood?: string; urgency?: string;
  supporting?: string[]; against?: string[];
  trend?: "new" | "up" | "down" | "same" | string; status?: "active" | "less_likely" | string;
};
export type WorkingDifferentialData = { conditions: Cond[]; updated_this_turn?: boolean; changed?: boolean; note?: string };

const L = (lang: string, en: string, bn: string, hi: string) => (lang === "bn" ? bn : lang === "hi" ? hi : en);

function Trend({ t: trend }: { t?: string; lang: string }) {
  const { t } = useI18n();
  if (trend === "new") return <span className="inline-flex items-center gap-0.5 rounded-full bg-info-soft px-1.5 py-0.5 text-[0.6875rem] font-semibold text-info"><Sparkles aria-hidden className="h-3 w-3" />{t.ansNew2}</span>;
  if (trend === "up") return <span className="inline-flex items-center gap-0.5 rounded-full bg-warn-soft px-1.5 py-0.5 text-[0.6875rem] font-semibold text-warn"><ArrowUp aria-hidden className="h-3 w-3" />{t.ansMoreLikely}</span>;
  if (trend === "down") return <span className="inline-flex items-center gap-0.5 rounded-full bg-surface-2 px-1.5 py-0.5 text-[0.6875rem] font-semibold text-muted"><ArrowDown aria-hidden className="h-3 w-3" />{t.ansLessLikely}</span>;
  return <span className="inline-flex items-center gap-0.5 text-[0.6875rem] text-muted"><Minus aria-hidden className="h-3 w-3" /></span>;
}

const LIK: Record<string, number> = { high: 3, moderate: 2, medium: 2, low: 1 };

/** The running list of conditions the symptoms may match — refreshed at every stage of the consultation. */
export function WorkingDifferential({ wd, lang }: { wd?: WorkingDifferentialData | null; lang: string }) {
  const { t } = useI18n();
  const [open, setOpen] = useState<number | null>(null);
  if (!wd?.conditions?.length) return null;
  const active = wd.conditions.filter((c) => c.status !== "less_likely");
  const less = wd.conditions.filter((c) => c.status === "less_likely");
  return (
    <section className="rounded-[16px] border border-accent/40 bg-accent-soft/40 p-3.5 shadow-[var(--e1)]" aria-label={t.ansPossibleConditionsSoFar}>
      <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
        <h3 className="font-bold text-text">{t.ansPossibleConditionsUpdatedAs}</h3>
        <span className={`rounded-full px-2 py-0.5 text-[0.6875rem] font-semibold ${wd.changed ? "bg-brand text-brand-ink" : "bg-surface-2 text-muted"}`}>
          {wd.changed ? t.ansUpdatedNow : t.ansNoChange}
        </span>
      </div>
      <ol className="space-y-1.5">
        {active.map((c, i) => {
          const lv = LIK[c.likelihood ?? ""] ?? 2;
          return (
            <li key={`${c.name_en}-${i}`} className="rounded-[12px] border border-border/70 bg-surface">
              <button type="button" onClick={() => setOpen(open === i ? null : i)} aria-expanded={open === i}
                className="flex w-full min-w-0 items-center gap-2 px-2.5 py-2 text-start">
                <span className="grid h-6 w-6 shrink-0 place-items-center rounded-full bg-surface-2 text-[0.75rem] font-bold">{i + 1}</span>
                <span className="min-w-0 flex-1">
                  <span className="block truncate font-semibold">{c.name}</span>
                  {c.name_en && c.name_en !== c.name && <span className="block truncate text-[0.75rem] text-muted">{c.name_en}</span>}
                </span>
                <span className="flex shrink-0 items-center gap-1.5">
                  <span aria-label={`likelihood ${c.likelihood}`} className="flex gap-0.5">
                    {[1, 2, 3].map((n) => <span key={n} className={`h-2 w-3 rounded-sm ${n <= lv ? "bg-accent" : "bg-border"}`} />)}
                  </span>
                  <Trend t={c.trend} lang={lang} />
                </span>
              </button>
              {open === i && (c.supporting?.length || c.against?.length) ? (
                <div className="space-y-1 border-t border-border/60 px-3 py-2 text-[0.8125rem]">
                  {!!c.supporting?.length && <p><strong className="text-ok">{t.ansFits}</strong> {c.supporting.join(" · ")}</p>}
                  {!!c.against?.length && <p><strong className="text-muted">{t.ansDoesnTFit}</strong> {c.against.join(" · ")}</p>}
                </div>
              ) : null}
            </li>
          );
        })}
      </ol>
      {less.length > 0 && (
        <p className="mt-2 text-[0.75rem] text-muted">
          {t.ansLessLikelyNow}{less.map((c) => c.name).join(", ")}
        </p>
      )}
      <p className="mt-2 text-[0.6875rem] text-muted">{wd.note}</p>
    </section>
  );
}
