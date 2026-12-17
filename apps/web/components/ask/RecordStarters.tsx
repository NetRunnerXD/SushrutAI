"use client";

/* The chat's opening screen: up to three things from the person's own record to ask about (their newest sugar
 * reading, their newest checked prescription, their blood pressure this month). Each row asks a plain question
 * that the chat answers from the record. With nothing on record, three general record questions are offered. */

import { Activity, Droplet, Pill } from "lucide-react";
import { useEffect, useMemo, useState } from "react";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";

type Vital = { type: string; value: number; unit: string; measured_at: string };
type Row = { key: string; tone: "warn" | "iris" | "brand"; Icon: typeof Pill; title: string; sub: string; q: string };

// Normal ranges for the readings people log at home (low, high); null means no limit on that side.
const RANGE: Record<string, [number | null, number | null]> = {
  glucose_f: [70, 99], glucose_pp: [null, 140], glucose_r: [null, 140], hr: [60, 100], spo2: [95, 100],
};
const SUGARS = ["glucose_f", "glucose_pp", "glucose_r"];
const OTHER = ["weight", "hr", "spo2", "temp"];

export function RecordStarters({ onAsk }: { onAsk: (q: string) => void }) {
  const { t, lang } = useI18n();
  const tt = (k: string, fb: string) => ((t as any)[k] as string | undefined) ?? fb;
  const [vitals, setVitals] = useState<Vital[] | null>(null);
  const [rxs, setRxs] = useState<any[] | null>(null);
  useEffect(() => {
    api<Vital[]>("/me/vitals").then((v) => setVitals(Array.isArray(v) ? v : [])).catch(() => setVitals([]));
    api<any[]>("/prescriptions").then((r) => setRxs((Array.isArray(r) ? r : []).filter((x) => x.status === "confirmed"))).catch(() => setRxs([]));
  }, []);
  const day = useMemo(() => {
    const f = new Intl.DateTimeFormat(bcp47(lang), { day: "numeric", month: "short" });
    return (s?: string) => { if (!s) return ""; const d = new Date(s); return isNaN(+d) ? s : f.format(d); };
  }, [lang]);

  const rows = useMemo(() => {
    const out: Row[] = [];
    const newest = (types: string[]) => (vitals ?? []).filter((v) => types.includes(v.type))
      .sort((a, b) => (a.measured_at < b.measured_at ? 1 : -1))[0];
    const reading = newest(SUGARS) ?? newest(OTHER);
    if (reading) {
      const name = tt(`recM_${reading.type}`, reading.type);
      const [lo, hi] = RANGE[reading.type] ?? [null, null];
      const state = hi != null && reading.value > hi ? tt("recHigh", "Above normal")
        : lo != null && reading.value < lo ? tt("recLow", "Below normal") : "";
      out.push({
        key: "reading", tone: "warn", Icon: Droplet,
        title: fill(tt("recStartReading", "{name} was {value} on {date}"), { name, value: `${reading.value} ${reading.unit}`, date: day(reading.measured_at) }),
        sub: [state, tt("recStartAsk", "ask about it")].filter(Boolean).join(" · "),
        q: fill(tt("recSendWhat", "What was my {name}?"), { name: name.toLowerCase() }),
      });
    }
    const rx = [...(rxs ?? [])].sort((a, b) => ((a.date || a.created_at) < (b.date || b.created_at) ? 1 : -1))[0];
    if (rx) {
      const n = (rx.medications ?? []).length;
      out.push({
        key: "rx", tone: "iris", Icon: Pill,
        title: fill(tt("recStartRx", "Prescription from {date}"), { date: day(rx.date || rx.created_at) }),
        sub: [n ? fill(tt("recStartMeds", "{n} medicines"), { n }) : "", tt("recStartRxQ", "how do I take them?")].filter(Boolean).join(" · "),
        q: tt("recQRx", "What did the doctor give me last time?"),
      });
    }
    const month = Date.now() - 30 * 86_400_000;
    const bp = (vitals ?? []).filter((v) => v.type === "bp_sys" && +new Date(v.measured_at) >= month).length;
    if (bp > 0) {
      out.push({
        key: "bp", tone: "brand", Icon: Activity,
        title: fill(tt("recStartBp", "Blood pressure: {n} readings this month"), { n: bp }),
        sub: tt("recStartBpQ", "How has it changed?"),
        q: tt("recQBp", "How has my BP changed?"),
      });
    }
    return out;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [vitals, rxs, t, day]);

  if (vitals === null || rxs === null) return null;
  return (
    <section className="rc-starters" aria-label={tt("recStarters", "From your records")}>
      <h2 className="rc-starters-title">{tt("recStarters", "From your records")}</h2>
      {rows.length ? (
        <div className="rc-start-list">
          {rows.map(({ key, tone, Icon, title, sub, q }) => (
            <button key={key} type="button" className="rc-start" onClick={() => onAsk(q)}>
              <span aria-hidden className="rc-start-icon" data-tone={tone}><Icon className="h-5 w-5" /></span>
              <span className="rc-start-text"><span className="rc-start-title">{title}</span><span className="rc-start-sub">{sub}</span></span>
            </button>
          ))}
        </div>
      ) : (
        <div className="rc-chips is-center">
          {[tt("recQSugar", "What was my last sugar reading?"), tt("recQBp", "How has my BP changed?"), tt("recQRx", "What did the doctor give me last time?")]
            .map((q) => <button key={q} type="button" className="rc-chip" onClick={() => onAsk(q)}>{q}</button>)}
        </div>
      )}
    </section>
  );
}
