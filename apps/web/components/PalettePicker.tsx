"use client";

import { usePrefs, type PaletteId } from "@/lib/prefs";

const PALETTES: { id: PaletteId; name: string; bg: string; acc: string; iris: string }[] = [
  { id: "midnight", name: "Midnight Clinic", bg: "#070D1F", acc: "#4FD1D9", iris: "#A99CFF" },
  { id: "original", name: "Original Logo", bg: "#0B1530", acc: "#5CB8BA", iris: "#8BC34A" },
  { id: "ocean", name: "Ocean Mist", bg: "#0F161C", acc: "#8CC3EE", iris: "#7FCAD6" },
  { id: "wellness", name: "Soft Wellness", bg: "#0E1726", acc: "#6FD0C8", iris: "#F2B08A" },
];

/** Visual colourway picker. Changing a chip updates data-palette and the token crossfade. */
export function PalettePicker({ className = "" }: { className?: string }) {
  const { prefs, setPrefs } = usePrefs();
  const current = (prefs.palette || "midnight") as PaletteId;
  return (
    <div className={`palette-row ${className}`} role="radiogroup" aria-label="Colour">
      {PALETTES.map((p) => {
        const on = current === p.id;
        return (
          <button key={p.id} type="button" role="radio" aria-checked={on} onClick={() => setPrefs({ palette: p.id })}
            className={`palette-swatch ${on ? "is-on" : ""}`} title={p.name}>
            <span className="palette-dots" aria-hidden>
              <i style={{ background: p.bg }} />
              <i style={{ background: p.acc }} />
              <i style={{ background: p.iris }} />
            </span>
            <span className="palette-name">{p.name}</span>
          </button>
        );
      })}
    </div>
  );
}
