"use client";

import { Home, MessageCircle, Pill, FolderHeart, UserRound, WifiOff, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import { api, ensureSession } from "@/lib/api";
import { I18nProvider, useI18n } from "@/lib/i18n";
import { PrefsProvider, usePrefs } from "@/lib/prefs";
import { EmergencyProvider, SOSButton } from "./Emergency";
import { FamilyTiers, ProfileBanner, ProfileSwitcher } from "./Family";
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

const NAV: { href: string; key: "navHome" | "navAsk" | "navMedicines" | "navRecords" | "navMe"; icon: LucideIcon }[] = [
  { href: "/", key: "navHome", icon: Home },
  { href: "/ask", key: "navAsk", icon: MessageCircle },
  { href: "/medicines", key: "navMedicines", icon: Pill },
  { href: "/records", key: "navRecords", icon: FolderHeart },
  { href: "/me", key: "navMe", icon: UserRound },
];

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

function NavItems({ nav, active, t, className = "" }: {
  nav: typeof NAV; active: (href: string) => boolean;
  t: Record<string, string>; className?: string;
}) {
  return (
    <ul className={className}>
      {nav.map((n) => {
        const on = active(n.href);
        return (
          <li key={n.href}>
            <Link href={n.href} aria-current={on ? "page" : undefined} title={t[n.key]}
              className={`nav-item ${on ? "is-on" : ""}`}>
              <n.icon aria-hidden className="h-[1.375rem] w-[1.375rem]" strokeWidth={on ? 2.4 : 2} />
              <span>{t[n.key]}</span>
            </Link>
          </li>
        );
      })}
    </ul>
  );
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

  const nav = prefs.simple ? NAV.filter((n) => ["/", "/ask", "/medicines"].includes(n.href)) : NAV;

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
      document.startViewTransition(async () => {
        router.push(href);
        const want = url.pathname + url.search;
        const t0 = performance.now();
        await new Promise<void>((resolve) => {
          const tick = () => {
            if (location.pathname + location.search === want || performance.now() - t0 > 1200) resolve();
            else requestAnimationFrame(tick);
          };
          requestAnimationFrame(tick);
        });
      });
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

  const active = (href: string) => (href === "/" ? path === "/" : path === href || path.startsWith(href + "/"));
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
        <nav aria-label="Main" className="w-full flex-1">
          <NavItems nav={nav} active={active} t={t as any} />
        </nav>
        <div className="rail-sos"><SOSButton /></div>
      </aside>

      <div className="stage-main">
        <header className="stage-top sticky top-0 z-20 print:hidden border-b border-border/60 bg-bg">
          <div className="mx-auto flex max-w-[1200px] items-center gap-2 px-3 py-2 sm:px-4 lg:px-8">
            {/* The name on every screen size (the rail already shows the mark on desktop) */}
            <Link href="/" className="flex min-h-12 min-w-12 shrink-0 items-center gap-2 rounded-[14px]" aria-label="Sushrut AI home">
              <LogoMark className="h-10 w-10 lg:hidden" />
              <span className="display truncate text-[1.25rem] lg:text-[1.5rem]">Sushrut AI</span>
            </Link>
            <div className="flex-1" />
            <ProfileSwitcher />
            <LanguageButton />
            <span className="sos-compact lg:hidden"><SOSButton compact /></span>
          </div>
          <div className="mx-auto max-w-[1200px]"><FamilyTiers /></div>
          <ProfileBanner />
          {!online && (
            <p role="status" className="flex items-center justify-center gap-2 bg-warn-soft px-4 py-1.5 text-[0.9375rem] font-semibold text-warn">
              <WifiOff aria-hidden className="h-4 w-4" />{t.youreOffline}
            </p>
          )}
        </header>

        {/* The scroller spans the full width so its scrollbar sits at the window edge; the content column is
            centred inside it */}
        <main id="main" tabIndex={-1}
          className={`stage-body w-full flex-1 print:p-0 ${isAsk ? "ask-screen pb-0" : "pb-[calc(1.25rem+var(--nav-h)+env(safe-area-inset-bottom))] lg:pb-12"}`}>
          <div className={`mx-auto w-full max-w-[1200px] px-4 pt-5 md:px-6 lg:px-8 lg:pt-8 print:p-0 ${isAsk ? "flex min-h-0 flex-1 flex-col" : ""}`}>
            {content}
          </div>
        </main>

        <nav aria-label="Main" className="bottom-nav print:hidden lg:hidden">
          <NavItems nav={nav} active={active} t={t as any} />
        </nav>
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

export function Shell({ children }: { children: ReactNode }) {
  return (
    <PrefsProvider>
      <I18nProvider>
        <EmergencyProvider>
          <VoiceLoopProvider><LiveTalkProvider><Inner>{children}</Inner></LiveTalkProvider></VoiceLoopProvider>
        </EmergencyProvider>
      </I18nProvider>
    </PrefsProvider>
  );
}
