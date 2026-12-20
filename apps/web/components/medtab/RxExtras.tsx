"use client";

import { CalendarClock, ClipboardList, FlaskConical } from "lucide-react";
import { useEffect, useState } from "react";
import { Storylines } from "@/components/answer/Storylines";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import type { Messages } from "@/lib/i18n";

/* The reading screen's extras that the concept video does not show, kept from the earlier prescription page:
   the doctor's advice, tests and next visit; questions to ask about the prescription; and, once saved, a short
   story for each medicine. */

/** What else the doctor wrote: advice, tests to get done, the next visit. */
export function RxNotes({ rx }: { rx: any }) {
  const { t } = useI18n();
  const advice: string[] = rx.advice ?? [], tests: string[] = rx.tests ?? [];
  if (!advice.length && !tests.length && !rx.follow_up) return null;
  return (
    <section className="mt-card mt-notes space-y-3">
      {advice.length > 0 && (
        <div>
          <h2 className="flex items-center gap-2 font-bold"><ClipboardList aria-hidden className="h-5 w-5 text-muted" />{t.rxAdvice}</h2>
          <ul className="mt-1.5 list-disc space-y-1 ps-9 marker:text-muted">{advice.map((a) => <li key={a}>{a}</li>)}</ul>
        </div>
      )}
      {tests.length > 0 && (
        <div>
          <h2 className="flex items-center gap-2 font-bold"><FlaskConical aria-hidden className="h-5 w-5 text-muted" />{t.rxTests}</h2>
          <div className="mt-1.5 flex flex-wrap gap-1.5 ps-7">{tests.map((x) => <span key={x} className="rounded-full bg-surface-2 px-2.5 py-0.5 text-[0.9375rem]">{x}</span>)}</div>
        </div>
      )}
      {rx.follow_up && (
        <p className="flex items-center gap-2"><CalendarClock aria-hidden className="h-5 w-5 text-muted" /><b>{t.rxFollowUp}:</b> {rx.follow_up}</p>
      )}
    </section>
  );
}

/** After saving: each medicine's salt, a cheaper same-salt option and how it went before, as short stories. */
export function RxStories({ names, printed }: { names: string[]; printed: string[] }) {
  const { lang } = useI18n();
  const [items, setItems] = useState<any[] | null>(null);
  const key = names.join("|");
  useEffect(() => {
    if (!names.length) return;
    api<any[]>("/medicines/storyline", { method: "POST", body: JSON.stringify({ names: names.slice(0, 8), printed, lang }) })
      .then(setItems).catch(() => setItems([]));
  }, [key, lang]);  // eslint-disable-line react-hooks/exhaustive-deps
  if (items === null) return <div className="skeleton h-24" />;
  return <Storylines items={items} />;
}

/** Questions to tap about this prescription, in the person's language (the server's list is English). */
export function rxQuestions(r: any, t: Messages): string[] {
  const meds: any[] = r.medicines ?? [];
  const out = meds.slice(0, 2).map((m) => fill(t.qFor, { name: m.name }));
  if (meds.length) out.push(t.qTogether, t.qMissed);
  if (meds.some((m) => m.price?.cheaper_generic)) out.push(t.qGenericSame);
  if (meds.some((m) => m.price?.course_inr != null)) out.push(t.qCost);
  return [...new Set(out)].slice(0, 6);
}

/** The salt as text for /medicines/storyline (`printed: list[str]`). `composition` is a list of {generic, strength,
 *  unit} and, for a medicine not found in the database, only the brand guessed as a salt ("tab allegra"), so the
 *  salt written on the prescription line ("Allegra: Fexofenadine(30 MG) 5 ml - …") comes first. */
export function printedSalt(m: any): string {
  const line = typeof m.raw === "string" && m.raw.includes(":") ? m.raw.slice(m.raw.indexOf(":") + 1) : "";
  const salt = line.split(/\s+-\s+|\s\d+(?:\.\d+)?\s*(?:ml|sachets?|tabs?|tablets?|caps?|capsules?|drops?|puffs?)\b/i)[0]?.trim();
  if (salt && /[a-z]{4}/i.test(salt)) return salt;
  if (typeof m.composition === "string") return m.composition;
  if (m.product_id && Array.isArray(m.composition))
    return m.composition.map((c: any) => [c.generic, c.strength != null ? `${c.strength} ${c.unit ?? ""}`.trim() : ""].filter(Boolean).join(" ")).join(" + ");
  return "";
}
