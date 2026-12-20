"use client";

import { AlertTriangle, CheckCircle2, CircleAlert, MapPin, Navigation, PiggyBank, Phone, X } from "lucide-react";
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { fill, useI18n } from "@/lib/i18n";
import { directions, KENDRA_MAP, nearestKendras, type Kendra, type KendraAnswer } from "@/lib/kendras";
import { clock12, inr, loadDetail, type TabDetail, type TabMed } from "@/lib/medtab";
import { locationAllowed } from "@/lib/nearby";
import { AskAbout } from "@/components/AskAbout";
import { KendraMap } from "./KendraMap";
import { PillAvatar, SLOT_ICON } from "./Parts";

const EASE = "cubic-bezier(0.2, 0, 0, 1)";

/**
 * One medicine's page, opened from its card with a container transform: the card's box grows into the sheet, the
 * card's contents fade out early and the page's contents fade in once the box has nearly arrived. Closing runs it
 * back into the card. Focus moves into the sheet and back to the card; Escape closes it.
 */
export function MedDetail({ med, idx, order, from, onClose }: {
  med: TabMed; idx: number; order: Record<string, number>; from: HTMLElement | null; onClose: () => void;
}) {
  const { t } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  const scrim = useRef<HTMLDivElement>(null);
  const [d, setD] = useState<TabDetail | null>(null);
  const [closing, setClosing] = useState(false);
  useEffect(() => { loadDetail(med.id).then(setD).catch(() => setD(null)); }, [med.id]);

  const reduce = typeof window !== "undefined" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const morph = useCallback((open: boolean) => {
    const el = box.current;
    if (!el) return Promise.resolve();
    const end = el.getBoundingClientRect();
    const start = from?.getBoundingClientRect();
    const fade = [{ opacity: open ? 0 : 1 }, { opacity: open ? 1 : 0 }];
    scrim.current?.animate(fade, { duration: reduce ? 0 : 420, easing: EASE, fill: "forwards" });
    if (!start || reduce) {
      return el.animate([{ opacity: open ? 0 : 1 }, { opacity: open ? 1 : 0 }], { duration: reduce ? 1 : 200, fill: "forwards" }).finished;
    }
    const g = el.querySelector<HTMLElement>(".mt-ghost-row");
    if (g) { g.style.left = `${start.left - end.left}px`; g.style.top = `${start.top - end.top}px`; g.style.width = `${start.width}px`; }
    const clip = (r: DOMRect) => `inset(${r.top - end.top}px ${end.right - r.right}px ${end.bottom - r.bottom}px ${r.left - end.left}px round 24px)`;
    const frames = [{ clipPath: clip(start) }, { clipPath: `inset(0px 0px 0px 0px round 32px)` }];
    const a = el.animate(open ? frames : [...frames].reverse(), { duration: open ? 560 : 480, easing: EASE, fill: "forwards" });
    el.querySelector(".mt-sheet-in")?.animate(open ? [{ opacity: 0 }, { opacity: 0, offset: 0.55 }, { opacity: 1 }]
      : [{ opacity: 1 }, { opacity: 0, offset: 0.4 }, { opacity: 0 }], { duration: open ? 560 : 480, fill: "forwards" });
    el.querySelector(".mt-sheet-ghost")?.animate(open ? [{ opacity: 1 }, { opacity: 0, offset: 0.3 }, { opacity: 0 }]
      : [{ opacity: 0 }, { opacity: 0, offset: 0.5 }, { opacity: 1 }], { duration: open ? 560 : 480, fill: "forwards" });
    return a.finished;
  }, [from, reduce]);

  useLayoutEffect(() => { morph(true); }, [morph]);
  const close = useCallback(() => {
    if (closing) return;
    setClosing(true);
    morph(false).then(() => { onClose(); from?.focus(); });
  }, [closing, morph, onClose, from]);

  useEffect(() => {
    const el = box.current;
    el?.querySelector<HTMLElement>(".mt-close")?.focus();
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") { e.preventDefault(); close(); }
      if (e.key === "Tab" && el) {
        const f: HTMLElement[] = Array.from(el.querySelectorAll<HTMLElement>('a[href],button:not([disabled])'));
        if (!f.length) return;
        if (e.shiftKey && document.activeElement === f[0]) { e.preventDefault(); f.at(-1)!.focus(); }
        else if (!e.shiftKey && document.activeElement === f.at(-1)) { e.preventDefault(); f[0].focus(); }
      }
    };
    document.addEventListener("keydown", onKey);
    const prev = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => { document.removeEventListener("keydown", onKey); document.body.style.overflow = prev; };
  }, [close]);

  const m = d ?? med;
  const sub = [m.salt, m.form ? (m.form.toUpperCase() === "CAP" ? "Capsule" : m.form.toUpperCase() === "TAB" ? "Tablet" : null) : null,
    m.doctor ? fill(t.mtab.by, { name: m.doctor.replace(/^dr\.?\s*/i, "") }) : null].filter(Boolean).join("  ·  ");

  return createPortal(
    <div className="mt-layer" role="presentation">
      <div ref={scrim} className="mt-scrim" onClick={close} />
      <div ref={box} className="mt-sheet" role="dialog" aria-modal="true" aria-labelledby="mt-sheet-title">
        <div className="mt-sheet-ghost" aria-hidden>
          <div className="mt-ghost-row">
            <PillAvatar i={idx} />
            <span><b>{med.name}</b>{med.salt && <span>{med.salt}</span>}</span>
          </div>
        </div>
        <div className="mt-sheet-in">
          <header className="mt-sheet-head">
            <PillAvatar i={idx} size="lg" />
            <div className="min-w-0">
              <h2 id="mt-sheet-title" className="mt-sheet-title">{m.name}</h2>
              {sub && <p className="mt-sheet-sub">{sub}</p>}
            </div>
            <button type="button" className="mt-close" onClick={close} aria-label={t.mtab.close}><X aria-hidden /></button>
          </header>
          <div className="mt-sheet-grid">
            <div className="mt-sheet-a">
              <PriceBlock m={m} />
              <HowToTake m={m} />
            </div>
            <div className="mt-sheet-b">
              <KendraBlock />
              <OthersBlock d={d} order={order} />
            </div>
          </div>
          <div className="mt-sheet-ask"><AskAbout refId={`med:${m.id}`} label={m.name} /></div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

function PriceBlock({ m }: { m: TabMed }) {
  const { t } = useI18n();
  const p = m.price;
  const [go, setGo] = useState(false);
  useEffect(() => { const id = requestAnimationFrame(() => requestAnimationFrame(() => setGo(true))); return () => cancelAnimationFrame(id); }, []);
  if (p.unit_inr == null) {
    return <section className="mt-panel"><h3 className="mt-kicker">{t.mtab.sameSaltLower}</h3><p className="mt-muted">{t.mtab.noPrice}</p></section>;
  }
  const rows: [string, string, number, string, string][] = [[m.name, t.mtab.yourBrand, p.unit_inr, "brand", inr(p.unit_inr)]];
  if (p.ja_unit_inr != null) rows.push([m.salt || p.ja_name || "", t.mtab.janAushadhi, p.ja_unit_inr, "ja", inr(p.ja_unit_inr)]);
  return (
    <section className="mt-panel mt-price">
      <h3 className="mt-kicker">{t.mtab.sameSaltLower}</h3>
      <ul className="mt-price-rows">
        {rows.map(([name, who, v, kind, label]) => (
          <li key={kind} className={`mt-price-row is-${kind}`}>
            <p><span className="mt-price-name">{name}</span><span className="mt-price-who">  ·  {who}</span>
              <span className="mt-price-v">{fill(t.mtab.each, { p: label })}</span></p>
            <span className="mt-pbar" aria-hidden><span style={{ width: go ? `${Math.max(3, (100 * v) / p.unit_inr!)}%` : "0%" }} /></span>
          </li>
        ))}
      </ul>
      {p.save_inr != null && (
        <div className="mt-price-save">
          <PiggyBank aria-hidden />
          <div><p className="mt-price-save-h">{fill(t.mtab.saveCourse, { p: inr(p.save_inr, true) })}</p>
            <p className="mt-muted">{t.mtab.askFirst}</p></div>
        </div>
      )}
    </section>
  );
}

function HowToTake({ m }: { m: TabMed }) {
  const { t } = useI18n();
  if (!m.how_to_take?.length) return null;
  return (
    <section className="mt-panel mt-how">
      <h3 className="mt-kicker">{t.mtab.howToTake}</h3>
      <ul>
        {m.how_to_take.map((h) => {
          const Icon = SLOT_ICON[h.slot];
          const [amount, ...rest] = h.note.split(" · ");
          return (
            <li key={h.slot}>
              <Icon aria-hidden />
              <div><p className="mt-how-h">{fill(t.mtab.slotCount, { slot: t.mtab[h.slot], n: amount })}</p>
                {rest.length > 0 && <p className="mt-muted">{rest.join(" · ").replace(/^./, (c) => c.toUpperCase())}</p>}</div>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function KendraBlock() {
  const { t } = useI18n();
  const [ans, setAns] = useState<KendraAnswer | null>(null);
  const [state, setState] = useState<"idle" | "asking" | "failed">("idle");
  const find = useCallback(() => {
    setState("asking");
    nearestKendras().then((a) => { setAns(a); setState("idle"); }).catch(() => setState("failed"));
  }, []);
  useEffect(() => { locationAllowed().then((ok) => { if (ok) find(); }); }, [find]);
  const k: (Kendra & { open_status?: any; opening_hours?: string | null }) | undefined = ans?.kendras?.[0] as any;
  const you = (ans as any)?.from as { lat: number; lon: number } | undefined;
  const os = k?.open_status;
  const hours = os ? (os.always ? t.mtab.open24 : os.open ? fill(t.mtab.openUntil, { t: clock12(os.until) })
    : os.opens ? fill(t.mtab.opensAt, { t: clock12(os.opens) }) : t.mtab.closedNow) : null;
  return (
    <section className="mt-panel mt-kendra">
      <h3 className="mt-kicker">{t.mtab.nearest}</h3>
      {k && you ? (
        <>
          <KendraMap you={you} to={k} />
          <p className="mt-kendra-name">{k.name}</p>
          <p className="mt-muted">{[fill(t.mtab.away, { km: k.distance_km }), hours].filter(Boolean).join("  ·  ")}</p>
          <div className="mt-kendra-acts">
            <a className="mt-btn mt-btn-fill" href={directions(k)} target="_blank" rel="noreferrer"><Navigation aria-hidden />{t.mtab.directions}</a>
            {k.phone && <a className="mt-btn mt-btn-out" href={`tel:${k.phone}`}><Phone aria-hidden />{t.mtab.call}</a>}
          </div>
        </>
      ) : ans && !ans.kendras?.length ? (
        <>
          <p className="mt-muted">{t.mtab.noKendra}</p>
          <a className="mt-btn mt-btn-out" href={KENDRA_MAP} target="_blank" rel="noreferrer"><MapPin aria-hidden />{t.mtab.searchMaps}</a>
        </>
      ) : (
        <>
          <p className="mt-muted">{t.mtab.locWhy}</p>
          <div className="mt-kendra-acts">
            <button type="button" className="mt-btn mt-btn-fill" onClick={find} disabled={state === "asking"}><MapPin aria-hidden />{t.mtab.findKendra}</button>
            {state === "failed" && <a className="mt-btn mt-btn-out" href={KENDRA_MAP} target="_blank" rel="noreferrer">{t.mtab.searchMaps}</a>}
          </div>
        </>
      )}
    </section>
  );
}

function OthersBlock({ d, order }: { d: TabDetail | null; order: Record<string, number> }) {
  const { t } = useI18n();
  if (!d) return <section className="mt-panel mt-others"><h3 className="mt-kicker">{t.mtab.withOthers}</h3><div className="skeleton h-10" /></section>;
  return (
    <section className="mt-panel mt-others">
      <h3 className="mt-kicker">{t.mtab.withOthers}</h3>
      {d.with_others.length === 0 ? <p className="mt-muted">{t.mtab.onlyOne}</p> : (
        <ul>
          {d.with_others.map((o, i) => {
            const avoid = o.findings.some((f) => f.severity === "avoid");
            const caution = !avoid && o.findings.length > 0;
            const label = !o.checked || d.check_unavailable ? t.mtab.notChecked : avoid ? t.mtab.avoid : caution ? t.mtab.checkFirst : t.mtab.noWarnings;
            const tone = !o.checked || d.check_unavailable ? "muted" : avoid ? "danger" : caution ? "warn" : "ok";
            const Icon = tone === "ok" ? CheckCircle2 : tone === "danger" ? CircleAlert : AlertTriangle;
            return (
              <li key={o.id}>
                <PillAvatar i={order[o.id] ?? i + 1} size="sm" />
                <span className="mt-others-name">{o.name}</span>
                <span className={`mt-chip is-${tone}`}><Icon aria-hidden />{label}</span>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
