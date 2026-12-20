"use client";

import "./health.css";
import { ChevronLeft } from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useRef, useState } from "react";
import { ReadPageButton } from "@/components/ReadPage";
import { RecordsWorkspace } from "@/components/records/RecordsWorkspace";
import { AddPanel, DangerCard, SavedToast, useOpenAlerts } from "@/components/healthtab/Readings";
import { KnowsPanel } from "@/components/healthtab/Knows";
import { useWords } from "@/components/healthtab/words";
import { CheckInCard, ListenPill, NeedsALook, NumberTiles, TipLine } from "@/components/healthtab/Daily";
import { Panel, ReadoutPanel, reqKey, TrendPanel, useWide, VisitPanel, type PanelReq } from "@/components/healthtab/Panels";
import { HealthStory, MoreLinks, Papers } from "@/components/healthtab/Records";
import { fill, useI18n } from "@/lib/i18n";
import { deleteReadings, loadDaily, type Daily, type Paper } from "@/lib/healthtab";

/* Health, as the Health concept video: a Daily | Records switch with Listen beside it.
   Daily: today's check-in, what needs a look, my numbers (a tile opens the number's page) and the season's tip.
   Records: add a paper, my papers (a lab report opens its readout), and share with a doctor (the visit sheet).
   On wide landscape screens a page opens as a panel beside the column, which moves aside for it; on phones and
   upright tablets it is a sheet from the bottom.
   Older links to a records section (/health?tab=labs, ?tab=vitals, ?view=context...) still open that section on its
   own, with a way back. Layout and sizes: health.css. */

type View = "daily" | "records";
const DEEP_SECTIONS = ["context", "status", "library", "labs", "timeline", "encounters", "images", "vitals", "family", "insights"];

function Switch({ view, onPick }: { view: View; onPick: (v: View) => void }) {
  const { t } = useI18n();
  return (
    <div role="tablist" aria-label={t.healthTitle} className="ht-switch" data-on={view}>
      <span className="ht-switch-thumb" aria-hidden />
      {(["daily", "records"] as View[]).map((v) => (
        <Link key={v} href={v === "daily" ? "/health" : "/health?view=records"} role="tab" aria-selected={view === v} scroll={false}
          className="ht-switch-tab" onClick={(e) => { e.preventDefault(); onPick(v); }}>{t.htab[v]}</Link>
      ))}
    </div>
  );
}

function HealthHome() {
  const { t } = useI18n();
  const w = useWords();
  const params = useSearchParams();
  const router = useRouter();
  const wide = useWide();
  const section = params.get("view") === "context" ? "context" : params.get("tab");
  // "Add a reading" links from other pages open the small form over Daily, not the full list of numbers
  const adding = section === "vitals" && params.get("add") === "1";
  const deep = section && !adding && DEEP_SECTIONS.includes(section) ? section : null;
  const asked: View = params.get("view") === "records" ? "records" : "daily";
  const [view, setView] = useState<View>(asked);
  const [shown, setShown] = useState<View>(asked);   // the tab on screen, a moment behind `view` while they swap
  const [daily, setDaily] = useState<Daily | null>(null);
  const [failed, setFailed] = useState(false);
  const [panel, setPanel] = useState<{ req: PanelReq; from: HTMLElement | null } | null>(null);
  const [refresh, setRefresh] = useState(0);
  const [toast, setToast] = useState<{ text: string; ids: string[] } | null>(null);
  useEffect(() => { if (adding) setPanel({ req: { kind: "add", measure: null }, from: null }); }, [adding]);
  const swap = useRef<number | null>(null);

  const alerts = useOpenAlerts(daily?.alerts);

  const reload = useCallback(() => loadDaily().then((d) => { setDaily(d); setFailed(false); }).catch(() => setFailed(true)), []);
  useEffect(() => {
    reload();
    const on = () => { reload(); setRefresh((n) => n + 1); };
    window.addEventListener("sushrut:data-changed", on);
    return () => window.removeEventListener("sushrut:data-changed", on);
  }, [reload]);
  useEffect(() => { if (asked !== view) { setView(asked); setShown(asked); } }, [asked]); // eslint-disable-line react-hooks/exhaustive-deps

  // Daily <-> Records: the thumb moves at once; the old tab slides out and fades, then the new one comes in
  const pick = (v: View) => {
    if (v === view) return;
    setView(v); setPanel(null);
    router.replace(v === "daily" ? "/health" : "/health?view=records", { scroll: false });
    if (swap.current) clearTimeout(swap.current);
    swap.current = window.setTimeout(() => setShown(v), window.matchMedia("(prefers-reduced-motion: reduce)").matches ? 0 : 180);
  };
  const open = (req: PanelReq, from: HTMLElement | null) => setPanel((p) => (p && reqKey(p.req) === reqKey(req) ? p : { req, from }));
  const openKey = panel ? reqKey(panel.req) : null;
  const label = panel?.req.kind === "trend" ? t.htab.myNumbers : panel?.req.kind === "readout" ? t.htab.labKicker
    : panel?.req.kind === "add" ? t.htab.addReading : panel?.req.kind === "knows" ? t.htab.knows : t.htab.visitTitle;
  const add = (measure: string | null, el: HTMLElement | null) => open({ kind: "add", measure }, el);
  const closePanel = () => { setPanel(null); if (adding) router.replace("/health", { scroll: false }); };
  // from a warning: straight to that number's readings, where the wrong one can be corrected
  const fix = (measure: string) => setPanel({ req: { kind: "trend", key: measure }, from: null });

  if (deep) {
    const back: View = deep === "vitals" ? "daily" : "records";
    return (
      <div className="hp">
        <header className="hp-head">
          <h1 className="hp-title">{t.healthTitle}</h1>
          <div className="hp-listen"><ReadPageButton /></div>
        </header>
        <section id="records" className="hp-records is-deep">
          <Link href={back === "daily" ? "/health" : "/health?view=records"} className="hp-more hp-back">
            <ChevronLeft aria-hidden className="h-4 w-4 rtl:-scale-x-100" />{back === "daily" ? (t as any).backToDaily : (t as any).backToRecords}</Link>
          <RecordsWorkspace embedded />
        </section>
      </div>
    );
  }

  return (
    <div className={`ht-root ${panel && wide ? "has-panel" : ""}`}>
      <h1 className="sr-only">{t.healthTitle}</h1>
      <header className="ht-head">
        <Switch view={view} onPick={pick} />
        <div className="ht-listen"><ListenPill /></div>
      </header>
      <div className={`ht-col ${view !== shown ? "is-leaving" : ""}`} data-dir={view === "records" ? "fwd" : "back"} role="tabpanel"
        aria-label={shown === "daily" ? t.htab.daily : t.htab.records} key={shown}>
        {shown === "daily" ? (
          failed && !daily ? <p className="ht-muted">{(t as any).loadFailed ?? "Could not load. Check the connection and try again."}</p>
            : !daily ? <div aria-busy="true" className="ht-stack"><div className="skeleton h-40 rounded-[22px]" /><div className="skeleton h-52 rounded-[22px]" /></div>
              : (
                <div className="ht-stack">
                  <DangerCard alerts={alerts.open} onFix={fix} onClose={alerts.close} />
                  <CheckInCard d={daily} onDone={reload} />
                  <NeedsALook d={daily} warned={alerts.open} />
                  <NumberTiles d={daily} open={panel?.req.kind === "trend" ? panel.req.key : null}
                    onOpen={(key, el) => open({ kind: "trend", key }, el)} onAdd={add} />
                  <TipLine />
                </div>
              )
        ) : (
          <div className="ht-stack">
            <Papers refresh={refresh} openId={panel?.req.kind === "readout" ? panel.req.id : null}
              onOpen={(p: Paper, el) => open({ kind: "readout", id: p.id }, el)}
              onDeleted={(id) => setPanel((x) => (x?.req.kind === "readout" && x.req.id === id ? null : x))}
              onRead={(id) => {
                setRefresh((n) => n + 1);
                requestAnimationFrame(() => open({ kind: "readout", id }, document.querySelector<HTMLElement>(`[data-paper="${id}"]`)));
              }} />
            <MoreLinks visitOpen={openKey === "visit"} onVisit={(el) => open({ kind: "visit" }, el)}
              knowsOpen={openKey === "knows"} onKnows={(el) => open({ kind: "knows" }, el)} />
            <HealthStory />
          </div>
        )}
      </div>
      {panel && (
        <Panel req={panel.req} from={panel.from} wide={wide} label={label} onClose={closePanel}>
          {panel.req.kind === "trend" ? <TrendPanel numKey={panel.req.key} onAddReading={(m) => add(m, null)} />
            : panel.req.kind === "add" ? <AddPanel measure={panel.req.measure} onPick={(m) => add(m, null)} onFix={fix}
                onSaved={(ids, m, danger) => { if (danger) return; closePanel(); setToast({ ids, text: fill(t.htab.savedN, { name: w.name(m) }) }); }} />
            : panel.req.kind === "knows" ? <KnowsPanel />
            : panel.req.kind === "readout" ? <ReadoutPanel id={panel.req.id} onSaved={() => setRefresh((n) => n + 1)} />
              : <VisitPanel />}
        </Panel>
      )}
      {toast && <SavedToast text={toast.text} onClose={() => setToast(null)}
        onUndo={toast.ids.length ? async () => { try { await deleteReadings(toast.ids); setToast({ ids: [], text: t.htab.undone }); } catch (e: any) { setToast({ ids: toast.ids, text: e.message }); } } : undefined} />}
    </div>
  );
}

export default function HealthPage() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><HealthHome /></Suspense>;
}
