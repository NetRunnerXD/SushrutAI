"use client";

import { AlertTriangle, ArrowDown, ArrowRight, ArrowUp, Check, ChevronDown, FlaskConical, Minus, Pencil, X } from "lucide-react";
import { useEffect, useState } from "react";
import { useDate } from "@/components/PriceView";
import { AskRecord } from "@/components/records/AskRecord";
import { ListenExplain } from "@/components/records/ListenExplain";
import { Skeleton } from "@/components/ui/Card";
import { Banner, DisclaimerChip } from "@/components/ui/Trust";
import { api } from "@/lib/api";
import { fill, useI18n, type Messages } from "@/lib/i18n";

type Value = {
  name: string; value: number | null; value_text: string | null; unit: string | null; ref_low: number | null; ref_high: number | null;
  status: "high" | "low" | "normal" | "check" | "no_range" | "no_value"; percent_outside: number | null; far: boolean;
  position: number | null; measures: string | null; can_mean: string | null; panel: string; panel_label: string;
  earlier: { value: number | null; value_text: string | null; on: string | null }[]; trend: "up" | "down" | "same" | null; check_reason: string | null;
};
type Panel = { id: string; label: string; values: Value[]; outside: number };
export type LabReadoutData = {
  kind: "lab_report"; ref: string; title: string; date: string | null; outside: string[];
  counts: { total: number; outside: number; far: number; check: number; normal: number; no_range: number };
  panels: Panel[]; next_step: string; questions: string[];
};

const panelName = (t: Messages, p: Panel) => {
  const v = (t as unknown as Record<string, unknown>)[`roPanel_${p.id}`];
  return typeof v === "string" ? v : p.label;
};

/** Questions to tap, in the person's language, from what this report shows (the server's list is English). */
function questionsFor(d: LabReadoutData, t: Messages): string[] {
  const vals = d.panels.flatMap((p) => p.values);
  const out: string[] = [];
  for (const v of vals) {
    if ((v.status === "high" || v.status === "low") && out.length < 4) {
      out.push(fill(v.status === "high" ? t.qHigh : t.qLow, { name: v.name }));
      if (v.earlier.length && out.length < 4) out.push(fill(t.qChange, { name: v.name }));
    }
  }
  if (d.counts.outside) out.push(t.qFirst, t.qRepeat); else out.push(t.qWhatCheck);
  if (d.counts.check) out.push(t.qWhyCheck);
  out.push(t.qDoctor);
  return [...new Set(out)].slice(0, 6);
}

const fmt = (n: number | null | undefined) => (n == null ? "" : String(+n.toFixed(2)));

function Status({ v }: { v: Value }) {
  const { t } = useI18n();
  const m = { high: { cls: "bg-danger-soft text-danger", Icon: ArrowUp, w: t.roHigh }, low: { cls: "bg-warn-soft text-warn", Icon: ArrowDown, w: t.roLow },
    normal: { cls: "bg-ok-soft text-ok", Icon: Check, w: t.roInRange }, check: { cls: "bg-warn-soft text-warn", Icon: AlertTriangle, w: t.roCheckPaper },
    no_range: { cls: "bg-surface-2 text-muted", Icon: Minus, w: t.roNoRange }, no_value: { cls: "bg-surface-2 text-muted", Icon: Minus, w: t.roNoRange } }[v.status];
  return <span className={`inline-flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[0.8125rem] font-bold ${m.cls}`}><m.Icon aria-hidden className="h-3.5 w-3.5" />{m.w}</span>;
}

/** A bar whose middle half is the usual range, with a dot where this value sits (position from the server). */
function Bar({ v }: { v: Value }) {
  const { t } = useI18n();
  if (v.position == null) return null;
  const range = v.ref_low != null && v.ref_high != null ? fill(t.roRange, { lo: fmt(v.ref_low), hi: fmt(v.ref_high) })
    : v.ref_high != null ? fill(t.roUpTo, { hi: fmt(v.ref_high) }) : fill(t.roAtLeast, { lo: fmt(v.ref_low) });
  const open = v.ref_low == null ? "start-0 w-3/4" : v.ref_high == null ? "start-1/4 w-3/4" : "start-1/4 w-1/2";
  return (
    <div className="w-full" role="img" aria-label={`${v.value_text ?? fmt(v.value)} ${v.unit ?? ""}. ${range}`}>
      <div aria-hidden className="relative h-2.5 w-full overflow-hidden rounded-full bg-warn-soft shadow-[var(--well)]">
        <div className={`absolute inset-y-0 bg-ok-soft ${open}`} />
        <div className={`absolute top-1/2 h-3.5 w-3.5 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-surface rtl:translate-x-1/2
          ${v.status === "high" || v.status === "low" ? "bg-danger" : "bg-ok"}`} style={{ insetInlineStart: `${v.position * 100}%` }} />
      </div>
      <p aria-hidden className="mt-0.5 text-[0.75rem] text-muted">{range}{v.unit ? ` ${v.unit}` : ""}</p>
    </div>
  );
}

function Row({ v }: { v: Value }) {
  const { t } = useI18n();
  const date = useDate();
  const [open, setOpen] = useState(false);
  const last = [...v.earlier].reverse().find((e) => e.value != null || e.value_text);
  const trend = v.trend && last ? fill(v.trend === "up" ? t.roTrendUp : v.trend === "down" ? t.roTrendDown : t.roTrendSame,
    { v: `${last.value_text ?? fmt(last.value)}${v.unit ? ` ${v.unit}` : ""}`, d: date(last.on) }) : null;
  const TrendIcon = v.trend === "up" ? ArrowUp : v.trend === "down" ? ArrowDown : ArrowRight;
  const outside = v.status === "high" || v.status === "low";
  const more = v.measures || v.can_mean;
  return (
    <li className="py-3">
      <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <p className="min-w-0 font-semibold">{v.name}</p>
        <p className="flex items-baseline gap-2">
          <span className={`font-mono text-[1.0625rem] font-bold ${outside ? "text-danger" : ""}`}>{v.value_text ?? (fmt(v.value) || "—")}</span>
          {v.unit && <span className="text-[0.8125rem] text-muted">{v.unit}</span>}
          <Status v={v} />
        </p>
      </div>
      <div className="mt-1.5 grid gap-1.5 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-start sm:gap-4">
        <Bar v={v} />
        <div className="space-y-0.5 text-[0.8125rem] sm:text-end">
          {outside && v.percent_outside != null && (
            <p className={`font-semibold ${v.far ? "text-danger" : "text-warn"}`}>
              {fill(v.status === "high" ? t.roAbove : t.roBelow, { p: v.percent_outside })}{v.far ? ` · ${t.roFar}` : ""}</p>)}
          {trend && <p className="inline-flex items-center gap-1 text-muted"><TrendIcon aria-hidden className="h-3.5 w-3.5" />{trend}</p>}
        </div>
      </div>
      {v.status === "check" && <p className="mt-1.5 flex gap-1.5 text-[0.875rem] text-warn"><AlertTriangle aria-hidden className="mt-0.5 h-4 w-4 shrink-0" />{t.roCheckWhy}</p>}
      {more && (
        <div className="mt-1.5">
          <button type="button" aria-expanded={open} onClick={() => setOpen((o) => !o)}
            className="inline-flex min-h-10 items-center gap-1 rounded-full px-1 text-[0.875rem] font-semibold text-info">
            <ChevronDown aria-hidden className={`h-4 w-4 transition-transform ${open ? "rotate-180" : ""}`} />{open ? t.roLess : t.roMore}</button>
          {open && (
            <div className="mt-1 space-y-1.5 rounded-[12px] bg-surface-2 p-3 text-[0.9375rem] leading-relaxed">
              {v.measures && <p><b>{t.roMeasures}:</b> {v.measures}</p>}
              {v.can_mean && <p><b>{v.status === "high" ? t.roCanMeanHigh : t.roCanMeanLow}:</b> {v.can_mean}</p>}
            </div>
          )}
        </div>
      )}
    </li>
  );
}

/** The readout of a checked lab report: how many values are outside their usual range and by how much, grouped as a
 *  report prints them, what each test measures, how it changed since last time, what to do next, and questions. */
export function LabReadout({ docId, onEdit, onClose }: { docId: string; onEdit: () => void; onClose: () => void }) {
  const { t } = useI18n();
  const date = useDate();
  const [d, setD] = useState<LabReadoutData | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [onlyOutside, setOnlyOutside] = useState(false);
  useEffect(() => {
    setD(null); setErr(null);
    api<LabReadoutData>(`/me/readout?ref=${encodeURIComponent(`doc:${docId}`)}`, {}, true, true)
      .then((r) => { setD(r); setOnlyOutside(r.counts.outside > 0 && r.counts.total > 12); })
      .catch(() => setErr(t.roNotReady));
  }, [docId, t.roNotReady]);

  if (err) return <div className="space-y-3"><Banner tone="warning">{err}</Banner>
    <div className="flex gap-2"><button type="button" onClick={onEdit} className="btn btn-primary"><Pencil aria-hidden className="h-4 w-4" />{t.roEditValues}</button>
      <button type="button" onClick={onClose} className="btn btn-outline">{t.roClose}</button></div></div>;
  if (!d) return <Skeleton className="h-64" />;
  const c = d.counts;
  const next = c.far ? t.roNextFar : c.outside ? t.roNextOutside : t.roNextNormal;
  const panels = onlyOutside ? d.panels.map((p) => ({ ...p, values: p.values.filter((v) => v.status === "high" || v.status === "low" || v.status === "check") }))
    .filter((p) => p.values.length) : d.panels;
  const tiles: [string, number, string][] = [[t.roOutside, c.outside, c.outside ? "text-danger" : ""], [t.roInRangeN, c.normal, "text-ok"],
    [t.roToCheck, c.check, c.check ? "text-warn" : ""], [t.roNoRangeN, c.no_range, ""]];
  return (
    <div className="space-y-4">
      <header className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-[0.8125rem] font-semibold text-muted">{t.roTitle}{d.date ? ` · ${date(d.date)}` : ""}</p>
          <h2 className="display break-words text-[1.375rem] font-bold leading-tight">{d.title}</h2>
        </div>
        <div className="flex flex-wrap gap-2">
          <ListenExplain refId={d.ref} compact />
          <button type="button" onClick={onEdit} className="inline-flex min-h-12 items-center gap-1.5 rounded-full bg-surface-2 px-3 text-[0.875rem] font-semibold hover:bg-border">
            <Pencil aria-hidden className="h-4 w-4" />{t.roEditValues}</button>
          <button type="button" onClick={onClose} aria-label={t.roClose} className="grid h-12 w-12 place-items-center rounded-full hover:bg-surface-2"><X aria-hidden className="h-5 w-5" /></button>
        </div>
      </header>

      <dl className="grid grid-cols-2 gap-2 sm:grid-cols-4">
        {tiles.map(([label, n, cls]) => (
          <div key={label} className="well rounded-[14px] p-3">
            <dt className="text-[0.8125rem] font-semibold text-muted">{label}</dt>
            <dd className={`font-mono text-[1.5rem] font-bold leading-tight ${n ? cls : "text-muted"}`}>{n}</dd>
          </div>
        ))}
      </dl>

      <Banner tone={c.far ? "danger" : c.outside ? "warning" : "success"}>
        <p className="font-semibold">{c.outside ? fill(t.roOutsideSummary, { n: c.outside, m: c.total, names: d.outside.slice(0, 6).join(", ") }) : fill(t.roAllInRange, { n: c.total })}</p>
        <p>{next}</p>
      </Banner>

      {c.outside > 0 && c.total > c.outside && (
        <button type="button" onClick={() => setOnlyOutside((o) => !o)} aria-pressed={onlyOutside}
          className="inline-flex min-h-11 items-center rounded-full border-[1.5px] border-border-input bg-surface px-3.5 font-semibold hover:bg-surface-2">
          {onlyOutside ? fill(t.roShowAll, { n: c.total }) : t.roShowOutside}</button>
      )}

      <div className="space-y-3">
        {panels.map((p) => (
          <section key={p.id} aria-label={p.label} className="rounded-[16px] border-[1.5px] border-border bg-surface px-3 shadow-[var(--rim)] sm:px-4">
            <h3 className="flex items-center justify-between gap-2 border-b border-border py-2.5 font-bold">
              <span className="flex items-center gap-2"><FlaskConical aria-hidden className="h-4 w-4 text-muted" />{panelName(t, p)}</span>
              {p.outside > 0 && <span className="rounded-full bg-danger-soft px-2 py-0.5 text-[0.8125rem] font-bold text-danger">{fill(t.roPanelOutside, { n: p.outside })}</span>}
            </h3>
            <ul className="divide-y divide-border">{p.values.map((v, i) => <Row key={`${v.name}-${i}`} v={v} />)}</ul>
          </section>
        ))}
      </div>

      <AskRecord refId={d.ref} label={d.title} title={t.roAskTitle} questions={questionsFor(d, t)} />
      <DisclaimerChip />
    </div>
  );
}
