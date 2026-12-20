"use client";

// The server sends keys, dates and numbers; the words are chosen here, so every language gets its own.
import { useMemo } from "react";
import type { NumberPage, Paper, ReadRow } from "@/lib/healthtab";
import { bcp47, fill, useI18n } from "@/lib/i18n";

/** The questions the server suggests, by their English text -> key in htab.askq. */
const ASK_KEYS: Record<string, string> = {
  "Why is it going up?": "up", "What should I eat?": "eat", "Is my medicine working?": "med", "What does this number mean?": "mean",
  "Is my blood pressure okay?": "okBp", "What lowers blood pressure?": "lowBp", "Is my weight healthy?": "okWeight",
  "How can I lose weight safely?": "loseWeight", "Why is my weight changing?": "whyWeight", "Is my pulse normal?": "okPulse",
  "What changes my pulse?": "whyPulse", "When should I worry about my pulse?": "worryPulse", "When should I test again?": "again",
  "When should I see a doctor?": "doctor",
};

export function useWords() {
  const { t, lang } = useI18n();
  return useMemo(() => {
    const h = t.htab;
    const names = h.names as Record<string, string>;
    const loc = `${bcp47(lang)}-u-nu-latn`;
    const day = (iso: string, year = false) => new Date(iso.length === 10 ? `${iso}T12:00:00` : iso)
      .toLocaleDateString(loc, { day: "numeric", month: "short", ...(year || new Date(iso).getFullYear() !== new Date().getFullYear() ? { year: "numeric" } : {}) });
    const month = (iso: string) => new Date(`${iso.slice(0, 10)}T12:00:00`).toLocaleDateString(loc, { month: "long",
      ...(new Date(iso).getFullYear() !== new Date().getFullYear() ? { year: "numeric" } : {}) });
    const name = (key: string, fallback = "") => names[key] ?? fallback;
    return {
      h, lang, day, month, name,
      time: (iso: string) => new Date(iso).toLocaleTimeString(loc, { hour: "numeric", minute: "2-digit" }),
      range: (r: { lo: number | null; hi: number | null }) => (r.lo != null && r.hi != null ? fill(h.normalTo, { a: r.lo, b: r.hi })
        : r.hi != null ? fill(h.normalUnder, { b: r.hi }) : r.lo != null ? fill(h.normalOver, { a: r.lo }) : null),
      ask: (q: string, p: Pick<NumberPage, "key" | "label">) => {
        const k = ASK_KEYS[q];
        const n = name(p.key, p.label);
        if (k) return (h.askq as Record<string, string>)[k] ?? q;
        if (/ okay\?$/.test(q)) return fill(h.askq.ok, { name: n });
        if (/^What does my /.test(q)) return fill(h.askq.whatMean, { name: n });
        if (/^How can I improve /.test(q)) return fill(h.askq.improve, { name: n });
        return q;
      },
      group: (key: string, fallback: string) => (h.groups as Record<string, string>)[key] ?? fallback,
      /** "Normal 70 to 100" on a report's row, from the text the server made. */
      rowRange: (x: ReadRow) => {
        const m = x.range?.match(/^Normal (under |over )?([\d.e+-]+)(?: to ([\d.e+-]+))?$/);
        return !m ? x.range : m[1] === "under " ? fill(h.normalUnder, { b: m[2] }) : m[1] === "over " ? fill(h.normalOver, { a: m[2] })
          : fill(h.normalTo, { a: m[2], b: m[3] });
      },
      rowTag: (x: ReadRow) => (x.tag === "In range" ? h.inRange : x.pct != null ? fill(x.out === "H" ? h.above : h.below, { n: Math.max(x.pct, 1) })
        : x.out === "H" ? h.aboveRange : x.out === "L" ? h.belowRange : x.tag),
      paper: (p: Paper): { title: string; sub: string; status: string | null } => {
        const d = day(p.day, true), n = p.n ?? null;
        const count = (one: string, many: string) => (n === 1 ? one : fill(many, { n: n ?? 0 }));
        if (p.kind === "prescription") return { title: h.addRx, sub: d, status: n == null ? null : count(h.oneMed, h.nMeds) };
        if (p.kind === "scan") return { title: (h.scanWords as Record<string, string>)[p.modality ?? ""] ?? h.addScan, sub: d,
          status: !p.scanned ? null : n ? count(h.oneThing, h.nThings) : h.readByAi };
        return { title: h.addLab, sub: n ? `${d} · ${count(h.oneResult, h.results)}` : d,
          status: !n ? h.notReadYet : p.reviewed === false ? h.checkSave : p.abnormal ? fill(h.outsideShort, { n: p.abnormal }) : h.allInRange };
      },
    };
  }, [t, lang]);
}
