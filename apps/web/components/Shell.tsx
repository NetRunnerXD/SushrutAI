"use client";

import { WifiOff } from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode, Suspense } from "react";
import { api, ensureSession } from "@/lib/api";
import { I18nProvider, useI18n } from "@/lib/i18n";
import { PrefsProvider, usePrefs } from "@/lib/prefs";
import { EmergencyProvider, SOSButton } from "./Emergency";
import { ProfileBanner } from "./Family";
import { LanguageButton } from "./LanguagePicker";
import { LiveTalkProvider } from "./LiveTalkProvider";
import { VoiceLoopProvider } from "./VoiceLoop";
import { DoseNotifier } from "./DoseNotifier";
import { ServiceAlert } from "./ServiceAlert";
import { MobileFrame, useReportPathToFrame } from "./desktop/MobileFrame";
import { useUiMode } from "@/lib/ui-mode";
import { OrbLayer } from "./orb/OrbStage";
import { LogoSplash } from "./LogoSplash";
import { BackendGate } from "./BackendGate";
import { useBackendReady } from "@/lib/backend-ready";
import { BottomBar, RailNav } from "./nav/BottomBar";
import { isTabScreen, tabIdOf } from "@/lib/nav";


function useOnline() {
  const [online, setOnline] = useState(true);
  useEffect(() => {
    const up = () => setOnline(navigator.onLine);
    up();
    window.addEventListener("online", up);
    window.addEventListener("offline", up);
    return () => { window.removeEventListener("online", up); window.removeEventListener("offline", up); };
  }, []);
  return online;
}

function Inner({ children }: { children: ReactNode }) {
  const { t, chosen } = useI18n();
  const path = usePathname();
  const router = useRouter();
  const online = useOnline();
  const [ready, setReady] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [localOnly, setLocalOnly] = useState(true);
  const isWelcome = path.startsWith("/welcome");
  const isAsk = path === "/ask" || path.startsWith("/ask/");
  const { prefs } = usePrefs();
  const mode = useUiMode();
  const wake = useBackendReady();
  useReportPathToFrame(path);
  const [framed, setFramed] = useState(false);
  useEffect(() => {
    const on = () => setFramed(mode === "mobile" && prefs.ui === "mobile" && window.self === window.top && window.innerWidth >= 640);
    on();
    window.addEventListener("resize", on);
    return () => window.removeEventListener("resize", on);
  }, [mode, prefs.ui]);
  useEffect(() => {
    const vv = window.visualViewport;
    if (!vv) return;
    const on = () => document.documentElement.toggleAttribute("data-kb", vv.height < window.innerHeight * 0.72 || window.innerHeight - vv.height > 160);
    vv.addEventListener("resize", on);
    return () => { vv.removeEventListener("resize", on); document.documentElement.removeAttribute("data-kb"); };
  }, []);

  const search = useSearchParams();
  const searchStr = search?.toString() ? `?${search.toString()}` : "";
  const tab = tabIdOf(path, searchStr);
  const onTab = isTabScreen(path, searchStr);
  const [barAway, setBarAway] = useState(false);

  useEffect(() => { setBarAway(false); }, [tab, onTab]);
  useEffect(() => {
    const sc = document.querySelector(".stage-body");
    if (!sc) return;
    let last = sc.scrollTop;
    const on = () => {
      const y = sc.scrollTop;
      if (y > last + 6 && y > 24) setBarAway(true);
      else if (y < last - 6) setBarAway(false);
      last = y;
    };
    sc.addEventListener("scroll", on, { passive: true });
    return () => sc.removeEventListener("scroll", on);
  }, [tab]);

  useEffect(() => {
    const on = () => {
      if (path === "/ask" || path.startsWith("/ask/")) return;
      router.push("/ask?live=1");
    };
    window.addEventListener("sushrut:orb-tap", on);
    return () => window.removeEventListener("sushrut:orb-tap", on);
  }, [path, router]);

  useEffect(() => {
    if (!wake.ready) return;
    (async () => {
      try {
        await ensureSession();
        const c = await api<{ active: string[] }>("/consents");
        const needsOnboarding = !c.active.includes("core_service");
        if (needsOnboarding && !isWelcome) { router.replace("/welcome"); return; }
        setReady(true);
        api<any>("/me/settings").then((s) => setLocalOnly(s.server_ai !== "gemini" && (s.offline_mode || !c.active.includes("cloud_llm_deidentified")))).catch(() => {});
      } catch (e: any) {
        setError(e.message);
        setReady(true);
      }
    })();
  }, [isWelcome, wake.ready]); // eslint-disable-line react-hooks/exhaustive-deps

  const pendingVtResolve = useRef<(() => void) | null>(null);

  useLayoutEffect(() => {
    if (pendingVtResolve.current) {
      pendingVtResolve.current();
      pendingVtResolve.current = null;
    }
  }, [children]);

  useEffect(() => {
    if (!chosen && !isWelcome) router.replace("/welcome");
  }, [chosen, isWelcome, router]);

  useEffect(() => {
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const a = (e.target as Element | null)?.closest?.("a[href]") as HTMLAnchorElement | null;
      if (!a || a.target === "_blank" || a.hasAttribute("download")) return;
      let url: URL;
      try { url = new URL(a.href, location.href); } catch { return; }
      if (url.origin !== location.origin) return;
      if (url.pathname === location.pathname && url.search === location.search) return;
      const reduce = document.documentElement.getAttribute("data-motion") === "reduce"
        || !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
      if (reduce || typeof document.startViewTransition !== "function") return;
      e.preventDefault();
      const href = url.pathname + url.search + url.hash;
      try {
        const vt = document.startViewTransition(
          () =>
            new Promise<void>((resolve) => {
              pendingVtResolve.current?.();
              pendingVtResolve.current = resolve;
              router.push(href);
              window.setTimeout(() => {
                if (pendingVtResolve.current === resolve) {
                  pendingVtResolve.current = null;
                  resolve();
                }
              }, 1500);
            }),
        );
        vt.finished.catch(() => {});
      } catch {
        router.push(href);
      }
    };
    document.addEventListener("click", onClick, true);
    return () => document.removeEventListener("click", onClick, true);
  }, [router]);

  if (isWelcome) return (
    <>
      <main id="main" className="min-h-dvh">{children}</main>
      <OrbLayer />
      <LogoSplash />
      <BackendGate />
    </>
  );

  const content = error ? (
    <div role="alert" className="rounded-[16px] border-[1.5px] border-danger bg-danger-soft p-4 text-danger">
      Cannot reach the SushrutAI server ({error}). Start it with: python main.py
    </div>
  ) : ready ? children : (
    <div className="space-y-3" aria-busy="true"><div className="skeleton h-28" /><div className="skeleton h-40" /></div>
  );
  if (mode === null) return <div className="min-h-dvh bg-bg" aria-busy="true" />;
  if (framed) return <MobileFrame />;

  return (
    <div className="app-shell">
      <div className="aurora" aria-hidden />
      <a href="#main" className="sr-only z-50 rounded-[14px] bg-brand px-4 py-3 font-semibold text-brand-ink focus:not-sr-only focus:fixed focus:start-3 focus:top-3">
        {t.skipToContent}
      </a>

      <aside className="orb-rail print:!hidden" aria-label="Main">
        <Link href="/" className="mb-6 grid h-12 w-12 place-items-center" aria-label="SushrutAI home">
          <LogoMark className="h-10 w-10" />
        </Link>
        <RailNav tab={tab} />
        <div className="rail-sos"><SOSButton /></div>
      </aside>

      <div className="stage-main">
        <header className="stage-top sticky top-0 z-20 print:hidden border-b border-border/60 bg-bg">
          <div className="mx-auto flex max-w-[1200px] items-center gap-2 px-3 py-2 sm:px-4 lg:px-8">
            <Link href="/" className="flex min-h-12 min-w-12 shrink-0 items-center gap-2 rounded-[14px]" aria-label="Sushrut AI home">
              <LogoMark className="h-10 w-10 lg:hidden" />
              <span className="display truncate text-[1.25rem] lg:text-[1.5rem]">Sushrut AI</span>
            </Link>
            <div className="flex-1" />
            {path !== "/" && <LanguageButton />}
            <span className="sos-compact lg:hidden"><SOSButton compact /></span>
          </div>
          <ProfileBanner />
          {!online && (
            <p role="status" className="flex items-center justify-center gap-2 bg-warn-soft px-4 py-1.5 text-[0.9375rem] font-semibold text-warn">
              <WifiOff aria-hidden className="h-4 w-4" />{t.youreOffline}
            </p>
          )}
        </header>

        {/* The scroller spans the full width so its scrollbar sits at the window edge; the content column is
            centred inside it. Padding keeps the floating tab bar from covering content. */}
        <main id="main" tabIndex={-1}
          className={`stage-body w-full flex-1 print:p-0 ${isAsk ? "ask-screen pb-0" : path === "/" ? "today-screen pb-0" : onTab ? "pb-[calc(1.25rem+var(--nav-h)+env(safe-area-inset-bottom))] lg:pb-12" : "pb-8 lg:pb-12"}`}>
          <div className={`mx-auto w-full min-w-0 max-w-[1200px] px-4 pt-5 md:px-6 lg:px-8 lg:pt-8 print:p-0 ${isAsk ? "flex min-h-0 min-w-0 flex-1 flex-col overflow-x-clip" : ""}`}>
            <TabKeep tab={tab} ready={ready && !error}>{content}</TabKeep>
          </div>
        </main>

        <BottomBar tab={tab} hidden={!onTab || barAway} />
      </div>

      <OrbLayer />
      <LogoSplash />
      <BackendGate />
      <DoseNotifier />
      <ServiceAlert />
    </div>
  );
}

/** The SushrutAI mark (the original logo: a health cross with leaves and a molecule). */
export function LogoMark({ className = "" }: { className?: string }) {
  return <img src="/brand/logo-mark.png" alt="" aria-hidden width={96} height={96} className={`shrink-0 object-contain ${className}`} />;
}

/** Keep visited tab roots mounted so returning to Today/Health/Meds/Me restores scroll and form state. */
function TabKeep({ tab, ready, children }: { tab: string | null; ready: boolean; children: ReactNode }) {
  const cache = useRef<Map<string, ReactNode>>(new Map());
  // Only cache a ready page — otherwise the first skeleton paint is frozen forever.
  if (tab && ready && !cache.current.has(tab)) cache.current.set(tab, children);
  if (!tab) return <>{children}</>;
  if (tab && !cache.current.has(tab)) return <>{children}</>;
  return (
    <>
      {[...cache.current.entries()].map(([k, node]) => (
        <div key={k} hidden={k !== tab} style={{ display: k === tab ? undefined : "none" }}>
          {node}
        </div>
      ))}
    </>
  );
}

export function Shell({ children }: { children: ReactNode }) {
  return (
    <PrefsProvider>
      <I18nProvider>
        <EmergencyProvider>
          <VoiceLoopProvider><LiveTalkProvider>
            <Suspense fallback={<div className="min-h-dvh bg-bg" aria-busy="true" />}>
              <Inner>{children}</Inner>
            </Suspense>
          </LiveTalkProvider></VoiceLoopProvider>
        </EmergencyProvider>
      </I18nProvider>
    </PrefsProvider>
  );
}
