"use client";

import { usePathname } from "next/navigation";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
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
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const hostRef = useRef<HTMLDivElement>(null);
  const handle = useRef<OrbHandle | null>(null);
  const path = usePathname();
  const loop = useVoiceLoop();
  const [hidden, setHidden] = useState(true);

  useEffect(() => {
    const cv = canvasRef.current;
    if (!cv) return;
    handle.current = mountOrb(cv, { getLevel: readOrbLevel });
    return () => { handle.current?.destroy(); handle.current = null; };
  }, []);

  const place = useCallback(() => {
    const host = hostRef.current;
    if (!host) return;
    const welcome = path?.startsWith("/welcome");
    const slot = document.querySelector<HTMLElement>(
      path === "/ask" || path?.startsWith("/ask/") ? "[data-orb-slot=dock]" : "[data-orb-slot=hero]",
    );
    if (welcome || !slot) {
      setHidden(true);
      host.style.opacity = "0";
      host.style.pointerEvents = "none";
      publishOrb({ placement: "hidden" });
      return;
    }
    const r = slot.getBoundingClientRect();
    const size = Math.max(48, Math.min(r.width, r.height));
    const scale = size / BASE;
    const x = r.left + r.width / 2 - BASE / 2;
    const y = r.top + r.height / 2 - BASE / 2;
    host.style.transform = `translate3d(${x}px, ${y}px, 0) scale(${scale})`;
    host.style.opacity = "1";
    host.style.pointerEvents = "auto";
    setHidden(false);
    publishOrb({ placement: path === "/ask" || path?.startsWith("/ask/") ? "dock" : "hero" });
  }, [path]);

  useEffect(() => {
    place();
    const ro = new ResizeObserver(place);
    ro.observe(document.documentElement);
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, { passive: true });
    // slots may mount a frame later
    const id = requestAnimationFrame(place);
    return () => { ro.disconnect(); window.removeEventListener("resize", place); window.removeEventListener("scroll", place); cancelAnimationFrame(id); };
  }, [place]);

  // Aggregate state: speech playback > ask stage > voice loop > idle
  useEffect(() => {
    const apply = () => {
      const snap = getOrbSnapshot();
      let next: OrbVisualState = snap.state;
      const mapped = mapLoop(loop?.state);
      if (mapped) next = mapped;
      if (typeof isSpeaking === "function" && isSpeaking()) next = "speaking";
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

  const onActivate = () => {
    const ev = new CustomEvent("sushrut:orb-tap");
    window.dispatchEvent(ev);
  };

  return (
    <div className="orb-layer" aria-hidden={hidden}>
      <div ref={hostRef} className="orb-host" style={{ opacity: 0 }}>
        <button type="button" onClick={onActivate} className="h-full w-full rounded-full focus:outline-none"
          aria-label="Talk to SushrutAI">
          <canvas ref={canvasRef} width={560} height={560} />
        </button>
      </div>
    </div>
  );
}

/** Invisible target the persistent orb morphs onto. */
export function OrbSlot({ placement, className = "", children }: { placement: OrbPlacement; className?: string; children?: ReactNode }) {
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
