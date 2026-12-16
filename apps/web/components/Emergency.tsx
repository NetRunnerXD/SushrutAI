"use client";

import { Ambulance, HeartHandshake, Hospital, Loader2, MapPin, Phone, Share2, ShieldAlert, Siren, Volume2 } from "lucide-react";
import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";
import { api } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { cachedNearby, dialOf, findNearby, locationAllowed, nearestToCall, position, reportNumber, type Nearby, type Place } from "@/lib/nearby";
import { speak } from "@/lib/voice";
import { Sheet } from "./ui/Sheet";

type Card = { age: number | null; sex: string | null; blood_group: string | null; emergency_contact: string | null;
              allergies: string[]; conditions: string[]; medicines: string[] };
const CACHE = "sushrut.emergencyCard";

const Ctx = createContext<{ openSOS: () => void }>({ openSOS: () => {} });
export const useSOS = () => useContext(Ctx);

function phoneOf(contact: string | null): string | null {
  const m = contact?.match(/(\+?\d[\d\s-]{8,}\d)/);
  return m ? m[1].replace(/[\s-]/g, "") : null;
}

/** Always-available emergency sheet. The responder card is cached locally so it works offline. */
export function EmergencyProvider({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const [card, setCard] = useState<Card | null>(null);
  const openSOS = useCallback(() => setOpen(true), []);
  // one list for the big button and the list below; the kept list shows at once, before any lookup finishes
  const [nearby, setNearby] = useState<Nearby | null>(null);
  useEffect(() => { if (open) setNearby((n) => n ?? cachedNearby()); }, [open]);

  useEffect(() => {
    if (!open) return;
    try { const c = localStorage.getItem(CACHE); if (c) setCard(JSON.parse(c)); } catch { /* ignore */ }
    api<Card>("/me/emergency-card").then((c) => {
      setCard(c);
      try { localStorage.setItem(CACHE, JSON.stringify(c)); } catch { /* ignore */ }
    }).catch(() => { /* offline: cached card stays */ });
  }, [open]);

  const contactPhone = phoneOf(card?.emergency_contact ?? null);
  const cardText = card ? [
    `${t.emergencyCard}`, card.blood_group ? `${t.bloodGroup}: ${card.blood_group}` : "",
    `${t.allergiesLabel}: ${card.allergies.join(", ") || t.none}`, `${t.conditionsLabel}: ${card.conditions.join(", ") || t.none}`,
    `${t.medicinesLabel}: ${card.medicines.join(", ") || t.none}`].filter(Boolean).join("\n") : "";

  const big = "flex min-h-16 w-full items-center gap-3 rounded-[16px] px-4 text-start text-[1.125rem] font-bold";
  return (
    <Ctx.Provider value={{ openSOS }}>
      {children}
      <Sheet open={open} onClose={() => setOpen(false)} title={<span className="flex items-center gap-2"><Siren aria-hidden className="h-6 w-6" />{t.sosTitle}</span>} tone="emergency">
        <div className="space-y-3">
          <NearestCall open={open} nearby={nearby} setNearby={setNearby} />
          <a href="tel:108" className={`${big} bg-emergency text-white`}><Ambulance aria-hidden className="h-7 w-7" />{t.call108}</a>
          <a href="tel:112" className={`${big} bg-emergency text-white`}><Phone aria-hidden className="h-7 w-7" />{t.call112}</a>
          {contactPhone && (
            <a href={`tel:${contactPhone}`} className={`${big} border-2 border-danger bg-surface text-danger`}>
              <Phone aria-hidden className="h-6 w-6" />{t.callContact}
            </a>
          )}
          <a href="tel:14416" className={`${big} bg-info-soft text-info`}><HeartHandshake aria-hidden className="h-6 w-6" />{t.teleManas}</a>
          <a href="https://www.google.com/maps/search/hospital+near+me" target="_blank" rel="noreferrer"
             className={`${big} bg-surface-2 text-text`}><Hospital aria-hidden className="h-6 w-6" />{t.nearestHospital}</a>

          <NearbyHelp nearby={nearby} setNearby={setNearby} />
          <section aria-labelledby="ecard" className="rounded-[16px] border-2 border-danger p-4">
            <h3 id="ecard" className="display mb-2 flex items-center gap-2 text-[1.125rem] font-bold text-danger"><ShieldAlert aria-hidden className="h-5 w-5" />{t.emergencyCard}</h3>
            {card ? (
              <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-[1rem]">
                {card.age != null && (<><dt className="text-muted">{t.uiAge}</dt><dd>{card.age}{card.sex ? ` · ${card.sex}` : ""}</dd></>)}
                <dt className="text-muted">{t.bloodGroup}</dt><dd className="font-semibold">{card.blood_group ?? "—"}</dd>
                <dt className="text-muted">{t.allergiesLabel}</dt><dd className="font-semibold text-danger">{card.allergies.join(", ") || t.none}</dd>
                <dt className="text-muted">{t.conditionsLabel}</dt><dd>{card.conditions.join(", ") || t.none}</dd>
                <dt className="text-muted">{t.medicinesLabel}</dt><dd>{card.medicines.join(", ") || t.none}</dd>
              </dl>
            ) : <p className="text-muted">…</p>}
            <p className="mt-2 text-[0.875rem] text-muted">{t.showToResponder}</p>
            {card && typeof navigator !== "undefined" && "share" in navigator && (
              <button onClick={() => navigator.share({ title: t.emergencyCard, text: cardText }).catch(() => {})}
                      className="mt-2 inline-flex min-h-12 items-center gap-2 rounded-[14px] bg-surface-2 px-4 font-semibold">
                <Share2 aria-hidden className="h-5 w-5" />{t.share}</button>
            )}
          </section>
        </div>
      </Sheet>
    </Ctx.Provider>
  );
}

export function SOSButton({ compact = false }: { compact?: boolean } = {}) {
  const { t } = useI18n();
  const { openSOS } = useSOS();
  return (
    <button onClick={openSOS} aria-label={t.sosOpen}
      className={compact
        ? "inline-flex h-9 min-h-9 shrink-0 items-center gap-1 rounded-full bg-emergency px-2.5 text-[0.7rem] font-bold tracking-wide text-white shadow-[inset_0_1px_0_rgb(255_255_255/25%),0_0_0_2px_rgb(255_255_255/14%)] hover:brightness-110"
        : "inline-flex min-h-12 items-center gap-1.5 shrink-0 rounded-full bg-emergency px-3 font-bold tracking-wide text-white shadow-[inset_0_1px_0_rgb(255_255_255/25%),0_0_0_2px_rgb(255_255_255/14%)] hover:brightness-110 sm:px-4"}>
      <Siren aria-hidden className={compact ? "h-3.5 w-3.5" : "h-5 w-5"} />{t.sos}
    </button>
  );
}

type NearbyProps = { nearby: Nearby | null; setNearby: (n: Nearby | null) => void };

function useKindLabel() {
  const { t } = useI18n();
  return (kind: string) => (kind === "ambulance" ? t.kindAmbulance : kind === "clinic" ? t.kindClinic : t.kindHospital);
}

/** "3 hours ago", in the person's language. */
function ago(at: number, lang: string): string {
  const min = Math.round((at - Date.now()) / 60000);
  const rtf = new Intl.RelativeTimeFormat(bcp47(lang), { numeric: "auto" });
  if (Math.abs(min) < 60) return rtf.format(min, "minute");
  if (Math.abs(min) < 60 * 48) return rtf.format(Math.round(min / 60), "hour");
  return rtf.format(Math.round(min / 1440), "day");
}

/** The big button at the top of the SOS sheet: call the nearest ambulance station or hospital that has a number.
 *  108 and 112 stay full size right below it. Looks up on its own only when location is already allowed. */
function NearestCall({ open, nearby, setNearby }: NearbyProps & { open: boolean }) {
  const { t, lang } = useI18n();
  const kind = useKindLabel();
  const [busy, setBusy] = useState(false);
  const [asking, setAsking] = useState<Place | null>(null);
  const [said, setSaid] = useState<"no" | null>(null);
  const [tried, setTried] = useState(false);

  const find = useCallback(async () => {
    setBusy(true);
    try { setNearby(await findNearby()); } catch { /* the list below says why; 108 is right below */ }
    setBusy(false);
  }, [setNearby]);

  useEffect(() => {
    if (!open || tried) return;
    setTried(true);
    locationAllowed().then((ok) => { if (ok) find(); });
  }, [open, tried, find]);

  const best = nearestToCall(nearby);
  const dial = best ? dialOf(best) : null;
  const answer = async (p: Place, connected: boolean) => {
    setAsking(null);
    if (!connected) setSaid("no");
    await reportNumber(dialOf(p)!, connected);
    const n = cachedNearby();
    if (n) setNearby(n);
  };

  if (best && dial) {
    return (
      <div className="space-y-1.5">
        <a href={`tel:${dial}`} onClick={() => { setAsking(best); setSaid(null); }}
           className="flex min-h-20 w-full items-center gap-3 rounded-[16px] bg-emergency px-4 text-start text-white">
          {best.kind === "ambulance" ? <Ambulance aria-hidden className="h-8 w-8 shrink-0" /> : <Hospital aria-hidden className="h-8 w-8 shrink-0" />}
          <span className="min-w-0 flex-1">
            <span className="block text-[1.125rem] font-bold">{fill(t.callNearest, { name: best.name })}</span>
            {/* the number in full: on a laptop there may be nothing to dial with */}
            <span className="block text-[1.25rem] font-bold tabular-nums tracking-wide" dir="ltr">{dial}</span>
          </span>
        </a>
        <p className="text-[0.875rem] text-muted">
          {kind(best.kind)} · {best.distance_km} km · {best.checked ? t.numberChecked : t.numberUnchecked}
          {nearby?.at ? <> · {fill(t.savedList, { ago: ago(nearby.at, lang) })}</> : null}
        </p>
        {asking && (
          <div className="flex flex-wrap items-center gap-2 rounded-[14px] bg-surface-2 p-2" role="group" aria-label={fill(t.callConnected, { name: asking.name })}>
            <span className="flex-1 font-semibold">{fill(t.callConnected, { name: asking.name })}</span>
            <button type="button" onClick={() => answer(asking, true)} className="min-h-11 rounded-full bg-surface px-4 font-semibold">{t.connectedYes}</button>
            <a href="tel:108" onClick={() => answer(asking, false)} className="inline-flex min-h-11 items-center rounded-full bg-emergency px-4 font-bold text-white">{t.connectedNo}</a>
          </div>
        )}
      </div>
    );
  }
  if (busy) {
    return <p className="flex items-center gap-2 text-[1rem]"><Loader2 aria-hidden className="h-5 w-5 animate-spin" />{t.nearestFinding}</p>;
  }
  if (said === "no" || nearby) return <p className="text-[0.9375rem] text-muted">{t.noNearestNumber}</p>;
  return (
    <button type="button" onClick={find}
            className="flex min-h-14 w-full items-center gap-3 rounded-[16px] border-2 border-danger bg-surface px-4 text-start font-bold text-danger">
      <Hospital aria-hidden className="h-6 w-6" />{t.findNearestToCall}</button>
  );
}

/** Nearest hospitals and ambulance services with direct numbers (OpenStreetMap), and a short summary to play on
 *  speaker to the responder once the call connects. */
function NearbyHelp({ nearby: n, setNearby }: NearbyProps) {
  const { t, lang } = useI18n();
  const kind = useKindLabel();
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const find = async () => {
    setBusy(true); setErr(null);
    try { setNearby(await findNearby()); } catch (e: any) { setErr(e?.code === 1 ? t.locationDenied : (e?.message || t.nearbyFailed)); }
    setBusy(false);
  };
  const playSummary = async () => {
    let q = "";
    try { const p = await position(4000); q = `&lat=${p.coords.latitude}&lon=${p.coords.longitude}`; } catch { /* without location */ }
    try {
      const r = await api<{ text: string }>(`/emergency/summary?symptoms=${q}`);
      speak(r.text, "en", "en-IN");  // responders: English
    } catch { speak(t.sosTitle, lang, bcp47(lang)); }
  };
  return (
    <section aria-labelledby="nearby" className="space-y-2 rounded-[16px] border border-border p-3">
      <div className="flex flex-wrap items-center gap-2">
        <h3 id="nearby" className="flex flex-1 items-center gap-2 font-bold"><MapPin aria-hidden className="h-5 w-5 text-danger" />{t.nearbyTitle}</h3>
        <button type="button" onClick={find} disabled={busy} className="inline-flex min-h-11 items-center gap-1.5 rounded-full bg-surface-2 px-3 font-semibold">
          {busy ? <Loader2 aria-hidden className="h-4 w-4 animate-spin" /> : <Hospital aria-hidden className="h-4 w-4" />}{n ? t.refresh : t.findNearby}</button>
      </div>
      {err && <p className="text-[0.9375rem] text-danger">{err}</p>}
      {n && (
        <ul className="space-y-1.5">
          {n.places.slice(0, 5).map((p) => {
            const d = dialOf(p);
            return (
              <li key={`${p.name}-${p.distance_km}`} className="flex items-center gap-2 rounded-[12px] bg-surface-2 p-2">
                <span className="min-w-0 flex-1"><span className="block truncate font-semibold">{p.name}</span>
                  <span className="text-[0.8125rem] text-muted">{p.distance_km} km · {kind(p.kind)}{p.emergency_dept ? ` · ${t.hasEmergency}` : ""}
                    {p.reported_dead ? ` · ${t.numberDead}` : p.checked ? ` · ${t.numberChecked}` : ""}</span>
                  {d && <span className="block text-[0.875rem] tabular-nums" dir="ltr">{d}</span>}
                  {!d && p.phone && <span className="block text-[0.8125rem] text-muted">{fill(t.needsAreaCode, { phone: p.phone })}</span>}
                </span>
                {d ? <a href={`tel:${d}`} aria-label={`${t.call}: ${p.name}`}
                    className="inline-flex min-h-11 items-center gap-1 rounded-full bg-emergency px-3 font-bold text-white"><Phone aria-hidden className="h-4 w-4" />{t.call}</a>
                  : !p.phone && <span className="text-[0.8125rem] text-muted">{t.noNumber}</span>}
              </li>
            );
          })}
          {n.places.length === 0 && <li className="text-muted">{n.unavailable ? t.nearbyUnavailable : t.nearbyNone}</li>}
          {n.phones_incomplete && <li className="text-[0.875rem] text-muted">{t.nearbyPhonesMissing}</li>}
        </ul>
      )}
      <button type="button" onClick={playSummary} className="inline-flex min-h-12 w-full items-center gap-2 rounded-[14px] border-2 border-danger px-3 font-semibold text-danger">
        <Volume2 aria-hidden className="h-5 w-5" />{t.playResponderSummary}</button>
      <p className="text-[0.8125rem] text-muted">{t.nearbyNote}</p>
    </section>
  );
}
