"use client";

import { Home, HeartPulse, MessageCircle, Pill, UserRound, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { useLayoutEffect, useRef } from "react";
import { OrbSlot } from "@/components/orb/OrbStage";
import { TABS, type TabId } from "@/lib/nav";
import { useI18n } from "@/lib/i18n";

const ICONS: Record<TabId, LucideIcon> = {
  today: Home,
  health: HeartPulse,
  meds: Pill,
  me: UserRound,
};

/**
 * Solid frosted pill bar: Today, Health, centre orb (Ask), Meds, Me.
 * The selected tab is a sliding spring pill that expands to show its label; its icon fills.
 */
export function BottomBar({ tab, hidden }: { tab: TabId | null; hidden: boolean }) {
  const { t } = useI18n();
  const rail = useRef<HTMLUListElement>(null);
  const pill = useRef<HTMLSpanElement>(null);

  useLayoutEffect(() => {
    const bar = rail.current;
    const ind = pill.current;
    if (!bar || !ind) return;
    const measure = () => {
      const on = tab ? bar.querySelector<HTMLElement>(`[data-tab="${tab}"]`) : null;
      const br = bar.getBoundingClientRect();
      // Hidden bar (desktop width, keyboard open): nothing to measure yet; the observer below re-runs this when it shows
      if (!on || br.width === 0) { ind.style.opacity = "0"; return; }
      const r = on.getBoundingClientRect();
      ind.style.opacity = "1";
      ind.style.width = `${r.width}px`;
      ind.style.transform = `translate3d(${r.left - br.left}px, 0, 0)`;
    };
    measure();
    // Re-measure when the bar changes size: rotating a tablet across the desktop breakpoint, or the selected tab
    // widening to show its label, used to leave the pill at zero width (no visible current tab)
    const ro = new ResizeObserver(measure);
    ro.observe(bar);
    bar.querySelectorAll(".tab-slot").forEach((el) => ro.observe(el));
    // Switching to a right-to-left language mirrors the tabs without resizing them, so watch the direction too
    const mo = new MutationObserver(measure);
    mo.observe(document.documentElement, { attributes: true, attributeFilter: ["dir"] });
    return () => { ro.disconnect(); mo.disconnect(); };
  }, [tab, hidden]);

  const goAsk = (e: React.MouseEvent) => {
    // The persistent orb also handles the tap; this hits the disc if the orb hasn't painted yet.
    if ((e.target as HTMLElement).closest(".orb-host")) return;
    window.dispatchEvent(new CustomEvent("sushrut:orb-tap"));
  };

  return (
    <nav aria-label="Main" className={`tab-bar print:hidden lg:hidden ${hidden ? "is-away" : ""}`}>
      <div className="tab-bar-shell">
        <ul ref={rail} className="tab-bar-slots">
          <span ref={pill} className="tab-pill" aria-hidden />
          {TABS.slice(0, 2).map((n) => (
            <TabLink key={n.id} id={n.id} href={n.href} label={(t as any)[n.key]} current={tab === n.id} Icon={ICONS[n.id]} />
          ))}
          <li className="tab-orb-slot">
            <button type="button" className="tab-orb-disc" onClick={goAsk} aria-label={(t as any).navAsk || "Ask"}>
              <OrbSlot placement="dock" className="orb-slot-bar">
                <span aria-hidden className="orb-slot-fallback"><MessageCircle /></span>
              </OrbSlot>
            </button>
          </li>
          {TABS.slice(2).map((n) => (
            <TabLink key={n.id} id={n.id} href={n.href} label={(t as any)[n.key]} current={tab === n.id} Icon={ICONS[n.id]} />
          ))}
        </ul>
      </div>
    </nav>
  );
}

function TabLink({ id, href, label, current, Icon }: {
  id: TabId; href: string; label: string; current: boolean; Icon: LucideIcon;
}) {
  return (
    <li data-tab={id} className={`tab-slot ${current ? "is-on" : ""}`}>
      <Link href={href} aria-current={current ? "page" : undefined} title={label}
        className={`tab-item ${current ? "is-on" : ""}`}>
        <Icon aria-hidden className="tab-ico" strokeWidth={current ? 2.4 : 2} fill={current ? "currentColor" : "none"} />
        <span className="tab-label">{label}</span>
      </Link>
    </li>
  );
}

/** Desktop rail: same order, Ask as a first-class centre entry. It is a plain link to the Ask page: it used to fire
 *  the orb-tap event, which on the Ask page toggled the microphone instead of opening Ask, and elsewhere raced a
 *  second handler that sent it to a different URL. The orb docks here on other pages; on Home and Ask a glyph
 *  stands in for it. */
export function RailNav({ tab, askOn = false }: { tab: TabId | null; askOn?: boolean }) {
  const { t } = useI18n();
  const ask = (t as any).navAsk || "Ask";
  return (
    <nav aria-label="Main" className="rail-nav w-full flex-1">
      <ul>
        {TABS.slice(0, 2).map((n) => (
          <RailLink key={n.id} href={n.href} label={(t as any)[n.key]} current={tab === n.id} Icon={ICONS[n.id]} />
        ))}
        <li>
          <Link href="/ask" className="rail-orb" aria-current={askOn ? "page" : undefined} title={ask}>
            <OrbSlot placement="dock" className="orb-slot-rail">
              <span aria-hidden className="orb-slot-fallback"><MessageCircle /></span>
            </OrbSlot>
            <span>{ask}</span>
          </Link>
        </li>
        {TABS.slice(2).map((n) => (
          <RailLink key={n.id} href={n.href} label={(t as any)[n.key]} current={tab === n.id} Icon={ICONS[n.id]} />
        ))}
      </ul>
    </nav>
  );
}

function RailLink({ href, label, current, Icon }: { href: string; label: string; current: boolean; Icon: LucideIcon }) {
  return (
    <li>
      <Link href={href} aria-current={current ? "page" : undefined} title={label}
        className={`nav-item ${current ? "is-on" : ""}`}>
        <Icon aria-hidden className="h-[1.375rem] w-[1.375rem]" strokeWidth={current ? 2.4 : 2} fill={current ? "currentColor" : "none"} />
        <span>{label}</span>
      </Link>
    </li>
  );
}
