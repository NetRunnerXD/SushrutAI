import { api } from "./api";

export type Place = { name: string; kind: string; phone: string | null; distance_km: number; emergency_dept?: boolean;
                      address?: string | null;
                      dial?: string | null;        // what the dialler gets; null when the map's number can't be dialled as written
                      checked?: boolean;           // the number matched Google Maps
                      reported_dead?: boolean };   // several people said it did not connect
export type Nearby = { places: Place[]; national: { name: string; phone: string }[]; lat: number; lon: number; at?: number;
                       best?: Place | null;        // the place for the big call button; null: 108 goes first
                       unavailable?: boolean; phones_incomplete?: boolean };  // map down, or Google phone lookup failed

const KEY = "sushrut.nearby";
const DEAD = "sushrut.nearbyDead";
const NATIONAL = new Set(["108", "112", "102", "14416"]);
const BEST_MAX_KM = 25;

/** The phone's location (asks for permission the first time). */
export function position(timeoutMs = 10000): Promise<GeolocationPosition> {
  return new Promise((res, rej) => {
    if (!("geolocation" in navigator)) { rej(new Error("no geolocation")); return; }
    navigator.geolocation.getCurrentPosition(res, rej, { enableHighAccuracy: false, timeout: timeoutMs, maximumAge: 300000 });
  });
}

/** True when location was already allowed for this site, so a lookup will not pop up a permission prompt. */
export async function locationAllowed(): Promise<boolean> {
  try { return (await navigator.permissions.query({ name: "geolocation" })).state === "granted"; } catch { return false; }
}

/** Nearest hospitals / ambulance services; the last list is kept on the device for when there is no signal. */
export async function findNearby(): Promise<Nearby> {
  try {
    const p = await position();
    const r = await api<Nearby>(`/emergency/nearby?lat=${p.coords.latitude}&lon=${p.coords.longitude}`);
    if (r.unavailable) return cachedNearby() ?? r;  // keep the last good list rather than an empty one
    try { localStorage.setItem(KEY, JSON.stringify({ ...r, at: Date.now() })); } catch { /* ignore */ }
    return withDeadMarked(r);
  } catch (e) {
    const cached = cachedNearby();
    if (cached) return cached;
    throw e;
  }
}

export function cachedNearby(): Nearby | null {
  try { const c = localStorage.getItem(KEY); return c ? withDeadMarked(JSON.parse(c)) : null; } catch { return null; }
}

/** What to dial for a place: the server's checked number, or for an older server only a +91 / toll-free / short number. */
export function dialOf(p: Place): string | null {
  if (p.dial !== undefined) return p.dial;
  const d = (p.phone ?? "").split(/[;,/]/)[0].replace(/[^\d+]/g, "");
  return /^(\+\d{10,15}|1[0-9]{2,4}|1800\d{6,7}|1860\d{6,7})$/.test(d) ? d : null;
}

function deadNumbers(): Set<string> {
  try { return new Set(JSON.parse(localStorage.getItem(DEAD) ?? "[]")); } catch { return new Set(); }
}

/** Numbers this person said did not connect lose the big button on this device straight away. */
function withDeadMarked(n: Nearby): Nearby {
  const dead = deadNumbers();
  if (!dead.size) return n;
  const places = n.places.map((p) => (dialOf(p) && dead.has(dialOf(p)!) ? { ...p, reported_dead: true } : p));
  const best = n.best && dead.has(dialOf(n.best) ?? "") ? pickBest(places) : n.best;
  return { ...n, places, best };
}

/** Same rule as the server: nearest dialable place within 25 km, ambulance stations and emergency departments 1 km ahead. */
export function pickBest(places: Place[]): Place | null {
  const score = (p: Place) => p.distance_km - (p.kind === "ambulance" ? 1 : 0) - (p.emergency_dept ? 1 : 0);
  const ok = places.filter((p) => { const d = dialOf(p); return d && !NATIONAL.has(d) && !p.reported_dead && p.distance_km <= BEST_MAX_KM; });
  return ok.sort((a, b) => score(a) - score(b))[0] ?? null;
}

/** The place for the big button: the server's pick when it sent one, else the same rule here (older server). */
export function nearestToCall(n: Nearby | null): Place | null {
  if (!n) return null;
  return n.best !== undefined ? n.best : pickBest(n.places);
}

/** The nearest place with a direct number, else the national ambulance number. */
export function bestToCall(n: Nearby | null): { name: string; phone: string } {
  const p = nearestToCall(n);
  return p ? { name: p.name, phone: dialOf(p)! } : { name: "Ambulance", phone: "108" };
}

/** Did the call connect? Kept on this device, and sent to the server, which counts answers from many people. */
export async function reportNumber(dial: string, connected: boolean): Promise<void> {
  const dead = deadNumbers();
  if (connected) dead.delete(dial); else dead.add(dial);
  try { localStorage.setItem(DEAD, JSON.stringify([...dead])); } catch { /* ignore */ }
  try {
    await api("/emergency/report", { method: "POST", body: JSON.stringify({ dial, connected }) }, true, true);
  } catch { /* offline or older server: the answer still counts on this device */ }
}
