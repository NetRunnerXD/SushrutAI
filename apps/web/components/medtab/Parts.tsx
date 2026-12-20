"use client";

import { BedDouble, Check, CheckCircle2, ChevronRight, Moon, PiggyBank, Sun, Sunrise, type LucideIcon } from "lucide-react";
import { useI18n, fill } from "@/lib/i18n";
import { clock12, pillColours, shortDate, weekAround, type Dose, type Slot, type TabMed } from "@/lib/medtab";

export const SLOT_ICON: Record<Slot | "as_needed", LucideIcon> = {
  morning: Sunrise, afternoon: Sun, night: Moon, bedtime: BedDouble, as_needed: Sun,
};

/** The two-tone capsule on a soft disc that stands for one medicine. */
export function PillAvatar({ i, size = "md" }: { i: number; size?: "sm" | "md" | "lg" }) {
  const [a, b] = pillColours(i);
  return (
    <span className={`mt-pill mt-pill-${size}`} aria-hidden>
      <svg viewBox="-32 -32 64 64">
        <g transform="rotate(-35)">
          <clipPath id={`pl${i}`}><rect x="-20" y="-11" width="20" height="22" /></clipPath>
          <rect x="-20" y="-10" width="40" height="20" rx="10" fill={b} />
          <rect x="-20" y="-10" width="40" height="20" rx="10" fill={a} clipPath={`url(#pl${i})`} />
          <rect x="-20" y="-10" width="40" height="20" rx="10" fill="none" stroke="currentColor" strokeOpacity=".22" strokeWidth="1.4" />
        </g>
      </svg>
    </span>
  );
}

/** Seven days around today; the chosen one is filled. Tapping a day shows that day's doses. */
export function WeekStrip({ today, day, onPick }: { today: string; day: string; onPick: (iso: string) => void }) {
  const { lang } = useI18n();
  const fmt = new Intl.DateTimeFormat(lang === "hi" ? "hi-IN" : "en-IN", { weekday: "short", timeZone: "UTC" });
  return (
    <ol className="mt-week" aria-label="Week">
      {weekAround(today).map((d) => {
        const sel = d.iso === day;
        const [y, m, dd] = d.iso.split("-").map(Number);
        return (
          <li key={d.iso}>
            <button type="button" onClick={() => onPick(d.iso)} aria-pressed={sel}
              className={`mt-day ${sel ? "is-on" : ""} ${d.iso < today ? "is-past" : ""}`}
              aria-label={new Date(Date.UTC(y, m - 1, dd)).toLocaleDateString("en-IN", { weekday: "long", day: "numeric", month: "long", timeZone: "UTC" })}>
              <span className="mt-day-w">{fmt.format(new Date(Date.UTC(y, m - 1, dd)))}</span>
              <span className="mt-day-n">{d.day}</span>
            </button>
          </li>
        );
      })}
    </ol>
  );
}

/** Doses taken out of doses due, as a ring. */
export function Ring({ done, total }: { done: number; total: number }) {
  const { t } = useI18n();
  const r = 40, c = 2 * Math.PI * r, frac = total ? Math.min(1, done / total) : 0;
  return (
    <div className="mt-ring" role="img" aria-label={`${done}/${total} ${t.mtab.takenToday}`}>
      <svg viewBox="-50 -50 100 100" aria-hidden>
        <circle r={r} className="mt-ring-track" />
        {frac > 0 && <circle r={r} className="mt-ring-fill" strokeDasharray={`${c * frac} ${c}`} transform="rotate(-90)" />}
        <text y="9" textAnchor="middle">{done}/{total}</text>
      </svg>
      <span>{t.mtab.takenToday}</span>
    </div>
  );
}

/** One dose: time, medicine, note, and Taken (which turns into the time it was marked). */
export function DoseCard({ d, idx, onTake, onSkip, canMark, pressing }: {
  d: Dose; idx: number; onTake: () => void; onSkip: () => void; canMark: boolean; pressing?: boolean;
}) {
  const { t } = useI18n();
  const taken = d.status === "taken";
  const skipped = d.status === "skipped";
  return (
    <li className={`mt-dose ${taken ? "is-taken" : ""} ${skipped ? "is-skipped" : ""}`}>
      <PillAvatar i={idx} size="lg" />
      <div className="mt-dose-text">
        <p className="mt-dose-top">{d.time && <span className="mt-dose-time">{clock12(d.time)}</span>}
          <span className="mt-dose-name">{d.name}</span></p>
        <p className="mt-dose-note">{d.note}</p>
      </div>
      {skipped ? (
        <button type="button" className="mt-skipped" onClick={onSkip} disabled={!canMark}
          aria-label={`${d.name}: ${t.skipped}. ${t.mtab.undo}`}>{t.skipped}</button>
      ) : taken ? (
        <button type="button" className="mt-taken" onClick={onTake} disabled={!canMark}
          aria-label={`${d.name}: ${t.mtab.taken} ${clock12(d.marked_at)}. ${t.mtab.undo}`}>
          <CheckCircle2 aria-hidden /><span>{clock12(d.marked_at)}</span>
        </button>
      ) : (
        <span className="mt-dose-acts">
          {canMark && <button type="button" className="mt-skip" onClick={onSkip} aria-label={`${t.skip}: ${d.name}`}>{t.skip}</button>}
          <button type="button" className={`mt-btn mt-btn-out mt-take ${pressing ? "is-press" : ""}`} onClick={onTake} disabled={!canMark}
            aria-label={`${t.mtab.taken}: ${d.name}`}>
            <Check aria-hidden /><span>{canMark ? t.mtab.taken : t.mtab.notYet}</span>
          </button>
        </span>
      )}
    </li>
  );
}

/** A medicine under "My medicines": name, salt, and how long the course lasts. */
export function MyMedCard({ m, idx, onOpen, hidden }: { m: TabMed; idx: number; onOpen: (el: HTMLElement) => void; hidden?: boolean }) {
  const { t, lang } = useI18n();
  const s = m.supply;
  const left = s ? (s.days_left === 1 ? t.mtab.dayLeft : fill(t.mtab.daysLeft, { n: s.days_left })) : null;
  return (
    <li>
      <button type="button" className={`mt-card mt-mymed ${hidden ? "is-hidden" : ""}`} data-med={m.id}
        onClick={(e) => onOpen(e.currentTarget)} aria-haspopup="dialog">
        <PillAvatar i={idx} />
        <span className="mt-mymed-text">
          <span className="mt-mymed-name">{m.name}</span>
          {m.salt && <span className="mt-mymed-salt">{m.salt}</span>}
          {s && (
            <span className="mt-supply">
              <span className="mt-bar" aria-hidden><span style={{ width: `${Math.max(2, Math.round((s.share_left ?? 0) * 100))}%` }} /></span>
              <span className="mt-supply-text">{left}<span className="mt-refill"> · {fill(t.mtab.refillBy, { d: shortDate(s.refill_by, lang === "hi" ? "hi-IN" : "en-IN") })}</span></span>
            </span>
          )}
        </span>
        <ChevronRight aria-hidden className="mt-chev" />
      </button>
    </li>
  );
}

export function SavingsCard({ inr, onOpen }: { inr: string; onOpen?: () => void }) {
  const { t } = useI18n();
  return (
    <button type="button" className="mt-card mt-save" onClick={onOpen}>
      <span className="mt-save-ico" aria-hidden><PiggyBank /></span>
      <span className="mt-save-text">
        <span className="mt-save-head">{fill(t.mtab.saveCourse, { p: inr })}</span>
        <span className="mt-save-sub">{t.mtab.sameSalts}</span>
      </span>
      <ChevronRight aria-hidden className="mt-chev" />
    </button>
  );
}
