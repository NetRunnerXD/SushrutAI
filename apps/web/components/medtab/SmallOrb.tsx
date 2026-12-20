"use client";

import { useEffect, useRef } from "react";
import { mountOrb, type OrbHandle, type OrbVisualState } from "@/lib/neural-orb";

/** The small orb beside "Reading your prescription…": thinking while it reads, idle when it is done. */
export function SmallOrb({ state, className = "" }: { state: OrbVisualState; className?: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  const h = useRef<OrbHandle | null>(null);
  useEffect(() => {
    if (!ref.current) return;
    h.current = mountOrb(ref.current, { state });
    return () => { h.current?.destroy(); h.current = null; };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { h.current?.setState(state); }, [state]);
  return <canvas ref={ref} className={className} aria-hidden />;
}
