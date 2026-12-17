"use client";

/* Cards the chat draws under an answer that came from the person's own record (structured.record from the API:
 * app/llm/record_lookup.py). A reading can be stepped older/newer on the card itself; the page keeps the reading
 * on screen as the chat's "focus", so a typed "and before that?" steps from what the person is looking at. */

import { ArrowDown, ArrowUp, ChevronLeft, ChevronRight, FileText, FlaskConical, Home, Minus, Pill, Plus, Stethoscope } from "lucide-react";
import Link from "next/link";
import { useEffect, useMemo, useState } from "react";
import { bcp47, fill, useI18n } from "@/lib/i18n";

export type RecPoint = { at: string; value: number; value2?: number; source: string; status: "H" | "L" | "N"; doc_id?: string; title?: string };
export type RecFocus = { kind: string; measure?: string; at?: string; op?: string; id?: string };
export type RecCard = {
  kind: "reading" | "compare" | "series" | "rx" | "ask" | "none" | "med";
  measure: string; label: string; unit?: string; range?: [number | null, number | null] | null; range2?: [number | null, number | null];
  points?: RecPoint[]; index?: number; compare_index?: number; edge?: "oldest" | "newest" | "no_month" | "no_year";
  options?: { measure: string; label: string; count: number; last: string }[];
  rx?: { id: string; date: string; doctor?: string; clinic?: string; diagnosis?: string; doc_id?: string;
         meds: { name: string; how: string; days?: number }[] };
  med?: { name: string; dose?: string; start?: string | null; status?: string };
  total?: number; focus?: RecFocus;
};

/** The card in an answer, when it has one. */
export const recordOf = (answer: any): RecCard | null => {
  const r = answer?.structured?.record;
  return r && typeof r === "object" && typeof r.kind === "string" ? (r as RecCard) : null;
};

type T = ReturnType<typeof useI18n>["t"];
const tt = (t: T, k: string, fb: string) => ((t as any)[k] as string | undefined) ?? fb;
/** The measure's name in the app language (the API sends English). */
export const measureName = (t: T, c: Pick<RecCard, "measure" | "label">) => tt(t, `recM_${c.measure}`, c.label);

function useDay() {
  const { lang } = useI18n();
  return useMemo(() => {
    const f = new Intl.DateTimeFormat(bcp47(lang), { day: "numeric", month: "short", year: "numeric" });
    return (iso: string) => { const d = new Date(`${iso.slice(0, 10)}T12:00:00`); return isNaN(+d) ? iso : f.format(d); };
  }, [lang]);
}
const SUGAR_KEYS = ["glucose_f", "glucose_pp", "glucose_r", "hba1c"];
const num = (v: number) => (Math.round(v * 10) / 10).toString();
const val = (p: RecPoint) => (p.value2 != null ? `${num(p.value)}/${num(p.value2)}` : num(p.value));
function useMonth() {
  const { lang } = useI18n();
  return useMemo(() => {
    const f = new Intl.DateTimeFormat(bcp47(lang), { month: "short", year: "2-digit" });
    return (iso: string) => { const d = new Date(`${iso.slice(0, 10)}T12:00:00`); return isNaN(+d) ? iso.slice(0, 7) : f.format(d); };
  }, [lang]);
}

const srcLabel = (t: T, source: string) => source === "lab" ? tt(t, "recLab", "Lab report")
  : source === "clinic" ? tt(t, "recClinic", "Clinic reading")
  : source === "estimate" ? tt(t, "recEstimate", "Your estimate") : tt(t, "recHome", "Home reading");

function SourceChip({ p }: { p: RecPoint }) {
  const { t } = useI18n();
  const Icon = p.source === "lab" ? FlaskConical : p.source === "clinic" ? Stethoscope : Home;
  const label = srcLabel(t, p.source);
  return <span className="rc-src"><Icon aria-hidden className="h-3.5 w-3.5" />{label}</span>;
}

function Status({ s }: { s: RecPoint["status"] }) {
  const { t } = useI18n();
  const label = s === "H" ? tt(t, "recHigh", "Above normal") : s === "L" ? tt(t, "recLow", "Below normal") : tt(t, "recNormal", "Normal");
  return <span className="rc-status" data-s={s}>{label}</span>;
}

function rangeText(c: RecCard): string | null {
  const one = (r?: [number | null, number | null] | null) => {
    if (!r) return null;
    const [lo, hi] = r;
    return lo != null && hi != null ? `${num(lo)}–${num(hi)}` : hi != null ? `< ${num(hi)}` : lo != null ? `> ${num(lo)}` : null;
  };
  const a = one(c.range);
  if (!a) return null;
  const b = one(c.range2);
  return b ? `${a}/${b}` : a;
}

/** Readings over time, oldest at the left; the normal band shaded; tap a dot to show that reading. */
function Spark({ c, sel, cmp, onPick, tall = false, wide = false }: { c: RecCard; sel: number; cmp?: number; onPick?: (i: number) => void; tall?: boolean; wide?: boolean }) {
  const day = useDay();
  const pts = c.points ?? [];
  const W = 320, H = tall ? 132 : 72, P = 10;
  const vals = pts.map((p) => p.value);
  const [lo, hi] = c.range ?? [null, null];
  const min = Math.min(...vals, lo ?? Infinity), max = Math.max(...vals, hi ?? -Infinity);
  const span = max - min || 1;
  const x = (i: number) => (pts.length === 1 ? W / 2 : P + ((pts.length - 1 - i) / (pts.length - 1)) * (W - 2 * P));
  const y = (v: number) => H - P - ((v - min) / span) * (H - 2 * P);
  if (!pts.length) return null;
  const line = pts.map((p, i) => `${i === pts.length - 1 ? "M" : "L"}${x(i).toFixed(1)},${y(p.value).toFixed(1)}`).reverse().join(" ");
  const bandTop = hi != null ? y(hi) : P, bandBot = lo != null ? y(lo) : H - P;
  return (
    <svg viewBox={`0 0 ${W} ${H}`} className={`rc-spark ${tall ? "is-tall" : wide ? "is-wide" : ""}`} role="img"
      aria-label={pts.map((p) => `${day(p.at)}: ${val(p)}`).reverse().join(", ")}>
      {(lo != null || hi != null) && <rect x={0} y={Math.min(bandTop, bandBot)} width={W} height={Math.abs(bandBot - bandTop)} className="rc-band" />}
      <path d={line} className="rc-line" />
      {pts.map((p, i) => (
        <g key={i}>
          <circle cx={x(i)} cy={y(p.value)} r={i === sel ? 6 : i === cmp ? 5 : 3.2} data-s={p.status}
            className={`rc-dot ${i === sel ? "is-sel" : i === cmp ? "is-cmp" : ""}`} />
          {onPick && (
            <circle cx={x(i)} cy={y(p.value)} r={14} className="rc-hit" onClick={() => onPick(i)}>
              <title>{`${day(p.at)}: ${val(p)}`}</title>
            </circle>
          )}
        </g>
      ))}
    </svg>
  );
}

function ReadingCard({ c, onFocus }: { c: RecCard; onFocus?: (f: RecFocus) => void }) {
  const { t } = useI18n();
  const day = useDay();
  const monthOf = useMonth();
  const pts = c.points ?? [];
  const [i, setI] = useState(c.index ?? 0);
  useEffect(() => setI(c.index ?? 0), [c.index, c.focus?.at]);
  const go = (n: number) => {
    const k = Math.max(0, Math.min(pts.length - 1, n));
    setI(k);
    onFocus?.({ kind: "reading", measure: c.measure, at: pts[k].at, op: "latest" });
  };
  const p = pts[i];
  if (!p) return null;
  const prev = pts[i + 1];
  const d = prev ? p.value - prev.value : 0;
  const rng = rangeText(c);
  const change = !prev ? "" : d === 0 ? fill(tt(t, "recSame", "Same as on {date}"), { date: day(prev.at) })
    : fill(tt(t, "recVsPrev", "{d} since {date} ({v})"), { d: `${d > 0 ? "+" : "−"}${num(Math.abs(d))}`, date: day(prev.at), v: val(prev) });
  return (
    <article className="rc-card is-reading" aria-label={measureName(t, c)}>
      <header className="rc-row">
        <h3 className="rc-title">{measureName(t, c)}</h3>
        {pts.length > 1 && <span className="rc-count">{fill(tt(t, "recOf", "{i} of {n}"), { i: i + 1, n: pts.length })}</span>}
      </header>
      {c.edge && <p className="rc-edge">{c.edge === "oldest" ? tt(t, "recOldest", "This is your oldest reading. There is nothing before it.")
        : c.edge === "newest" ? tt(t, "recNewest", "This is your newest reading.") : tt(t, "recNoMonth", "Nothing from then. Here is the closest reading.")}</p>}
      <div className="rc-main">
        <p className="rc-value is-hero"><strong>{val(p)}</strong> <span>{c.unit}</span></p>
        <Status s={p.status} />
      </div>
      <p className="rc-meta"><span>{day(p.at)}</span><SourceChip p={p} /></p>
      {(rng || prev) && (
        <p className="rc-meta">
          {rng && <span className="rc-range">{fill(tt(t, "recNormalRange", "Normal {range}"), { range: rng })}</span>}
          {rng && prev && <span aria-hidden>·</span>}
          {prev && (
            <span className="rc-delta" data-dir={d > 0 ? "up" : d < 0 ? "down" : "same"}>
              {d > 0 ? <ArrowUp aria-hidden className="h-4 w-4" /> : d < 0 ? <ArrowDown aria-hidden className="h-4 w-4" /> : <Minus aria-hidden className="h-4 w-4" />}
              {change}
            </span>
          )}
        </p>
      )}
      {pts.length > 1 && (
        <div className="rc-chart">
          <Spark c={c} sel={i} onPick={go} wide />
          <p className="rc-axis" aria-hidden><span>{monthOf(pts[pts.length - 1].at)}</span><span>{monthOf(pts[0].at)}</span></p>
        </div>
      )}
      <div className="rc-foot">
        {pts.length > 1 && (
          <div className="rc-step" role="group" aria-label={measureName(t, c)}>
            <button type="button" onClick={() => go(i + 1)} disabled={i >= pts.length - 1}>
              <ChevronLeft aria-hidden className="h-4 w-4 rtl:-scale-x-100" />{tt(t, "recOlder", "Older")}</button>
            <button type="button" onClick={() => go(i - 1)} disabled={i <= 0}>
              {tt(t, "recNewer", "Newer")}<ChevronRight aria-hidden className="h-4 w-4 rtl:-scale-x-100" /></button>
          </div>
        )}
        {p.doc_id && <Link href="/health?tab=labs" className="rc-link"><FileText aria-hidden className="h-4 w-4" />{tt(t, "recOpenReport", "Open report")}</Link>}
      </div>
    </article>
  );
}

function CompareCard({ c }: { c: RecCard }) {
  const { t } = useI18n();
  const day = useDay();
  const pts = c.points ?? [];
  const a = pts[c.index ?? 0], b = pts[c.compare_index ?? 1];
  if (!a || !b) return null;
  const d = a.value - b.value;
  return (
    <article className="rc-card" aria-label={measureName(t, c)}>
      <header className="rc-head">
        <span className="rc-kicker">{tt(t, "recFromRecords", "From your records")}</span>
        <h3 className="rc-title">{measureName(t, c)}</h3>
      </header>
      <div className="rc-pair">
        {[b, a].map((p, k) => (
          <div key={k} className="rc-side">
            <p className="rc-side-date">{day(p.at)}</p>
            <p className="rc-value"><strong>{val(p)}</strong> <span>{c.unit}</span></p>
            <Status s={p.status} />
          </div>
        ))}
      </div>
      <p className="rc-delta is-big" data-dir={d > 0 ? "up" : d < 0 ? "down" : "same"}>
        {d > 0 ? <ArrowUp aria-hidden className="h-4 w-4" /> : d < 0 ? <ArrowDown aria-hidden className="h-4 w-4" /> : <Minus aria-hidden className="h-4 w-4" />}
        {d === 0 ? tt(t, "recNoChange", "No change") : fill(tt(t, "recChange", "{d} {unit}"), { d: `${d > 0 ? "+" : "−"}${num(Math.abs(d))}`, unit: c.unit ?? "" })}
      </p>
      {pts.length > 2 && <Spark c={c} sel={c.index ?? 0} cmp={c.compare_index} />}
    </article>
  );
}

function SeriesCard({ c, onFocus }: { c: RecCard; onFocus?: (f: RecFocus) => void }) {
  const { t } = useI18n();
  const day = useDay();
  const pts = c.points ?? [];
  const [i, setI] = useState(0);
  if (!pts.length) return null;
  const vals = pts.map((p) => p.value);
  const hiI = vals.indexOf(Math.max(...vals)), loI = vals.indexOf(Math.min(...vals));
  const pick = (k: number) => { setI(k); onFocus?.({ kind: "reading", measure: c.measure, at: pts[k].at, op: "all" }); };
  return (
    <article className="rc-card" aria-label={measureName(t, c)}>
      <header className="rc-head">
        <span className="rc-kicker">{fill(tt(t, "recNReadings", "{n} readings"), { n: pts.length })}</span>
        <h3 className="rc-title">{measureName(t, c)}</h3>
      </header>
      <Spark c={c} sel={i} onPick={pick} tall />
      <dl className="rc-stats">
        <div><dt>{tt(t, "recLatest", "Latest")}</dt><dd>{val(pts[0])} <span>{day(pts[0].at)}</span></dd></div>
        <div><dt>{tt(t, "recHighest", "Highest")}</dt><dd>{val(pts[hiI])} <span>{day(pts[hiI].at)}</span></dd></div>
        <div><dt>{tt(t, "recLowest", "Lowest")}</dt><dd>{val(pts[loI])} <span>{day(pts[loI].at)}</span></dd></div>
      </dl>
      <p className="rc-meta"><span>{day(pts[i].at)}: <strong>{val(pts[i])} {c.unit}</strong></span><SourceChip p={pts[i]} /><Status s={pts[i].status} /></p>
    </article>
  );
}

function RxCard({ c }: { c: RecCard }) {
  const { t } = useI18n();
  const day = useDay();
  const rx = c.rx;
  if (!rx) return null;
  const date = /^\d{4}-\d{2}-\d{2}/.test(rx.date) ? day(rx.date) : rx.date;
  return (
    <article className="rc-card" aria-label={tt(t, "recRxTitle", "Prescription")}>
      <header className="rc-head">
        <span className="rc-kicker">{c.total && c.total > 1 ? fill(tt(t, "recRxOf", "Prescription {i} of {n}"), { i: (c.index ?? 0) + 1, n: c.total })
          : tt(t, "recRxTitle", "Prescription")}</span>
        <h3 className="rc-title">{date}</h3>
      </header>
      {c.edge && <p className="rc-edge">{c.edge === "oldest" ? tt(t, "recRxOldest", "This is your oldest prescription.")
        : c.edge === "newest" ? tt(t, "recRxNewest", "This is your newest prescription.") : tt(t, "recRxNoMonth", "No prescription from then.")}</p>}
      {(rx.doctor || rx.clinic) && <p className="rc-meta"><Stethoscope aria-hidden className="h-4 w-4" />{[rx.doctor, rx.clinic].filter(Boolean).join(" · ")}</p>}
      {rx.diagnosis && <p className="rc-dx"><span>{tt(t, "recFor", "For")}</span> {rx.diagnosis}</p>}
      <ul className="rc-meds">
        {rx.meds.map((m, k) => (
          <li key={k}>
            <Pill aria-hidden className="h-4 w-4 shrink-0 text-brand" />
            <span className="rc-med-name">{m.name}</span>
            <span className="rc-med-how">{[m.how, m.days ? fill(tt(t, "recDays", "{n} days"), { n: m.days }) : ""].filter(Boolean).join(" · ")}</span>
          </li>
        ))}
      </ul>
      <div className="rc-foot">
        <Link href={`/medicines/rx?id=${encodeURIComponent(rx.id)}`} className="rc-link"><FileText aria-hidden className="h-4 w-4" />{tt(t, "recOpenRx", "Open prescription")}</Link>
      </div>
    </article>
  );
}

function AskWhich({ c, onAsk }: { c: RecCard; onAsk: (q: string) => void }) {
  const { t } = useI18n();
  const day = useDay();
  return (
    <div className="rc-card is-ask" role="group" aria-label={tt(t, "recWhich", "Which one do you mean?")}>
      <p className="rc-kicker">{tt(t, "recWhich", "Which one do you mean?")}</p>
      <div className="rc-options">
        {(c.options ?? []).map((o) => (
          <button key={o.measure} type="button" className="rc-option"
            onClick={() => onAsk(fill(tt(t, "recSendWhat", "What was my {name}?"), { name: measureName(t, o).toLowerCase() }))}>
            <strong>{measureName(t, o)}</strong>
            <span>{fill(tt(t, "recNLast", "{n} readings · last {date}"), { n: o.count, date: day(o.last) })}</span>
          </button>
        ))}
      </div>
    </div>
  );
}

function NoneCard({ c }: { c: RecCard }) {
  const { t } = useI18n();
  const rx = c.measure === "rx";
  return (
    <div className="rc-card is-none">
      <p className="rc-title">{rx ? tt(t, "recNoRx", "No checked prescriptions yet")
        : fill(tt(t, "recNoneTitle", "No {name} readings yet"), { name: measureName(t, c).toLowerCase() })}</p>
      <p className="rc-none-body">{rx ? tt(t, "recNoRxBody", "Add a photo of a prescription and check it, and I can answer from it.")
        : tt(t, "recNoneBody", "Add a reading or upload a lab report, and I can keep track of it for you.")}</p>
      <div className="rc-foot">
        {rx ? <Link href="/medicines/rx" className="rc-link"><Plus aria-hidden className="h-4 w-4" />{tt(t, "recAddRx", "Add a prescription")}</Link> : <>
          <Link href="/health?tab=vitals&add=1" className="rc-link"><Plus aria-hidden className="h-4 w-4" />{tt(t, "recAddReading", "Add a reading")}</Link>
          <Link href="/health?tab=labs" className="rc-link"><FileText aria-hidden className="h-4 w-4" />{tt(t, "recUploadReport", "Upload a report")}</Link>
        </>}
      </div>
    </div>
  );
}

function MedCard({ c }: { c: RecCard }) {
  const { t } = useI18n();
  const day = useDay();
  const m = c.med;
  if (!m) return null;
  return (
    <div className="rc-card">
      <header className="rc-head"><span className="rc-kicker">{tt(t, "recFromMeds", "From your medicines")}</span>
        <h3 className="rc-title">{m.name}{m.dose ? ` · ${m.dose}` : ""}</h3></header>
      <p className="rc-meta">{m.start ? fill(tt(t, "recStarted", "Started on {date}"), { date: day(m.start) }) : tt(t, "recNoStart", "Start date not recorded")}</p>
    </div>
  );
}

export function RecordCard({ c, onAsk, onFocus }: { c: RecCard; onAsk: (q: string) => void; onFocus?: (f: RecFocus) => void }) {
  switch (c.kind) {
    case "reading": return <ReadingCard c={c} onFocus={onFocus} />;
    case "compare": return <CompareCard c={c} />;
    case "series": return <SeriesCard c={c} onFocus={onFocus} />;
    case "rx": return <RxCard c={c} />;
    case "ask": return <AskWhich c={c} onAsk={onAsk} />;
    case "none": return <NoneCard c={c} />;
    case "med": return <MedCard c={c} />;
    default: return null;
  }
}

/** Next questions under an answer from the record: each one is sent as the person's own message. */
export function RecordChips({ c, onAsk }: { c: RecCard; onAsk: (q: string) => void }) {
  const { t } = useI18n();
  const name = measureName(t, c).toLowerCase();
  const say = (k: string, fb: string) => fill(tt(t, k, fb), { name });
  let chips: [string, string][] = [];
  const n = c.points?.length ?? 0;
  if (c.kind === "reading" || c.kind === "compare") {
    chips = [
      ...(n > 1 && c.edge !== "oldest" ? [[tt(t, "recChipBefore", "Before that"), say("recSendBefore", "And before that?")] as [string, string]] : []),
      ...(n > 2 ? [[tt(t, "recChipAll", "Show all"), say("recSendAll", "Show all my {name} readings")] as [string, string]] : []),
      ...(n > 2 ? [[tt(t, "recChipHighest", "Highest"), say("recSendHighest", "What was my highest {name}?")] as [string, string]] : []),
      ...(n > 1 && c.kind === "reading" ? [[tt(t, "recChipCompare", "Compare with the one before"), say("recSendCompare", "Has it gone up or down since the reading before?")] as [string, string]] : []),
    ];
  } else if (c.kind === "series") {
    chips = [[tt(t, "recChipHighest", "Highest"), say("recSendHighest", "What was my highest {name}?")],
             [tt(t, "recChipLowest", "Lowest"), say("recSendLowest", "What was my lowest {name}?")],
             [tt(t, "recChipFirst", "First reading"), say("recSendFirst", "What was my first {name} reading?")]];
  } else if (c.kind === "rx") {
    chips = [
      ...((c.total ?? 1) > 1 && c.edge !== "oldest" ? [[tt(t, "recChipRxBefore", "The time before that"), tt(t, "recSendRxBefore", "And the prescription before that?")] as [string, string]] : []),
      [tt(t, "recChipRxHow", "How to take these"), tt(t, "recSendRxHow", "How should I take these medicines?")],
    ];
  }
  // the same question for the measure people most often check beside this one
  if (c.kind === "reading" || c.kind === "compare" || c.kind === "series") {
    if (SUGAR_KEYS.includes(c.measure)) chips.push([tt(t, "recChipSameBp", "Same for my BP"), tt(t, "recSendSameBp", "Same for my BP")]);
    else if (c.measure === "bp") chips.push([tt(t, "recChipSameSugar", "Same for my fasting sugar"), tt(t, "recSendSameSugar", "Same for my fasting sugar")]);
  }
  chips = chips.slice(0, 4);
  if (!chips.length) return null;
  return (
    <div className="rc-chips" role="group" aria-label={tt(t, "recNextQ", "Ask next")}>
      {chips.map(([label, q], k) => (
        <button key={label} type="button" className={`rc-chip ${k === 0 ? "is-lead" : ""}`} onClick={() => onAsk(q)}>{label}</button>
      ))}
    </div>
  );
}

/** Computers: the readings behind the newest card, newest first, with the one on screen marked; then the other
 * records this chat has shown. Tap a row to go back to its answer. */
export function RecordsPanel({ items, onJump, currentAt }: {
  items: { turn: number; c: RecCard }[]; onJump: (turn: number) => void; currentAt?: string;
}) {
  const { t } = useI18n();
  const day = useDay();
  const main = [...items].reverse().find(({ c }) => (c.points?.length ?? 0) > 0);
  const rest = items.filter((x) => x !== main).reverse();
  const at = currentAt ?? main?.c.points?.[main.c.index ?? 0]?.at;
  const rng = main ? rangeText(main.c) : null;
  return (
    <aside className="ask-recpanel" aria-label={tt(t, "recPanelTitle", "Records in this chat")}>
      <h2 className="rc-panel-title">{tt(t, "recPanelTitle", "Records in this chat")}</h2>
      {main && (
        <section className="rc-panel-sec">
          <p className="rc-panel-kicker">{measureName(t, main.c)}{main.c.unit ? ` · ${main.c.unit}` : ""}</p>
          <ol className="rc-panel-list">
            {(main.c.points ?? []).slice(0, 10).map((p) => {
              const on = p.at === at;
              return (
                <li key={p.at + val(p)}>
                  <button type="button" onClick={() => onJump(main.turn)} className={`rc-panel-row ${on ? "is-on" : ""}`} aria-current={on || undefined}>
                    <span className="rc-panel-val">{day(p.at)} · {srcLabel(t, p.source)}{on ? ` · ${tt(t, "recShowing", "showing")}` : ""}</span>
                    <strong data-s={p.status}>{val(p)}</strong>
                  </button>
                </li>
              );
            })}
          </ol>
          {rng && <p className="rc-panel-note">{fill(tt(t, "recNormalRange", "Normal {range}"), { range: rng })}</p>}
        </section>
      )}
      {rest.length > 0 && (
        <section className="rc-panel-sec">
          <p className="rc-panel-kicker">{tt(t, "recAlsoChat", "Also in this chat")}</p>
          <ol className="rc-panel-list">
            {rest.map(({ turn, c }) => {
              const p = c.points?.[c.index ?? 0];
              return (
                <li key={turn}>
                  <button type="button" onClick={() => onJump(turn)} className="rc-panel-item">
                    <span className="rc-panel-name">{c.kind === "rx" ? tt(t, "recRxTitle", "Prescription") : measureName(t, c)}</span>
                    <span className="rc-panel-val">
                      {c.kind === "rx" && c.rx ? (/^\d{4}-/.test(c.rx.date) ? day(c.rx.date) : c.rx.date)
                        : p ? <>{val(p)} {c.unit} · {day(p.at)}</> : c.kind === "ask" ? tt(t, "recWhich", "Which one do you mean?") : "—"}
                    </span>
                  </button>
                </li>
              );
            })}
          </ol>
        </section>
      )}
    </aside>
  );
}
