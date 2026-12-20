"use client";

import { api } from "./api";

/** The Medicine tab's data: today's doses (GET /me/doses) and the medicines with course, supply and price
 *  (GET /me/medicine-tab). Shapes follow services/api/app/routers/{records,medicine_tab}.py. */

export type Slot = "morning" | "afternoon" | "night" | "bedtime";

export type Dose = {
  medication_id: string; name: string; slot: "morning" | "afternoon" | "night" | "as_needed"; section: Slot | "as_needed";
  time: string | null; timing: string | null; status: "taken" | "skipped" | null; marked_at: string | null;
  note: string; product_id: string | null; days_left: number | null;
};
export type DayDoses = { day: string; today: string; items: Dose[]; progress: { done: number; total: number } };

export type TabMed = {
  id: string; name: string; salt: string | null; product_id: string | null; form: string | null;
  code: string | null; timing: string | null; slots: Record<Slot, number>; per_day: number | null;
  course_days: number | null; start_date: string | null; end_date: string | null;
  supply: { units_total: number; units_left: number; days_left: number; refill_by: string; share_left: number } | null;
  price: { unit_inr: number | null; basis: string | null; unit_word: string | null; course_inr: number | null;
           ja_unit_inr: number | null; ja_name: string | null; ja_course_inr: number | null; save_inr: number | null };
  doctor: string | null; rx_id: string | null;
  how_to_take: { slot: Slot; count: number; note: string }[];
};
export type TabOverview = { today: string; medicines: TabMed[]; savings: { inr: number | null; medicines: number; source: string } };
export type TabDetail = TabMed & {
  with_others: { id: string; name: string; findings: any[]; checked: boolean }[];
  check_source: string | null; check_unavailable: boolean;
};

export const loadDoses = (day?: string) => api<DayDoses>(`/me/doses${day ? `?day=${day}` : ""}`);
export const loadOverview = () => api<TabOverview>("/me/medicine-tab");
export const loadDetail = (id: string) => api<TabDetail>(`/me/medicine-tab/${encodeURIComponent(id)}`);
export const markDose = (d: Dose, status: "taken" | "skipped" | "clear", day?: string) =>
  api("/me/doses", { method: "POST", body: JSON.stringify({ medication_id: d.medication_id, slot: d.slot, status, day }) });

/** "08:00" -> "8:00 AM" (the clock the concept shows; a 24-hour reader still reads it). */
export function clock12(hhmm: string | null | undefined): string {
  if (!hhmm) return "";
  const m = String(hhmm).match(/^(\d{1,2}):(\d{2})/);
  if (!m) return String(hhmm);
  const h = Number(m[1]);
  return `${h % 12 || 12}:${m[2]} ${h < 12 ? "AM" : "PM"}`;
}

/** "8 AM" where the minutes are 00 (the short form a phone's snackbar has room for). */
export const clockShort = (hhmm: string) => clock12(hhmm).replace(":00 ", " ");

/** "8:00 AM, 9:00 AM and 9:00 PM" (short: "8 AM, 9 AM and 9 PM"). */
export function joinTimes(times: string[], and: string, short = false): string {
  const t = times.map(short ? clockShort : clock12);
  return t.length <= 1 ? (t[0] ?? "") : `${t.slice(0, -1).join(", ")} ${and} ${t.at(-1)}`;
}

/** Two-tone capsule colours, one pair per medicine in list order (the first is the aqua one, as in the concept). */
const PILLS: [string, string][] = [
  ["#5FB9BE", "#F3F7F7"], ["#E6B84A", "#F6E7B8"], ["#E58A7A", "#F8DCD5"], ["#8E86D8", "#E5E2FA"],
  ["#7DBA6E", "#E3F1DD"], ["#5C8FD6", "#DCE8F8"],
];
export const pillColours = (i: number): [string, string] => PILLS[((i % PILLS.length) + PILLS.length) % PILLS.length];

/** Rupees as the concept shows them: "₹16", "₹1.10", "₹533". */
export function inr(n: number | null | undefined, whole = false): string {
  if (n == null) return "";
  if (whole || Number.isInteger(n)) return `₹${Math.round(n).toLocaleString("en-IN")}`;
  return `₹${n.toFixed(2)}`;
}

/** The seven days shown above the doses: three before today, today, three after. ISO dates, local clock. */
export function weekAround(todayIso: string): { iso: string; dow: number; day: number }[] {
  const [y, mo, d] = todayIso.split("-").map(Number);
  return Array.from({ length: 7 }, (_, i) => {
    const dt = new Date(Date.UTC(y, mo - 1, d + i - 3));
    return { iso: dt.toISOString().slice(0, 10), dow: dt.getUTCDay(), day: dt.getUTCDate() };
  });
}

/** "19 Jan" from an ISO date. */
export function shortDate(iso: string | null | undefined, locale = "en-IN"): string {
  if (!iso) return "";
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString(locale, { day: "numeric", month: "short", timeZone: "UTC" });
}

/** A prescription photo picked on the Medicine tab, handed to the reading screen so it can show the photo at once
 *  and read it, without a second pick. Kept in memory only, for one navigation. */
let pending: File | null = null;
export function handOver(f: File) { pending = f; }
export function takeHandOver(): File | null { const f = pending; pending = null; return f; }
