"use client";
// Client for the guided consultation API (services/api/app/routers/guided.py): start with what's wrong, answer one
// question at a time, get a summary, save it to the records or add a reminder.
import { api, downloadFile } from "@/lib/api";

export type Tone = "ok" | "warn" | "danger" | null;
export interface GOption { value: string; label: string; exclusive?: boolean }
export interface GScale {
  min: number; max: number; step: number; unit: string; start: number; ticks: number[];
  bands: { from: number; to: number; label: string; tone: Tone }[];
  skip: { value: string; label: string };
}
export interface GQuestion {
  key: string; kind: "single" | "multi" | "scale"; caption: string; icon: "heart" | "reading" | "person";
  card_title: boolean; text: string; options: GOption[]; scale: GScale | null;
}
export interface GAnswered { values: string[]; number?: number | null; label: string | null; skipped?: boolean }
export interface GTurn {
  role: "user" | "assistant"; at: string; text?: string;
  lead?: string | null; ask?: string | null; question?: GQuestion | null; answered?: GAnswered;
}
export interface GNote { key: string; label: string; value: string; pill: string; tone: Tone }
export interface GStage { key: string; label: string; fill: number; state: "done" | "active" | "todo" }
export interface GSummary {
  heading: string; note: string;
  conditions: { name: string; plain: string }[];
  doctor: { title: string; plain: string; alternative: string | null; qualification: string; timing: string; urgency: string; why: string; find: string };
  tests: { name: string; full: string; why: string }[];
  until_then: string[]; sooner: string; asked: number; minutes: number; urgent: boolean; share_text: string;
}
export interface GEmergency { kind: "emergency" | "urgent" | "mental_health"; messages: string[]; call_numbers: string[]; signs: string[] }
export interface GView {
  id: string; status: "asking" | "done" | "emergency"; lang: string; title: string | null; started_at: string;
  stages: GStage[]; stage: string; turns: GTurn[]; pending: string | null; notes: GNote[];
  still_to_ask: { key: string; label: string }[]; summary: GSummary | null; emergency: GEmergency | null;
  asked: number; disclaimer: string; saved: boolean;
}
export interface GAnswer { key: string; values?: string[]; number?: number | null; text?: string }

const BASE = "/consultations/guided";
const CURRENT = "sushrut.guided.current";

export const Guided = {
  start: (text: string, lang: string, channel: "text" | "voice") =>
    api<GView>(BASE, { method: "POST", body: JSON.stringify({ text, lang, channel }) }),
  get: (id: string) => api<GView>(`${BASE}/${encodeURIComponent(id)}`, { cache: "no-store" } as RequestInit),
  answer: (id: string, a: GAnswer) => api<GView>(`${BASE}/${encodeURIComponent(id)}/answer`, { method: "POST", body: JSON.stringify(a) }),
  save: (id: string) => api<{ encounter_id: string; saved: boolean }>(`${BASE}/${encodeURIComponent(id)}/save`, { method: "POST" }),
  reminder: (id: string) => downloadFile(`${BASE}/${encodeURIComponent(id)}/reminder.ics?hour=9`, "sushrut-follow-up.ics"),
  remember(id: string | null) {
    try { id ? localStorage.setItem(CURRENT, id) : localStorage.removeItem(CURRENT); } catch { /* private mode */ }
  },
  remembered(): string | null {
    try { return localStorage.getItem(CURRENT); } catch { return null; }
  },
};

/** The band a scale value falls in ("Moderate fever"). */
export function bandOf(scale: GScale, v: number) {
  return scale.bands.find((b) => v >= b.from && v < b.to) ?? scale.bands[scale.bands.length - 1];
}

export function fmtReading(v: number, unit: string) {
  return `${Math.abs(v - Math.round(v)) < 0.05 ? v.toFixed(0) : v.toFixed(1)}${unit}`;
}
