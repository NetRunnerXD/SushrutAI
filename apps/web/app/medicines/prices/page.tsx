"use client";

import { ExternalLink, Search } from "lucide-react";
import Link from "next/link";
import { useEffect, useState } from "react";
import { rupees, unitWord, useDate } from "@/components/PriceView";
import { EmptyState, PageTitle, Skeleton } from "@/components/ui/Card";
import { Banner } from "@/components/ui/Trust";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";

type Kind = "generics" | "caps";
type ListOut = {
  kind: Kind; total: number; page: number; size: number; items: any[]; groups: [string, number][];
  source: { name: string; url: string; as_of: string | null; gst_note?: string };
  coverage: { own: number; cap: number; generic: number; generic_other_release: number; none: number; total: number; priced: number };
  note: string;
};
const SIZE = 50;

/** Every generic medicine price the app knows, with its source: Jan Aushadhi MRPs, and the government's ceiling
 *  prices (NPPA) for medicines on the essential list. GET /medicines/prices. */
export default function PriceList() {
  const { t } = useI18n();
  const date = useDate();
  const [kind, setKind] = useState<Kind>("generics");
  const [q, setQ] = useState("");
  const [query, setQuery] = useState("");
  const [group, setGroup] = useState("");
  const [page, setPage] = useState(1);
  const [data, setData] = useState<ListOut | null>(null);
  const [items, setItems] = useState<any[]>([]);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const id = setTimeout(() => { setQuery(q.trim()); setPage(1); }, 300);
    return () => clearTimeout(id);
  }, [q]);
  useEffect(() => { setPage(1); setGroup(""); }, [kind]);
  useEffect(() => {
    let live = true;
    setBusy(true); setErr(null);
    const qs = new URLSearchParams({ kind, q: query, group, page: String(page), size: String(SIZE) });
    api<ListOut>(`/medicines/prices?${qs}`, {}, true, true)
      .then((r) => { if (!live) return; setData(r); setItems((x) => (page === 1 ? r.items : [...x, ...r.items])); })
      .catch((e) => live && setErr(e.message)).finally(() => live && setBusy(false));
    return () => { live = false; };
  }, [kind, query, group, page]);

  const cov = data?.coverage;
  return (
    <div className="stage-page mx-auto max-w-5xl space-y-4 pb-16">
      <PageTitle back="/medicines" sub={t.plSub}>{t.plTitle}</PageTitle>

      <div role="tablist" aria-label={t.plTitle} className="flex gap-1 border-b border-border">
        {([["generics", t.plTabGenerics], ["caps", t.plTabCaps]] as [Kind, string][]).map(([k, label]) => (
          <button key={k} role="tab" aria-selected={kind === k} onClick={() => setKind(k)}
            className={`min-h-12 border-b-[3px] px-3 font-semibold ${kind === k ? "border-brand font-bold" : "border-transparent text-muted"}`}>{label}</button>
        ))}
      </div>
      {kind === "caps" && <p className="text-[0.9375rem] text-muted">{t.plCapsHelp}</p>}

      <div className="flex flex-wrap gap-2">
        <label className="relative min-w-[14rem] flex-1">
          <span className="sr-only">{t.plSearch}</span>
          <Search aria-hidden className="pointer-events-none absolute start-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted" />
          <input type="search" className="input min-h-12 ps-9" value={q} onChange={(e) => setQ(e.target.value)} placeholder={t.plSearch} />
        </label>
        {data && data.groups.length > 1 && (
          <select aria-label={t.plAllGroups} className="input min-h-12 w-auto max-w-[16rem]" value={group} onChange={(e) => { setGroup(e.target.value); setPage(1); }}>
            <option value="">{t.plAllGroups}</option>
            {data.groups.map(([g, n]) => <option key={g} value={g}>{g} ({n})</option>)}
          </select>
        )}
      </div>

      {err && <Banner tone="warning">{err}</Banner>}
      {data && <p aria-live="polite" className="text-[0.875rem] text-muted">{fill(t.plCount, { n: data.total.toLocaleString("en-IN") })}</p>}
      {!data && busy ? <Skeleton className="h-64" /> : items.length === 0 && !busy ? <EmptyState icon={Search} text={t.plEmpty} /> : (
        <ul className="divide-y divide-border rounded-[16px] border-[1.5px] border-border bg-surface px-3 shadow-[var(--rim)] sm:px-4">
          {items.map((i, n) => kind === "generics" ? (
            <li key={i.id ?? `${i.name}-${n}`} className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 py-3">
              <div className="min-w-0 flex-1">
                {i.id ? <Link href={`/medicines/${i.id}`} className="font-semibold hover:underline">{i.name}</Link>
                  : <p className="font-semibold">{i.name}</p>}
                {i.salts && <p className="text-[0.875rem] text-muted">{i.salts}</p>}
                <p className="text-[0.8125rem] text-muted">{[i.group, i.pack].filter(Boolean).join(" · ")}</p>
              </div>
              <div className="text-end">
                <p className="font-mono text-[1.0625rem] font-bold">₹{rupees(i.mrp_inr)}</p>
                {i.per_unit_inr != null && <p className="text-[0.875rem] text-muted">₹{rupees(i.per_unit_inr)} {fill(t.plPerUnit, { u: unitWord(t, i.unit_word) })}</p>}
                {i.cap_per_unit_inr != null && <p className="text-[0.8125rem] text-muted">{fill(t.plCapVs, { c: rupees(i.cap_per_unit_inr), u: i.cap_unit || unitWord(t, i.unit_word) })}</p>}
              </div>
            </li>
          ) : (
            <li key={i.id} className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 py-3">
              <div className="min-w-0 flex-1">
                <p className="font-semibold">{i.name}</p>
                <p className="text-[0.875rem] text-muted">{i.dose}</p>
                <p className="text-[0.8125rem] text-muted">{i.so_number} · {i.group}{i.effective_from ? ` · ${date(i.effective_from)}` : ""}</p>
              </div>
              <div className="text-end">
                <p className="font-mono text-[1.0625rem] font-bold">₹{rupees(i.ceiling_inr)} <span className="text-[0.8125rem] font-normal text-muted">/ {i.unit}</span></p>
                {i.generic && <p className="text-[0.8125rem]">{i.generic.id ? <Link href={`/medicines/${i.generic.id}`} className="text-info underline">
                  {fill(t.plGenericAt, { p: rupees(i.generic.per_unit_inr ?? i.generic.mrp_inr) })}</Link>
                  : <span title={i.generic.name}>{fill(t.plGenericAt, { p: rupees(i.generic.per_unit_inr ?? i.generic.mrp_inr) })}</span>}</p>}
              </div>
            </li>
          ))}
        </ul>
      )}
      {data && items.length < data.total && (
        <button type="button" disabled={busy} onClick={() => setPage((p) => p + 1)} className="btn btn-outline w-full">{t.plMore}</button>
      )}

      {data && (
        <footer className="space-y-1.5 rounded-[16px] bg-surface-2 p-3 text-[0.875rem] text-muted sm:p-4">
          <p>{fill(t.priceSourceLine, { s: data.source.name })}{data.source.as_of ? ` · ${fill(t.priceAsOf, { d: date(data.source.as_of) })}` : ""}
            {" · "}<a href={data.source.url} target="_blank" rel="noreferrer noopener" className="inline-flex items-center gap-0.5 font-semibold text-info underline">
              {t.priceSourceLink}<ExternalLink aria-hidden className="h-3 w-3" /></a></p>
          {data.source.gst_note && <p>{data.source.gst_note}</p>}
          <p>{data.note}</p>
          {cov && cov.total > 0 && <p>{fill(t.plCoverage, { p: cov.priced.toLocaleString("en-IN"), t: cov.total.toLocaleString("en-IN"),
            own: cov.own.toLocaleString("en-IN"), cap: cov.cap.toLocaleString("en-IN"), gen: (cov.generic + cov.generic_other_release).toLocaleString("en-IN") })}</p>}
        </footer>
      )}
    </div>
  );
}
