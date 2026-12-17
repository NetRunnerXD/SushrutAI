"use client";

import { AlertTriangle, BadgeIndianRupee, ChevronRight, FlaskConical, MapPin, Search, ShieldAlert } from "lucide-react";
import { useParams } from "next/navigation";
import Link from "next/link";
import { useEffect, useMemo, useState } from "react";
import { ListenButton } from "@/components/Voice";
import { Card, CardHeader, PageTitle, Skeleton } from "@/components/ui/Card";
import { Banner, DisclaimerChip, SourceList } from "@/components/ui/Trust";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { speak } from "@/lib/voice";
import { AskAbout } from "@/components/AskAbout";
import { LabelPart } from "@/components/medicine/Label";
import { Together } from "@/components/medicine/Together";
import { PriceView } from "@/components/PriceView";

const rs = (n?: number | null) => (n == null ? "—" : `₹${n.toFixed(2)}`);
const SHOW_FIRST = 30;   // a common salt can have hundreds of brands; the rest are one tap away
const cap = (s: string) => (s ? s[0].toUpperCase() + s.slice(1) : s);
const strength = (c: any) => c.strength == null ? "" : `${c.strength} ${c.unit ?? ""}`.trim() + (c.per ? ` / ${c.per.replace(/^1(?=[a-z])/, "")}` : "");
/** "pantoprazole sodium" printed for generic "pantoprazole": the salt form is the extra words. */
const saltForm = (c: any) => {
  const label = String(c.label || "").toLowerCase(), g = String(c.generic || "").toLowerCase();
  return label && label !== g && label.startsWith(g) ? label.slice(g.length).trim() : "";
};
type Tab = "overview" | "how" | "effects" | "warnings" | "together" | "cheaper";

export default function MedicineDetail() {
  const { t, lang } = useI18n();
  const { id } = useParams<{ id: string }>();
  const [p, setP] = useState<any>(null);
  const [alt, setAlt] = useState<any>(null);
  const [g, setG] = useState<any>(null);
  const [d, setD] = useState<any>(null);        // the FDA label details for every salt
  const [mine, setMine] = useState<any>(null);  // this medicine checked with the ones the person takes
  const [tab, setTab] = useState<Tab>("overview");
  const [showAll, setShowAll] = useState(false);
  const [filter, setFilter] = useState("");
  const shown = useMemo(() => {
    const f = filter.trim().toLowerCase();
    const all: any[] = alt?.alternatives ?? [];
    return f ? all.filter((a) => `${a.name} ${a.manufacturer ?? ""}`.toLowerCase().includes(f)) : all;
  }, [alt, filter]);

  useEffect(() => {
    setAlt(null); setFilter(""); setShowAll(false); setD(null); setMine(null);  // opening another medicine from the list
    api<any>(`/medicines/${id}`).then((prod) => {
      setP(prod);
      const generic = prod.composition?.[0]?.generic;
      if (generic) api(`/medicines/guidance/${encodeURIComponent(generic)}?lang=${lang}&explain=true`).then(setG).catch(() => setG({}));
    });
    api(`/medicines/${id}/alternatives`).then(setAlt).catch(() => {});
    api(`/medicines/${id}/details`).then(setD).catch(() => setD({ labels: [], no_label_for: [], service_unavailable: true }));
    api(`/medicines/mine/check?with_product=${encodeURIComponent(id)}`).then(setMine).catch(() => setMine(false));
  }, [id, lang]);

  if (!p) return <div className="space-y-3"><Skeleton className="h-10 w-2/3" /><Skeleton className="h-40" /></div>;
  const ex = g?.explanation;
  const tabs: [Tab, string][] = [["overview", t.overview], ["how", t.guidance], ["effects", t.sideEffects],
    ["warnings", t.warnings], ["together", t.medsTogetherTab],
    ["cheaper", alt?.total ? `${t.medsSameSaltTab} · ${alt.total}` : t.cheaperOptions]];
  const labelsLoading = d === null ? <Skeleton className="h-24" /> : null;
  const personal = g?.alerts ?? [];
  const say = (txt: string) => speak(txt, lang, bcp47(lang));

  return (
    <div className="stage-page mx-auto max-w-3xl space-y-4 desk:max-w-[1100px]">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <PageTitle sub={[p.manufacturer, p.dose_form || p.form].filter(Boolean).join(" · ") || undefined}>{p.name}</PageTitle>
        <AskAbout refId={`product:${p.id}`} label={p.name} />
      </div>

      <Card>
        <CardHeader icon={FlaskConical} title={t.medsInside} sub={t.medsSaltComposition} />
        <ul className="divide-y divide-border rounded-[16px] well">
          {p.composition?.map((c: any, i: number) => (
            <li key={`${c.generic}-${i}`} className="flex items-baseline justify-between gap-3 px-3 py-2.5">
              <span className="min-w-0">
                <span className="block font-semibold">{cap(c.generic)}</span>
                {saltForm(c) && <span className="block text-[0.875rem] text-muted">{fill(t.medsSaltForm, { salt: saltForm(c) })}</span>}
              </span>
              <span className="shrink-0 font-mono text-[1.0625rem] font-semibold tabular-nums">{strength(c) || "—"}</span>
            </li>
          ))}
        </ul>
        <div className="mt-3 flex flex-wrap gap-1.5">
          {(p.dose_form || p.form) && <span className="rounded-full bg-surface-2 px-3 py-1 text-[0.875rem]">{p.dose_form || p.form}</span>}
          {!p.dose_form && p.release_type && p.release_type !== "IR" && <span className="rounded-full bg-surface-2 px-3 py-1 text-[0.875rem]">{p.release_type}</span>}
          {p.is_janaushadhi && <span className="rounded-full bg-accent px-3 py-1 text-[0.875rem] font-semibold text-accent-ink">{t.janAushadhi}</span>}
        </div>
        {alt && (
          <button type="button" onClick={() => { setTab("cheaper"); document.getElementById("med-tabs")?.scrollIntoView({ behavior: "smooth", block: "start" }); }}
            className="mt-3 flex w-full min-h-12 items-center justify-between gap-3 rounded-[14px] bg-brand-soft px-3 text-start font-semibold text-text hover:brightness-105">
            <span>{alt.total ? fill(t.medsSameSaltCount, { n: alt.total }) : t.medsNoOtherProductWith}</span>
            {alt.total > 0 && <ChevronRight aria-hidden className="h-5 w-5 shrink-0" />}
          </button>
        )}
      </Card>

      {p.price_view ? <PriceView view={p.price_view} /> : p.price && (
        <p className="text-[0.9375rem]"><span className="font-mono text-[1.25rem] font-semibold">{rs(p.price.per_unit_inr)}</span> {t.perUnit} ·
          MRP {rs(p.price.mrp_inr)}<br /><span className="text-muted">{fill(t.priceSource, { source: p.price.source, date: p.price.observed_on })}</span></p>
      )}

      {personal.some((a: any) => a.level === "high") && (
        <Banner tone="danger" title={t.warnings}>{personal.filter((a: any) => a.level === "high").map((a: any, i: number) => <p key={i}>{a.text}</p>)}</Banner>
      )}

      <div id="med-tabs" role="tablist" aria-label={p.name} className="scroll-mt-20 no-scrollbar -mx-4 flex gap-1 overflow-x-auto border-b border-border px-4">
        {tabs.map(([k, label]) => (
          <button key={k} role="tab" aria-selected={tab === k} aria-controls={`panel-${k}`} id={`tab-${k}`} onClick={() => setTab(k)}
            className={`min-h-12 shrink-0 border-b-[3px] px-3 font-semibold ${tab === k ? "border-brand font-bold text-text" : "border-transparent text-muted"}`}>{label}</button>
        ))}
      </div>

      <section role="tabpanel" id={`panel-${tab}`} aria-labelledby={`tab-${tab}`} className="space-y-4">
        {tab === "overview" && (
          <>
            {ex?.what_it_is_for && (
              <Card>
                <h2 className="mb-1 text-[1rem] font-bold">{t.medsPlainWords}</h2>
                <p className="text-[1.0625rem]">{ex.what_it_is_for}</p>
                <div className="mt-3"><ListenButton label={t.readAloud} onClick={() => say(ex.what_it_is_for)} /></div>
              </Card>
            )}
            {labelsLoading ?? <LabelPart d={d} part="overview" />}
          </>
        )}

        {tab === "how" && (
          <>
            {labelsLoading ?? <LabelPart d={d} part="how" />}
            {ex?.how_to_take?.length > 0 && (
              <Card className="space-y-3">
                <h2 className="text-[1rem] font-bold">{t.medsPlainWords}</h2>
                <ul className="list-disc space-y-1 ps-5">{ex.how_to_take.map((x: string, i: number) => <li key={i}>{x}</li>)}</ul>
                {ex.with_food && <p className="rounded-[12px] bg-surface-2 p-3"><b>{t.medsFood}</b> {ex.with_food}</p>}
                <ListenButton label={t.readAloud} onClick={() => say([...(ex.how_to_take ?? []), ex.with_food ?? ""].join(". "))} />
              </Card>
            )}
          </>
        )}

        {tab === "effects" && (
          <>
            {labelsLoading ?? <LabelPart d={d} part="effects" />}
            {(ex?.common_side_effects?.length > 0 || ex?.serious_side_effects_see_doctor?.length > 0) && (
              <Card className="space-y-2">
                <h2 className="text-[1rem] font-bold">{t.medsPlainWords}</h2>
                <ul className="list-disc space-y-1 ps-5">{(ex.common_side_effects ?? []).map((x: string, i: number) => <li key={i}>{x}</li>)}</ul>
                {ex.serious_side_effects_see_doctor?.length > 0 && (
                  <><h3 className="flex items-center gap-2 font-semibold text-danger"><ShieldAlert aria-hidden className="h-5 w-5" />{t.seeDoctorIf}</h3>
                  <ul className="list-disc space-y-1 ps-5">{ex.serious_side_effects_see_doctor.map((x: string, i: number) => <li key={i}>{x}</li>)}</ul></>
                )}
              </Card>
            )}
          </>
        )}

        {tab === "cheaper" && (
          <div className="space-y-3">
            {alt?.warnings?.map((w: string, i: number) => <Banner key={i} tone={i === 0 && alt.nti?.length ? "danger" : "warning"}>{w}</Banner>)}
            {alt?.banned_fdc?.map((b: any, i: number) => (
              <Banner key={i} tone={b.status === "in_force" ? "danger" : "warning"} icon={AlertTriangle} title="CDSCO">{b.description}{b.status !== "in_force" ? ` — ${b.status_note}` : ""}</Banner>
            ))}
            {!alt ? <Skeleton className="h-24" /> : alt.alternatives.length === 0 ? (
              <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{t.medsNoOtherProductWith}</p>
            ) : (
              <Card className="space-y-3">
                <CardHeader title={t.medsSameSaltTitle} sub={`${fill(t.medsSameSaltCount, { n: alt.total ?? alt.alternatives.length })} ${t.medsCheapestFirst}.`} />
                {alt.alternatives.length > 8 && (
                  <div className="relative">
                    <label htmlFor="same-salt-filter" className="sr-only">{t.medsFilterSameSalt}</label>
                    <Search aria-hidden className="pointer-events-none absolute start-3 top-1/2 h-5 w-5 -translate-y-1/2 text-muted" />
                    <input id="same-salt-filter" type="search" className="input ps-10" value={filter} placeholder={t.medsFilterSameSalt}
                      onChange={(e) => { setFilter(e.target.value); setShowAll(false); }} />
                  </div>
                )}
                {shown.length === 0 ? <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{fill(t.medsNoFilterMatch, { q: filter })}</p> : (
                  <ul className="divide-y divide-border">
                    {(showAll ? shown : shown.slice(0, SHOW_FIRST)).map((a: any) => (
                      <li key={a.id}>
                        <Link href={`/medicines/${a.id}`} className="flex min-h-14 items-center gap-3 rounded-[12px] px-1 py-2 hover:bg-surface-2">
                          <span className="min-w-0 flex-1">
                            <span className="flex flex-wrap items-center gap-1.5">
                              <span className="font-semibold">{a.name}</span>
                              {a.is_janaushadhi && <span className="rounded bg-accent px-1.5 text-[0.75rem] font-bold text-accent-ink">{t.janAushadhi}</span>}
                            </span>
                            <span className="block truncate text-[0.875rem] text-muted">{[a.manufacturer, a.dose_form].filter(Boolean).join(" · ")}</span>
                          </span>
                          {a.price?.per_unit_inr != null && (
                            <span className="shrink-0 text-end">
                              <span className="block font-mono font-semibold">{rs(a.price.per_unit_inr)}</span>
                              {a.savings_pct > 0 ? <span className="inline-flex items-center gap-0.5 text-[0.75rem] font-semibold text-ok">
                                <BadgeIndianRupee aria-hidden className="h-3.5 w-3.5" />−{a.savings_pct}%</span>
                                : <span className="text-[0.75rem] text-muted">{t.perUnit}</span>}
                            </span>
                          )}
                          <ChevronRight aria-hidden className="h-5 w-5 shrink-0 text-muted" />
                        </Link>
                      </li>
                    ))}
                  </ul>
                )}
                {!showAll && shown.length > SHOW_FIRST && (
                  <button type="button" className="btn btn-outline w-full" onClick={() => setShowAll(true)}>{fill(t.medsShowAll, { n: shown.length })}</button>
                )}
              </Card>
            )}
            <a href="https://www.google.com/maps/search/Jan+Aushadhi+Kendra+near+me" target="_blank" rel="noreferrer" className="btn btn-outline">
              <MapPin aria-hidden className="h-5 w-5" />{t.findKendra}</a>
          </div>
        )}

        {tab === "warnings" && (
          <div className="space-y-3">
            {personal.map((a: any, i: number) => <Banner key={i} tone={a.level === "high" ? "danger" : "warning"}>{a.text}</Banner>)}
            {labelsLoading ?? <LabelPart d={d} part="warnings" />}
          </div>
        )}

        {tab === "together" && (
          <div className="space-y-3">
            {labelsLoading ?? <LabelPart d={d} part="interactions" />}
            {mine === null ? <Skeleton className="h-24" /> : mine && mine.medicines?.length > 1 ? (
              <Together r={mine} title={t.medsWithMine} />
            ) : mine ? <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{t.medsWithMineEmpty}</p> : null}
          </div>
        )}
      </section>

      {d?.labels?.length > 0 && <SourceList sources={d.labels.map((l: any, i: number) => ({ n: i + 1, title: `${l.us_name} · ${d.source}`, url: l.url }))} />}
      {(p.credit || alt?.credit) && <p className="text-[0.8125rem] text-muted">{fill(t.medsDataCredit, { credit: p.credit || alt.credit })}</p>}
      <DisclaimerChip />
    </div>
  );
}
