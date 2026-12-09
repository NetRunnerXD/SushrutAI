"use client";

import { ChevronRight, Download, HeartPulse, History, Plus } from "lucide-react";
import { previewPdf } from "@/components/PdfPreview";
import { ReadPageButton } from "@/components/ReadPage";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Suspense, useEffect, useState } from "react";
import { RecordsWorkspace } from "@/components/records/RecordsWorkspace";
import { Sparkline, statusOf, VITAL_META } from "@/components/Trends";
import { api, downloadFile } from "@/lib/api";
import { formatChatDate } from "@/lib/safe";
import { useI18n, tx } from "@/lib/i18n";

/* Health. The records come first (their section nav is a side column on desktop, a scrolling row on phones), then
   a band with the latest readings (one tile per measure, tap to see its trend) beside the recent consultations.
   Layout and sizes live in globals.css under "Health". */

type Chat = { id: string; title: string; updated_at: string; count?: number };
type Reading = { type: string; value: number; measured_at: string };

const TILES: { key: string; types: string[]; label?: string }[] = [
  { key: "bp", types: ["bp_sys", "bp_dia"], label: "Blood pressure" },
  { key: "glucose_f", types: ["glucose_f"] },
  { key: "hr", types: ["hr"] },
  { key: "spo2", types: ["spo2"] },
  { key: "weight", types: ["weight"] },
];

function HealthHome() {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const router = useRouter();
  const [chats, setChats] = useState<Chat[] | null>(null);
  const [vitals, setVitals] = useState<Reading[] | null>(null);
  useEffect(() => {
    api<Chat[]>("/chat/sessions").then((rows) => setChats(rows.slice(0, 4))).catch(() => setChats([]));
    api<Reading[]>("/me/vitals").then(setVitals).catch(() => setVitals([]));
  }, []);

  const series = (type: string) => (vitals ?? []).filter((v) => v.type === type)
    .map((v) => ({ t: +new Date(v.measured_at), v: v.value })).sort((a, b) => a.t - b.t);

  // opens a records section and brings it into view
  const openRecords = (tab: string, extra = "") => {
    router.replace(`/health?tab=${tab}${extra}`, { scroll: false });
    requestAnimationFrame(() => document.getElementById("records")?.scrollIntoView({ behavior: "smooth", block: "start" }));
  };

  return (
    <div className="hp">
      {/* ---------------------------------------------------------------- header */}
      <header className="hp-head">
        <div className="min-w-0">
          <h1 className="hp-title">{t.healthTitle}</h1>
          <p className="hp-sub">{t.healthSummary}</p>
        </div>
        <div className="hp-exports">
          <ReadPageButton />
          <button type="button" className="hp-pill" onClick={() => previewPdf("/records/history-export", "sushrutai-medical-report.pdf")}
            title={t.healthPdfReport}><Download aria-hidden className="h-4 w-4" /><span>{t.healthPdfReport}</span></button>
          <button type="button" className="hp-pill" onClick={() => downloadFile("/me/export/fhir", "sushrutai-health-record.json")}
            title={t.exportFhir}><Download aria-hidden className="h-4 w-4" /><span>{t.exportFhir}</span></button>
        </div>
      </header>

      {/* ---------------------------------------------------------------- records */}
      <section id="records" className="hp-records" aria-labelledby="hp-rec-h">
        <h2 id="hp-rec-h" className="hp-h2">{t.recordsSections || t.recordsTitle}</h2>
        <RecordsWorkspace embedded />
      </section>

      {/* ---------------------------------------------------------------- at a glance: readings + consultations */}
      <div className="hp-glance">
        {/* readings */}
        <section className="hp-vitals" aria-labelledby="hp-vit-h">
          <div className="hp-band-head">
            <h2 id="hp-vit-h" className="hp-h2">{t.latestReadings || t.vitals}</h2>
            <button type="button" className="hp-more" onClick={() => openRecords("vitals")}><HeartPulse aria-hidden className="h-4 w-4" />{t.seeTrends || t.vitals}</button>
          </div>
          {vitals !== null && vitals.length === 0 ? (
            /* nothing recorded yet: one invitation instead of five empty tiles */
            <button type="button" className="hp-vital-start" onClick={() => openRecords("vitals", "&add=1")}>
              <span aria-hidden className="hp-vital-start-ico"><HeartPulse className="h-6 w-6" /></span>
              <span className="min-w-0 flex-1">
                <span className="hp-vital-start-title">{t.addReading}</span>
                <span className="hp-vital-start-body">{TILES.map((x) => tx(t, x.label ?? VITAL_META[x.types[0]]?.label ?? "")).join(", ")}</span>
              </span>
              <Plus aria-hidden className="h-5 w-5 shrink-0" />
            </button>
          ) : (
          <ul className="hp-vital-row">
            {TILES.map((tile) => {
              const s = tile.types.map(series);
              const last = s.map((x) => x.at(-1));
              const has = last.every(Boolean) && last.length > 0;
              const meta = VITAL_META[tile.types[0]];
              const label = tx(t, tile.label ?? meta?.label ?? tile.key);
              const unit = meta?.unit ?? "";
              const status = has ? tile.types.map((ty, i) => statusOf(last[i]!.v, VITAL_META[ty]?.lo, VITAL_META[ty]?.hi))
                .find((x) => x === "high" || x === "low") ?? statusOf(last[0]!.v, meta?.lo, meta?.hi) : null;
              return (
                <li key={tile.key}>
                  <button type="button" className={`hp-vital ${has ? "" : "is-empty"}`} data-status={status ?? undefined}
                    onClick={() => openRecords("vitals", has ? "" : "&add=1")}>
                    <span className="hp-vital-label">
                      <span aria-hidden className="hp-vital-dot" />{label}
                    </span>
                    {vitals === null ? <span className="skeleton hp-vital-skel" /> : has ? (
                      <span className="hp-vital-value">
                        {last.map((p) => +p!.v.toFixed(1)).join("/")}<span className="hp-vital-unit">{unit}</span>
                      </span>
                    ) : (
                      <span className="hp-vital-none">{t.addReading}</span>
                    )}
                    <span className="hp-vital-foot">
                      {has ? (
                        <>
                          <span className="hp-vital-when">{new Date(last[0]!.t).toLocaleDateString(undefined, { day: "numeric", month: "short" })}</span>
                          <Sparkline points={s[0]} lo={meta?.lo} hi={meta?.hi} label={label} />
                        </>
                      ) : <Plus aria-hidden className="h-4 w-4" />}
                    </span>
                  </button>
                </li>
              );
            })}
          </ul>
          )}
        </section>

        <section className="hp-consults" aria-labelledby="hp-con-h">
          <div className="hp-consults-head">
            <h2 id="hp-con-h" className="hp-h2">{t.lastConsults}</h2>
            <Link href="/history" className="hp-more"><History aria-hidden className="h-4 w-4" />{t.quickHistory}</Link>
          </div>
          {chats === null ? (
            <div className="space-y-2" aria-busy="true"><div className="skeleton h-12 rounded-[14px]" /><div className="skeleton h-12 rounded-[14px]" /></div>
          ) : chats.length === 0 ? (
            <p className="hp-empty">{t.noConsults}</p>
          ) : (
            <ul className="hp-consult-list">
              {chats.map((c) => (
                <li key={c.id}>
                  <Link href={`/ask?session=${c.id}`} className="hp-consult">
                    <span className="min-w-0 flex-1">
                      <span className="hp-consult-title">{c.title || t.navAsk}</span>
                      <span className="hp-consult-date">{formatChatDate(c, lang)}</span>
                    </span>
                    <span className="hp-consult-go">{t.continueConsult}</span>
                    <ChevronRight aria-hidden className="h-4 w-4 shrink-0 rtl:-scale-x-100" />
                  </Link>
                </li>
              ))}
            </ul>
          )}
        </section>
      </div>
    </div>
  );
}

export default function HealthPage() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><HealthHome /></Suspense>;
}
