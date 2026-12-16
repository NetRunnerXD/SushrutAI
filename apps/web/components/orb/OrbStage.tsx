"use client";

import { useI18n } from "@/lib/i18n";
import { usePathname } from "next/navigation";
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { mountOrb, type OrbHandle, type OrbVisualState } from "@/lib/neural-orb";
import { getOrbSnapshot, onOrb, publishOrb, readOrbLevel, type OrbPlacement } from "@/lib/orb-bus";
import { useVoiceLoop } from "@/components/VoiceLoop";
import { isSpeaking, SPEECH_STATE_EVENT } from "@/lib/voice";

const BASE = 280; // CSS px of the host; we scale to the slot

function mapLoop(s: string | undefined): OrbVisualState | null {
  switch (s) {
    case "speech": case "listening": case "waiting_for_continuation": case "pause_detected": return "listening";
    case "transcribing": return "thinking";
    case "session_paused": return "idle";
    default: return null;
  }
}

/** ONE canvas, mounted once in the shell, morphed between Home (hero) and Ask (dock) with transform only. */
export function OrbLayer() {
  const { t } = useI18n();
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const hostRef = useRef<HTMLDivElement>(null);
  const handle = useRef<OrbHandle | null>(null);
  const path = usePathname();
  const loop = useVoiceLoop();
  const [hidden, setHidden] = useState(true);
  const [ready, setReady] = useState(false);
  useEffect(() => setReady(true), []);

  useEffect(() => {
    if (!ready) return;
    const cv = canvasRef.current;
    if (!cv) return;
    handle.current = mountOrb(cv, { getLevel: readOrbLevel });
    return () => { handle.current?.destroy(); handle.current = null; };
  }, [ready]);

  const slotRo = useRef<ResizeObserver | null>(null);

  const place = useCallback(() => {
    const host = hostRef.current;
    if (!host) return;
    const slot = pickOrbSlot(path);
    // Tell every slot whether the orb sits on it, so empty nav slots can show their fallback glyph
    document.querySelectorAll<HTMLElement>("[data-orb-slot]").forEach((el) => el.toggleAttribute("data-orb-here", el === slot));
    if (!slot) {
      setHidden(true);
      host.style.opacity = "0";
      host.style.pointerEvents = "none";
      publishOrb({ placement: "hidden" });
      return false;
    }
    const kind = (slot.getAttribute("data-orb-slot") || "dock") as OrbPlacement;
    const r = slot.getBoundingClientRect();
    if (r.width < 8 || r.height < 8) return false;
    const size = Math.max(48, Math.min(r.width, r.height));
    const scale = size / BASE;
    const x = r.left + r.width / 2 - BASE / 2;
    const y = r.top + r.height / 2 - BASE / 2;
    host.style.transform = `translate3d(${x}px, ${y}px, 0) scale(${scale})`;
    host.style.opacity = "1";
    host.style.pointerEvents = "auto";
    setHidden(false);
    publishOrb({ placement: kind });
    if (slotRo.current) {
      slotRo.current.disconnect();
      slotRo.current.observe(slot);
    }
    return true;
  }, [path]);

  useLayoutEffect(() => {
    place();
    slotRo.current = new ResizeObserver(() => place());
    const ro = slotRo.current;
    ro.observe(document.documentElement);
    const onSlot = () => place();
    window.addEventListener("sushrut:orb-slot", onSlot);
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, { capture: true, passive: true });
    let n = 0, raf = 0;
    // follow the slot every frame for ~0.6 s after a page change, so the orb rides the page's entrance (.page-enter)
    const tick = () => { place(); if (++n < 36) raf = requestAnimationFrame(tick); };
    raf = requestAnimationFrame(tick);
    // A slot can move without resizing (content above it loads: Ask's suggestion chips, Home's day sheet), which no
    // observer reports; check its position a few times a second and follow it when it moves.
    let last = "";
    const watch = window.setInterval(() => {
      const slot = document.querySelector<HTMLElement>("[data-orb-here]");
      if (!slot) return;
      const r = slot.getBoundingClientRect();
      const key = `${Math.round(r.left)},${Math.round(r.top)},${Math.round(r.width)}`;
      if (key !== last) { last = key; place(); }
    }, 250);
    return () => {
      clearInterval(watch);
      ro.disconnect();
      slotRo.current = null;
      window.removeEventListener("sushrut:orb-slot", onSlot);
      window.removeEventListener("resize", place);
      window.removeEventListener("scroll", place, true);
      cancelAnimationFrame(raf);
    };
  }, [place]);

  // Aggregate state: speech playback > ask stage > voice loop > idle
  useEffect(() => {
    const apply = () => {
      const snap = getOrbSnapshot();
      let next: OrbVisualState = snap.state;
      if (snap.state !== "waking") {
        const mapped = mapLoop(loop?.state);
        if (mapped) next = mapped;
        if (typeof isSpeaking === "function" && isSpeaking()) next = "speaking";
      }
      handle.current?.setState(next);
    };
    apply();
    const off = onOrb(apply);
    window.addEventListener(SPEECH_STATE_EVENT, apply);
    const id = window.setInterval(apply, 200);
    return () => { off(); window.removeEventListener(SPEECH_STATE_EVENT, apply); clearInterval(id); };
  }, [loop?.state]);

  useEffect(() => {
    const mo = new MutationObserver(() => handle.current?.refreshColors());
    mo.observe(document.documentElement, { attributes: true, attributeFilter: ["data-palette", "data-theme", "data-contrast"] });
    return () => mo.disconnect();
  }, []);

  // Onboarding shows the orb as a picture only: no live talk before the person has agreed to the notice.
  const inert = !!path?.startsWith("/welcome");
  const onActivate = () => {
    if (inert) return;
    const ev = new CustomEvent("sushrut:orb-tap");
    window.dispatchEvent(ev);
  };

  const node = (
    <div className="orb-layer" aria-hidden={hidden}>
      <div ref={hostRef} className="orb-host" style={{ opacity: 0 }}>
        <button type="button" onClick={onActivate} disabled={inert} tabIndex={inert ? -1 : undefined}
          className={`h-full w-full rounded-full focus:outline-none ${inert ? "pointer-events-none" : ""}`}
          aria-label={t.orbTalkToSushrutai} aria-hidden={inert || undefined}>
          <canvas ref={canvasRef} width={560} height={560} />
        </button>
      </div>
    </div>
  );
  if (!ready) return null;
  return createPortal(node, document.body);
}


function isShownSlot(el: HTMLElement) {
  let n: HTMLElement | null = el;
  while (n) {
    if (n.classList.contains("is-away")) return false;
    const s = getComputedStyle(n);
    if (s.display === "none" || s.visibility === "hidden") return false;
    n = n.parentElement;
  }
  const r = el.getBoundingClientRect();
  return r.width >= 8 && r.height >= 8;
}

function usableSlots(kind: string) {
  return [...document.querySelectorAll<HTMLElement>(`[data-orb-slot="${kind}"]`)].filter(isShownSlot);
}

/** gate > Home/Welcome hero > Ask page dock > nav dock (bar or rail). */
function pickOrbSlot(path: string | null): HTMLElement | null {
  const gate = usableSlots("gate")[0];
  if (gate) return gate;
  const onHome = path === "/" || !!path?.startsWith("/welcome");
  if (onHome) {
    const hero = usableSlots("hero")[0];
    if (hero) return hero;
  }
  const docks = usableSlots("dock");
  const pageDock = docks.find((d) => !d.closest(".tab-bar, .orb-rail, .rail-nav"));
  const navDock = docks.find((d) => d.closest(".tab-bar, .orb-rail, .rail-nav"));
  if (path === "/ask" || path?.startsWith("/ask/")) return pageDock ?? navDock ?? null;
  return pageDock ?? navDock ?? null;
}

/** Invisible target the persistent orb morphs onto. */
export function OrbSlot({ placement, className = "", children }: { placement: OrbPlacement; className?: string; children?: ReactNode }) {
  useEffect(() => {
    window.dispatchEvent(new Event("sushrut:orb-slot"));
    return () => { window.dispatchEvent(new Event("sushrut:orb-slot")); };
  }, [placement]);
  return (
    <div data-orb-slot={placement} className={`orb-slot orb-slot-${placement} ${className}`} aria-hidden="true">
      {children}
    </div>
  );
}

export function useOrbSlot(placement: OrbPlacement) {
  useEffect(() => {
    publishOrb({ placement });
    return () => publishOrb({ placement: "hidden" });
  }, [placement]);
}
