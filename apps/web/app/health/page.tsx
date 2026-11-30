"use client";

import { ChevronRight, HeartPulse, History, MessageCircle, Syringe } from "lucide-react";
import Link from "next/link";
import { Suspense, useEffect, useState } from "react";
import { RecordsWorkspace } from "@/components/records/RecordsWorkspace";
import { PageTitle } from "@/components/ui/Card";
import { api } from "@/lib/api";
import { formatChatDate } from "@/lib/safe";
import { useI18n } from "@/lib/i18n";

type Chat = { id: string; title: string; updated_at: string; count?: number };

function HealthHome() {
  const { t, lang } = useI18n();
  const [chats, setChats] = useState<Chat[] | null>(null);
  const [vitals, setVitals] = useState<Record<string, any>>({});
  useEffect(() => {
    api<Chat[]>("/chat/sessions").then((rows) => setChats(rows.slice(0, 8))).catch(() => setChats([]));
    api<any[]>("/me/vitals").then((vs) => {
      const latest: Record<string, any> = {};
      for (const v of vs) latest[v.type] = v;
      setVitals(latest);
    }).catch(() => {});
  }, []);

  const bp = vitals.bp_sys && vitals.bp_dia ? `${vitals.bp_sys.value}/${vitals.bp_dia.value}` : null;
  const bits = [
    bp && `BP ${bp}`,
    vitals.weight && `${vitals.weight.value} kg`,
    vitals.glucose_f && `Sugar ${vitals.glucose_f.value}`,
  ].filter(Boolean) as string[];

  return (
    <div className="stage-page mx-auto max-w-6xl space-y-6">
      <PageTitle sub={(t as any).healthSummary}>{(t as any).healthTitle}</PageTitle>

      {bits.length > 0 && (
        <p className="rounded-[18px] border border-border bg-surface px-4 py-3 text-[0.975rem] shadow-[var(--rim)]">
          {bits.join(" · ")}
        </p>
      )}

      <ul className="grid grid-cols-3 gap-2">
        {[
          { href: "/ask", icon: MessageCircle, label: (t as any).healthTalk },
          { href: "/history", icon: History, label: (t as any).quickHistory },
          { href: "/me/care", icon: Syringe, label: (t as any).quickCare },
        ].map((x) => (
          <li key={x.href}>
            <Link href={x.href} className="flex min-h-16 flex-col items-center justify-center gap-1 rounded-[18px] border border-border bg-surface px-2 py-3 text-center text-[0.875rem] font-semibold shadow-[var(--rim)] hover:bg-surface-2">
              <x.icon aria-hidden className="h-5 w-5" />{x.label}
            </Link>
          </li>
        ))}
      </ul>

      <section aria-labelledby="consults-h" className="space-y-3">
        <h2 id="consults-h" className="text-[0.75rem] font-extrabold uppercase tracking-[0.16em] text-muted">{(t as any).lastConsults}</h2>
        {chats === null ? <div className="skeleton h-24" /> : chats.length === 0 ? (
          <p className="rounded-[16px] border border-border bg-surface p-4 text-muted">{(t as any).noConsults}</p>
        ) : (
          <ul className="divide-y divide-border overflow-hidden rounded-[18px] border border-border bg-surface shadow-[var(--rim)]">
            {chats.map((c) => (
              <li key={c.id}>
                <Link href={`/ask?session=${c.id}`} className="flex min-h-14 items-center gap-3 px-4 py-3 hover:bg-surface-2">
                  <HeartPulse aria-hidden className="h-5 w-5 shrink-0 text-muted" />
                  <span className="min-w-0 flex-1">
                    <span className="block truncate font-semibold">{c.title || (t as any).navAsk}</span>
                    <span className="block text-[0.8125rem] text-muted">{formatChatDate(c, lang)}</span>
                  </span>
                  <span className="text-[0.875rem] font-semibold text-info">{(t as any).continueConsult}</span>
                  <ChevronRight aria-hidden className="h-5 w-5 text-muted" />
                </Link>
              </li>
            ))}
          </ul>
        )}
      </section>

      <RecordsWorkspace embedded />
    </div>
  );
}

export default function HealthPage() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><HealthHome /></Suspense>;
}
