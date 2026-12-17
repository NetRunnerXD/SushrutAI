"use client";

import { Camera, ChevronRight, FileText, Pill, Search } from "lucide-react";
import Link from "next/link";
import { Suspense, useEffect, useState } from "react";
import { useSearchParams } from "next/navigation";
import { DoseTimeline } from "@/components/Doses";
import { Card, CardHeader, EmptyState, PageTitle, Skeleton } from "@/components/ui/Card";
import { DosePictogram } from "@/components/ui/Medical";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { AskAbout } from "@/components/AskAbout";
import { AddMedicine } from "@/components/AddMedicine";
import { Refills } from "@/components/Refills";
import { Together } from "@/components/medicine/Together";

const rs = (n?: number | null) => (n == null ? "—" : `₹${n.toFixed(2)}`);

function MedicinesInner() {
  const { t } = useI18n();
  const params = useSearchParams();
  const catalogue = params.get("view") === "catalogue" || params.get("view") === "prices";
  const [q, setQ] = useState(params.get("q") || "");
  const [results, setResults] = useState<any[] | null>(null);
  const [searching, setSearching] = useState(false);
  const [mine, setMine] = useState<any[] | null>(null);
  const [rx, setRx] = useState<any[]>([]);

  const [together, setTogether] = useState<any>(null);   // the medicines the person takes, checked together
  const loadMine = () => {
    api<any[]>("/me/medications").then(setMine).catch(() => setMine([]));
    api<any>("/medicines/mine/check").then(setTogether).catch(() => setTogether(null));
  };
  useEffect(() => {
    loadMine();
    api<any[]>("/prescriptions").then(setRx).catch(() => {});
    if ((params.get("view") === "catalogue" || params.get("view") === "prices") && (params.get("q") || "").trim().length >= 2) {
      const qq = params.get("q")!;
      setSearching(true);
      api<any>(`/medicines/search?q=${encodeURIComponent(qq)}`).then((r) => setResults(r.results)).finally(() => setSearching(false));
    }
  }, []);

  async function search(e?: React.FormEvent) {
    e?.preventDefault();
    if (q.trim().length < 2) return;
    setSearching(true);
    try { setResults((await api<any>(`/medicines/search?q=${encodeURIComponent(q)}`)).results); } finally { setSearching(false); }
  }

  const active = (mine ?? []).filter((m) => !m.status || String(m.status).toLowerCase() === "active");
  return (
    <div className="stage-page space-y-5">
      <PageTitle>{catalogue ? ((t as any).catTitle || t.medsTitle) : t.medsTitle}</PageTitle>
      {catalogue && <p className="text-muted">{(t as any).catBody} <Link href="/medicines/prices" className="font-semibold text-info underline">{t.plOpenList}</Link></p>}
      {!catalogue && (
        <p className="flex flex-wrap gap-2">
          <Link href="/medicines?view=catalogue" className="btn btn-outline">{t.catTitle}</Link>
          <Link href="/medicines/prices" className="btn btn-outline">{t.plOpenList}</Link>
        </p>
      )}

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

      <div className="grid gap-5 lg:grid-cols-2">
        <div className="space-y-5">
          <Link href="/medicines/rx" className="flex min-h-20 items-center gap-4 rounded-[20px] bg-brand p-4 text-brand-ink shadow-[inset_0_1px_0_rgb(255_255_255/18%),var(--e2)] hover:bg-brand-strong">
            <Camera aria-hidden className="h-8 w-8 shrink-0" />
            <span><span className="block text-[1.125rem] font-semibold">{t.addPrescription}</span>
              <span className="text-[0.9375rem] opacity-90">{t.rxUpload}</span></span>
          </Link>
          <Refills />
          <AddMedicine onAdded={loadMine} />
          <Card>
            <CardHeader title={t.myMedicines} />
            {mine === null ? <Skeleton className="h-16" /> : active.length === 0 ? (
              <EmptyState icon={Pill} art="meds" text={t.noMedsToday} />
            ) : (
              <ul className="divide-y divide-border">
                {active.map((m) => (
                  <li key={m.id} className="py-3 first:pt-0 last:pb-0">
                    <div className="mb-2 flex flex-wrap items-center justify-between gap-2"><p className="font-semibold">{m.name}</p>
                      <AskAbout compact refId={`med:${m.id}`} label={m.name} /></div>
                    {(() => {
                      const x = together?.medicines?.find((y: any) => y.name === m.name);
                      if (!x?.salts) return null;
                      const pid = m.product_id || x.product_id;
                      return (
                        <p className="mb-2 text-[0.9375rem] text-muted">{t.medsContains} <span className="font-semibold text-text">{x.salts}</span>
                          {pid && <Link href={`/medicines/${pid}`} className="ms-2 font-semibold text-info underline">{t.medsDetails}</Link>}</p>
                      );
                    })()}
                    <DosePictogram frequency={m.frequency} timing={m.timing} />
                    {m.end_date && <p className="mt-1.5 text-[0.875rem] text-muted">{t.medsUntil} {new Date(m.end_date).toLocaleDateString()}</p>}
                  </li>
                ))}
              </ul>
            )}
          </Card>
        </div>
        <div className="space-y-5">
          {together?.medicines?.length > 1 && <Together r={together} title={t.medsWithMine} />}
          <DoseTimeline />
          {rx.length > 0 && (
            <Card>
              <CardHeader title={t.rxTitle} />
              <ul className="space-y-1">
                {rx.map((r) => (
                  <li key={r.id}>
                    <Link href={`/medicines/rx?id=${r.id}`} className="flex min-h-12 items-center justify-between gap-2 rounded-[12px] px-2 hover:bg-surface-2">
                      <span className="min-w-0 truncate">{r.medications?.map((m: any) => m.name).join(", ") || t.rxTitle}</span>
                      <span className={`shrink-0 rounded-full px-2 text-[0.8125rem] font-semibold ${r.status === "confirmed" ? "bg-ok-soft text-ok" : "bg-warn-soft text-warn"}`}>
                        {r.status === "confirmed" ? "✓" : t.rxReview}</span>
                    </Link>
                  </li>
                ))}
              </ul>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}


export default function Medicines() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><MedicinesInner /></Suspense>;
}
