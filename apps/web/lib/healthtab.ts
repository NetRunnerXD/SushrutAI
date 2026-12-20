// The Health tab's data (app/routers/health_tab.py and /me/visit-summary), as the Health concept video shows it.
import { api, API, authFetch } from "@/lib/api";

export type Mood = "good" | "okay" | "unwell";
export type WeekDay = { day: string; mood: Mood | null; today: boolean; future: boolean };
export type FlagPoint = { at: string; value: number; value2?: number; label: string };
export type Flag = { measure: string; direction: "up" | "down"; outside_range: boolean; label: string; unit: string; text: string; points: FlagPoint[] };
export type TileStatus = "normal" | "high" | "low" | "steady" | "up" | "down";
export type Tile = { key: string; label: string; unit: string; has: boolean; value?: string; at?: string; source?: string;
  status?: TileStatus; series?: number[] };
export type VitalType = "bp_sys" | "bp_dia" | "hr" | "spo2" | "temp" | "glucose_f" | "glucose_pp" | "glucose_r" | "weight";
/** A reading that must not wait (services/api/app/safety/vital_alerts.py). */
export type VitalAlert = { code: string; level: "emergency" | "urgent"; type: VitalType; value: number; value2?: number | null; numbers: string[]; at?: string };
export type Daily = { alerts?: VitalAlert[]; today: string; checkin: { mood: Mood | null; at: string | null; week: WeekDay[] }; flags: Flag[]; tiles: Tile[] };

export type NumPoint = { at: string; value: number; value2: number | null; report: boolean; source: string; title: string | null; label: string;
  ids: string[]; time: string };
export type NumberPage = { key: string; label: string; unit: string; has: boolean; value?: string; status?: TileStatus;
  change: { direction: "up" | "down" | "same"; pct: number; since: string; since_at: string } | null;
  range2: { lo: number; hi: number } | null;
  range: { lo: number | null; hi: number | null; text: string | null }; scale: { min: number; max: number; step: number };
  points: NumPoint[]; ask: string[]; in_visit: boolean };

export type Tone = "neutral" | "warn" | "ok" | "accent";
export type Paper = { id: string; kind: "lab" | "prescription" | "scan"; title: string; place: string | null; sub: string;
  status: { text: string; tone: Tone } | null; href: string | null; reviewed?: boolean; day: string; mime: string | null; rx_id?: string;
  n?: number | null; abnormal?: number; modality?: string | null; scanned?: boolean };

export type ReadRow = { name: string; value: number | null; value_text: string | null; unit: string | null; range: string | null;
  out: "H" | "L" | null; tag: string | null; pct: number | null; bar: { lo: number; hi: number; value: number } | null };
export type Readout = { id: string; place: string | null; day: string; date: string; from_photo: boolean; saved: boolean; values: any[];
  count: number; outside: number; in_range: number;
  groups: { key: string; name: string; outside: number; count: number; rows: ReadRow[] }[];
  all_in_range: { key: string; name: string; count: number }[] };

export const loadDaily = () => api<Daily>("/me/health/daily");
export const loadNumber = (key: string) => api<NumberPage>(`/me/health/numbers/${key}`);
export const loadPapers = () => api<Paper[]>("/me/health/papers");
export const loadReadout = (id: string) => api<Readout>(`/me/health/readout/${id}`);
export const loadVisit = () => api<any>("/me/visit-summary");

// ---- readings typed in at home. Errors are shown beside the form, so no pop-up as well (silent).
export const MEASURE_TYPES: Record<string, VitalType[]> = { bp: ["bp_sys", "bp_dia"], glucose_f: ["glucose_f"], glucose_pp: ["glucose_pp"],
  glucose_r: ["glucose_r"], weight: ["weight"], hr: ["hr"], spo2: ["spo2"], temp: ["temp"] };
export const ALERT_MEASURE: Record<string, string> = Object.fromEntries(Object.entries(MEASURE_TYPES).flatMap(([m, ts]) => ts.map((x) => [x, m])));
/** What the server accepts (VITAL_RANGES in app/routers/profile.py), checked here first so the answer is instant. */
export const LIMITS: Record<VitalType, [number, number]> = { bp_sys: [50, 260], bp_dia: [30, 160], hr: [25, 250], spo2: [50, 100], temp: [30, 44],
  glucose_f: [20, 700], glucose_pp: [20, 900], glucose_r: [20, 900], weight: [0.5, 350] };
const changed = () => window.dispatchEvent(new Event("sushrut:data-changed"));
export async function saveReadings(rows: { type: VitalType; value: number; measured_at?: string }[]) {
  const r = await api<{ ids: string[]; alerts: VitalAlert[] }>("/me/vitals", { method: "POST", body: JSON.stringify(rows) }, true, true);
  changed();
  return r;
}
export async function editReading(id: string, value: number) { await api(`/me/vitals/${id}`, { method: "PATCH", body: JSON.stringify({ value }) }, true, true); changed(); }
export async function deleteReadings(ids: string[]) { for (const id of ids) await api(`/me/vitals/${id}`, { method: "DELETE" }, true, true); changed(); }

export async function checkIn(mood: Mood) {
  await api("/me/checkins", { method: "POST", body: JSON.stringify({ mood }) }, true, true);
  window.dispatchEvent(new Event("sushrut:data-changed"));
}

export const addToVisit = (key: string) => api<{ in_visit: boolean }>(`/me/health/numbers/${key}/visit`, { method: "POST" });
export const removeFromVisit = (key: string) => api<{ in_visit: boolean }>(`/me/health/numbers/${key}/visit`, { method: "DELETE" });
export const remindToCheck = (key: string) =>
  api<{ due_day: string; label: string }>(`/me/health/numbers/${key}/remind`, { method: "POST", body: JSON.stringify({ days: 7 }) });

/** Save a lab report's values as they were read (the readout's "Save to my records"). */
export async function saveReport(r: Readout) {
  const results = r.values.map((v: any) => ({ test_name: v.test_name, loinc_code: v.loinc_code ?? null, value: v.value ?? null,
    value_text: v.value_text ?? null, unit: v.unit ?? null, ref_low: v.ref_low ?? null, ref_high: v.ref_high ?? null }));
  await api(`/reports/${r.id}/confirm`, { method: "POST", body: JSON.stringify({ results, report_date: r.day, title: r.place }) });
  window.dispatchEvent(new Event("sushrut:data-changed"));
}

/** The doctor visit sheet as a one-page PDF (a Blob), from /me/visit-sheet/export. */
export async function visitPdf(): Promise<Blob> {
  const r = await authFetch(`${API}/me/visit-sheet/export`);
  if (!r.ok) throw new Error("Could not make the PDF. Please try again.");
  return r.blob();
}

/** The sheet as plain text, for the QR code and for sharing as text. */
export function visitText(s: any, L: { meds: string; numbers: string; worse: string; allergies: string; questions: string }): string {
  const lines: string[] = [];
  const name = s?.patient?.name;
  if (name) lines.push(name + (s.patient.age ? `, ${s.patient.age}` : ""));
  if (s?.medicines?.length) lines.push(`${L.meds}: ` + s.medicines.map((m: any) => m.name + (m.how ? ` (${m.how.toLowerCase()})` : "")).join("; "));
  const nums = (s?.readings ?? []).slice(0, 6).map((r: any) => `${r.label} ${fmt(r.latest)} ${r.unit}`);
  if (nums.length) lines.push(`${L.numbers}: ` + nums.join("; "));
  for (const w of s?.worsening ?? []) lines.push(`${L.worse}: ${w.label} ` + w.points.map((p: any) => fmt(p)).join(" > ") + ` ${w.unit}`);
  const ac = [...(s?.allergies ?? []).map((a: string) => `${a} allergy`), ...(s?.conditions ?? [])];
  if (ac.length) lines.push(`${L.allergies}: ` + ac.join(", "));
  return lines.join("\n");
}

export function fmt(p: { value: number; value2?: number | null }): string {
  const n = (v: number) => (Number.isInteger(v) ? String(v) : String(+v.toFixed(1)));
  return p.value2 != null ? `${n(p.value)}/${n(p.value2)}` : n(p.value);
}

/** The latest numbers on the visit sheet: blood pressure, fasting sugar, HbA1c and weight first, as the video. */
export function sheetNumbers(readings: any[]): any[] {
  const pref = ["bp", "glucose_f", "hba1c", "weight", "hr", "chol", "ldl", "spo2"];
  return [...readings].sort((a, b) => (pref.indexOf(a.measure) + 99) % 99 - (pref.indexOf(b.measure) + 99) % 99 || 0).slice(0, 4);
}
