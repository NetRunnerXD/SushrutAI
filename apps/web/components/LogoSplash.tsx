"use client";

import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { mountOrb, type OrbHandle } from "@/lib/neural-orb";

/** First-load logo-to-orb splash. The mark is painted in layout HTML before React hydrates.
 *  Skipped when ?shot= is present or after it has played this session. */
function shouldPlay() {
  try {
    if (new URLSearchParams(location.search).has("shot")) return false;
    if (sessionStorage.getItem("sushrut.splash") === "1") return false;
  } catch { /* ignore */ }
  return true;
}

function markPlayed() {
  try { sessionStorage.setItem("sushrut.splash", "1"); } catch { /* ignore */ }
  try { window.dispatchEvent(new Event("sushrut:splash-done")); } catch { /* ignore */ }
}

export function LogoSplash() {
  const handle = useRef<OrbHandle | null>(null);
  const [phase, setPhase] = useState<"off" | "logo" | "orb" | "out">("off");

  useLayoutEffect(() => {
    const root = document.getElementById("sushrut-splash");
    if (!root || !shouldPlay()) {
      root?.remove();
      markPlayed();
      return;
    }
    let cancelled = false;
    const timers: number[] = [];
    const img = root.querySelector("img");

    const play = () => {
      if (cancelled) return;
      root.className = "logo-splash is-logo";
      root.removeAttribute("hidden");
      setPhase("logo");
      const reduce = document.documentElement.getAttribute("data-motion") === "reduce"
        || !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
      if (reduce) {
        timers.push(window.setTimeout(() => {
          setPhase("off");
          markPlayed();
          root.remove();
        }, 350));
        return;
      }
      timers.push(window.setTimeout(() => setPhase("orb"), 700));
      timers.push(window.setTimeout(() => setPhase("out"), 1700));
      timers.push(window.setTimeout(() => {
        setPhase("off");
        markPlayed();
        root.remove();
      }, 2350));
    };

    const ready = img && "decode" in img ? img.decode() : Promise.resolve();
    Promise.resolve(ready).then(play).catch(play);

    return () => {
      cancelled = true;
      timers.forEach(clearTimeout);
    };
  }, []);

  useEffect(() => {
    const root = document.getElementById("sushrut-splash");
    if (root && phase !== "off") root.className = `logo-splash is-${phase}`;
  }, [phase]);

  useEffect(() => {
    if (phase === "off" || phase === "logo") return;
    const wrap = document.querySelector("#sushrut-splash .splash-orb-wrap");
    if (!wrap) return;
    let cv = wrap.querySelector("canvas");
    if (!cv) {
      cv = document.createElement("canvas");
      cv.width = 560;
      cv.height = 560;
      wrap.appendChild(cv);
    }
    handle.current = mountOrb(cv, { state: "idle" });
    return () => { handle.current?.destroy(); handle.current = null; };
  }, [phase]);

  return null;
}
