import { api } from "./api";
import { position } from "./nearby";

export type Kendra = { code: string; name: string; address: string | null; district?: string | null; state?: string | null;
                       pin?: string | null; phone: string | null; lat: number; lon: number; distance_km: number };
export type KendraAnswer = { kendras: Kendra[]; source: string | null; source_url?: string | null; as_of: string | null;
                             official: boolean; unavailable: boolean; note: string; max_km?: number };

/** A map search, for when the location is refused or nothing is listed near the person. */
export const KENDRA_MAP = "https://www.google.com/maps/search/Jan+Aushadhi+Kendra+near+me";

/** Directions in the phone's map app to one Kendra. */
export const directions = (k: Kendra) => `https://www.google.com/maps/dir/?api=1&destination=${k.lat},${k.lon}`;

let last: { at: number; answer: Promise<KendraAnswer> } | null = null;

/** The nearest Kendras to the phone (asks for the location the first time). One lookup is shared by every
 *  card on the page for 10 minutes, so the location is asked once. */
export function nearestKendras(): Promise<KendraAnswer> {
  if (last && Date.now() - last.at < 600000) return last.answer;
  const answer = position().then((p) =>
    api<KendraAnswer>(`/medicines/kendras/nearby?lat=${p.coords.latitude}&lon=${p.coords.longitude}`));
  last = { at: Date.now(), answer };
  answer.catch(() => { last = null; });
  return answer;
}
