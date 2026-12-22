"use client";

import { WifiOff } from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useEffect, useLayoutEffect, useState, type ReactNode, Suspense } from "react";
import { api, ensureSession } from "@/lib/api";
import { I18nProvider, useI18n } from "@/lib/i18n";
import { PrefsProvider, usePrefs } from "@/lib/prefs";
import { EmergencyProvider, SOSButton } from "./Emergency";
import { ProfileBanner } from "./Family";
import { LanguageButton } from "./LanguagePicker";
import { AccountButton, AccountSheet } from "./Account";
import { LiveTalkProvider } from "./LiveTalkProvider";
import { VoiceLoopProvider } from "./VoiceLoop";
import { DoseNotifier } from "./DoseNotifier";
import { ServiceAlert } from "./ServiceAlert";
import { MobileFrame, useReportPathToFrame } from "./desktop/MobileFrame";
import { useUiMode } from "@/lib/ui-mode";
import { OrbLayer } from "./orb/OrbStage";
import { LogoSplash } from "./LogoSplash";
import { BackendGate } from "./BackendGate";
import { PdfPreviewHost } from "./PdfPreview";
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
  // /landing is the public marketing page: no app shell, tab bar, splash or backend loader, and no onboarding redirect
  const isLanding = path === "/landing" || path.startsWith("/landing/");
  const isAsk = path === "/ask" || path.startsWith("/ask/") || path === "/consult";
  // The guided consultation is a focused, full-screen page with its own header (logo, language, SOS): no rail or tab bar
  const isFocus = path === "/consultation";
  // Health is a records workspace (section nav + library + preview): it gets the room a big screen has
  const pageMax = path === "/health" ? "max-w-[1200px] desk:max-w-[1600px]" : "max-w-[1200px]";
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
  // A new page starts at its top: the pages share one scroller, which otherwise kept the last page's position
  useLayoutEffect(() => {
    const sc = document.querySelector(".stage-body");
    if (sc) sc.scrollTop = 0;
  }, [path]);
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
      // The Ask page handles the tap itself (it toggles the voice); anywhere else, including the symptom check
      // under /ask/, the tap opens Ask in live voice. This is the only navigating handler, so taps never race.
      // Before consent there is nothing to open: onboarding handles its own taps.
      if (path === "/ask" || path.startsWith("/welcome")) return;
      router.push("/ask?live=1");
    };
    window.addEventListener("sushrut:orb-tap", on);
    return () => window.removeEventListener("sushrut:orb-tap", on);
  }, [path, router]);

  useEffect(() => {
    if (!wake.ready || isLanding) return;
    (async () => {
      try {
        await ensureSession();
        const c = await api<{ active: string[] }>("/consents");
        const needsOnboarding = !c.active.includes("core_service");
        if (needsOnboarding && !isWelcome && !isLanding) { router.replace("/landing"); return; }
        setReady(true);
        api<any>("/me/settings").then((s) => setLocalOnly(s.server_ai !== "gemini" && (s.offline_mode || !c.active.includes("cloud_llm_deidentified")))).catch(() => {});
      } catch (e: any) {
        setError(e.message);
        setReady(true);
      }
    })();
  }, [isWelcome, wake.ready]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    // New visitors (no language chosen yet) see the landing page first; returning users go straight to the app
    if (!chosen && !isWelcome && !isLanding) router.replace("/landing");
  }, [chosen, isWelcome, router]);

  // Links navigate natively and the new page appears at once. Clicks used to be wrapped in a View Transition
  // that froze the old page until the new route rendered (up to 1.5 s) and then cross-faded for 300 ms.

  useEffect(() => {
    // A new visitor is sent from / to /landing while the logo splash is still playing; that unmounts LogoSplash
    // before it removes the splash, which then covered the landing page until a refresh. Landing has no splash.
    if (!isLanding) return;
    document.getElementById("sushrut-splash")?.remove();
    try { sessionStorage.setItem("sushrut.splash", "1"); } catch { /* ignore */ }
  }, [isLanding]);

  if (isLanding) return <>{children}</>;

  if (isWelcome) return (
    <>
      <main id="main" className="min-h-dvh">{children}</main>
      <OrbLayer />
      <LogoSplash />
      <BackendGate />
      <PdfPreviewHost />
      <AccountSheet />
    </>
  );

  const content = error ? (
    <div role="alert" className="rounded-[16px] border-[1.5px] border-danger bg-danger-soft p-4 text-danger">
      {t.uiCannotReachTheSushrutai}{error}{t.uiStartItWithPython}
    </div>
  ) : ready ? children : (
    <div className="space-y-3" aria-busy="true"><div className="skeleton h-28" /><div className="skeleton h-40" /></div>
  );
  if (mode === null) return <div className="min-h-dvh bg-bg" aria-busy="true" />;
  if (framed) return <MobileFrame />;

  if (isFocus) return (
    <div className="min-h-dvh w-full bg-bg text-text">
      {content}
      <LogoSplash />
      <BackendGate />
      <AccountSheet />
      <ServiceAlert />
    </div>
  );

  return (
    <div className="app-shell">
      <div className="aurora" aria-hidden />
      <a href="#main" className="sr-only z-50 rounded-[14px] bg-brand px-4 py-3 font-semibold text-brand-ink focus:not-sr-only focus:fixed focus:start-3 focus:top-3">
        {t.skipToContent}
      </a>

      <aside className="orb-rail print:!hidden" aria-label={t.deskMain}>
        <Link href="/" className="mb-6 grid h-12 w-12 place-items-center" aria-label={t.deskSushrutaiHome}>
          <LogoMark className="h-10 w-10" />
        </Link>
        <RailNav tab={tab} askOn={isAsk} />
        <div className="rail-sos"><SOSButton /></div>
      </aside>

      <div className="stage-main">
        {/* One top bar for every page. On Ask the chat's own header (its name, the assistant's status and the chat
            tools) is portalled into #stage-top-slot and the wordmark slides away to make room (globals.css, "top bar
            on Ask"); leaving Ask slides it back. */}
        <header className="stage-top sticky top-0 z-20 print:hidden border-b border-border/60 bg-bg">
          <div className={`stage-top-row mx-auto flex ${pageMax} items-center gap-2 px-3 py-2 sm:px-4 lg:px-8`}>
            <Link href="/" className="stage-brand flex min-h-12 shrink-0 items-center gap-2 rounded-[14px]" aria-label={t.uiSushrutAiHome}>
              <LogoMark className="stage-brand-mark h-10 w-10 lg:hidden" />
              <span className="stage-brand-word display truncate text-[1.25rem] lg:text-[1.5rem]">Sushrut AI</span>
            </Link>
            <div id="stage-top-slot" className="stage-top-slot" />
            {path !== "/" && <span className="stage-lang"><LanguageButton /></span>}
            <span className="stage-account"><AccountButton /></span>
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
          <div className={`mx-auto w-full min-w-0 ${pageMax} px-4 pt-5 md:px-6 lg:px-8 lg:pt-8 print:p-0 ${isAsk ? "flex min-h-0 min-w-0 flex-1 flex-col overflow-x-clip" : ""}`}>
            {/* One copy of the page. A tab cache used to keep a wrapper per visited tab, but `children` is the router's
                slot and always renders the current page, so every visited tab mounted it again: each page's requests
                ran once per tab visited, and a few tab switches hit the server's rate limit. */}
            <div key={`p:${path}`} className="page-enter">{content}</div>
          </div>
        </main>

        <BottomBar tab={tab} hidden={!onTab || barAway} />
      </div>

      <OrbLayer />
      <LogoSplash />
      <BackendGate />
      <PdfPreviewHost />
      <AccountSheet />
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
/* Every page change plays one short entrance (.page-enter in globals.css): the new page is on screen at once and
   settles in over ~0.4 s, so nothing waits on the old page. Kept tab pages replay it when they are shown again,
   because an animation restarts when its element comes back from display: none. */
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
