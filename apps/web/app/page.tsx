"use client";

import { Camera, FileText, HeartPulse, History, Mic, Pill, Syringe } from "lucide-react";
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
  useEffect(() => {
    if (reduce) return;
    const id = window.setInterval(() => setHint((h) => (h + 1) % SYMPTOM_CHIPS.length), 4000);
    return () => clearInterval(id);
  }, [reduce]);

  const kicker = `${greeting(t)}${first ? `, ${first}` : ""}`;
  const prompt = first ? fill((t as any).homePromptNamed || "How are you feeling today, {name}?", { name: first }) : ((t as any).homePrompt || "How are you feeling today?");
  const accent = (t as any).homePromptAccent || "feeling";
  const chip = SYMPTOM_CHIPS[hint] ?? SYMPTOM_CHIPS[0];
  const hintLabel = (t as any).symptoms?.[chip.key] || chip.complaint;

  const actions: { href: string; icon: typeof HeartPulse; label: string }[] = [
    { href: "/health", icon: HeartPulse, label: (t as any).quickHealth },
    { href: "/medicines", icon: Pill, label: (t as any).quickMeds },
    { href: "/me/care", icon: Syringe, label: (t as any).quickCare },
    { href: "/medicines/rx", icon: FileText, label: (t as any).quickScan },
    { href: "/history", icon: History, label: (t as any).quickHistory },
  ];

  const todayBlock = (
    <section aria-labelledby="today-h" className="space-y-3">
      <h2 id="today-h" className="text-[0.75rem] font-extrabold uppercase tracking-[0.16em] text-muted">{(t as any).homeTodaySection}</h2>
      {glance === null ? <div className="skeleton h-28" /> : glance.length === 0 ? (
        <div className="rounded-[20px] border border-border bg-surface p-5 shadow-[var(--rim)]">
          <p className="font-semibold">{(t as any).homeAllClear}</p>
          <p className="mt-1 text-[0.9375rem] text-muted">{(t as any).homeAllClearBody}</p>
        </div>
      ) : (
        <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          {glance.map((g, i) => (
            <li key={i}>
              <Link href={g.href} onClick={g.kind === "follow" ? (e) => { e.preventDefault(); askWith(g.title); } : undefined}
                className="block min-h-[7rem] rounded-[20px] border border-border bg-surface p-4 shadow-[var(--rim)] hover:bg-surface-2">
                <p className={`text-[0.7rem] font-extrabold uppercase tracking-[0.14em] ${g.tone === "warn" ? "text-warn" : g.tone === "info" ? "text-info" : "text-brand"}`}>{g.kicker}</p>
                <p className="mt-2 text-[1.15rem] font-semibold leading-snug">{g.title}</p>
                {g.sub && <p className="mt-1 font-mono text-[0.9375rem] text-muted">{g.sub}</p>}
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );

  const quickBlock = (
    <section aria-labelledby="quick-h" className="space-y-3">
      <h2 id="quick-h" className="text-[0.75rem] font-extrabold uppercase tracking-[0.16em] text-muted">{(t as any).homeQuick}</h2>
      <ul className="grid grid-cols-2 gap-2 sm:grid-cols-3">
        {actions.map((a) => (
          <li key={a.href}>
            <Link href={a.href} className="flex min-h-16 items-center gap-3 rounded-[18px] border border-border bg-surface px-3 py-3 font-semibold shadow-[var(--rim)] hover:bg-surface-2">
              <span aria-hidden className="grid h-10 w-10 shrink-0 place-items-center rounded-full well text-text"><a.icon className="h-5 w-5" /></span>
              <span className="min-w-0 leading-snug">{a.label}</span>
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );

  const askBar = (
    <form className="home-askbar" onSubmit={(e) => { e.preventDefault(); askWith(typed.trim() || undefined); }}>
      <label htmlFor="home-ask" className="sr-only">{(t as any).homeAskHint}</label>
      <input id="home-ask" className="home-askbar-input" value={typed} onChange={(e) => setTyped(e.target.value)}
        placeholder={(t as any).homeAskHint} />
      <Link href="/medicines/rx" className="home-askbar-btn" aria-label={(t as any).quickScan}><Camera className="h-5 w-5" /></Link>
      <button type="submit" className="home-askbar-mic" aria-label={(t as any).navAsk}><Mic className="h-5 w-5" /></button>
      <p className="home-askbar-try">
        <button type="button" onClick={() => askWith(chip.complaint)} className="text-[0.875rem] text-muted">
          <span className="me-1 opacity-70">{(t as any).homeTryPrefix}</span>
          “{hintLabel}”
        </button>
      </p>
    </form>
  );

  return (
    <div className="stage-page today-page mx-auto max-w-3xl desk:max-w-[1200px]">
      <p className="text-[0.75rem] font-extrabold uppercase tracking-[0.16em] text-muted">{kicker}</p>
      <h1 className="home-prompt display mt-1 text-[2rem] leading-tight sm:text-[2.4rem]">{accentWord(prompt, accent)}</h1>

      <div className="mt-6 grid gap-8 lg:grid-cols-12 lg:items-start">
        <div className="lg:col-span-6">
          <button type="button" onClick={() => askWith()} className="mx-auto block w-full max-w-[420px] cursor-pointer border-0 bg-transparent p-0"
            aria-label={(t as any).navAsk}>
            <OrbSlot placement="hero" className="my-2" />
          </button>
          {askBar}
        </div>
        <div className="space-y-8 lg:col-span-6">
          {todayBlock}
          {quickBlock}
        </div>
      </div>
    </div>
  );
}
