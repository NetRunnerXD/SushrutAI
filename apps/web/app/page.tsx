"use client";

import { Camera, Check, ChevronRight, FileText, HeartPulse, History, Mic, Pill, Send, Syringe, MessageCircleQuestion } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useMemo, useState } from "react";
import { markTaken, minutesUntil, nextDose, SimpleHome, useDataChanged, type DoseItem } from "@/components/Home";
import { useActiveProfile } from "@/components/Family";
import { OrbSlot } from "@/components/orb/OrbStage";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { usePrefs } from "@/lib/prefs";
import { SYMPTOM_CHIPS } from "@/lib/symptoms";

/* Home ("Today"). Two jobs, in this order: tell SushrutAI what is wrong (speak to the orb, or type), and see what
   needs doing today. The orb is the one bold thing on the page; everything else stays quiet. Layout and sizes live
   in globals.css under "Home". */

type Row =
  | { kind: "dose"; dose: DoseItem }
  | { kind: "care"; title: string }
  | { kind: "follow"; title: string };

export default function Home() {
  const { prefs } = usePrefs();
  if (prefs.simple) return <SimpleHome />;
  return <TodayHome />;
}

function greeting(t: { greetingMorning: string; greetingAfternoon: string; greetingEvening: string }) {
  const h = new Date().getHours();
  return h < 12 ? t.greetingMorning : h < 17 ? t.greetingAfternoon : t.greetingEvening;
}

const tapOrb = () => window.dispatchEvent(new CustomEvent("sushrut:orb-tap"));

function TodayHome() {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const { prefs } = usePrefs();
  const router = useRouter();
  const who = useActiveProfile();
  const first = who?.name?.split(" ")[0] || "";

  const askWith = (text?: string) => {
    if (text) try { sessionStorage.setItem("sushrut.pendingAsk", text); } catch { /* ignore */ }
    router.push("/ask");
  };

  // ---- today's data
  const [doses, setDoses] = useState<DoseItem[] | null>(null);
  const [care, setCare] = useState<{ title: string }[]>([]);
  const [follow, setFollow] = useState<{ text: string }[]>([]);
  const load = useCallback(async () => {
    const [d, c, f] = await Promise.all([
      api<any>("/me/doses").catch(() => ({ items: [] })),
      api<any>("/me/care-schedule").catch(() => ({ items: [] })),
      api<any[]>("/me/follow-ups?due=true").catch(() => []),
    ]);
    setDoses(d.items ?? []);
    setCare((c.items ?? []).filter((x: any) => x.status === "overdue" || x.status === "due").slice(0, 2));
    setFollow((f ?? []).slice(0, 2));
  }, []);
  useEffect(() => { load(); }, [load]);
  useDataChanged(load);

  const scheduled = (doses ?? []).filter((d) => d.slot !== "as_needed" && d.time);
  const done = scheduled.filter((d) => d.status === "taken").length;
  const upcoming = scheduled
    .filter((d) => d.status !== "taken" && d.status !== "skipped")
    .sort((a, b) => (a.time! < b.time! ? -1 : 1))
    .slice(0, 3);
  const rows: Row[] = [
    ...upcoming.map((dose) => ({ kind: "dose" as const, dose })),
    ...care.map((c) => ({ kind: "care" as const, title: c.title })),
    ...follow.map((f) => ({ kind: "follow" as const, title: f.text })),
  ];
  const next = nextDose(doses);

  const [busy, setBusy] = useState<string | null>(null);
  const take = async (d: DoseItem) => {
    const key = `${d.medication_id}:${d.slot}`;
    setBusy(key);
    try { await markTaken(d); } finally { setBusy(null); }
  };

  const when = (d: DoseItem) => {
    if (!d.time) return "";
    const m = minutesUntil(d.time);
    return m <= 0 ? (m > -60 ? t.dueNow : t.overdue) : m < 60 ? fill(t.inMinutes, { n: m }) : fill(t.inHours, { h: Math.floor(m / 60), m: m % 60 });
  };

  const dateLine = useMemo(() => {
    try { return new Intl.DateTimeFormat(bcp47(lang), { weekday: "long", day: "numeric", month: "long" }).format(new Date()); }
    catch { return ""; }
  }, [lang]);

  // ---- composer hint: cycles through common symptoms (still when motion is reduced)
  const reduce = prefs.motion === "reduce";
  const hints = useMemo(() => [
    t.homeAskHint as string,
    ...SYMPTOM_CHIPS.map((c) => `${t.homeTryPrefix} “${t.symptoms?.[c.key] || c.complaint}”`),
  ], [t]);
  const [hint, setHint] = useState(0);
  useEffect(() => {
    if (reduce) return;
    const id = window.setInterval(() => setHint((h) => (h + 1) % hints.length), 4000);
    return () => clearInterval(id);
  }, [reduce, hints.length]);
  const [typed, setTyped] = useState("");

  const question = first ? fill(t.homePromptNamed || "How are you feeling today, {name}?", { name: first }) : (t.homePrompt || "How are you feeling today?");

  const shortcuts: { href: string; icon: typeof HeartPulse; label: string }[] = [
    { href: "/health", icon: HeartPulse, label: t.quickHealth },
    { href: "/medicines", icon: Pill, label: t.navMeds || t.quickMeds },
    { href: "/me/care", icon: Syringe, label: t.quickCare },
    { href: "/medicines/rx", icon: FileText, label: t.quickScanShort || t.quickScan },
    { href: "/history", icon: History, label: t.quickHistory },
  ];

  return (
    <div className="today-page hm">
      <div className="hm-scroll">
        {/* ---------------------------------------------------------------- talk */}
        <section className="hm-talk" aria-labelledby="hm-q">
          <p className="hm-hello">{greeting(t)}</p>
          <h1 id="hm-q" className="hm-question" dir="auto">{question}</h1>

          <div className="hm-orb-wrap">
            <span aria-hidden className="hm-halo" />
            <button type="button" onClick={tapOrb} className="hm-orb" aria-label={t.tapToSpeak || t.navAsk}>
              <OrbSlot placement="hero" className="hm-orb-slot" />
            </button>
          </div>
          <p className="hm-orb-caption"><Mic aria-hidden className="h-4 w-4" />{t.tapToSpeak}</p>

          {/* chips + composer: docked above the tab bar on phones and tablets, in place under the orb on desktop */}
          <div className="hm-dock">
            <div className="suggest-row hm-chips">
              <div className="suggest-scroller" role="list" aria-label={t.quickSymptoms || t.suggestedForYou}>
                {SYMPTOM_CHIPS.map((c) => {
                  const Icon = c.icon;
                  return (
                    <button key={c.key} type="button" role="listitem" className="suggest-chip" onClick={() => askWith(c.complaint)}>
                      <Icon aria-hidden className="h-3.5 w-3.5" />
                      {t.symptoms?.[c.key] || c.complaint}
                    </button>
                  );
                })}
              </div>
            </div>
            <form className="hm-composer" onSubmit={(e) => { e.preventDefault(); askWith(typed.trim() || undefined); }}>
              <Link href="/medicines/rx" className="hm-composer-btn" aria-label={t.quickScan} title={t.quickScan}>
                <Camera className="h-5 w-5" />
              </Link>
              <div className="hm-composer-field">
                <label htmlFor="home-ask" className="sr-only">{t.homeAskHint}</label>
                <input id="home-ask" value={typed} onChange={(e) => setTyped(e.target.value)} autoComplete="off" enterKeyHint="send" />
                {!typed && (
                  <span className="hm-composer-hint" aria-hidden="true">
                    <span key={hint} className="hm-composer-hint-word">{hints[hint] ?? hints[0]}</span>
                  </span>
                )}
              </div>
              {typed.trim() ? (
                <button type="submit" className="hm-composer-go" aria-label={t.send}><Send className="h-5 w-5" /></button>
              ) : (
                <button type="button" onClick={tapOrb} className="hm-composer-go" aria-label={t.tapToSpeak || t.navAsk}><Mic className="h-5 w-5" /></button>
              )}
            </form>
          </div>
        </section>

        {/* ---------------------------------------------------------------- the day */}
        <section className="hm-day" aria-labelledby="hm-day-h">
          <header className="hm-day-head">
            <h2 id="hm-day-h">{t.homeTodaySection}</h2>
            {dateLine && <p>{dateLine}</p>}
          </header>

          {scheduled.length > 0 && (
            <div className="hm-progress" aria-label={`${t.todayMeds}: ${done}/${scheduled.length}`}>
              <span className="hm-progress-label">{t.todayMeds}</span>
              <span className="hm-progress-num" aria-hidden>{done}<span>/{scheduled.length}</span></span>
              <span className="hm-progress-bar" aria-hidden><span style={{ width: `${(done / scheduled.length) * 100}%` }} /></span>
            </div>
          )}

          {doses === null ? (
            <div className="hm-rows" aria-busy="true"><div className="skeleton h-14 rounded-[14px]" /><div className="skeleton h-14 rounded-[14px]" /></div>
          ) : rows.length === 0 ? (
            <div className="hm-clear">
              <span aria-hidden className="hm-clear-mark"><Check className="h-5 w-5" /></span>
              <div>
                <p className="hm-clear-title">{t.homeAllClear}</p>
                <p className="hm-clear-body">{t.homeAllClearBody}</p>
              </div>
            </div>
          ) : (
            <ul className="hm-rows">
              {rows.map((r, i) => {
                if (r.kind === "dose") {
                  const d = r.dose;
                  const key = `${d.medication_id}:${d.slot}`;
                  const late = d.time ? minutesUntil(d.time) <= -60 : false;
                  return (
                    <li key={key} className={`hm-row ${d === next ? "is-next" : ""}`}>
                      <span className={`hm-time ${late ? "is-late" : ""}`}>{d.time}</span>
                      <Link href="/medicines" className="hm-row-main">
                        <span className="hm-row-title">{d.name}</span>
                        <span className={`hm-row-sub ${late ? "text-warn" : ""}`}>{when(d)}</span>
                      </Link>
                      <button type="button" className="hm-take" disabled={busy === key} onClick={() => take(d)}
                        aria-label={`${t.taken}: ${d.name}`}>
                        <Check aria-hidden className="h-4 w-4" /><span>{t.taken}</span>
                      </button>
                    </li>
                  );
                }
                const care = r.kind === "care";
                return (
                  <li key={`${r.kind}-${i}`} className="hm-row">
                    <span aria-hidden className={`hm-dot ${care ? "is-warn" : "is-info"}`}>
                      {care ? <Syringe className="h-4 w-4" /> : <MessageCircleQuestion className="h-4 w-4" />}
                    </span>
                    {care ? (
                      <Link href="/me/care" className="hm-row-main">
                        <span className="hm-row-title">{r.title}</span>
                        <span className="hm-row-sub text-warn">{t.chipDue || t.dueNow}</span>
                      </Link>
                    ) : (
                      <button type="button" className="hm-row-main" onClick={() => askWith(r.title)}>
                        <span className="hm-row-title">{r.title}</span>
                        <span className="hm-row-sub text-info">{t.cardAttention || t.followUpsDue}</span>
                      </button>
                    )}
                    <ChevronRight aria-hidden className="hm-chev rtl:-scale-x-100" />
                  </li>
                );
              })}
            </ul>
          )}

          <nav className="hm-shortcuts" aria-label={t.homeQuick}>
            <h2 className="hm-shortcuts-h">{t.homeQuick}</h2>
            <ul>
              {shortcuts.map((s) => (
                <li key={s.href}>
                  <Link href={s.href} className="hm-shortcut" title={s.label}>
                    <span aria-hidden className="hm-shortcut-ico"><s.icon className="h-5 w-5" /></span>
                    <span className="hm-shortcut-lab">{s.label}</span>
                  </Link>
                </li>
              ))}
            </ul>
          </nav>
        </section>
      </div>
    </div>
  );
}
