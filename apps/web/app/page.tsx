"use client";

import { Camera, FileText, HeartPulse, History, Mic, Pill, Send, Syringe } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { nextDose, SimpleHome, useDataChanged } from "@/components/Home";
import { useActiveProfile } from "@/components/Family";
import { OrbSlot } from "@/components/orb/OrbStage";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { usePrefs } from "@/lib/prefs";
import { SYMPTOM_CHIPS } from "@/lib/symptoms";

function greeting(t: { greetingMorning: string; greetingAfternoon: string; greetingEvening: string }) {
  const h = new Date().getHours();
  return h < 12 ? t.greetingMorning : h < 17 ? t.greetingAfternoon : t.greetingEvening;
}

function accentWord(text: string, word: string) {
  const i = word ? text.toLowerCase().indexOf(word.toLowerCase()) : -1;
  if (i < 0) return text;
  return <>{text.slice(0, i)}<em className="home-accent not-italic">{text.slice(i, i + word.length)}</em>{text.slice(i + word.length)}</>;
}

type Glance = { kind: "dose" | "care" | "follow"; title: string; kicker: string; sub?: string; href: string; tone?: "warn" | "accent" | "info" };

export default function Home() {
  const { prefs } = usePrefs();
  if (prefs.simple) return <SimpleHome />;
  return <TodayHome />;
}

function TodayHome() {
  const { t } = useI18n();
  const { prefs } = usePrefs();
  const router = useRouter();
  const who = useActiveProfile();
  const [hint, setHint] = useState(0);
  const [typed, setTyped] = useState("");
  const [glance, setGlance] = useState<Glance[] | null>(null);
  const first = who?.name?.split(" ")[0] || "";

  const askWith = (text?: string) => {
    if (text) try { sessionStorage.setItem("sushrut.pendingAsk", text); } catch { /* ignore */ }
    router.push("/ask");
  };

  const load = useCallback(async () => {
    const out: Glance[] = [];
    const [doses, care, follow] = await Promise.all([
      api<any>("/me/doses").catch(() => ({ items: [] })),
      api<any>("/me/care-schedule").catch(() => ({ items: [] })),
      api<any[]>("/me/follow-ups?due=true").catch(() => []),
    ]);
    const next = nextDose(doses.items ?? []);
    if (next) out.push({ kind: "dose", kicker: (t as any).chipNextDose || "Next dose", title: next.name, sub: next.time || "", href: "/medicines", tone: "accent" });
    for (const c of (care.items ?? []).filter((c: any) => c.status === "overdue" || c.status === "due").slice(0, 2)) {
      out.push({ kind: "care", kicker: (t as any).chipDue || "Due", title: c.title, href: "/me/care", tone: "warn" });
    }
    for (const f of follow.slice(0, 2)) {
      out.push({ kind: "follow", kicker: t.cardAttention || "Follow-up", title: f.text, href: "/ask", tone: "info" });
    }
    setGlance(out);
  }, [t]);
  useEffect(() => { load(); }, [load]);
  useDataChanged(load);

  useEffect(() => {
    const on = () => router.push("/ask");
    window.addEventListener("sushrut:orb-tap", on);
    return () => window.removeEventListener("sushrut:orb-tap", on);
  }, [router]);

  const reduce = prefs.motion === "reduce";
  const hintPhrases = [
    (t as any).homeAskHint as string,
    ...SYMPTOM_CHIPS.map((c) => `${(t as any).homeTryPrefix} “${(t as any).symptoms?.[c.key] || c.complaint}”`),
  ];
  useEffect(() => {
    if (reduce) return;
    const id = window.setInterval(() => setHint((h) => (h + 1) % hintPhrases.length), 4000);
    return () => clearInterval(id);
  }, [reduce, hintPhrases.length]);

  const kicker = `${greeting(t)}${first ? `, ${first}` : ""}`;
  const prompt = first ? fill((t as any).homePromptNamed || "How are you feeling today, {name}?", { name: first }) : ((t as any).homePrompt || "How are you feeling today?");
  const accent = (t as any).homePromptAccent || "feeling";
  const hintText = hintPhrases[hint] ?? hintPhrases[0];

  const actions: { href: string; icon: typeof HeartPulse; label: string; short: string }[] = [
    { href: "/health", icon: HeartPulse, label: (t as any).quickHealth, short: (t as any).quickHealth },
    { href: "/medicines", icon: Pill, label: (t as any).quickMeds, short: (t as any).navMeds || (t as any).quickMeds },
    { href: "/me/care", icon: Syringe, label: (t as any).quickCare, short: (t as any).quickCare },
    { href: "/medicines/rx", icon: FileText, label: (t as any).quickScan, short: (t as any).quickScanShort || "Scan" },
    { href: "/history", icon: History, label: (t as any).quickHistory, short: (t as any).quickHistory },
  ];

  return (
    <div className="today-page">
      <div className="today-stage">
        <div className="today-lead">
          <p className="today-kicker">{kicker}</p>
          <h1 className="home-prompt display today-prompt">{accentWord(prompt, accent)}</h1>
          <button type="button" onClick={() => askWith()} className="today-orb" aria-label={(t as any).navAsk}>
            <OrbSlot placement="hero" className="my-0" />
          </button>
        </div>

        <div className="today-glance">
          <section aria-labelledby="today-h" className="today-section">
            <h2 id="today-h" className="today-label">{(t as any).homeTodaySection}</h2>
            {glance === null ? <div className="skeleton h-24 rounded-[18px]" /> : glance.length === 0 ? (
              <div className="today-card">
                <p className="font-semibold">{(t as any).homeAllClear}</p>
                <p className="mt-1 text-[0.9375rem] text-muted">{(t as any).homeAllClearBody}</p>
              </div>
            ) : (
              <ul className="today-cards">
                {glance.map((g, i) => (
                  <li key={i}>
                    <Link href={g.href} onClick={g.kind === "follow" ? (e) => { e.preventDefault(); askWith(g.title); } : undefined}
                      className="today-card">
                      <p className={`today-card-kicker ${g.tone === "warn" ? "text-warn" : g.tone === "info" ? "text-info" : "text-brand"}`}>{g.kicker}</p>
                      <p className="today-card-title">{g.title}</p>
                      {g.sub && <p className="today-card-sub">{g.sub}</p>}
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section aria-labelledby="quick-h" className="today-section">
            <h2 id="quick-h" className="today-label">{(t as any).homeQuick}</h2>
            <ul className="today-actions">
              {actions.map((a) => (
                <li key={a.href}>
                  <Link href={a.href} aria-label={a.label} className="today-action">
                    <span aria-hidden className="today-action-ico"><a.icon className="h-4 w-4" /></span>
                    <span className="today-action-lab">{a.short}</span>
                  </Link>
                </li>
              ))}
            </ul>
          </section>
        </div>
      </div>

      <div className="today-dock">
        <div className="suggest-row">
          <div className="suggest-scroller" role="list" aria-label={(t as any).suggestedForYou}>
            {SYMPTOM_CHIPS.map((c) => {
              const Icon = c.icon;
              const label = (t as any).symptoms?.[c.key] || c.complaint;
              return (
                <button key={c.key} type="button" role="listitem" className="suggest-chip"
                  onClick={() => askWith(c.complaint)}>
                  <Icon aria-hidden className="h-3.5 w-3.5" />
                  {label}
                </button>
              );
            })}
          </div>
        </div>

        <form className="home-composer" onSubmit={(e) => { e.preventDefault(); askWith(typed.trim() || undefined); }}>
          <Link href="/medicines/rx" className="home-composer-btn" aria-label={(t as any).quickScan}>
            <Camera className="h-5 w-5" />
          </Link>
          <div className="home-composer-field">
            <label htmlFor="home-ask" className="sr-only">{(t as any).homeAskHint}</label>
            <input id="home-ask" value={typed} onChange={(e) => setTyped(e.target.value)} autoComplete="off" />
            {!typed && (
              <span className="home-composer-hint" aria-hidden="true">
                <span key={hint} className="home-composer-hint-word">{hintText}</span>
              </span>
            )}
          </div>
          <button type="submit" className="home-composer-mic" aria-label={typed.trim() ? t.send : (t as any).navAsk}>
            {typed.trim() ? <Send className="h-5 w-5" /> : <Mic className="h-5 w-5" />}
          </button>
        </form>
      </div>
    </div>
  );
}
