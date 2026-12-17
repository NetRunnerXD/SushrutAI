"use client";

import { Loader2, MessageCircle, Send } from "lucide-react";
import Link from "next/link";
import { useRef, useState } from "react";
import { askHref } from "@/components/AskAbout";
import { Banner } from "@/components/ui/Trust";
import { ApiError, api } from "@/lib/api";
import { useI18n } from "@/lib/i18n";

type Turn = { role: "user" | "assistant"; content: string; red?: boolean };

/** Questions about one checked record, answered on the page: one-tap questions made for this record, or the person's
 *  own. The record's facts (and a prescription's prices) go with each question (POST /me/readout/ask). */
export function AskRecord({ refId, label, questions, title }: { refId: string; label: string; questions: string[]; title: string }) {
  const { t, lang } = useI18n();
  const [turns, setTurns] = useState<Turn[]>([]);
  const [q, setQ] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const end = useRef<HTMLDivElement>(null);
  const asked = new Set(turns.filter((x) => x.role === "user").map((x) => x.content));

  async function ask(question: string) {
    const text = question.trim();
    if (!text || busy) return;
    setErr(null);
    setBusy(true);
    setQ("");
    const history = turns.map(({ role, content }) => ({ role, content }));
    setTurns((x) => [...x, { role: "user", content: text }]);
    try {
      const r = await api<{ reply: string; red_flag?: boolean }>("/me/readout/ask", { method: "POST",
        body: JSON.stringify({ ref: refId, question: text, lang, history }) }, true, true);
      setTurns((x) => [...x, { role: "assistant", content: r.reply, red: !!r.red_flag }]);
    } catch (e) {
      setErr(e instanceof ApiError && e.status === 503 ? t.roAskBusy : e instanceof ApiError && e.status === 404 ? t.roNotReady : t.roAskFailed);
      setTurns((x) => x.slice(0, -1));
      setQ(text);
    } finally {
      setBusy(false);
      requestAnimationFrame(() => end.current?.scrollIntoView({ behavior: "smooth", block: "nearest" }));
    }
  }

  return (
    <section aria-label={title} className="space-y-3 rounded-[16px] border-[1.5px] border-border bg-surface p-3 shadow-[var(--rim)] sm:p-4">
      <h2 className="flex items-center gap-2 font-bold"><MessageCircle aria-hidden className="h-5 w-5 text-muted" />{title}</h2>
      {questions.some((x) => !asked.has(x)) && (
        <div className="flex flex-wrap gap-1.5">
          {questions.filter((x) => !asked.has(x)).map((x) => (
            <button key={x} type="button" disabled={busy} onClick={() => ask(x)}
              className="inline-flex min-h-11 items-center rounded-full border-[1.5px] border-info/50 bg-surface px-3 text-start text-[0.9375rem] font-semibold text-info hover:bg-info-soft disabled:opacity-50">{x}</button>
          ))}
        </div>
      )}
      {turns.length > 0 && (
        <ol aria-live="polite" className="space-y-2">
          {turns.map((x, i) => (
            <li key={i} className={x.role === "user" ? "flex justify-end" : ""}>
              {x.role === "user"
                ? <p className="max-w-[85%] rounded-[14px] bg-brand-soft px-3 py-2"><span className="sr-only">{t.roYou}: </span>{x.content}</p>
                : x.red ? <Banner tone="danger"><p className="whitespace-pre-line">{x.content}</p></Banner>
                  : <p className="whitespace-pre-line rounded-[14px] bg-surface-2 px-3 py-2 leading-relaxed">{x.content}</p>}
            </li>
          ))}
        </ol>
      )}
      {busy && <p role="status" className="flex items-center gap-2 text-muted"><Loader2 aria-hidden className="h-4 w-4 animate-spin" />{t.thinking}</p>}
      {err && <Banner tone="warning">{err}</Banner>}
      <form onSubmit={(e) => { e.preventDefault(); ask(q); }} className="flex gap-2">
        <label className="sr-only" htmlFor={`ask-${refId}`}>{t.roAskPlaceholder}</label>
        <input id={`ask-${refId}`} className="input min-h-12 flex-1" value={q} maxLength={2000} onChange={(e) => setQ(e.target.value)} placeholder={t.roAskPlaceholder} />
        <button className="btn btn-primary" disabled={busy || !q.trim()}><Send aria-hidden className="h-5 w-5" /><span className="sr-only sm:not-sr-only">{t.roAskSend}</span></button>
      </form>
      <div ref={end} className="flex flex-wrap items-center justify-between gap-2 text-[0.8125rem] text-muted">
        <p>{t.roAskNote}</p>
        <Link href={askHref(refId, label)} className="font-semibold text-info underline">{t.roAskInChat}</Link>
      </div>
    </section>
  );
}
