"use client";

import { Activity, CalendarCheck, ChevronLeft, ChevronRight, Download, FileText, FlaskConical, HeartPulse, NotebookPen, Pill,
  Plus, Share2, Sun, UserRound, type LucideIcon } from "lucide-react";
import { previewPdf } from "@/components/PdfPreview";
import { ReadPageButton } from "@/components/ReadPage";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useEffect, useState } from "react";
import { TipCard, TodayCard } from "@/components/Home";
import { RecordsWorkspace } from "@/components/records/RecordsWorkspace";
import { Sparkline, statusOf, VITAL_META } from "@/components/Trends";
import { api, downloadFile } from "@/lib/api";
import { formatChatDate } from "@/lib/safe";
import { bcp47, fill, useI18n, tx } from "@/lib/i18n";

/* Health, in two tabs under one header.
   Daily: how you feel today, what needs a look, and your numbers (BP, sugar, weight, pulse), then the season's tip.
   Records: one Add button and your papers, beside your health story and three links.
   Any older link to a records section (/health?tab=labs, ?tab=vitals, ?view=context...) opens that section on its own,
   with its section list and a way back. Layout and sizes live in globals.css under "Health". */

type Chat = { id: string; title: string; updated_at: string };
type Reading = { type: string; value: number; measured_at: string };
type View = "daily" | "records";

const TILES: { key: string; types: string[]; label?: string; always: boolean }[] = [
  { key: "bp", types: ["bp_sys", "bp_dia"], label: "Blood pressure", always: true },
  { key: "glucose_f", types: ["glucose_f"], always: true },
  { key: "weight", types: ["weight"], always: true },
  { key: "hr", types: ["hr"], always: true },
  { key: "spo2", types: ["spo2"], always: false },
  { key: "temp", types: ["temp"], always: false },
];
const DEEP_SECTIONS = ["context", "status", "library", "labs", "timeline", "encounters", "images", "vitals", "family", "insights"];

const shortDate = (d: string | number | Date, lang: string) =>
  new Date(d).toLocaleDateString(bcp47(lang), { day: "numeric", month: "short" });

// ---------------------------------------------------------------- shared bits

function useReadings() {
  const [vitals, setVitals] = useState<Reading[] | null>(null);
  useEffect(() => { api<Reading[]>("/me/vitals").then(setVitals).catch(() => setVitals([])); }, []);
  const series = (type: string) => (vitals ?? []).filter((v) => v.type === type)
    .map((v) => ({ t: +new Date(v.measured_at), v: v.value })).sort((a, b) => a.t - b.t);
  return { vitals, series };
}

/** One row that opens something: an icon, a title, a line under it. */
function Row({ href, icon: Icon, title, sub, tone }: { href: string; icon: LucideIcon; title: string; sub?: string; tone?: "warn" | "danger" | "info" }) {
  return (
    <Link href={href} className="hp-row" data-tone={tone}>
      <span aria-hidden className="hp-row-ico"><Icon className="h-5 w-5" /></span>
      <span className="min-w-0 flex-1">
        <span className="hp-row-title">{title}</span>
        {sub && <span className="hp-row-sub">{sub}</span>}
      </span>
      <ChevronRight aria-hidden className="hp-row-go rtl:-scale-x-100" />
    </Link>
  );
}

// ---------------------------------------------------------------- Daily

type Look = { key: string; href: string; icon: LucideIcon; title: string; sub?: string; tone: "warn" | "danger" | "info" };

function NeedsALook({ vitals, series }: ReturnType<typeof useReadings>) {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const [labs, setLabs] = useState<any[] | null>(null);
  const [care, setCare] = useState<any[] | null>(null);
  const [unwell, setUnwell] = useState(0);
  useEffect(() => {
    api<any[]>("/reports/labs").then(setLabs).catch(() => setLabs([]));
    api<any>("/me/care-schedule").then((r) => setCare(r.items ?? [])).catch(() => setCare([]));
    api<any>("/me/checkins?days=7").then((r) => {
      // days in a row, up to today, that were checked in as unwell
      const byDay = new Map<string, string>((r.items ?? []).map((i: any) => [String(i.day), i.mood]));
      let n = 0;
      for (let d = new Date(); ; d.setDate(d.getDate() - 1)) {
        const key = d.toLocaleDateString("en-CA");
        if (byDay.get(key) === "unwell") n++;
        else if (n > 0 || byDay.has(key) || key !== new Date().toLocaleDateString("en-CA")) break;
        if (n > 7) break;
      }
      setUnwell(n);
    }).catch(() => {});
  }, []);

  if (vitals === null || labs === null || care === null) {
    return <div className="space-y-2" aria-busy="true"><div className="skeleton h-16 rounded-[18px]" /><div className="skeleton h-16 rounded-[18px]" /></div>;
  }

  const items: Look[] = [];
  if (unwell >= 2) items.push({ key: "unwell", href: "/ask", icon: Activity, tone: "danger",
    title: fill(t.lookUnwell, { n: unwell }), sub: t.lookUnwellSub });
  for (const tile of TILES) {
    const last = tile.types.map((ty) => series(ty).at(-1));
    if (!last.every(Boolean)) continue;
    const st = tile.types.map((ty, i) => statusOf(last[i]!.v, VITAL_META[ty]?.lo, VITAL_META[ty]?.hi));
    const bad = st.find((s) => s === "high") ?? st.find((s) => s === "low");
    if (!bad) continue;
    const name = tx(t, tile.label ?? VITAL_META[tile.types[0]]?.label ?? tile.key);
    items.push({ key: `v-${tile.key}`, href: "/health?tab=vitals", icon: HeartPulse, tone: "warn",
      title: fill(bad === "high" ? t.lookHigh : t.lookLow, { name, date: shortDate(last[0]!.t, lang) }),
      sub: `${last.map((p) => +p!.v.toFixed(1)).join("/")} ${VITAL_META[tile.types[0]]?.unit ?? ""}. ${t.lookCheckAgain}` });
  }
  // lab tests whose latest result is outside the range
  const latest = new Map<string, any>();
  for (const l of labs) {
    const k = String(l.test_name).trim().toLowerCase();
    const prev = latest.get(k);
    if (!prev || +new Date(l.observed_at) > +new Date(prev.observed_at)) latest.set(k, l);
  }
  const abn = [...latest.values()].filter((l) => l.flag === "H" || l.flag === "L");
  if (abn.length) items.push({ key: "labs", href: "/health?tab=labs", icon: FlaskConical, tone: "warn",
    title: fill(t.lookLabs, { n: abn.length }), sub: abn.slice(0, 3).map((l) => l.test_name).join(", ") });
  for (const c of care.filter((c) => c.status === "due" || c.status === "overdue").slice(0, 3)) {
    items.push({ key: `c-${c.code}`, href: "/me/care", icon: CalendarCheck, tone: c.status === "overdue" ? "danger" : "info",
      title: lang === "hi" && c.title_hi ? c.title_hi : c.title,
      sub: fill(c.status === "overdue" ? t.lookOverdue : t.lookDueBy, { date: shortDate(c.due_by, lang) }) });
  }

  if (!items.length) return <p className="hp-empty">{t.lookNothing}</p>;
  return (
    <ul className="hp-rows">
      {items.map((i) => <li key={i.key}><Row href={i.href} icon={i.icon} title={i.title} sub={i.sub} tone={i.tone} /></li>)}
    </ul>
  );
}

function MyNumbers({ vitals, series }: ReturnType<typeof useReadings>) {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const tiles = TILES.filter((x) => x.always || x.types.every((ty) => series(ty).length));
  return (
    <>
      <ul className="hp-vital-row is-grid">
        {tiles.map((tile) => {
          const s = tile.types.map(series);
          const last = s.map((x) => x.at(-1));
          const has = last.length > 0 && last.every(Boolean);
          const meta = VITAL_META[tile.types[0]];
          const label = tx(t, tile.label ?? meta?.label ?? tile.key);
          const status = has ? tile.types.map((ty, i) => statusOf(last[i]!.v, VITAL_META[ty]?.lo, VITAL_META[ty]?.hi))
            .find((x) => x === "high" || x === "low") ?? statusOf(last[0]!.v, meta?.lo, meta?.hi) : null;
          return (
            <li key={tile.key}>
              <Link href={has ? "/health?tab=vitals" : "/health?tab=vitals&add=1"} className={`hp-vital ${has ? "" : "is-empty"}`}
                data-status={status ?? undefined} aria-label={has ? undefined : `${t.addReading}: ${label}`}>
                <span className="hp-vital-label"><span aria-hidden className="hp-vital-dot" />{label}</span>
                {vitals === null ? <span className="skeleton hp-vital-skel" /> : has ? (
                  <span className="hp-vital-value">
                    {last.map((p) => +p!.v.toFixed(1)).join("/")}<span className="hp-vital-unit">{meta?.unit ?? ""}</span>
                  </span>
                ) : <span className="hp-vital-none">{t.addShort}</span>}
                <span className="hp-vital-foot">
                  {has ? (
                    <>
                      <span className="hp-vital-when">{shortDate(last[0]!.t, lang)}</span>
                      <Sparkline points={s[0]} lo={meta?.lo} hi={meta?.hi} label={label} />
                    </>
                  ) : <Plus aria-hidden className="h-4 w-4" />}
                </span>
              </Link>
            </li>
          );
        })}
      </ul>
      <p className="hp-note">{t.numbersHelp}</p>
    </>
  );
}

function Daily() {
  const { t: tt } = useI18n();
  const t = tt as any;
  const readings = useReadings();
  return (
    <div className="hp-cols is-daily">
      <div className="hp-col">
        <TodayCard />
        <section className="hp-block" aria-labelledby="hp-look-h">
          <h2 id="hp-look-h" className="hp-h2">{t.needsLook}</h2>
          <NeedsALook {...readings} />
        </section>
      </div>
      <section className="hp-col hp-block" aria-labelledby="hp-num-h">
        <div className="hp-band-head">
          <h2 id="hp-num-h" className="hp-h2">{t.myNumbers}</h2>
          <Link href="/health?tab=vitals&add=1" className="hp-pill is-primary"><Plus aria-hidden className="h-4 w-4" />{t.addReading}</Link>
        </div>
        <MyNumbers {...readings} />
      </section>
      <div className="hp-col hp-tip"><TipCard /></div>
    </div>
  );
}

// ---------------------------------------------------------------- Records

type Story = { key: string; at: number; href: string; icon: LucideIcon; title: string; sub: string };
const STORY_ICON: Record<string, LucideIcon> = { prescription: Pill, lab: FlaskConical, episode: Activity, health: NotebookPen };

function HealthStory() {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const [rows, setRows] = useState<Story[] | null>(null);
  useEffect(() => {
    Promise.all([
      api<Chat[]>("/chat/sessions").catch(() => [] as Chat[]),
      api<any[]>("/me/timeline").catch(() => [] as any[]),
    ]).then(([chats, events]) => {
      const out: Story[] = chats.map((c) => ({ key: `c-${c.id}`, at: +new Date(c.updated_at), href: `/ask?session=${c.id}`, icon: UserRound,
        title: c.title ? fill(t.storyTalked, { topic: c.title }) : t.navAsk, sub: formatChatDate(c, lang) }));
      // readings are under My numbers; the story keeps papers and health events
      for (const [i, e] of events.filter((e) => e.type !== "vital").entries()) {
        out.push({ key: `e-${i}`, at: +new Date(e.at), icon: STORY_ICON[e.type] ?? FileText,
          href: e.type === "prescription" && e.id ? `/medicines/rx?id=${e.id}` : e.type === "lab" ? "/health?tab=labs" : "/health?tab=timeline",
          title: e.summary || t[`event_${e.type}`] || e.type, sub: `${t[`event_${e.type}`] ?? ""} · ${shortDate(e.at, lang)}` });
      }
      setRows(out.sort((a, b) => b.at - a.at).slice(0, 5));
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [lang]);
  if (rows === null) return <div className="space-y-2" aria-busy="true"><div className="skeleton h-14 rounded-[14px]" /><div className="skeleton h-14 rounded-[14px]" /></div>;
  if (!rows.length) return <p className="hp-empty">{t.storyEmpty}</p>;
  return (
    <>
      <ul className="hp-rows is-list">
        {rows.map((r) => <li key={r.key}><Row href={r.href} icon={r.icon} title={r.title} sub={r.sub} /></li>)}
      </ul>
      <Link href="/health?tab=timeline" className="hp-more">{t.seeEverything}<ChevronRight aria-hidden className="h-4 w-4 rtl:-scale-x-100" /></Link>
    </>
  );
}

function ShareWithDoctor() {
  const { t: tt } = useI18n();
  const t = tt as any;
  const [open, setOpen] = useState(false);
  return (
    <div className="hp-share">
      <button type="button" className="hp-row" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
        <span aria-hidden className="hp-row-ico"><Share2 className="h-5 w-5" /></span>
        <span className="min-w-0 flex-1">
          <span className="hp-row-title">{t.shareDoctor}</span>
          <span className="hp-row-sub">{t.shareDoctorHelp}</span>
        </span>
        <ChevronRight aria-hidden className={`hp-row-go transition-transform ${open ? "rotate-90" : "rtl:-scale-x-100"}`} />
      </button>
      {open && (
        <div className="hp-share-body">
          <button type="button" className="hp-pill is-primary" onClick={() => previewPdf("/records/history-export", "sushrutai-medical-report.pdf")}>
            <Download aria-hidden className="h-4 w-4" />{t.healthPdfReport}</button>
          <button type="button" className="hp-pill" onClick={() => downloadFile("/me/export/fhir", "sushrutai-health-record.json")}>
            <Download aria-hidden className="h-4 w-4" />{t.exportFhir}</button>
        </div>
      )}
    </div>
  );
}

function Records() {
  const { t: tt } = useI18n();
  const t = tt as any;
  return (
    <div className="hp-cols is-records">
      <section className="hp-col hp-papers" aria-label={t.myPapers}>
        <RecordsWorkspace embedded only="library" />
      </section>
      <aside className="hp-col">
        <section className="hp-block" aria-labelledby="hp-story-h">
          <h2 id="hp-story-h" className="hp-h2">{t.myStory}</h2>
          <HealthStory />
        </section>
        <nav className="hp-rows is-list" aria-label={t.healthMore}>
          <Row href="/me/care" icon={CalendarCheck} title={t.careTitle} />
          <ShareWithDoctor />
          <Row href="/health?tab=status" icon={UserRound} title={t.knowsAboutMe} />
        </nav>
      </aside>
    </div>
  );
}

// ---------------------------------------------------------------- page

function HealthHome() {
  const { t: tt } = useI18n();
  const t = tt as any;
  const params = useSearchParams();
  const section = params.get("view") === "context" ? "context" : params.get("tab");
  const deep = section && DEEP_SECTIONS.includes(section) ? section : null;
  // readings belong to Daily; every other section to Records
  const view: View = deep ? (deep === "vitals" ? "daily" : "records") : params.get("view") === "records" ? "records" : "daily";

  const tab = (v: View, Icon: LucideIcon, label: string) => (
    <Link href={v === "daily" ? "/health" : "/health?view=records"} role="tab" aria-selected={view === v} scroll={false}
      className={`hp-switch-tab ${view === v ? "is-on" : ""}`}>
      <Icon aria-hidden className="h-5 w-5" />{label}
    </Link>
  );

  return (
    <div className="hp">
      <header className="hp-head">
        <h1 className="hp-title">{t.healthTitle}</h1>
        <div role="tablist" aria-label={t.healthTitle} className="hp-switch">
          {tab("daily", Sun, t.healthDaily)}
          {tab("records", FileText, t.healthRecords)}
        </div>
        <div className="hp-listen"><ReadPageButton /></div>
      </header>

      <div role="tabpanel" aria-label={view === "daily" ? t.healthDaily : t.healthRecords} className="hp-body">
        {deep ? (
          <section id="records" className="hp-records is-deep">
            <Link href={view === "daily" ? "/health" : "/health?view=records"} className="hp-more hp-back">
              <ChevronLeft aria-hidden className="h-4 w-4 rtl:-scale-x-100" />{view === "daily" ? t.backToDaily : t.backToRecords}</Link>
            <RecordsWorkspace embedded />
          </section>
        ) : view === "daily" ? <Daily /> : <Records />}
      </div>
    </div>
  );
}

export default function HealthPage() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><HealthHome /></Suspense>;
}
