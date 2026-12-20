"use client";

import "./medicines.css";
import { AlarmClock, Camera, ChevronRight, FileText, Pill, ScanText, Search } from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useMemo, useRef, useState, type FormEvent, type ReactNode } from "react";
import { PageTitle } from "@/components/ui/Card";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { DoseCard, MyMedCard, Ring, SavingsCard, SLOT_ICON, WeekStrip } from "@/components/medtab/Parts";
import { MedDetail } from "@/components/medtab/Detail";
import { AddMedicine } from "@/components/AddMedicine";
import { Refills } from "@/components/Refills";
import { Together } from "@/components/medicine/Together";
import { handOver, inr, joinTimes, loadDoses, loadOverview, markDose, type DayDoses, type Dose, type Slot, type TabMed, type TabOverview } from "@/lib/medtab";

const rs = (n?: number | null) => (n == null ? "—" : `₹${n.toFixed(2)}`);
const SECTIONS: (Slot | "as_needed")[] = ["morning", "afternoon", "night", "bedtime", "as_needed"];

/**
 * The Medicine tab, as the medicine concept video: an empty tab that offers to read a prescription; once medicines
 * are saved, the day's doses by part of the day with a ring of what is taken, and "My medicines" with how long each
 * course lasts and what the same salts cost at Jan Aushadhi. A medicine opens into its own page (MedDetail).
 */
function MedicineTab() {
  const { t } = useI18n();
  const router = useRouter();
  const params = useSearchParams();
  const [ov, setOv] = useState<TabOverview | null>(null);
  const [doses, setDoses] = useState<DayDoses | null>(null);
  const [day, setDay] = useState<string | null>(null);
  const [open, setOpen] = useState<{ med: TabMed; el: HTMLElement } | null>(null);
  const [snack, setSnack] = useState<{ text: string; rx: string } | null>(null);
  const [failed, setFailed] = useState(false);
  const [rx, setRx] = useState<any[]>([]);           // the person's prescriptions, newest first
  const [together, setTogether] = useState<any>(null); // their medicines checked together
  const savedRx = useRef<string | null>(params.get("saved"));
  const dayRef = useRef<string | null>(null);
  dayRef.current = day;

  const reload = useCallback(async (d?: string | null) => {
    try {
      const [o, ds] = await Promise.all([loadOverview(), loadDoses(d ?? undefined)]);
      setOv(o); setDoses(ds); setFailed(false);
      api<any[]>("/prescriptions").then(setRx).catch(() => {});
      api<any>("/medicines/mine/check").then(setTogether).catch(() => setTogether(null));
      if (!d) setDay(ds.today);
      return { o, ds };
    } catch { setFailed(true); return null; }
  }, []);

  useEffect(() => {
    reload(null).then((r) => {
      const rx = savedRx.current;
      if (!r || !rx) return;
      savedRx.current = null;
      router.replace("/medicines", { scroll: false });
      const ids = new Set(r.o.medicines.filter((m) => m.rx_id === rx).map((m) => m.id));
      const times = [...new Set<string>(r.ds.items.filter((i) => ids.has(i.medication_id) && i.time).map((i) => i.time as string))].sort();
      if (times.length) {
        const wide = window.matchMedia("(min-width: 1024px)").matches;
        setSnack({ rx, text: fill(wide ? t.mtab.remindersSet : t.mtab.remindersSetShort, { times: joinTimes(times, t.mtab.and, !wide) }) });
      }
    });
    const on = () => reload(dayRef.current);
    window.addEventListener("sushrut:data-changed", on);
    return () => window.removeEventListener("sushrut:data-changed", on);
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!snack) return;
    const id = setTimeout(() => setSnack(null), 7000);
    return () => clearTimeout(id);
  }, [snack]);

  const pickDay = (iso: string) => { setDay(iso); loadDoses(iso).then(setDoses).catch(() => {}); };

  async function take(d: Dose, as: "taken" | "skipped" = "taken") {
    if (!doses || !day) return;
    const next = d.status === as ? "clear" : as;
    const hm = new Date().toTimeString().slice(0, 5);
    const was = d.status === "taken" ? 1 : 0, now = next === "taken" ? 1 : 0;
    setDoses({ ...doses, items: doses.items.map((i) => i === d ? { ...i, status: next === "clear" ? null : next, marked_at: hm } : i),
      progress: { ...doses.progress, done: doses.progress.done - was + now } });
    try {
      await markDose(d, next, day);
      window.dispatchEvent(new Event("sushrut:data-changed"));
    } catch { reload(day); }
  }

  async function undo() {
    if (!snack) return;
    const rx = snack.rx;
    setSnack(null);
    try {
      await api(`/prescriptions/${rx}/undo`, { method: "POST" });
      window.dispatchEvent(new Event("sushrut:data-changed"));
      router.push(`/medicines/rx?id=${rx}`);
    } catch (e: any) { setSnack({ rx: "", text: e.message }); }
  }

  const order = useMemo(() => Object.fromEntries((ov?.medicines ?? []).map((m, i) => [m.id, i])), [ov]);
  if (failed && !ov) return <div className="mt-root"><p className="mt-muted">Could not load your medicines. Check the connection and try again.</p></div>;
  if (!ov || !doses || !day) return <div className="mt-root" aria-busy="true"><div className="skeleton h-24" /><div className="skeleton mt-4 h-64" /></div>;

  const meds = ov.medicines;
  if (!meds.length) {
    return (
      <div className="mt-root mt-empty-screen">
        <div className="mt-weekrow"><WeekStrip today={doses.today} day={day} onPick={pickDay} /></div>
        <section className="mt-card mt-empty" aria-labelledby="mt-empty-h">
          <span className="mt-empty-ico" aria-hidden><ScanText /></span>
          <h1 id="mt-empty-h" className="mt-empty-h">{t.mtab.addTitle}</h1>
          <p className="mt-empty-p">{t.mtab.addBody}</p>
          <PickRx className="mt-btn mt-btn-fill mt-btn-big"><Camera aria-hidden />{t.mtab.readRx}</PickRx>
          <Link href="/medicines?view=catalogue" className="mt-btn mt-btn-out mt-btn-big2">{t.mtab.searchMed}</Link>
        </section>
        <div className="mt-empty-extras"><Extras together={null} rx={rx} onAdded={() => reload(dayRef.current)} /></div>
        {snack && <Snack text={snack.text} />}
      </div>
    );
  }

  const canMark = day <= doses.today;
  const bySection = SECTIONS.map((s) => [s, doses.items.filter((i) => i.section === s)] as const).filter(([, l]) => l.length);
  return (
    <div className="mt-root mt-today">
      <h1 className="sr-only">{t.medsTitle}</h1>
      <div className="mt-left">
        <div className="mt-weekrow">
          <WeekStrip today={doses.today} day={day} onPick={pickDay} />
          <Ring done={doses.progress.done} total={doses.progress.total} />
        </div>
        {bySection.length === 0 ? <p className="mt-muted mt-nodoses">{t.mtab.noDoses}</p> : bySection.map(([s, list]) => {
          const Icon = SLOT_ICON[s];
          return (
            <section key={s} className="mt-sec" aria-labelledby={`mt-sec-${s}`}>
              <h2 id={`mt-sec-${s}`} className="mt-sec-h"><Icon aria-hidden />{s === "as_needed" ? t.mtab.asNeeded : t.mtab[s]}</h2>
              <ol className="mt-doses">
                {list.map((d) => <DoseCard key={d.medication_id + d.slot} d={d} idx={order[d.medication_id] ?? 0} canMark={canMark} onTake={() => take(d)} onSkip={() => take(d, "skipped")} />)}
              </ol>
            </section>
          );
        })}
        {snack && <Snack text={snack.text} onUndo={snack.rx ? undo : undefined} />}
      </div>
      <aside className="mt-right" aria-labelledby="mt-mine-h">
        <div className="mt-refills"><Refills /></div>
        <h2 id="mt-mine-h" className="mt-kicker mt-mine-h">{t.mtab.myMeds}</h2>
        <ul className="mt-mymeds">
          {meds.map((m, i) => <MyMedCard key={m.id} m={m} idx={i} onOpen={(el) => setOpen({ med: m, el })} hidden={open?.med.id === m.id} />)}
        </ul>
        {ov.savings.inr != null && ov.savings.inr > 0 && (
          <SavingsCard inr={inr(ov.savings.inr, true)} onOpen={() => {
            const best = [...meds].sort((a, b) => (b.price.save_inr ?? 0) - (a.price.save_inr ?? 0))[0];
            const el = document.querySelector<HTMLElement>(`[data-med="${best.id}"]`);
            if (el) setOpen({ med: best, el });
          }} />
        )}
        <PickRx className="mt-btn mt-btn-out mt-another"><ScanText aria-hidden />{t.mtab.readAnother}</PickRx>
        <Extras together={together} rx={rx} onAdded={() => reload(dayRef.current)} />
      </aside>
      {open && <MedDetail med={open.med} idx={order[open.med.id] ?? 0} order={order} from={open.el}
        onClose={() => setOpen(null)} />}
    </div>
  );
}

/** A button that opens the photo picker (camera or gallery on a phone) and takes the photo to the reading screen. */
function PickRx({ className, children }: { className: string; children: ReactNode }) {
  const router = useRouter();
  const input = useRef<HTMLInputElement>(null);
  return (
    <>
      <button type="button" className={className} onClick={() => input.current?.click()}>{children}</button>
      <input ref={input} type="file" accept="image/*,application/pdf" className="sr-only" tabIndex={-1} aria-hidden
        onChange={(e) => { const f = e.target.files?.[0]; if (f) { handOver(f); router.push("/medicines/rx?new=1"); } e.target.value = ""; }} />
    </>
  );
}

/** What the earlier Medicine page had beyond the concept video, kept under "My medicines": adding a medicine by
 *  hand, what the person's medicines say about each other, and their prescriptions (saved and still to check). */
function Extras({ together, rx, onAdded }: { together: any; rx: any[]; onAdded: () => void }) {
  const { t } = useI18n();
  return (
    <div className="mt-extras">
      <AddMedicine onAdded={onAdded} />
      {together?.medicines?.length > 1 && (together.findings?.length > 0 || together.avoid?.length > 0) && <Together r={together} title={t.medsWithMine} />}
      {rx.length > 0 && (
        <section aria-labelledby="mt-rx-h">
          <h2 id="mt-rx-h" className="mt-kicker mt-rx-h">{t.rxTitle}</h2>
          <ul className="mt-rxlist">
            {rx.map((r) => (
              <li key={r.id}>
                <Link href={`/medicines/rx?id=${r.id}`} className="mt-card mt-rxrow">
                  <FileText aria-hidden />
                  <span className="mt-rxrow-text">
                    <span className="mt-rxrow-names">{r.medications?.map((m: any) => [m.name, m.strength].filter(Boolean).join(" ")).join(", ") || t.rxTitle}</span>
                    <span className="mt-muted">{[r.doctor?.name, r.date || (r.created_at ? new Date(r.created_at).toLocaleDateString() : null)].filter(Boolean).join(" · ")}</span>
                  </span>
                  <span className={`mt-chip ${r.status === "confirmed" ? "is-ok" : "is-warn"}`}>{r.status === "confirmed" ? t.mtab.savedShort : t.rxReview}</span>
                </Link>
              </li>
            ))}
          </ul>
        </section>
      )}
    </div>
  );
}

function Snack({ text, onUndo }: { text: string; onUndo?: () => void }) {
  const { t } = useI18n();
  return (
    <div className="mt-snack" role="status">
      <AlarmClock aria-hidden />
      <span>{text}</span>
      {onUndo && <button type="button" onClick={onUndo}>{t.mtab.undo}</button>}
    </div>
  );
}

/** Search the medicine list (the Medicine tab's "Search a medicine"), as before. */
function Catalogue() {
  const { t } = useI18n();
  const params = useSearchParams();
  const [q, setQ] = useState(params.get("q") || "");
  const [results, setResults] = useState<any[] | null>(null);
  const [searching, setSearching] = useState(false);
  async function search(e?: FormEvent, qq = q) {
    e?.preventDefault();
    if (qq.trim().length < 2) return;
    setSearching(true);
    try { setResults((await api<any>(`/medicines/search?q=${encodeURIComponent(qq)}`)).results); } finally { setSearching(false); }
  }
  useEffect(() => { const qq = params.get("q"); if (qq && qq.trim().length >= 2) search(undefined, qq); }, []); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="stage-page space-y-5">
      <PageTitle>{(t as any).catTitle || t.medsTitle}</PageTitle>
      <p className="text-muted">{(t as any).catBody} <Link href="/medicines/prices" className="font-semibold text-info underline">{t.plOpenList}</Link></p>
      <form onSubmit={search} role="search" className="stage-search flex gap-2">
        <label htmlFor="msearch" className="sr-only">{t.medsSearch}</label>
        <div className="relative flex-1">
          <Search aria-hidden className="pointer-events-none absolute start-3 top-1/2 h-5 w-5 -translate-y-1/2 text-muted" />
          <input id="msearch" type="search" className="input ps-10" value={q} onChange={(e) => setQ(e.target.value)} placeholder={t.medsSearch} />
        </div>
        <button className="btn btn-primary" disabled={searching || q.trim().length < 2}><Search aria-hidden className="h-5 w-5" /><span className="sr-only sm:not-sr-only">{t.searchLabel}</span></button>
      </form>
      {results && (
        <section aria-live="polite" aria-label={t.medsSearchResults}>
          {results.length === 0 ? <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{t.medsNoMatchTryThe}</p> : (
            <>
              <p className="mb-2 text-[0.875rem] text-muted">{fill(t.medsResultsCount, { n: results.length })}</p>
              <ul className="space-y-2">
                {results.map((p) => (
                  <li key={p.id}>
                    <Link href={`/medicines/${p.id}`} className="flex min-h-16 items-center gap-3 rounded-[16px] border border-border bg-surface p-3 hover:border-border-input">
                      <span aria-hidden className="grid h-10 w-10 shrink-0 place-items-center rounded-full well text-text"><Pill className="h-5 w-5" /></span>
                      <span className="min-w-0 flex-1">
                        <span className="block font-semibold">{p.name}</span>
                        {p.salts && <span className="block text-[0.9375rem] font-medium text-text">{p.salts}</span>}
                        <span className="flex flex-wrap gap-1.5 text-[0.8125rem]">
                          {p.is_janaushadhi && <span className="rounded bg-accent px-1.5 font-semibold text-accent-ink">{t.janAushadhi}</span>}
                          {p.matched_on === "salt" && <span className="rounded bg-surface-2 px-1.5">{t.medsMatchedBySalt}</span>}
                          <span className="text-muted">{p.dose_form || `${p.form ?? ""} ${p.release_type !== "IR" ? `· ${p.release_type}` : ""}`}{p.manufacturer ? ` · ${p.manufacturer}` : ""}</span>
                        </span>
                      </span>
                      {p.price?.per_unit_inr != null && (
                        <span className="shrink-0 text-end"><span className="block font-mono font-semibold">{rs(p.price.per_unit_inr)}</span>
                          <span className="text-[0.75rem] text-muted">{t.perUnit}</span></span>
                      )}
                      <ChevronRight aria-hidden className="h-5 w-5 shrink-0 text-muted" />
                    </Link>
                  </li>
                ))}
              </ul>
            </>
          )}
        </section>
      )}
    </div>
  );
}

function MedicinesInner() {
  const params = useSearchParams();
  const v = params.get("view");
  return v === "catalogue" || v === "prices" ? <Catalogue /> : <MedicineTab />;
}

export default function Medicines() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><MedicinesInner /></Suspense>;
}
