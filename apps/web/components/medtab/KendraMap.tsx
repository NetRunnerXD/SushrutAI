"use client";

import { Cross } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { useI18n } from "@/lib/i18n";

/** A small street map with the person and one Kendra, built from OpenStreetMap tiles (no map library). The zoom is
 *  the closest one that fits both points; a line joins them. The route itself opens in the map app (Directions). */
const TILE = 256;
const px = (lat: number, lon: number, z: number) => {
  const n = TILE * 2 ** z, s = Math.sin((lat * Math.PI) / 180);
  return { x: ((lon + 180) / 360) * n, y: (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n };
};

export function KendraMap({ you, to }: { you: { lat: number; lon: number }; to: { lat: number; lon: number } }) {
  const { t } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ w: 0, h: 0 });
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    const ro = new ResizeObserver(() => setSize({ w: el.clientWidth, h: el.clientHeight }));
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  const { w, h } = size;
  let view: null | { z: number; ox: number; oy: number } = null;
  if (w > 0 && h > 0) {
    for (let z = 17; z >= 3; z--) {
      const a = px(you.lat, you.lon, z), b = px(to.lat, to.lon, z);
      if (Math.abs(a.x - b.x) <= w * 0.62 && Math.abs(a.y - b.y) <= h * 0.5) {
        view = { z, ox: (a.x + b.x) / 2 - w / 2, oy: (a.y + b.y) / 2 - h / 2 };
        break;
      }
    }
  }
  const tiles: { x: number; y: number; key: string; src: string }[] = [];
  let A = { x: 0, y: 0 }, B = { x: 0, y: 0 };
  if (view) {
    const { z, ox, oy } = view;
    const n = 2 ** z;
    for (let ty = Math.floor(oy / TILE); ty * TILE < oy + h; ty++) {
      for (let tx = Math.floor(ox / TILE); tx * TILE < ox + w; tx++) {
        if (ty < 0 || ty >= n) continue;
        const wx = ((tx % n) + n) % n;
        tiles.push({ x: tx * TILE - ox, y: ty * TILE - oy, key: `${z}/${tx}/${ty}`, src: `https://tile.openstreetmap.org/${z}/${wx}/${ty}.png` });
      }
    }
    const a = px(you.lat, you.lon, z), b = px(to.lat, to.lon, z);
    A = { x: a.x - ox, y: a.y - oy };
    B = { x: b.x - ox, y: b.y - oy };
  }
  return (
    <div ref={box} className="mt-map" role="img" aria-label="Map">
      {tiles.map((tl) => (
        // eslint-disable-next-line @next/next/no-img-element
        <img key={tl.key} src={tl.src} alt="" width={TILE} height={TILE} draggable={false} className="mt-map-tile"
          onError={(e) => { e.currentTarget.style.visibility = "hidden"; }}
          style={{ transform: `translate(${tl.x}px, ${tl.y}px)` }} />
      ))}
      {view && (
        <svg className="mt-map-over" width={w} height={h} aria-hidden>
          <line x1={A.x} y1={A.y} x2={B.x} y2={B.y} className="mt-map-route" />
          <circle cx={A.x} cy={A.y} r="14" className="mt-map-you-halo" />
          <circle cx={A.x} cy={A.y} r="7" className="mt-map-you" />
        </svg>
      )}
      {view && (
        <span className="mt-map-pin" style={{ left: B.x, top: B.y }} aria-hidden>
          <Cross />
        </span>
      )}
      <span className="mt-map-credit">{t.mtab.mapCredit}</span>
    </div>
  );
}
