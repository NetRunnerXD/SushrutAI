"use client";

import { Check, Download, MessageSquareText, Plus, Printer, QrCode, TrendingDown, TrendingUp, X } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { askHref } from "@/components/AskAbout";
import { previewPdf } from "@/components/PdfPreview";
import { api, downloadFile } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { qrMatrix } from "@/lib/patientCard";
import {
  addToVisit, fmt, loadNumber, MEASURE_TYPES, loadReadout, loadVisit, remindToCheck, removeFromVisit, saveReport, sheetNumbers, visitPdf, visitText,
  type NumberPage, type Readout,
} from "@/lib/healthtab";

import { ReadingList } from "./Readings";
import { useWords } from "./words";

const EASE = "cubic-bezier(.2,0,0,1)";
export type PanelReq = { kind: "trend"; key: string } | { kind: "readout"; id: string } | { kind: "visit" } | { kind: "add"; measure: string | null } | { kind: "knows" };
export const reqKey = (r: PanelReq) => (r.kind === "trend" ? `t-${r.key}` : r.kind === "readout" ? `r-${r.id}` : r.kind === "add" ? `a-${r.measure ?? ""}` : r.kind);

/** Desktop and landscape tablets show the panel beside the column (as the landscape video); phones and upright
 *  tablets show it as a sheet from the bottom over the tab (as the vertical video). */
export function useWide() {
  const q = "(min-width: 1024px) and (orientation: landscape)";
  const [wide, setWide] = useState(false);
  useEffect(() => {
    const m = window.matchMedia(q);
    const on = () => setWide(m.matches);
    on(); m.addEventListener("change", on);
    return () => m.removeEventListener("change", on);
  }, []);
  return wide;
}

/**
 * The panel a tile, a paper or a link opens. It grows out of what was tapped (a container transform), and a second
 * page opened while it is up slides in beside the first (shared axis). Escape, the close button or (on phones) the
 * dimmed tab behind it closes it.
 */
export function Panel({ req, from, wide, onClose, children, label }: {
  req: PanelReq; from: HTMLElement | null; wide: boolean; onClose: () => void; children: ReactNode; label: string;
}) {
  const { t } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  const scrim = useRef<HTMLDivElement>(null);
  const first = useRef(true);
  const reduce = typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const key = reqKey(req);
  const shown = useRef(key);
  shown.current = key;

  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    if (!first.current) {   // a new page while the panel is open: shared axis
      el.querySelector(".ht-pin")?.animate([{ opacity: 0, transform: "translateX(40px)" }, { opacity: 1, transform: "none" }],
        { duration: reduce ? 1 : 360, easing: EASE });
      return;
    }
    first.current = false;
    scrim.current?.animate([{ opacity: 0 }, { opacity: 1 }], { duration: reduce ? 1 : 300, fill: "forwards" });
    if (!wide) {
      el.animate([{ transform: "translateY(100%)" }, { transform: "none" }], { duration: reduce ? 1 : 420, easing: EASE });
      return;
    }
    const end = el.getBoundingClientRect();
    const start = from?.getBoundingClientRect();
    if (!start || reduce) { el.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 200 }); return; }
    const sx = start.width / end.width, sy = start.height / end.height;
    el.animate([{ transformOrigin: "0 0", transform: `translate(${start.left - end.left}px, ${start.top - end.top}px) scale(${sx}, ${sy})`, borderRadius: "22px" },
      { transformOrigin: "0 0", transform: "none" }], { duration: 620, easing: EASE });
    el.querySelector(".ht-pin")?.animate([{ opacity: 0 }, { opacity: 0, offset: 0.5 }, { opacity: 1 }], { duration: 620, easing: "linear" });
  }, [key]); // eslint-disable-line react-hooks/exhaustive-deps

  const close = useCallback(() => {
    const el = box.current;
    if (!el || reduce) { onClose(); return; }
    scrim.current?.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 260, fill: "forwards" });
    el.animate(wide ? [{ opacity: 1, transform: "none" }, { opacity: 0, transform: "translateX(60px)" }]
      : [{ transform: "none" }, { transform: "translateY(100%)" }], { duration: 300, easing: EASE, fill: "forwards" }).finished
      .then(() => { if (shown.current === key) { onClose(); from?.focus?.(); } });   // not when another page opened meanwhile
  }, [wide, onClose, from, reduce, key]);

  useEffect(() => {
    const k = (e: KeyboardEvent) => {
      if (e.key === "Escape") { close(); return; }
      if (e.key !== "Tab" || wide || !box.current) return;   // a sheet covers the page, so Tab stays inside it
      const f = [...box.current.querySelectorAll<HTMLElement>('a[href],button:not([disabled]),input,select,summary')].filter((x) => x.offsetParent);
      const first = f[0], last = f[f.length - 1], at = document.activeElement;
      if (!first) return;
      if (e.shiftKey ? at === first || !box.current.contains(at) : at === last || !box.current.contains(at)) { e.preventDefault(); (e.shiftKey ? last : first).focus(); }
    };
    window.addEventListener("keydown", k);
    return () => window.removeEventListener("keydown", k);
  }, [close, wide]);
  useEffect(() => { if (!box.current?.querySelector(".ht-pin input")) box.current?.querySelector<HTMLElement>(".ht-close")?.focus({ preventScroll: true }); }, [key]);

  const body = (
    <div className={`ht-layer ${wide ? "is-wide" : "is-sheet"}`}>
      {!wide && <div ref={scrim} className="ht-scrim" onClick={close} aria-hidden />}
      <div ref={box} className="ht-panel" role="dialog" aria-modal={!wide} aria-label={label}>
        {!wide && <span className="ht-grab" aria-hidden />}
        <button type="button" className="ht-close" aria-label={t.htab.close} onClick={close}><X /></button>
        <div className="ht-pin" key={key}>{children}</div>
      </div>
    </div>
  );
  return wide ? body : createPortal(body, document.body);
}

// ---------------------------------------------------------------- a number's page
export function TrendPanel({ numKey, onAdded, onAddReading }: { numKey: string; onAdded?: () => void; onAddReading?: (measure: string) => void }) {
  const { h, name, day, month, ask } = useWords();
  const [p, setP] = useState<NumberPage | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [visit, setVisit] = useState<"idle" | "busy" | "done">("idle");
  const [remind, setRemind] = useState<string | null>(null);
  const load = useCallback(() => loadNumber(numKey).then((x) => { setP(x); setVisit(x.in_visit ? "done" : "idle"); }).catch((e) => setErr(e.message)), [numKey]);
  useEffect(() => { setP(null); setErr(null); void load(); }, [load]);
  if (err) return <p className="ht-muted">{err}</p>;
  if (!p) return <div aria-busy="true" className="ht-pskel"><div className="skeleton h-10 w-1/2" /><div className="skeleton mt-6 h-64" /></div>;
  const tone = p.status === "high" || p.status === "low" ? "warn" : p.status === "up" || p.status === "down" ? "info" : "ok";
  const chg = p.change;
  const toggleVisit = async () => {
    setVisit("busy");
    try {
      if (visit === "done") { await removeFromVisit(p.key); setVisit("idle"); }
      else { await addToVisit(p.key); setVisit("done"); onAdded?.(); }
    } catch (e: any) { setVisit("idle"); setErr(e.message); }
  };
  return (
    <div className="ht-trend">
      <p className="ht-kicker">{h.myNumbers}</p>
      <h2 className="ht-ptitle">{name(p.key, p.label)}</h2>
      {onAddReading && MEASURE_TYPES[p.key] && <button type="button" className="ht-link" onClick={() => onAddReading(p.key)}><Plus aria-hidden />{h.addReading}</button>}
      {p.has ? (
        <>
          <div className="ht-bignum">
            <span className="ht-bignum-v">{p.value}</span><span className="ht-bignum-u">{p.unit}</span>
            {p.status && <span className="ht-chip" data-tone={tone}>{(h as any)[`st_${p.status}`]}</span>}
            {chg && (
              <span className="ht-change" data-tone={chg.direction === "same" ? "muted" : tone === "ok" ? "muted" : "warn"}>
                {chg.direction === "down" ? <TrendingDown aria-hidden /> : <TrendingUp aria-hidden />}
                {fill(chg.direction === "up" ? h.upSince : chg.direction === "down" ? h.downSince : h.sameSince, { pct: chg.pct, since: month(chg.since_at) })}
              </span>
            )}
          </div>
          <Chart p={p} />
          <p className="ht-legend">
            {p.range2 ? <>
              <span><span className="ht-lg" aria-hidden />{h.bpUpper}</span>
              <span><span className="ht-lg is-two" aria-hidden />{h.bpLower}</span>
            </> : <>
              <span><span className="ht-lg is-fill" aria-hidden />{h.labReport}</span>
              <span><span className="ht-lg" aria-hidden />{h.homeCheck}</span>
            </>}
          </p>
          <hr className="ht-hr" />
          <p className="ht-kicker">{h.askSushrut}</p>
          <div className="ht-chips">
            {p.ask.map((q) => <Link key={q} className="ht-qchip" href={`/ask?q=${encodeURIComponent(`${ask(q, p)} (${name(p.key, p.label)}: ${p.points.map((x) => fmt(x)).join(" → ")} ${p.unit})`)}`}>{ask(q, p)}</Link>)}
          </div>
          <div className="ht-actions">
            <button type="button" className={`ht-btn ${visit === "done" ? "ht-btn-ok" : "ht-btn-fill"}`} onClick={toggleVisit} disabled={visit === "busy"} aria-pressed={visit === "done"}>
              {visit === "done" ? <Check aria-hidden /> : <Plus aria-hidden />}{visit === "done" ? h.addedVisit : h.addVisit}
            </button>
            <button type="button" className="ht-btn ht-btn-out" disabled={!!remind}
              onClick={() => remindToCheck(p.key).then((r) => setRemind(day(r.due_day))).catch((e) => setErr(e.message))}>
              {remind ? <><Check aria-hidden />{fill(h.reminded, { d: remind })}</> : h.remind}
            </button>
          </div>
          <ReadingList p={p} onChanged={() => { setErr(null); void load(); }} />
        </>
      ) : <p className="ht-muted">{h.noReadings}</p>}
    </div>
  );
}

function Chart({ p }: { p: NumberPage }) {
  const { h, name, day, month, range } = useWords();
  const { min, max, step } = p.scale;
  const pts = p.points;
  const t0 = +new Date(pts[0].at), t1 = +new Date(pts[pts.length - 1].at);
  const X = (at: string) => (pts.length < 2 || t1 === t0 ? 50 : 3 + (94 * (+new Date(at) - t0)) / (t1 - t0));
  const Y = (v: number) => 100 - (100 * (v - min)) / (max - min);
  const grid: number[] = [];
  for (let g = min; g <= max + 1e-9; g += step) grid.push(+g.toFixed(4));
  const lo = p.range.lo ?? min, hi = p.range.hi;
  const hiOut = (v: number) => (hi != null && v > hi) || (p.range.lo != null && v < p.range.lo);
  const plot = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ w: 0, h: 0 });
  useLayoutEffect(() => {
    const el = plot.current;
    if (!el) return;
    const ro = new ResizeObserver(() => setSize({ w: el.clientWidth, h: el.clientHeight }));
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  const two = pts.filter((q) => q.value2 != null);
  const path2 = two.map((q, i) => `${i ? "L" : "M"}${(X(q.at) * size.w) / 100},${(Y(q.value2!) * size.h) / 100}`).join(" ");
  const path = pts.map((q, i) => `${i ? "L" : "M"}${(X(q.at) * size.w) / 100},${(Y(q.value) * size.h) / 100}`).join(" ");
  // a label under every reading, unless it would run into the one before
  let lastX = -100;
  const xl = pts.map((q, i) => {
    const x = X(q.at);
    const keep = i === pts.length - 1 || (x - lastX >= 11 && (pts.length - 1 === i || X(pts[pts.length - 1].at) - x >= 11));
    if (keep) lastX = x;
    return keep;
  });
  const gid = `g-${p.key}`;
  return (
    <div className="ht-chart">
      <div className="ht-chart-y" aria-hidden>{grid.map((g) => <span key={g} style={{ top: `${Y(g)}%` }}>{g}</span>)}</div>
      <div className="ht-plot" ref={plot}>
        {hi != null && (
          <div className="ht-band" style={{ top: `${Y(Math.min(hi, max))}%`, height: `${Y(Math.max(lo, min)) - Y(Math.min(hi, max))}%` }}>
            {p.range.text && <span>{range(p.range)}</span>}
          </div>
        )}
        {p.range2 && (
          <div className="ht-band is-two" style={{ top: `${Y(p.range2.hi)}%`, height: `${Y(p.range2.lo) - Y(p.range2.hi)}%` }}><span>{range(p.range2)}</span></div>
        )}
        {grid.map((g) => <span key={g} className="ht-gl" style={{ top: `${Y(g)}%` }} aria-hidden />)}
        {size.w > 0 && (
          <svg viewBox={`0 0 ${size.w} ${size.h}`} className="ht-line" aria-hidden>
            <defs>
              <linearGradient id={gid} x1="0" y1="1" x2="0" y2="0" gradientUnits="objectBoundingBox">
                <stop offset="0" stopColor="var(--brand)" /><stop offset="1" stopColor={hiOut(pts[pts.length - 1].value) ? "var(--warn)" : "var(--brand)"} />
              </linearGradient>
            </defs>
            {two.length > 1 && <path d={path2} pathLength={1} stroke="var(--accent)" fill="none" />}
            <path d={path} pathLength={1} stroke={`url(#${gid})`} fill="none" />
          </svg>
        )}
        <div className="ht-pts" aria-hidden>{two.map((q, i) => <span key={q.time + i} className={`ht-pt is-two ${p.range2 && (q.value2! > p.range2.hi || q.value2! < p.range2.lo) && q === pts[pts.length - 1] ? "is-out" : ""}`} style={{ left: `${X(q.at)}%`, top: `${Y(q.value2!)}%` }} />)}</div>
        <ol className="ht-pts" aria-label={`${name(p.key, p.label)}, ${pts.length}`}>
          {pts.map((q, i) => (
            <li key={q.at + i} className={`ht-pt ${q.report ? "is-report" : ""} ${hiOut(q.value) && i === pts.length - 1 ? "is-out" : ""}`}
              style={{ left: `${X(q.at)}%`, top: `${Y(q.value)}%`, animationDelay: `${0.3 + 1.2 * (pts.length > 1 ? i / (pts.length - 1) : 1)}s` }}>
              {q.report && <span className="ht-bub">{fmt(q)}</span>}
              <span className="sr-only">{day(q.at)}: {fmt(q)} {p.unit}, {q.report ? (q.title ?? h.labReport) : h.homeCheck}</span>
            </li>
          ))}
        </ol>
      </div>
      <div className="ht-chart-x" aria-hidden>
        {pts.map((q, i) => xl[i] && <span key={q.at + i} className={i === pts.length - 1 ? "is-last" : ""} style={{ left: `${X(q.at)}%` }}>{i === pts.length - 1 ? day(q.at) : month(q.at).slice(0, 3)}</span>)}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------- a lab report's readout
export function ReadoutPanel({ id, onSaved }: { id: string; onSaved: () => void }) {
  const w = useWords();
  const { t } = useI18n();
  const h = t.htab;
  const [r, setR] = useState<Readout | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => { setR(null); loadReadout(id).then(setR).catch((e) => setErr(e.message)); }, [id]);
  if (err) return <p className="ht-muted">{err}</p>;
  if (!r) return <div aria-busy="true" className="ht-pskel"><div className="skeleton h-10 w-1/2" /><div className="skeleton mt-6 h-64" /></div>;
  let n = 0;
  if (!r.count) {
    const again = async () => {
      setBusy(true); setErr(null);
      try { await api("/reports/parse", { method: "POST", body: JSON.stringify({ document_id: r.id }) }); setR(await loadReadout(r.id)); onSaved(); }
      catch (e: any) { setErr(e.message); } finally { setBusy(false); }
    };
    return (
      <div className="ht-readout">
        <p className="ht-kicker">{h.labKicker}</p>
        <h2 className="ht-ptitle">{r.place ?? h.labReport}</h2>
        <p className="ht-psub">{w.day(r.day, true)}</p>
        <p className="ht-muted">{h.notRead}</p>
        <div className="ht-actions"><button type="button" className="ht-btn ht-btn-fill" disabled={busy} onClick={again}>{busy ? h.reading : h.readAgain}</button></div>
      </div>
    );
  }
  const save = async () => {
    setBusy(true);
    try { await saveReport(r); setR({ ...r, saved: true }); onSaved(); } catch (e: any) { setErr(e.message); } finally { setBusy(false); }
  };
  return (
    <div className="ht-readout">
      <p className="ht-kicker">{h.labKicker}</p>
      <h2 className="ht-ptitle">{r.place ?? h.labReport}</h2>
      <p className="ht-psub">{w.day(r.day, true)}  ·  {fill(h.results, { n: r.count })}, {r.from_photo ? h.readFromPhoto : h.readFromFile}</p>
      <div className="ht-chips">
        {r.outside > 0 && <span className="ht-chip" data-tone="warn">{fill(h.outsideN, { n: r.outside })}</span>}
        {r.in_range > 0 && <span className="ht-chip" data-tone="ok"><Check aria-hidden />{fill(h.inRangeN, { n: r.in_range })}</span>}
      </div>
      {r.groups.map((g) => (
        <section key={g.key} className="ht-group" aria-label={w.group(g.key, g.name)}>
          <p className="ht-grouphead"><span className="ht-kicker">{w.group(g.key, g.name)}</span><span>{fill(h.groupOutside, { a: g.outside, b: g.count })}</span></p>
          <ul>
            {g.rows.map((x) => {
              const i = n++;
              return (
                <li key={x.name + i} className={`ht-res ${x.out ? "is-out" : ""}`} style={{ animationDelay: `${0.06 * i}s` }}>
                  <span className="ht-res-name">{x.name}{x.range && <span className="ht-res-range">{w.rowRange(x)}</span>}</span>
                  <span className="ht-res-val">{x.value_text}<span className="ht-res-unit">{x.unit}</span></span>
                  {x.bar ? (
                    <span className="ht-res-bar" aria-hidden>
                      <span className="ht-res-ok" style={{ left: `${x.bar.lo * 100}%`, width: `${(x.bar.hi - x.bar.lo) * 100}%` }} />
                      <span className="ht-res-dot" style={{ ["--from" as any]: `${((x.bar.lo + x.bar.hi) / 2) * 100}%`, left: `${x.bar.value * 100}%`, animationDelay: `${0.15 + 0.06 * i}s` }} />
                    </span>
                  ) : <span />}
                  <span className="ht-res-tag">{w.rowTag(x)}</span>
                </li>
              );
            })}
          </ul>
        </section>
      ))}
      {r.all_in_range.length > 0 && (
        <section className="ht-group" aria-label={h.allInRange}>
          <p className="ht-grouphead"><span className="ht-kicker">{h.allInRange}</span></p>
          <div className="ht-chips">{r.all_in_range.map((g) => <span key={g.key} className="ht-qchip is-static"><Check aria-hidden />{w.group(g.key, g.name)}  ·  {g.count}</span>)}</div>
        </section>
      )}
      <div className="ht-actions">
        <button type="button" className={`ht-btn ${r.saved ? "ht-btn-ok" : "ht-btn-fill"}`} disabled={r.saved || busy} onClick={save}>
          {r.saved && <Check aria-hidden />}{r.saved ? h.savedRecords : h.saveRecords}
        </button>
        <Link href={askHref(`doc:${r.id}`, r.place ?? h.labReport)} className="ht-btn ht-btn-out"><MessageSquareText aria-hidden />{h.askReport}</Link>
        {!r.saved && <Link href={`/health?tab=labs&doc=${r.id}`} className="ht-link ht-check-each">{h.seeValues}</Link>}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------- the doctor visit sheet
export function VisitPanel() {
  const names = useWords();
  const { t, lang } = useI18n();
  const h = t.htab;
  const [s, setS] = useState<any>(null);
  const [err, setErr] = useState<string | null>(null);
  const [qr, setQr] = useState(false);
  const [pdfBusy, setPdfBusy] = useState(false);
  useEffect(() => { loadVisit().then(setS).catch((e) => setErr(e.message)); }, []);
  const text = useMemo(() => (s ? visitText(s, { meds: h.medsNow, numbers: h.latestNumbers, worse: h.gettingWorse, allergies: h.allergiesConditions, questions: h.questions }) : ""), [s, h]);
  if (err) return <p className="ht-muted">{err}</p>;
  if (!s) return <div aria-busy="true" className="ht-pskel"><div className="skeleton h-10 w-1/2" /><div className="skeleton mt-6 h-64" /></div>;
  const short = (d: string) => new Date(d).toLocaleDateString(lang === "hi" ? "hi-IN" : "en-IN", { day: "numeric", month: "short" });
  const froms = [...new Set(s.medicines.map((m: any) => m.from?.doctor ? `${m.from.doctor}|${m.from.date}` : null).filter(Boolean))] as string[];
  const nums = sheetNumbers(s.readings ?? []);
  const qs: string[] = [...new Set<string>([...(s.my_questions ?? []), ...(s.questions_to_ask ?? [])])].slice(0, 4);
  const sharePdf = async () => {
    setPdfBusy(true);
    try {
      const b = await visitPdf();
      const f = new File([b], "doctor-visit-sheet.pdf", { type: "application/pdf" });
      if ((navigator as any).canShare?.({ files: [f] })) await navigator.share({ files: [f], title: h.visitTitle }).catch(() => {});
      else { const u = URL.createObjectURL(b); const a = document.createElement("a"); a.href = u; a.download = f.name; a.click(); setTimeout(() => URL.revokeObjectURL(u), 4000); }
    } catch (e: any) { setErr(e.message); } finally { setPdfBusy(false); }
  };
  return (
    <div className="ht-visit">
      <p className="ht-kicker">{h.shareKicker}</p>
      <h2 className="ht-ptitle">{h.visitTitle}</h2>
      <p className="ht-psub">{h.visitSub}  ·  {h.updatedNow}</p>
      <hr className="ht-hr" />
      <div className="ht-vgrid">
        <div className="ht-vcol">
          <section aria-label={h.medsNow}>
            <p className="ht-kicker">{h.medsNow}</p>
            {s.medicines.length ? (
              <ul className="ht-vmeds">{s.medicines.map((m: any, i: number) => <li key={m.name + i}><b>{m.name}</b>{m.how && <span>{m.how}</span>}</li>)}</ul>
            ) : <p className="ht-muted">{h.nothingYet}</p>}
            {froms.map((f) => { const [dr, d] = f.split("|"); return <p key={f} className="ht-vfrom">{fill(h.fromDr, { dr, d: short(d) })}</p>; })}
          </section>
          {nums.length > 0 && (
            <section aria-label={h.latestNumbers}>
              <p className="ht-kicker">{h.latestNumbers}</p>
              <ul className="ht-vnums">
                {nums.map((r: any) => (
                  <li key={r.measure} data-tone={r.latest.status === "H" || r.latest.status === "L" ? "warn" : undefined}>
                    <span>{names.name(r.measure, r.label)}</span><b>{fmt(r.latest)}<small>{r.unit}</small></b>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
        <div className="ht-vcol">
          {s.worsening?.length > 0 && (
            <section className="ht-worse" aria-label={h.gettingWorse}>
              <p className="ht-kicker is-warn"><TrendingUp aria-hidden />{h.gettingWorse}</p>
              {s.worsening.map((w: any, i: number) => (
                <div key={w.measure}>
                  <b>{names.name(w.measure, w.label)}</b>
                  <span className="ht-wchain">{w.points.map((x: any) => fmt(x)).join("  →  ")} {w.unit}</span>
                  {i === 0 && <small>{h.overLast3}</small>}
                </div>
              ))}
            </section>
          )}
          {(s.allergies.length > 0 || s.conditions.length > 0) && (
            <section aria-label={h.allergiesConditions}>
              <p className="ht-kicker">{h.allergiesConditions}</p>
              <div className="ht-chips">
                {s.allergies.map((a: string) => <span key={a} className="ht-chip" data-tone="danger">{fill(h.allergy, { a })}</span>)}
                {s.conditions.map((c: string) => <span key={c} className="ht-qchip is-static">{c}</span>)}
              </div>
            </section>
          )}
          {qs.length > 0 && (
            <section aria-label={h.questions}>
              <p className="ht-kicker">{h.questions}</p>
              <ul className="ht-vqs">{qs.map((q) => <li key={q}>{q}</li>)}</ul>
            </section>
          )}
        </div>
      </div>
      {qr && <QrBox text={text} onClose={() => setQr(false)} />}
      <div className="ht-actions">
        <button type="button" className="ht-btn ht-btn-fill" onClick={sharePdf} disabled={pdfBusy}><Download aria-hidden />{h.sharePdf}</button>
        <button type="button" className="ht-btn ht-btn-out" aria-pressed={qr} onClick={() => setQr((x) => !x)}><QrCode aria-hidden />{h.showQr}</button>
        <button type="button" className="ht-btn ht-btn-out" onClick={() => window.print()}><Printer aria-hidden />{h.print}</button>
      </div>
      <p className="ht-vmore">
        <button type="button" className="ht-link" onClick={() => previewPdf("/records/history-export", "sushrutai-medical-report.pdf")}>{h.fullReport}</button>
        <span aria-hidden> · </span>
        <button type="button" className="ht-link" onClick={() => downloadFile("/me/export/fhir", "sushrutai-health-record.json").catch(() => {})}>{h.fhir}</button>
        <span aria-hidden> · </span>
        <Link href="/me/visit" className="ht-link">{h.openSheet}</Link>
      </p>
    </div>
  );
}

function QrBox({ text, onClose }: { text: string; onClose: () => void }) {
  const { t } = useI18n();
  const m = useMemo(() => qrMatrix(text), [text]);
  const n = m.length;
  return (
    <div className="ht-qr" role="group" aria-label={t.htab.showQr}>
      <svg viewBox={`-2 -2 ${n + 4} ${n + 4}`} role="img" aria-label={t.htab.showQr} shapeRendering="crispEdges">
        <rect x={-2} y={-2} width={n + 4} height={n + 4} fill="#fff" />
        {m.flatMap((row, y) => row.map((on, x) => (on ? <rect key={`${x}-${y}`} x={x} y={y} width={1} height={1} fill="#000" /> : null)))}
      </svg>
      <p>{t.htab.qrHelp}</p>
      <button type="button" className="ht-link" onClick={onClose}>{t.htab.close}</button>
    </div>
  );
}
