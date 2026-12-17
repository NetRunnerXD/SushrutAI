"use client";

/* "Add from my records": pick a report, prescription or kind of reading to ask about. The pick is attached to the
 * next message the same way "Ask about this" attaches a record from another tab (doc:<id>, rx:<id>, vital:<type>). */

import { Activity, Camera, Ellipsis, FileText, Pill } from "lucide-react";
import { useEffect, useMemo, useState } from "react";
import { Sheet } from "@/components/ui/Sheet";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";

type Pick = { ref: string; label: string };
type Tab = "reports" | "rx" | "readings";
const VITAL_MEASURE: Record<string, string> = {
  bp_sys: "bp", hr: "hr", spo2: "spo2", temp: "temp", weight: "weight",
  glucose_f: "glucose_f", glucose_pp: "glucose_pp", glucose_r: "glucose_r",
};

export function RecordPicker({ open, onClose, onPick, onPhoto, photoLabel, onMore, moreLabel }: {
  open: boolean; onClose: () => void; onPick: (p: Pick) => void;
  onPhoto?: () => void; photoLabel?: string; onMore?: () => void; moreLabel?: string;
}) {
  const { t, lang } = useI18n();
  const tt = (k: string, fb: string) => ((t as any)[k] as string | undefined) ?? fb;
  const [tab, setTab] = useState<Tab>("reports");
  const [reports, setReports] = useState<any[] | null>(null);
  const [rxs, setRxs] = useState<any[] | null>(null);
  const [vitals, setVitals] = useState<any[] | null>(null);
  useEffect(() => {
    if (!open) return;
    api<any[]>("/reports/library").then((r) => setReports(r.filter((d) => d.reviewed && d.values > 0))).catch(() => setReports([]));
    api<any[]>("/prescriptions").then((r) => setRxs(r.filter((x) => x.status === "confirmed"))).catch(() => setRxs([]));
    api<any[]>("/me/vitals").then(setVitals).catch(() => setVitals([]));
  }, [open]);
  const day = useMemo(() => {
    const f = new Intl.DateTimeFormat(bcp47(lang), { day: "numeric", month: "short", year: "numeric" });
    return (s?: string) => { if (!s) return ""; const d = new Date(s); return isNaN(+d) ? s : f.format(d); };
  }, [lang]);
  // one row per kind of reading: the newest value
  const readings = useMemo(() => {
    const by: Record<string, any> = {};
    for (const v of vitals ?? []) if (VITAL_MEASURE[v.type] && (!by[v.type] || v.measured_at > by[v.type].measured_at)) by[v.type] = v;
    const dia = (vitals ?? []).filter((v) => v.type === "bp_dia");
    return Object.values(by).map((v) => {
      const m = VITAL_MEASURE[v.type];
      const d = v.type === "bp_sys" ? dia.find((x) => Math.abs(+new Date(x.measured_at) - +new Date(v.measured_at)) < 600_000) : null;
      return { type: v.type, name: tt(`recM_${m}`, m), value: d ? `${v.value}/${d.value}` : String(v.value), unit: v.unit, at: v.measured_at };
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [vitals, t]);
  const pick = (p: Pick) => { onPick(p); onClose(); };
  const TABS: [Tab, string, typeof FileText][] = [
    ["reports", tt("recPickReports", "Reports"), FileText], ["rx", tt("recPickRx", "Prescriptions"), Pill],
    ["readings", tt("recPickReadings", "Readings"), Activity],
  ];
  const rows: { key: string; title: string; sub: string; p: Pick }[] =
    tab === "reports" ? (reports ?? []).map((d) => ({
      key: d.id, title: d.title || tt("recLab", "Lab report"),
      sub: [day(d.report_date || d.uploaded_at), d.abnormal ? fill(tt("recPickAbnormal", "{n} outside normal"), { n: d.abnormal }) : ""].filter(Boolean).join(" · "),
      p: { ref: `doc:${d.id}`, label: `${d.title || tt("recLab", "Lab report")} · ${day(d.report_date || d.uploaded_at)}` },
    }))
    : tab === "rx" ? (rxs ?? []).map((r) => ({
      key: r.id, title: (r.medications ?? []).slice(0, 2).map((m: any) => m.name).filter(Boolean).join(", ") || tt("recRxTitle", "Prescription"),
      sub: [day(r.date || r.created_at), r.doctor?.name].filter(Boolean).join(" · "),
      p: { ref: `rx:${r.id}`, label: `${tt("recRxTitle", "Prescription")} · ${day(r.date || r.created_at)}` },
    }))
    : readings.map((v) => ({
      key: v.type, title: v.name, sub: `${v.value} ${v.unit} · ${day(v.at)}`,
      p: { ref: `vital:${v.type}`, label: v.name },
    }));
  const loading = tab === "reports" ? reports === null : tab === "rx" ? rxs === null : vitals === null;
  return (
    <Sheet open={open} onClose={onClose} title={onPhoto ? tt("recPlus", "Add a photo or a saved record") : tt("recPick", "Add from my records")} closeLabel={t.close}>
      <div className="rc-pick">
        {(onPhoto || onMore) && (
          <div className="rc-pick-actions">
            {onPhoto && (
              <button type="button" onClick={() => { onPhoto(); onClose(); }}>
                <Camera aria-hidden className="h-5 w-5" />{photoLabel ?? "Photo or file"}</button>
            )}
            {onMore && (
              <button type="button" onClick={() => { onClose(); onMore(); }}>
                <Ellipsis aria-hidden className="h-5 w-5" />{moreLabel ?? "More"}</button>
            )}
          </div>
        )}
        <p className="rc-pick-head">{tt("recPick", "Add from my records")}</p>
        <div role="tablist" className="rc-pick-tabs">
          {TABS.map(([k, label, Icon]) => (
            <button key={k} type="button" role="tab" aria-selected={tab === k} onClick={() => setTab(k)}>
              <Icon aria-hidden className="h-4 w-4" />{label}</button>
          ))}
        </div>
        <ul role="tabpanel" className="rc-pick-list">
          {loading ? <li className="rc-pick-empty">{t.thinking}</li>
            : !rows.length ? <li className="rc-pick-empty">{tt("recPickEmpty", "Nothing here yet.")}</li>
            : rows.map((r) => (
              <li key={r.key}>
                <button type="button" onClick={() => pick(r.p)}>
                  <span className="rc-pick-title">{r.title}</span><span className="rc-pick-sub">{r.sub}</span>
                </button>
              </li>
            ))}
        </ul>
      </div>
    </Sheet>
  );
}
