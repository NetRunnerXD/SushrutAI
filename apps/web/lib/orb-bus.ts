/** Tiny bus so the persistent orb can read mic/playback level and state without remounting. */
import type { OrbVisualState } from "./neural-orb";
import { simOrbLevel } from "./neural-orb";

export type OrbPlacement = "hero" | "dock" | "gate" | "hidden";

const EVT = "sushrut:orb";

type Payload = { state?: OrbVisualState; placement?: OrbPlacement };

let levelFn: ((t: number, state: OrbVisualState) => number) | null = null;
let state: OrbVisualState = "idle";
let placement: OrbPlacement = "hidden";

export function setOrbLevelSource(fn: ((t: number, state: OrbVisualState) => number) | null) {
  levelFn = fn;
}

export function readOrbLevel(t: number, s: OrbVisualState): number {
  try {
    const v = levelFn?.(t, s);
    if (typeof v === "number" && Number.isFinite(v)) return Math.max(0, Math.min(1, v));
  } catch { /* fall through */ }
  return simOrbLevel(s, t);
}

export function publishOrb(p: Payload) {
  if (p.state) state = p.state;
  if (p.placement) placement = p.placement;
  if (typeof window !== "undefined") window.dispatchEvent(new CustomEvent(EVT, { detail: { state, placement } }));
}

export function getOrbSnapshot() { return { state, placement }; }

export function onOrb(fn: (p: { state: OrbVisualState; placement: OrbPlacement }) => void) {
  const h = (e: Event) => fn((e as CustomEvent).detail);
  window.addEventListener(EVT, h);
  return () => window.removeEventListener(EVT, h);
}
