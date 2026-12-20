"use client";

import { Activity, ArrowRight, CalendarCheck, ChevronDown, ChevronRight, FlaskConical, HeartPulse, Plus, Syringe, TrendingDown, TrendingUp, type LucideIcon, MessageCircle, Volume2 } from "lucide-react";
import Link from "next/link";
import { useEffect, useState } from "react";
import { api } from "@/lib/api";
import { isSpeaking, readPage, stopSpeaking } from "@/lib/voice";
import { fill, useI18n } from "@/lib/i18n";
import { type VitalAlert, ALERT_MEASURE, checkIn, fmt, type Daily, type Flag, type Mood, type Tile } from "@/lib/healthtab";
import { useWords } from "./words";

/* Daily, as the Health concept video: how you feel today (three faces; once answered, the day's mood and this week's
   dots), what needs a look (a number that got worse in each of the last three reports, then the other things that
   need attention), my numbers (four tiles that open a number's page) and the season's tip. */

export function Face({ kind, size = 36 }: { kind: Mood; size?: number }) {
  const mouth = kind === "good" ? "M8.4 14.2 Q12 18 15.6 14.2" : kind === "okay" ? "M8.6 15.3 H15.4" : "M8.4 16.6 Q12 13 15.6 16.6";
  return (
    <svg viewBox="0 0 24 24" width={size} height={size} aria-hidden className="ht-face" fill="none" stroke="currentColor" strokeWidth={1.7} strokeLinecap="round">
      <circle cx="12" cy="12" r="10.2" />
      <circle cx="8.6" cy="10" r="0.9" fill="currentColor" stroke="none" />
      <circle cx="15.4" cy="10" r="0.9" fill="currentColor" stroke="none" />
      <path d={mouth} />
    </svg>
  );
}

export function CheckInCard({ d, onDone }: { d: Daily; onDone: () => void }) {
  const { t } = useI18n();
  const [failed, setFailed] = useState<string | null>(null);
  const h = t.htab;
  const [mood, setMood] = useState<Mood | null>(d.checkin.mood);
  const [at, setAt] = useState<string | null>(d.checkin.at);
  const [asking, setAsking] = useState(!d.checkin.mood);
  const [busy, setBusy] = useState(false);
  useEffect(() => { setMood(d.checkin.mood); setAt(d.checkin.at); setAsking(!d.checkin.mood); }, [d.checkin.mood, d.checkin.at]);
  const pick = async (m: Mood) => {
    setBusy(true); setMood(m); setFailed(null);
    try {
      await checkIn(m);
      setAt(new Date().toLocaleTimeString("en-US", { hour: "numeric", minute: "2-digit" }));
      setTimeout(() => setAsking(false), 380);
      onDone();
    } catch (e: any) { setMood(d.checkin.mood); setFailed(e.message); } finally { setBusy(false); }
  };
  const days = h.weekDays.split(",");
  const week = d.checkin.week.map((w) => (w.today ? { ...w, mood } : w));
  if (asking) {
    return (
      <section className="ht-card ht-check is-asking" aria-labelledby="ht-check-h">
        <h2 id="ht-check-h" className="ht-check-q">{h.howToday}</h2>
        <div className="ht-faces" role="group" aria-labelledby="ht-check-h">
          {(["good", "okay", "unwell"] as Mood[]).map((m) => (
            <button key={m} type="button" className="ht-facebtn" aria-pressed={mood === m} disabled={busy} onClick={() => pick(m)}>
              <Face kind={m} />{h[m]}
            </button>
          ))}
        </div>
        {failed && <p role="alert" className="ht-field-err">{failed}</p>}
      </section>
    );
  }
  return (
    <section className="ht-card ht-check is-done" aria-label={h.howToday}>
      <button type="button" className="ht-check-me" onClick={() => setAsking(true)}>
        <span className="ht-check-face"><Face kind={mood!} size={60} /></span>
        <span className="min-w-0">
          <span className="ht-check-title">{mood === "good" ? h.feelingGood : mood === "okay" ? h.feelingOkay : h.feelingUnwell}</span>
          <span className="ht-check-sub">{at ? fill(h.loggedAt, { t: at }) + "  ·  " : ""}{h.tapToChange}</span>
        </span>
      </button>
      {mood === "unwell" && (
        <Link href={`/ask?q=${encodeURIComponent(h.unwellAsk)}`} className="ht-btn ht-btn-fill ht-tell"><MessageCircle aria-hidden />{h.tellMe}</Link>
      )}
      <div className="ht-week" role="group" aria-label={h.thisWeek}>
        <p className="ht-kicker is-muted">{h.thisWeek}</p>
        <ol>
          {week.map((w, i) => (
            <li key={w.day} className={w.today ? "is-today" : ""}>
              <span className="ht-dot" data-mood={w.mood ?? undefined} aria-hidden />
              {w.mood && <span className="sr-only">{`${days[i]}: ${h[w.mood]}`}</span>}
              <span aria-hidden>{days[i]}</span>
            </li>
          ))}
        </ol>
      </div>
    </section>
  );
}

// ---------------------------------------------------------------- Needs a look
type Look = { key: string; href: string; icon: LucideIcon; title: string; sub?: string; tone: "warn" | "danger" | "info" };

/** Other things that need a look (from the earlier Health tab): days in a row unwell, a home reading out of range,
 *  lab results outside the range, and vaccines or check-ups that are due. */
function useOtherLooks(d: Daily, open: VitalAlert[]): Look[] | null {
  const { t: tt, lang } = useI18n();
  const { name, day: short } = useWords();
  const t = tt as any;
  const [labs, setLabs] = useState<any[] | null>(null);
  const [care, setCare] = useState<any[] | null>(null);
  const [unwell, setUnwell] = useState(0);
  useEffect(() => {
    api<any[]>("/reports/labs").then(setLabs).catch(() => setLabs([]));
    api<any>("/me/care-schedule").then((r) => setCare(r.items ?? [])).catch(() => setCare([]));
    api<any>("/me/checkins?days=7").then((r) => {
      const byDay = new Map<string, string>((r.items ?? []).map((i: any) => [String(i.day), i.mood]));
      let n = 0;
      for (let x = new Date(); ; x.setDate(x.getDate() - 1)) {
        const key = x.toLocaleDateString("en-CA");
        if (byDay.get(key) === "unwell") n++;
        else if (n > 0 || byDay.has(key) || key !== new Date().toLocaleDateString("en-CA")) break;
        if (n > 7) break;
      }
      setUnwell(n);
    }).catch(() => {});
  }, [d]);
  if (labs === null || care === null) return null;
  const flagged = new Set(d.flags.map((f) => f.label.toLowerCase()));
  const warned = new Set(open.map((a) => ALERT_MEASURE[a.type]));   // already in the red card above
  const out: Look[] = [];
  if (unwell >= 2) out.push({ key: "unwell", href: "/ask", icon: Activity, tone: "danger", title: fill(t.lookUnwell, { n: unwell }), sub: t.lookUnwellSub });
  for (const tile of d.tiles) {
    if (!tile.has || (tile.status !== "high" && tile.status !== "low") || flagged.has(tile.label.toLowerCase()) || warned.has(tile.key)) continue;
    if (tile.source === "lab") continue;   // lab results are counted below
    const danger = (d.alerts ?? []).find((a) => ALERT_MEASURE[a.type] === tile.key);   // its red card was closed
    out.push({ key: `v-${tile.key}`, href: "/health?tab=vitals", icon: HeartPulse, tone: danger ? "danger" : "warn",
      title: fill(tile.status === "high" ? t.lookHigh : t.lookLow, { name: name(tile.key, tile.label), date: short(tile.at!) }),
      sub: danger ? (t.htab.danger as Record<string, string>)[`${danger.code}_do`] : `${tile.value} ${tile.unit}. ${t.lookCheckAgain}` });
  }
  const latest = new Map<string, any>();
  for (const l of labs) {
    const k = String(l.test_name).trim().toLowerCase();
    const prev = latest.get(k);
    if (!prev || +new Date(l.observed_at) > +new Date(prev.observed_at)) latest.set(k, l);
  }
  const abn = [...latest.values()].filter((l) => l.flag === "H" || l.flag === "L");
  if (abn.length) out.push({ key: "labs", href: "/health?tab=labs", icon: FlaskConical, tone: "warn",
    title: fill(t.lookLabs, { n: abn.length }), sub: abn.slice(0, 3).map((l) => l.test_name).join(", ") });
  for (const c of care.filter((c) => c.status === "due" || c.status === "overdue").slice(0, 3)) {
    out.push({ key: `c-${c.code}`, href: "/me/care", icon: CalendarCheck, tone: "info",
      title: lang === "hi" && c.title_hi ? c.title_hi : c.title,
      sub: fill(c.status === "overdue" ? t.lookOverdue : t.lookDueBy, { date: short(c.due_by) }) });
  }
  return out;
}

function Chain({ f }: { f: Flag }) {
  const { day, month } = useWords();
  return (
    <div className="ht-chain">
      {f.points.map((p, i) => (
        <span key={p.at} className="ht-chain-step">
          <span className={`ht-chain-item ${i === f.points.length - 1 ? "is-last" : ""}`}>
            <span className="ht-chain-v">{fmt(p)}</span>
            <span className="ht-chain-d">{i === f.points.length - 1 ? day(p.at) : month(p.at)}</span>
          </span>
          {i < f.points.length - 1 && <ArrowRight aria-hidden className="ht-chain-arrow" />}
        </span>
      ))}
      <span className="ht-chain-u">{f.unit}</span>
    </div>
  );
}

export function NeedsALook({ d, warned }: { d: Daily; warned: VitalAlert[] }) {
  const { h, name: word } = useWords();
  const others = useOtherLooks(d, warned);
  const [more_open, setMoreOpen] = useState(false);
  const [f, ...more] = d.flags;
  const name = (x: Flag) => word(x.measure, x.label);
  const talk = (x: Flag) => `/ask?q=${encodeURIComponent(fill(h.talkAbout, { name: name(x).toLowerCase(), path: x.points.map(fmt).join(" → "), unit: x.unit }))}`;
  const rows: Look[] = [
    ...more.map((x) => ({ key: `f-${x.measure}`, href: talk(x), icon: x.direction === "up" ? TrendingUp : TrendingDown, tone: "warn" as const,
      title: fill(x.direction === "up" ? h.wentUp : h.wentDown, { name: name(x) }), sub: `${x.points.map(fmt).join(" → ")} ${x.unit}` })),
    ...(others ?? []),
  ];
  if (!f && !rows.length) return null;
  return (
    <section aria-labelledby="ht-look-h" className="ht-looks">
      {f ? (
        <div className="ht-card ht-look">
          <span className="ht-look-ico" aria-hidden>{f.direction === "up" ? <TrendingUp /> : <TrendingDown />}</span>
          <div className="ht-look-body">
            <h2 id="ht-look-h" className="ht-kicker is-warn">{h.needsLook}</h2>
            <p className="ht-look-title">{fill(f.direction === "up" ? h.wentUp : h.wentDown, { name: name(f) })}</p>
            <Chain f={f} />
          </div>
          <Link href={talk(f)} className="ht-btn ht-btn-out ht-look-talk">{h.talk}</Link>
        </div>
      ) : <h2 id="ht-look-h" className="ht-kicker is-warn">{h.needsLook}</h2>}
      {rows.length > 0 && f && !more_open && (
        <button type="button" className="ht-morelooks" aria-expanded={false} onClick={() => setMoreOpen(true)}>
          {fill(rows.length === 1 ? h.oneMoreLook : h.moreLooks, { n: rows.length })}<ChevronDown aria-hidden />
        </button>
      )}
      {rows.length > 0 && (!f || more_open) && (
        <ul className="ht-card ht-rows">
          {rows.map((r) => (
            <li key={r.key}>
              <Link href={r.href} className="ht-row" data-tone={r.tone}>
                <span className="ht-row-ico" aria-hidden><r.icon /></span>
                <span className="min-w-0 flex-1"><span className="ht-row-title">{r.title}</span>{r.sub && <span className="ht-row-sub">{r.sub}</span>}</span>
                <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

// ---------------------------------------------------------------- My numbers
export function Spark({ values, tone }: { values: number[]; tone: string }) {
  if (values.length < 2) return null;
  const lo = Math.min(...values), hi = Math.max(...values);
  const pts = values.map((v, i) => [4 + (152 * i) / (values.length - 1), 34 - (30 * (v - lo)) / Math.max(hi - lo, 1e-6)]);
  const [lx, ly] = pts[pts.length - 1];
  return (
    <span className="ht-sparkwrap" data-tone={tone} aria-hidden>
      <svg viewBox="0 0 160 40" preserveAspectRatio="none" className="ht-spark" data-tone={tone}>
        <polyline points={pts.map((p) => p.join(",")).join(" ")} fill="none" strokeWidth={2.6} strokeLinejoin="round" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
      </svg>
      <span className="ht-sparkdot" style={{ left: `${(lx / 160) * 100}%`, top: `${(ly / 40) * 100}%` }} />
    </span>
  );
}

export const toneOf = (s?: string) => (s === "high" || s === "low" ? "warn" : s === "up" || s === "down" ? "info" : "ok");

export function NumberTiles({ d, open, onOpen, onAdd }: {
  d: Daily; open: string | null; onOpen: (key: string, el: HTMLElement) => void; onAdd: (key: string | null, el: HTMLElement) => void;
}) {
  const { h, name } = useWords();
  return (
    <section aria-labelledby="ht-num-h" className="ht-numbers">
      <div className="ht-numhead">
        <h2 id="ht-num-h" className="ht-kicker">{h.myNumbers}</h2>
        <button type="button" className="ht-link" onClick={(e) => onAdd(null, e.currentTarget)}><Plus aria-hidden />{h.addReading}</button>
        {d.tiles.some((x) => x.has) && <p className="ht-numhint">{h.tapNumber}</p>}
      </div>
      <ul className="ht-tiles">
        {d.tiles.map((x: Tile) => {
          const tone = toneOf(x.status);
          return (
            <li key={x.key}>
              {x.has ? (
                <button type="button" className={`ht-card ht-tile ${open === x.key ? "is-open" : ""}`} data-tone={tone} data-num={x.key}
                  aria-haspopup="dialog" aria-expanded={open === x.key} onClick={(e) => onOpen(x.key, e.currentTarget)}>
                  <span className="ht-tile-label">{name(x.key, x.label)}</span>
                  <span className="ht-tile-value">{x.value}<span className="ht-tile-unit">{x.unit}</span></span>
                  <span className="ht-tile-st"><span className="ht-st-dot" aria-hidden />{(h as any)[`st_${x.status}`]}</span>
                  <Spark values={x.series ?? []} tone={tone} />
                </button>
              ) : (
                <button type="button" className="ht-card ht-tile is-empty" aria-label={`${h.addReading}: ${name(x.key, x.label)}`} onClick={(e) => onAdd(x.key, e.currentTarget)}>
                  <span className="ht-tile-label">{name(x.key, x.label)}</span>
                  <span className="ht-tile-add"><Plus aria-hidden />{h.addShort}</span>
                </button>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

// ---------------------------------------------------------------- the season's tip: one line, the rest on tap
export function TipLine() {
  const { t, lang } = useI18n();
  const [tip, setTip] = useState<any>(null);
  const [open, setOpen] = useState(false);
  useEffect(() => { api(`/me/tip?lang=${lang}`).then(setTip).catch(() => {}); }, [lang]);
  if (!tip?.text) return null;
  const text = String(tip.text);
  const cut = text.search(/[.।]\s/);
  const first = cut > 0 ? text.slice(0, cut + 1) : text;
  const rest = cut > 0 ? text.slice(cut + 2) : "";
  return (
    <div className="ht-card ht-tip">
      <button type="button" className="ht-tip-row" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
        <span className="ht-tip-ico" aria-hidden><Syringe /></span>
        <span className="ht-tip-text">{first}</span>
      </button>
      {open && (
        <div className="ht-tip-more">
          {rest && <p>{rest}</p>}
          <p className="ht-tip-src">{t.source}: <a href={tip.url} target="_blank" rel="noreferrer">{tip.source}</a></p>
        </div>
      )}
    </div>
  );
}

// ---------------------------------------------------------------- Listen: reads the tab aloud (the video's Listen pill)
export function ListenPill() {
  const { t, lang } = useI18n();
  const [on, setOn] = useState(false);
  useEffect(() => {
    if (!on) return;
    const id = setInterval(() => { if (!isSpeaking()) setOn(false); }, 600);
    return () => clearInterval(id);
  }, [on]);
  return (
    <button type="button" className="ht-listenbtn" aria-pressed={on} title={on ? t.stop : t.readPage}
      onClick={() => { if (on) { stopSpeaking(); setOn(false); } else { readPage(lang); setOn(true); } }}>
      <Volume2 aria-hidden className="ht-listen-ico" />
      <span>{on ? t.stop : t.htab.listen}</span>
    </button>
  );
}
