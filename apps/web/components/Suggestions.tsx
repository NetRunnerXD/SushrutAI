"use client";

import { useEffect, useRef, useState } from "react";
import { api } from "@/lib/api";
import { asSuggestions } from "@/lib/safe";
import { useI18n } from "@/lib/i18n";
import { SYMPTOM_CHIPS } from "@/lib/symptoms";

type Res = { items: string[]; source: "model" | "rules"; ms: number };

/** Model-written chips already fetched, per language, chat and reply: going back to a chat asks for none again. */
const seen = new Map<string, Res>();

/** Slim "ask next" chips from the person's data and the last answer (GET /chat/suggestions).
 *  Tap = send now. A long-press or right-click puts the text in the box to edit first. */
export function Suggestions({ sessionId, refreshKey, onSend, onEdit, fallbackSymptoms = false }: {
  sessionId: string | null; refreshKey: number; onSend: (q: string) => void; onEdit: (q: string) => void;
  variant?: "row" | "grid";
  fallbackSymptoms?: boolean;
}) {
  const { t, lang } = useI18n();
  const [res, setRes] = useState<Res | null>(null);
  const press = useRef<number | null>(null);
  const [writing, setWriting] = useState(false);
  useEffect(() => {
    let live = true;
    const key = `${lang}|${sessionId ?? ""}|${refreshKey}`;
    const known = seen.get(key);
    if (known) { setRes(known); setWriting(false); return; }
    setRes(null);
    const q = (mode: string) => new URLSearchParams({ lang, mode, ...(sessionId ? { session_id: sessionId } : {}) });
    // Wait a moment first: a new chat id, a finished reply and dev-mode double mounts arrive together, and only
    // the last of them needs chips.
    const timer = window.setTimeout(() => {
      api(`/chat/suggestions?${q("rules")}`).then((raw) => { const r = asSuggestions(raw); if (live) setRes((cur) => cur?.source === "model" ? cur : r); })
        .catch(() => live && setRes((cur) => cur ?? { items: [], source: "rules", ms: 0 }));
      setWriting(true);
      api(`/chat/suggestions?${q("model")}`).then((raw) => {
        const r = asSuggestions(raw);
        if (r.source === "model" && r.items.length) { seen.set(key, r); if (live) setRes(r); }
      }).catch(() => {}).finally(() => live && setWriting(false));
    }, 350);
    return () => { live = false; clearTimeout(timer); };
  }, [sessionId, refreshKey, lang]);

  const personal = res?.items ?? [];
  const symptoms = fallbackSymptoms
    ? SYMPTOM_CHIPS.map((c) => ({ key: c.key, label: (t as any).symptoms?.[c.key] || c.complaint, send: (t as any).symptoms?.[c.key] || c.complaint, Icon: c.icon }))
    : [];
  const items = personal.length
    ? personal.map((q) => ({ key: q, label: q, send: q, Icon: null as null }))
    : symptoms;
  if (!items.length && !writing) return null;

  const startPress = (q: string) => { press.current = window.setTimeout(() => { press.current = -1; onEdit(q); }, 550); };
  const endPress = () => { if (press.current && press.current > 0) clearTimeout(press.current); };

  return (
    <div className="suggest-row" aria-label={t.suggestedForYou} aria-busy={writing || undefined}>
      <div className="suggest-scroller" role="list">
        {!res && !fallbackSymptoms ? [0, 1, 2].map((i) => (
          <span key={i} role="presentation" className="suggest-chip is-skeleton skeleton" />
        )) : items.map((item) => {
          const Icon = item.Icon;
          return (
            <button key={item.key} type="button" role="listitem" className="suggest-chip"
              title={t.editSuggestion}
              onClick={() => { if (press.current === -1) { press.current = null; return; } onSend(item.send); }}
              onPointerDown={() => startPress(item.send)} onPointerUp={endPress} onPointerLeave={endPress}
              onContextMenu={(e) => { e.preventDefault(); onEdit(item.send); }}>
              {Icon ? <Icon aria-hidden className="h-3.5 w-3.5" /> : null}
              {item.label}
            </button>
          );
        })}
      </div>
    </div>
  );
}
