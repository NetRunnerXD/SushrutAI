/** Neural seed (O5) — canvas rAF renderer, no React. Ported from the Orb Stage concept / brand/v2 orbs. */

export type OrbVisualState = "idle" | "listening" | "thinking" | "speaking" | "interrupted" | "error" | "waking";

const TAU = Math.PI * 2;

function hexToRgb(hex: string): [number, number, number] {
  const h = hex.replace("#", "").trim();
  const full = h.length === 3 ? h.split("").map((c) => c + c).join("") : h;
  return [parseInt(full.slice(0, 2), 16), parseInt(full.slice(2, 4), 16), parseInt(full.slice(4, 6), 16)];
}
const rgba = (c: [number, number, number], a: number) => `rgba(${c[0] | 0},${c[1] | 0},${c[2] | 0},${a})`;
const lerpC = (a: [number, number, number], b: [number, number, number], t: number): [number, number, number] => [
  a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t,
];

export type OrbColors = {
  navy: [number, number, number]; teal: [number, number, number]; aqua: [number, number, number];
  aquaL: [number, number, number]; leaf: [number, number, number]; leafL: [number, number, number];
  blue: [number, number, number]; white: [number, number, number];
};

export function readOrbColors(el?: Element | null): OrbColors {
  const s = getComputedStyle((el as Element) || document.documentElement);
  const v = (n: string, fb: string) => (s.getPropertyValue(n).trim() || fb);
  const rgb = (n: string, fb: string) => {
    const raw = v(n, fb);
    if (raw.startsWith("#")) return hexToRgb(raw);
    const m = raw.match(/(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
    return m ? [+m[1], +m[2], +m[3]] as [number, number, number] : hexToRgb(fb);
  };
  return {
    navy: rgb("--text", "#1B2D5A"),
    teal: rgb("--brand", "#23767D"),
    aqua: rgb("--orb1", "#5CB8BA"),
    aquaL: rgb("--brand-strong", "#8FD0D0"),
    leaf: rgb("--iris", "#2F7A23"),
    leafL: rgb("--orb2", "#8BC34A"),
    blue: rgb("--orb3", "#3C6E9E"),
    white: [255, 255, 255],
  };
}

const PTS: [number, number, number][] = [];
{
  const n = 54;
  for (let i = 0; i < n; i++) {
    const y = 1 - 2 * (i + 0.5) / n, rad = Math.sqrt(Math.max(0, 1 - y * y)), th = i * 2.39996;
    PTS.push([Math.cos(th) * rad, y, Math.sin(th) * rad]);
  }
}
const EDG: [number, number][] = [];
for (let i = 0; i < PTS.length; i++) {
  for (let j = i + 1; j < PTS.length; j++) {
    const d = Math.hypot(PTS[i][0] - PTS[j][0], PTS[i][1] - PTS[j][1], PTS[i][2] - PTS[j][2]);
    if (d < 0.52) EDG.push([i, j]);
  }
}

export function simOrbLevel(state: OrbVisualState, t: number): number {
  if (state === "speaking") {
    return 0.25 + 0.6 * Math.abs(Math.sin(t * 5.3)) * (0.55 + 0.45 * Math.abs(Math.sin(t * 1.7 + 1)));
  }
  if (state === "listening" || state === "interrupted") {
    const env = Math.abs(Math.sin(t * 7.1)) * Math.abs(Math.sin(t * 2.3));
    const flutter = 0.5 + 0.5 * Math.sin(t * 13.7 + 0.4) * Math.sin(t * 3.1);
    return 0.12 + 0.55 * env * flutter;
  }
  if (state === "thinking") return 0.1 + 0.12 * (0.5 + 0.5 * Math.sin(t * 2.15));
  if (state === "waking") return 0.06 + 0.1 * (0.5 + 0.5 * Math.sin(t * 1.35));
  if (state === "error") return 0.08 + 0.1 * Math.abs(Math.sin(t * 4));
  return 0;
}

function halo(g: CanvasRenderingContext2D, r: number, core: number, t: number, c: [number, number, number], state: OrbVisualState) {
  for (let k = 0; k < 3; k++) {
    const p = ((t / 6) + k / 3) % 1;
    const inward = state === "listening" || state === "thinking" || state === "interrupted";
    const rr = inward ? core * (1.9 - 0.75 * p) : core * (1.12 + 0.75 * p);
    const al = inward ? 0.35 * p : 0.32 * (1 - p);
    if (rr < r) {
      g.strokeStyle = rgba(c, al * (state === "thinking" ? 0.85 : 1));
      g.lineWidth = r * 0.008 + r * 0.01 * (inward ? p : 1 - p);
      g.beginPath();
      g.arc(r, r, rr, 0, TAU);
      g.stroke();
    }
  }
}

function glow(g: CanvasRenderingContext2D, r: number, c: [number, number, number], a: number, rad: number) {
  const gr = g.createRadialGradient(r, r, 0, r, r, rad);
  gr.addColorStop(0, rgba(c, a));
  gr.addColorStop(1, rgba(c, 0));
  g.fillStyle = gr;
  g.fillRect(0, 0, 2 * r, 2 * r);
}

function drawNeural(g: CanvasRenderingContext2D, S: number, state: OrbVisualState, t: number, C: OrbColors, lv: number) {
  const r = S / 2;
  const listen = state === "listening" || state === "interrupted";
  const think = state === "thinking";
  const speak = state === "speaking";
  const err = state === "error";
  const waking = state === "waking";
  const R = r * 0.5 * (listen ? 0.9 + 0.04 * Math.sin(t * 3) : think || waking ? 0.88 + 0.03 * Math.sin(t * 1.25) : 1) * (1 + 0.08 * lv);
  const ry = t * (speak ? 0.55 : waking ? 0.14 : think ? 0.18 : err ? 0.45 : 0.3);
  const rx = 0.35;
  const accent = err ? C.leaf /* will be shifted by caller */ : think || waking ? C.leaf : C.aqua;
  glow(g, r, accent, (waking ? 0.12 : 0.22) + 0.2 * lv, r);
  halo(g, r, R, t, think || waking ? C.leaf : err ? C.leaf : C.teal, waking ? "thinking" : state);
  const wakeLit = waking ? Math.min(1, 0.06 + t / 22) : 1;

  const P = PTS.map(([x, y, z], i) => {
    const pul = 1 + (speak ? 0.09 * lv * Math.sin(t * 9 + i) : think ? 0.04 * Math.sin(t * 3 + i) : 0);
    let X = x * Math.cos(ry) + z * Math.sin(ry), Z = -x * Math.sin(ry) + z * Math.cos(ry);
    let Y = y * Math.cos(rx) - Z * Math.sin(rx);
    Z = y * Math.sin(rx) + Z * Math.cos(rx);
    return [r + X * R * pul, r + Y * R * pul, Z] as [number, number, number];
  });

  EDG.forEach(([i, j], k) => {
    const z = (P[i][2] + P[j][2]) / 2;
    const edgeOn = !waking || (i / Math.max(1, PTS.length - 1) <= wakeLit && j / Math.max(1, PTS.length - 1) <= wakeLit);
    g.strokeStyle = rgba(think || waking ? C.leaf : C.teal, (edgeOn ? 1 : 0.15) * (0.2 + 0.5 * (z + 1) / 2) * (waking ? 0.7 : 1));
    g.lineWidth = r * 0.009;
    g.beginPath();
    g.moveTo(P[i][0], P[i][1]);
    g.lineTo(P[j][0], P[j][1]);
    g.stroke();
    const pulse = state !== "idle" && state !== "waking" && k % 7 === Math.floor(t * (think ? 2.2 : 4)) % 7;
    if (pulse) {
      const p = (t * (think ? 0.85 : 1.6) + k * 0.13) % 1;
      g.fillStyle = rgba(think ? C.leaf : C.leafL, 0.9);
      g.beginPath();
      g.arc(P[i][0] + (P[j][0] - P[i][0]) * p, P[i][1] + (P[j][1] - P[i][1]) * p, r * 0.012, 0, TAU);
      g.fill();
    }
  });

  P.map((p, i) => [p, i] as const).sort((a, b) => a[0][2] - b[0][2]).forEach(([p, i]) => {
    const s = (p[2] + 1) / 2;
    const c = i % 9 === 0 ? C.leafL : i % 3 === 0 ? C.navy : (think && i % 5 === 0 ? C.leaf : C.aqua);
    const nodeOn = !waking || i / Math.max(1, P.length - 1) <= wakeLit;
    g.fillStyle = rgba(c, (nodeOn ? 1 : 0.18) * (0.35 + 0.65 * s));
    g.beginPath();
    g.arc(p[0], p[1], r * (0.018 + 0.03 * s), 0, TAU);
    g.fill();
  });

  g.fillStyle = rgba(C.aquaL, 0.5 + 0.3 * lv);
  g.beginPath();
  g.arc(r, r, r * (0.05 + 0.03 * lv), 0, TAU);
  g.fill();
}

function fitCanvas(cv: HTMLCanvasElement) {
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const css = cv.clientWidth || Math.round(cv.getBoundingClientRect().width) || 280;
  const S = Math.max(2, Math.round(css * dpr));
  if (cv.width !== S || cv.height !== S) { cv.width = S; cv.height = S; }
  return S;
}

function reducedMotion(): boolean {
  if (typeof document !== "undefined" && document.documentElement.getAttribute("data-motion") === "reduce") return true;
  return typeof window !== "undefined" && !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
}

export type OrbHandle = {
  setState: (s: OrbVisualState) => void;
  getState: () => OrbVisualState;
  refreshColors: () => void;
  destroy: () => void;
};

export function mountOrb(canvas: HTMLCanvasElement, opts: {
  state?: OrbVisualState;
  getLevel?: (t: number, state: OrbVisualState) => number;
} = {}): OrbHandle {
  let state: OrbVisualState = opts.state || "idle";
  let target = readOrbColors(canvas);
  let current = { ...target };
  let mix = 1;
  let running = true;
  const t0 = performance.now();
  const frozenT: Record<string, number> = { idle: 2.2, listening: 2.9, thinking: 3.1, speaking: 3.35, interrupted: 2.7, error: 1.8, waking: 4.4 };

  function colorsNow(): OrbColors {
    const t = mix;
    const keys = Object.keys(target) as (keyof OrbColors)[];
    const out = {} as OrbColors;
    for (const k of keys) out[k] = lerpC(current[k], target[k], t);
    return out;
  }

  function frame(now: number) {
    if (!running) return;
    const reduced = reducedMotion();
    const S = fitCanvas(canvas);
    const g = canvas.getContext("2d");
    if (!g) return;
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.clearRect(0, 0, S, S);
    if (mix < 1) mix = Math.min(1, mix + 0.045);
    const t = reduced ? (frozenT[state] || 2.2) : (now - t0) / 1000;
    const C = colorsNow();
    const lv = opts.getLevel ? opts.getLevel(t, state) : simOrbLevel(state, t);
    drawNeural(g, S, state, t, C, Math.max(0, Math.min(1, lv)));
    if (!reduced) requestAnimationFrame(frame);
  }
  requestAnimationFrame(frame);

  return {
    setState(s) {
      if (s === state) return;
      current = colorsNow();
      state = s;
      canvas.dataset.state = s;
      target = readOrbColors(canvas);
      mix = 0;
      if (reducedMotion()) requestAnimationFrame(frame);
    },
    getState: () => state,
    refreshColors() { current = colorsNow(); target = readOrbColors(canvas); mix = 0; if (reducedMotion()) requestAnimationFrame(frame); },
    destroy() { running = false; },
  };
}
