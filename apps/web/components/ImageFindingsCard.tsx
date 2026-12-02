"use client";

import { ScanSearch } from "lucide-react";
import { ConfidenceMeter, type ScreenFinding } from "@/components/ScanViewer";
import { useI18n } from "@/lib/i18n";

/** Each finding the AI reader is sure enough of to show (services/api/app/vision/gemini_xray.py SHOW_AT), numbered
 *  as on the film's boxes, with its confidence, where it is and whether the chest screening model agrees. */
export function ImageFindingsCard({ findings, quality, modality }: { findings: ScreenFinding[]; quality?: string; modality?: string }) {
  const { t } = useI18n();
  return (
    <section aria-labelledby="find-title" className="rounded-[16px] border-[1.5px] border-border bg-surface p-3 shadow-[var(--rim)] sm:p-4">
      <h3 id="find-title" className="display flex items-center gap-2 text-[1.125rem] font-bold">
        <ScanSearch aria-hidden className="h-5 w-5 text-muted" />{t.findingsTitle}
      </h3>
      {quality && quality !== "good" && <p className="mt-1 text-[0.875rem] text-warn">{t.qualityLimited}</p>}
      {findings.length === 0 ? (
        <>
          <p className="mt-2">{t.findingsNone}</p>
          {/* eval/reports/xray_gemini*.json: the reader misses many fractures and some pneumonias, so a clear read is not an all-clear */}
          {(modality === "chest_xray" || modality === "other_xray") && (
            <p className="mt-1.5 rounded-[10px] bg-warn-soft px-2.5 py-1.5 text-[0.875rem] text-warn">
              {modality === "chest_xray" ? t.findingsNoneChest : t.findingsNoneBone}
            </p>
          )}
        </>
      ) : (
        <>
          <ol className="mt-1.5 divide-y divide-border">
            {findings.map((f, i) => (
              <li key={`${i}-${f.text}`} className="flex gap-3 py-2.5">
                <span aria-hidden className={`grid h-6 w-6 shrink-0 place-items-center rounded-full text-[0.8125rem] font-bold tabular-nums text-surface
                  ${f.band === "likely" ? "bg-danger" : "bg-warn"}`}>{i + 1}</span>
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-col gap-1 sm:flex-row sm:items-center sm:justify-between sm:gap-3">
                    <span className="font-semibold">{f.text}</span>
                    {f.confidence != null && <ConfidenceMeter value={f.confidence} band={f.band} />}
                  </div>
                  {(f.location || f.label) && (
                    <p className="text-[0.875rem] text-muted">{[f.location, f.label].filter(Boolean).join(" · ")}</p>
                  )}
                  {f.urgent && <p className="text-[0.875rem] font-semibold text-danger">{t.urgentNote}</p>}
                  {f.screen_agrees != null && (
                    <p className="text-[0.8125rem] text-muted">{f.screen_agrees ? t.screenAgrees : t.screenDisagrees}</p>
                  )}
                </div>
              </li>
            ))}
          </ol>
          <p className="mt-1 text-[0.8125rem] text-muted">{t.confHelp}</p>
        </>
      )}
      <p className="mt-2 text-[0.875rem] text-muted">{t.screenConfirm}</p>
    </section>
  );
}
