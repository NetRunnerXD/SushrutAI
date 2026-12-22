"use client";

import { FileText, IndianRupee, Mic, Phone, WifiOff, type LucideIcon } from "lucide-react";
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { createPortal, flushSync } from "react-dom";
import { OrbSlot } from "@/components/orb/OrbStage";
import { useBackendReady, readWakeOverrides, ringProgress, stageFor } from "@/lib/backend-ready";
import { useI18n } from "@/lib/i18n";
import { publishOrb } from "@/lib/orb-bus";

const CARDS: { icon: LucideIcon; key: "wakeCardSpeak" | "wakeCardRx" | "wakeCardGeneric" }[] = [
  { icon: Mic, key: "wakeCardSpeak" },
  { icon: FileText, key: "wakeCardRx" },
  { icon: IndianRupee, key: "wakeCardGeneric" },
];

function reducedMotion() {
  if (typeof document === "undefined") return false;
  return document.documentElement.getAttribute("data-motion") === "reduce"
    || !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
}

function splashIsDone() {
  try {
    if (new URLSearchParams(location.search).has("shot")) return true;
    if (sessionStorage.getItem("sushrut.splash") === "1") return true;
    if (!document.getElementById("sushrut-splash")) return true;
  } catch { return true; }
  return false;
}

function WordIn({ text, active }: { text: string; active: boolean }) {
  const words = text.split(/(\s+)/).filter((w) => w.length);
  return (
    <span className="wake-words">
      {words.map((w, i) => (
        w.trim() === "" ? <span key={i}>{w}</span> : (
          <span key={i} className="wake-word" style={{ animationDelay: active ? `${i * 48}ms` : "0ms" }}>{w}</span>
        )
      ))}
    </span>
  );
}

export function BackendGate() {
  const wake = useBackendReady();
  const { t } = useI18n();
  const [splashDone, setSplashDone] = useState(false);
  const [phase, setPhase] = useState<"idle" | "show" | "success" | "out">("idle");
  const [card, setCard] = useState(0);
  const [mounted, setMounted] = useState(false);
  const [handoff, setHandoff] = useState(0);
  const [clock, setClock] = useState(0);
  const ringRef = useRef<SVGCircleElement>(null);
  const retryRef = useRef<HTMLButtonElement>(null);
  const shownAt = useRef(0);
  const originRef = useRef(0);
  const force = typeof window !== "undefined" ? readWakeOverrides().force : "";
  const hold = force === "hold" || force === "1";
  const forceView = force === "timeout" || force === "offline" || hold;

  useEffect(() => setMounted(true), []);

  useEffect(() => {
    if (splashIsDone()) { setSplashDone(true); return; }
    const on = () => setSplashDone(true);
    window.addEventListener("sushrut:splash-done", on);
    const id = window.setInterval(() => { if (splashIsDone()) { setSplashDone(true); clearInterval(id); } }, 200);
    return () => { window.removeEventListener("sushrut:splash-done", on); clearInterval(id); };
  }, []);

  const pastSkip = wake.elapsed >= 800 || wake.status === "timeout" || wake.status === "offline";
  const shouldShow = forceView || (splashDone && !wake.skipped && !wake.ready && pastSkip);

  useEffect(() => {
    if (shouldShow && phase === "idle") {
      setPhase("show");
      shownAt.current = performance.now();
      if (!originRef.current) originRef.current = performance.now() - Math.max(wake.elapsed, 0);
    }
  }, [shouldShow, phase]);

  // Handoff when the real backend is healthy, unless a shot is holding the mid-state.
  // One step per phase: show → success → out → idle. (When this was one effect, setPhase("success") re-ran it,
  // its cleanup cleared the timers and the re-run returned early, so the gate stayed on screen for good.)
  useEffect(() => {
    if (hold || force === "timeout" || force === "offline") return;
    if (!wake.ready || phase !== "show") return;
    setPhase("success");
    publishOrb({ state: "idle", placement: "gate" });
  }, [wake.ready, phase, hold, force]);

  useEffect(() => {
    if (phase !== "success") return;
    const reduce = reducedMotion();
    const t1 = window.setTimeout(() => setHandoff(1), reduce ? 0 : 80);
    const t2 = window.setTimeout(() => {
      const go = () => setPhase("out");
      // A hidden tab cannot run a view transition (it rejects with InvalidStateError), so it just swaps. Every promise
      // the transition returns is handled: an uncaught one made dev Fast Refresh fully reload the app on its next update.
      if (!reduce && !document.hidden && typeof document.startViewTransition === "function") {
        try {
          const vt = document.startViewTransition(() => flushSync(() => go()));
          vt.ready.catch(() => {});
          vt.updateCallbackDone.catch(() => {});
          vt.finished.catch(() => {});
        } catch {
          go();
        }
      } else go();
    }, reduce ? 280 : 900);
    return () => { clearTimeout(t1); clearTimeout(t2); };
  }, [phase]);

  useEffect(() => {
    if (phase !== "out") return;
    const t = window.setTimeout(() => setPhase("idle"), reducedMotion() ? 220 : 600);
    return () => clearTimeout(t);
  }, [phase]);


  useEffect(() => {
    if (phase !== "show" && phase !== "success") {
      document.documentElement.removeAttribute("data-gate");
      return;
    }
    document.documentElement.setAttribute("data-gate", "1");
    const id = window.setInterval(() => setClock(performance.now()), 400);
    return () => {
      clearInterval(id);
      document.documentElement.removeAttribute("data-gate");
    };
  }, [phase]);
  useEffect(() => {
    if (phase !== "show") return;
    publishOrb({ state: "waking", placement: "gate" });
    return () => { publishOrb({ state: "idle" }); };
  }, [phase]);

  useEffect(() => {
    if (phase !== "show") return;
    const id = window.setInterval(() => setCard((c) => (c + 1) % CARDS.length), reducedMotion() ? 5000 : 4200);
    return () => clearInterval(id);
  }, [phase]);

  // Drive the ring from rAF — no React state per frame.
  useEffect(() => {
    if (phase !== "show" && phase !== "success") return;
    let raf = 0;
    const tick = () => {
      const el = ringRef.current;
      if (el) {
        const force = readWakeOverrides().force;
        const nowElapsed = originRef.current ? performance.now() - originRef.current : wake.elapsed;
        const done = wake.ready && force !== "hold" && force !== "1" && force !== "timeout" && force !== "offline";
        const p = force === "timeout" ? 0.9 : ringProgress(nowElapsed, done, phase === "success" || handoff ? 1 : 0);
        const C = 2 * Math.PI * 46;
        el.style.strokeDashoffset = String(C * (1 - p));
      }
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, [phase, wake.ready, wake.elapsed, hold, handoff]);

  useLayoutEffect(() => {
    if ((wake.status === "timeout" || wake.status === "offline" || force === "timeout" || force === "offline") && phase === "show") {
      retryRef.current?.focus();
    }
  }, [wake.status, phase, force]);

  if (!mounted) return null;
  if (phase === "idle" && !shouldShow) return null;
  if (phase === "idle") return null;

  const uiStatus = force === "timeout" ? "timeout" : force === "offline" ? "offline" : wake.status;
  const liveElapsed = originRef.current ? Math.max(wake.elapsed, (clock || performance.now()) - originRef.current) : wake.elapsed;
  const stage = uiStatus === "offline" ? "offline" : uiStatus === "timeout" ? "longer" : stageFor(liveElapsed, wake.attempts, uiStatus);
  const statusText =
    stage === "offline" ? t.wakeOffline
    : stage === "longer" ? t.wakeTakingLonger
    : stage === "almost" ? t.wakeStatusAlmost
    : stage === "knowledge" ? t.wakeStatusKnowledge
    : t.wakeStatusWake;
  const showRetry = stage === "longer" || stage === "offline";
  const CardIcon = CARDS[card].icon;
  const reduce = reducedMotion();
  const C = 2 * Math.PI * 46;

  const node = (
    <div
      id="sushrut-gate"
      className={`backend-gate is-${phase}${reduce ? " is-reduce" : ""}`}
      role="dialog"
      aria-modal="true"
      aria-label={t.wakeAria}
    >
      <div className="backend-gate-stage">
        <div className="backend-gate-orb">
          <svg className="backend-gate-ring" viewBox="0 0 100 100" aria-hidden>
            <circle className="backend-gate-ring-track" cx="50" cy="50" r="46" fill="none" />
            <circle
              ref={ringRef}
              className="backend-gate-ring-value"
              cx="50" cy="50" r="46" fill="none"
              strokeDasharray={C}
              strokeDashoffset={C}
              transform="rotate(-90 50 50)"
            />
          </svg>
          {(phase === "show" || phase === "success") && <OrbSlot placement="gate" className="orb-slot-gate" />}
        </div>

        <p className="backend-gate-status" aria-live="polite">{statusText}</p>

        {!showRetry && (
          <div className="backend-gate-card" key={card}>
            <span className="backend-gate-icon" aria-hidden>
              <CardIcon className="h-6 w-6" strokeWidth={2.1} />
            </span>
            <p className="backend-gate-line">
              <WordIn text={t[CARDS[card].key]} active={!reduce && phase === "show"} />
            </p>
          </div>
        )}

        {showRetry && (
          <div className="backend-gate-fail">
            {stage === "offline" && <WifiOff aria-hidden className="h-5 w-5" />}
            <button
              ref={retryRef}
              type="button"
              className="btn btn-primary backend-gate-retry" autoFocus
              onClick={() => wake.retry()}
            >
              {t.wakeRetry}
            </button>
          </div>
        )}
      </div>
      {/* a sleeping server can take a minute to wake: this screen must never stand between a person and an ambulance */}
      <div className="backend-gate-sos">
        {["108", "112"].map((n) => (
          <a key={n} href={`tel:${n}`} className="btn btn-outline"><Phone aria-hidden className="h-5 w-5" />{t.call} {n}</a>
        ))}
      </div>
    </div>
  );

  return createPortal(node, document.body);
}

