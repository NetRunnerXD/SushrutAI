"use client";

import { useEffect, useRef, useState } from "react";
import { mountOrb, type OrbHandle } from "@/lib/neural-orb";

/** First-load logo-to-orb splash. Skipped when ?shot=1 or after it has played this session. */
export function LogoSplash() {
  const [phase, setPhase] = useState<"off" | "logo" | "orb" | "out">("off");
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const handle = useRef<OrbHandle | null>(null);

  useEffect(() => {
    try {
      if (new URLSearchParams(location.search).has("shot")) return;
      if (sessionStorage.getItem("sushrut.splash") === "1") return;
    } catch { /* ignore */ }
    const reduce = document.documentElement.getAttribute("data-motion") === "reduce"
      || !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    setPhase("logo");
    if (reduce) {
      const t = window.setTimeout(() => {
        setPhase("off");
        try { sessionStorage.setItem("sushrut.splash", "1"); } catch { /* ignore */ }
      }, 350);
      return () => clearTimeout(t);
    }
    const t1 = window.setTimeout(() => setPhase("orb"), 650);
    const t2 = window.setTimeout(() => setPhase("out"), 1650);
    const t3 = window.setTimeout(() => {
      setPhase("off");
      try { sessionStorage.setItem("sushrut.splash", "1"); } catch { /* ignore */ }
    }, 2300);
    return () => { clearTimeout(t1); clearTimeout(t2); clearTimeout(t3); };
  }, []);

  useEffect(() => {
    if (phase === "off" || phase === "logo") return;
    const cv = canvasRef.current;
    if (!cv) return;
    handle.current = mountOrb(cv, { state: "idle" });
    return () => { handle.current?.destroy(); handle.current = null; };
  }, [phase]);

  if (phase === "off") return null;
  return (
    <div className={`logo-splash is-${phase}`} role="dialog" aria-label="SushrutAI" aria-live="polite">
      <img className="splash-logo" src="/brand/logo-mark.png" alt="" width={160} height={160} />
      <div className="splash-orb-wrap" aria-hidden>
        <canvas ref={canvasRef} width={560} height={560} />
      </div>
    </div>
  );
}
