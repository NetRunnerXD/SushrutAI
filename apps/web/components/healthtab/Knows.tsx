"use client";

import { ChevronRight, Plus, Trash2 } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { useWords } from "./words";

type Item = { id: string; text: string };

/** What Sushrut knows about me: the facts its answers use, in one place, each one the person's to add or remove. */
export function KnowsPanel() {
  const { t: tt } = useI18n();
  const t = tt as any;
  const { h } = useWords();
  const [p, setP] = useState<any>(null);
  const [cond, setCond] = useState<Item[]>([]);
  const [allg, setAllg] = useState<Item[]>([]);
  const [meds, setMeds] = useState<Item[]>([]);
  const [err, setErr] = useState<string | null>(null);
  const load = useCallback(async () => {
    try {
      const [a, b, c, d] = await Promise.all([api<any>("/me/profile"), api<any[]>("/me/conditions"), api<any[]>("/me/allergies"), api<any[]>("/me/medications")]);
      setCond(b.filter((x) => x.status !== "resolved").map((x) => ({ id: x.id, text: x.display })));
      setAllg(c.map((x) => ({ id: x.id, text: x.substance })));
      setMeds(d.filter((x) => x.status === "active").map((x) => ({ id: x.id, text: x.name })));
      setP(a ?? {});
    } catch (e: any) { setErr(e.message); }
  }, []);
  useEffect(() => { void load(); }, [load]);
  if (err && !p) return <p className="ht-muted" role="alert">{err}</p>;
  if (!p) return <div aria-busy="true" className="ht-pskel"><div className="skeleton h-10 w-1/2" /><div className="skeleton mt-6 h-64" /></div>;
  const pick = (m: Record<string, string>, v: any) => (v == null || v === "" ? null : m[String(v)] ?? null);
  const about = [p.name, p.age != null && fill(t.yearsOld, { n: p.age }), pick({ male: t.male, female: t.female, intersex: t.meIntersex }, p.sex),
    p.blood_group && `${t.bloodGroup} ${p.blood_group}`].filter(Boolean) as string[];
  const habits = [
    [t.meDiet, pick({ veg: t.meVegetarian, non_veg: t.meNonVeg, eggetarian: t.meEggetarian, vegan: t.meVegan, jain: t.meJain }, p.diet)],
    [t.meSmoking, pick({ never: t.meNever, former: t.meUsedTo, current: t.yes }, p.smoking_status)],
    [t.mePhysicalActivity, pick({ sedentary: t.meMostlySitting, light: t.themeLight, moderate: t.meModerate, active: t.meActive }, p.activity_level)],
  ].filter(([, v]) => v) as [string, string][];
  return (
    <div className="ht-knows">
      <h2 className="ht-ptitle">{h.knows}</h2>
      <p className="ht-psub">{h.kWhy}</p>
      <section aria-label={h.kAbout}>
        <h3 className="ht-kicker">{h.kAbout}</h3>
        <p className={about.length ? "" : "ht-muted"}>{about.length ? about.join(" · ") : h.kNone}</p>
      </section>
      <Editable title={h.kConditions} add={h.kAddCondition} hint={h.kHintCondition} items={cond} path="/me/conditions" body={(v) => ({ display: v })} onChange={load} />
      <Editable title={h.kAllergies} add={h.kAddAllergy} hint={h.kHintAllergy} items={allg} path="/me/allergies" body={(v) => ({ substance: v })} onChange={load} />
      <section aria-label={h.medsNow}>
        <h3 className="ht-kicker">{h.medsNow}</h3>
        {meds.length ? <ul>{meds.map((m) => <li key={m.id}>{m.text}</li>)}</ul> : <p className="ht-muted">{h.kNone}</p>}
        <Link href="/medicines" className="ht-link">{t.navMedicines}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
      </section>
      <section aria-label={h.kHabits}>
        <h3 className="ht-kicker">{h.kHabits}</h3>
        {habits.length ? <ul>{habits.map(([k, v]) => <li key={k}>{k}: <b>{v}</b></li>)}</ul> : <p className="ht-muted">{h.kNone}</p>}
        <Link href="/me" className="ht-link">{h.kEdit}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
      </section>
      <hr className="ht-hr" />
      <Link href="/health?tab=status" className="ht-link">{h.kMore}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
    </div>
  );
}

function Editable({ title, add, hint, items, path, body, onChange }: {
  title: string; add: string; hint: string; items: Item[]; path: string; body: (v: string) => object; onChange: () => Promise<void>;
}) {
  const { t } = useI18n();
  const { h } = useWords();
  const [open, setOpen] = useState(false);
  const [text, setText] = useState("");
  const [asking, setAsking] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const run = async (f: () => Promise<unknown>) => { setBusy(true); setErr(null); try { await f(); await onChange(); setOpen(false); setText(""); setAsking(null); } catch (e: any) { setErr(e.message); } finally { setBusy(false); } };
  return (
    <section aria-label={title}>
      <h3 className="ht-kicker">{title}</h3>
      {items.length ? (
        <ul>{items.map((x) => (
          <li key={x.id} className="ht-reading">
            <span className="min-w-0 flex-1">{x.text}</span>
            {asking === x.id
              ? <span className="ht-newacts"><button type="button" className="ht-del-yes" disabled={busy} onClick={() => run(() => api(`${path}/${x.id}`, { method: "DELETE" }, true, true))}>{t.delete}</button><button type="button" className="ht-link" autoFocus onClick={() => setAsking(null)}>{t.cancel}</button></span>
              : <button type="button" className="ht-bin" aria-label={`${t.delete}: ${x.text}`} onClick={() => setAsking(x.id)}><Trash2 aria-hidden /></button>}
          </li>))}</ul>
      ) : <p className="ht-muted">{h.kNone}</p>}
      {open ? (
        <form onSubmit={(e) => { e.preventDefault(); const v = text.trim(); if (v) run(() => api(path, { method: "POST", body: JSON.stringify(body(v)) }, true, true)); }}>
          <label className="ht-field"><span className="sr-only">{add}</span><input className="ht-when" value={text} maxLength={120} placeholder={hint} autoFocus onChange={(e) => setText(e.target.value)} /></label>
          <span className="ht-newacts"><button type="submit" className="ht-btn ht-btn-fill" disabled={busy || !text.trim()}>{t.save}</button><button type="button" className="ht-link" onClick={() => { setOpen(false); setText(""); }}>{t.cancel}</button></span>
        </form>
      ) : <button type="button" className="ht-link" onClick={() => setOpen(true)}><Plus aria-hidden />{add}</button>}
      {err && <p role="alert" className="ht-field-err">{err}</p>}
    </section>
  );
}
