"use client";

import { useEffect, useState } from "react";
import { API, apiRoot, ensureSession } from "@/lib/api";

export const WAKE = {
  skipMs: 800,
  timeoutMs: 90_000,
  ringMs: 45_000,
  pollMin: 1500,
  pollMax: 3000,
  tryMs: 4000,
} as const;

export type WakeStatus = "probing" | "ready" | "timeout" | "offline";
export type WakeStage = "wake" | "knowledge" | "almost" | "longer" | "offline";

export type WakeSnap = {
  ready: boolean;
  skipped: boolean;
  status: WakeStatus;
  stage: WakeStage;
  attempts: number;
  elapsed: number;
  online: boolean;
};

export type WakeOverrides = { force: string; timeoutMs: number };

const listeners = new Set<(s: WakeSnap) => void>();
let started = false;
let timer: number | null = null;
let t0 = 0;
let attempts = 0;
let ready = false;
let skipped = false;
let status: WakeStatus = "probing";
let stop = false;

export function readWakeOverrides(): WakeOverrides {
  try {
    const q = new URLSearchParams(location.search);
    const timeout = Number(q.get("wakeTimeout"));
    return {
      force: (q.get("gate") || "").toLowerCase(),
      timeoutMs: Number.isFinite(timeout) && timeout > 0 ? timeout : WAKE.timeoutMs,
    };
  } catch {
    return { force: "", timeoutMs: WAKE.timeoutMs };
  }
}

function isBrowserOnline() {
  return typeof navigator === "undefined" || navigator.onLine !== false;
}

function snap(): WakeSnap {
  const elapsed = t0 ? Math.max(0, (typeof performance !== "undefined" ? performance.now() : Date.now()) - t0) : 0;
  const online = isBrowserOnline();
  let st: WakeStatus = status;
  if (ready) st = "ready";
  else if (!online) st = "offline";
  const stage = stageFor(elapsed, attempts, st);
  return { ready, skipped, status: st, stage, attempts, elapsed, online };
}

export function stageFor(elapsed: number, tries: number, st: WakeStatus): WakeStage {
  if (st === "offline") return "offline";
  if (st === "timeout" || elapsed >= (typeof window !== "undefined" ? readWakeOverrides().timeoutMs : WAKE.timeoutMs)) return "longer";
  if (elapsed >= 25_000 || tries >= 9) return "almost";
  if (elapsed >= 8_000 || tries >= 3) return "knowledge";
  return "wake";
}

/** Ease the ring toward 90% over ~45s; only a real ready state may complete it. */
export function ringProgress(elapsed: number, isReady: boolean, handoff = 0): number {
  if (isReady) return Math.min(1, 0.9 + 0.1 * Math.min(1, handoff));
  const t = Math.min(1, elapsed / WAKE.ringMs);
  // ease-out cubic toward 90%
  return 0.9 * (1 - Math.pow(1 - t, 3));
}

function emit() {
  const s = snap();
  listeners.forEach((fn) => fn(s));
}

async function probeHealthz(ms = WAKE.tryMs): Promise<boolean> {
  const url = `${apiRoot(API)}/healthz`;
  const once = async (mode: RequestMode): Promise<"ok" | "down" | "cors"> => {
    const ctrl = new AbortController();
    const t = window.setTimeout(() => ctrl.abort(), ms);
    try {
      const r = await fetch(url, { method: "GET", cache: "no-store", signal: ctrl.signal, mode, credentials: "omit" });
      if (mode === "no-cors") return "ok";
      if (r.ok || r.type === "opaque" || r.status === 0) return "ok";
      return "down";
    } catch {
      if (ctrl.signal.aborted) return "down";
      return mode === "cors" ? "cors" : "down";
    } finally {
      window.clearTimeout(t);
    }
  };
  const first = await once("cors");
  if (first === "ok") return true;
  if (first === "cors") return (await once("no-cors")) === "ok";
  return false;
}

function backoff(tryNo: number) {
  const t = WAKE.pollMin + (WAKE.pollMax - WAKE.pollMin) * Math.min(1, (tryNo - 1) / 6);
  return t;
}

async function warmUp() {
  // The landing page only wakes the server (the /healthz polling above); visitors get no guest session until they open the app
  if (location.pathname.startsWith("/landing")) return;
  try { await ensureSession(); } catch { /* health is up; the shell can surface auth errors */ }
}

async function tick(immediate = false) {
  if (stop || ready) return;
  if (!isBrowserOnline()) {
    status = "offline";
    emit();
    timer = window.setTimeout(() => { void tick(true); }, 2000);
    return;
  }
  if (!immediate && attempts > 0) {
    /* scheduled */
  }
  attempts += 1;
  emit();
  const ok = await probeHealthz();
  const elapsed = performance.now() - t0;
  const limit = readWakeOverrides().timeoutMs;
  if (ok) {
    skipped = elapsed <= WAKE.skipMs;
    await warmUp();
    ready = true;
    status = "ready";
    emit();
    return;
  }
  status = elapsed >= limit ? "timeout" : "probing";
  emit();
  if (stop || ready) return;
  timer = window.setTimeout(() => { void tick(true); }, backoff(attempts));
}

export function startBackendProbe() {
  if (started || typeof window === "undefined") return;
  started = true;
  t0 = performance.now();
  const force = readWakeOverrides().force;
  if (force === "timeout") {
    status = "timeout";
    attempts = 12;
    t0 = performance.now() - 95_000;
    emit();
    return;
  }
  if (force === "offline") {
    status = "offline";
    emit();
    return;
  }
  void tick(true);
}

export function retryBackendProbe() {
  if (timer != null) window.clearTimeout(timer);
  timer = null;
  if (ready) return;
  status = isBrowserOnline() ? "probing" : "offline";
  void tick(true);
}

export function getWakeSnap() { return snap(); }

export function subscribeWake(fn: (s: WakeSnap) => void) {
  listeners.add(fn);
  fn(snap());
  return () => { listeners.delete(fn); };
}

export function useBackendReady() {
  const [s, setS] = useState<WakeSnap>(() => snap());
  useEffect(() => {
    startBackendProbe();
    return subscribeWake(setS);
  }, []);
  useEffect(() => {
    const on = () => emit();
    window.addEventListener("online", on);
    window.addEventListener("offline", on);
    return () => {
      window.removeEventListener("online", on);
      window.removeEventListener("offline", on);
    };
  }, []);
  return { ...s, retry: retryBackendProbe };
}
