"use client";

import { tx, useI18n } from "@/lib/i18n";
import { Check } from "lucide-react";
import { usePrefs, type PaletteId } from "@/lib/prefs";

const PALETTES: { id: PaletteId; name: string; blurb: string; bg: string; acc: string; iris: string; surface: string }[] = [
  { id: "original", name: "Original Logo", blurb: "Navy, teal and leaf green, straight from the logo", bg: "#F4F7F4", acc: "#5CB8BA", iris: "#8BC34A", surface: "#FFFFFF" },
  { id: "midnight", name: "Midnight Clinic", blurb: "Inky navy with an aqua glow, dark first", bg: "#070D1F", acc: "#4FD1D9", iris: "#A99CFF", surface: "#121A33" },
  { id: "ocean", name: "Ocean Mist", blurb: "Cool blue-grey glass, quiet and airy", bg: "#E8EEF3", acc: "#5A8FB8", iris: "#7FCAD6", surface: "#FFFFFF" },
  { id: "wellness", name: "Soft Wellness", blurb: "Warm cream, sage and peach", bg: "#F7F1E8", acc: "#5BA89A", iris: "#F2B08A", surface: "#FFFCF7" },
];

/** Visual colourway picker with live swatches and a circular-reveal theme switch. */
export function PalettePicker({ className = "" }: { className?: string }) {
  const { t } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  const current = (prefs.palette || "midnight") as PaletteId;

  const pick = (id: PaletteId, ev: React.MouseEvent) => {
    if (id === current) return;
    const reduce = document.documentElement.getAttribute("data-motion") === "reduce"
      || !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    const apply = () => setPrefs({ palette: id });
    if (reduce || document.hidden || typeof document.startViewTransition !== "function") { apply(); return; }
    const x = ev.clientX, y = ev.clientY;
    const r = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
    const vt = document.startViewTransition(apply);
    vt.ready.then(() => {
      document.documentElement.animate(
        { clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${r}px at ${x}px ${y}px)`] },
        { duration: 520, easing: "cubic-bezier(0.32, 0.72, 0, 1)", pseudoElement: "::view-transition-new(root)" },
      );
    }).catch(() => {});
  };

  return (
    <div className={`grid grid-cols-1 gap-3 sm:grid-cols-2 ${className}`} role="radiogroup" aria-label={t.theme}>
      {PALETTES.map((p) => {
        const on = current === p.id;
        return (
          <button key={p.id} type="button" role="radio" aria-checked={on} onClick={(e) => pick(p.id, e)}
            className={`overflow-hidden rounded-[20px] border-2 text-start shadow-[var(--rim)] ${on ? "border-brand" : "border-border hover:border-border-input"}`}>
            <span className="relative block aspect-[16/10] p-3" style={{ background: p.bg }} aria-hidden>
              <span className="absolute start-3 top-3 h-10 w-10 rounded-full opacity-90" style={{ background: p.acc }} />
              <span className="absolute start-8 top-5 h-8 w-8 rounded-full opacity-80" style={{ background: p.iris }} />
              <span className="absolute bottom-3 start-3 end-3 h-6 rounded-full" style={{ background: p.surface, boxShadow: "inset 0 0 0 1px rgb(0 0 0 / 8%)" }} />
              {on && <span className="absolute end-2 top-2 grid h-6 w-6 place-items-center rounded-full bg-brand text-brand-ink"><Check className="h-4 w-4" strokeWidth={3} /></span>}
            </span>
            <span className="block bg-surface px-3 py-2">
              <span className="block font-semibold">{tx(t, p.name)}</span>
              <span className="block text-[0.8125rem] text-muted">{tx(t, p.blurb)}</span>
            </span>
          </button>
        );
      })}
    </div>
  );
}
