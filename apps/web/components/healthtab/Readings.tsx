"use client";

import { AlertTriangle, Check, MapPin, Pencil, Phone, Trash2, Undo2, X } from "lucide-react";
import Link from "next/link";
import { useEffect, useId, useRef, useState } from "react";
import { ALERT_MEASURE, deleteReadings, editReading, fmt, LIMITS, MEASURE_TYPES, saveReadings, type NumberPage, type NumPoint, type VitalAlert, type VitalType } from "@/lib/healthtab";
import { fill, useI18n } from "@/lib/i18n";
import { useWords } from "./words";

const ADDABLE = ["bp", "glucose_f", "glucose_pp", "weight", "hr", "spo2", "temp"];
const UNITS: Record<string, string> = { bp: "mmHg", glucose_f: "mg/dL", glucose_pp: "mg/dL", weight: "kg", hr: "bpm", spo2: "%", temp: "°C" };

/** A reading that must not wait: what it is, what to do, and the buttons to do it. Shown where the number was typed
 *  and at the top of Daily until a newer reading replaces it. */
const CLOSED_KEY = "sushrut.closedAlerts";
const idOf = (a: VitalAlert) => `${a.code}@${a.at ?? ""}`;

/** The warnings still open. Closing one is remembered for that reading only: the next dangerous reading warns again,
 *  and a closed one stays listed under "Needs a look" (Daily.tsx). */
export function useOpenAlerts(alerts: VitalAlert[] | undefined) {
  const [closed, setClosed] = useState<string[]>(() => { try { return JSON.parse(localStorage.getItem(CLOSED_KEY) ?? "[]"); } catch { return []; } });
  const open = (alerts ?? []).filter((a) => !closed.includes(idOf(a)));
  const close = () => {
    const next = [...closed, ...open.map(idOf)].slice(-30);
    setClosed(next);
    try { localStorage.setItem(CLOSED_KEY, JSON.stringify(next)); } catch { /* closed until the page reloads */ }
  };
  return { open, close };
}

export function DangerCard({ alerts, onFix, onClose }: { alerts: VitalAlert[]; onFix?: (measure: string) => void; onClose?: () => void }) {
  const { t } = useI18n();
  const { h } = useWords();
  if (!alerts.length) return null;
  const now = alerts.some((a) => a.level === "emergency");
  const words = h.danger as Record<string, string>;
  const item = (a: VitalAlert) => (
    <div key={a.code} className="ht-danger-item">
      <p className="ht-danger-what">{fill(words[a.code], { v: a.value2 != null ? `${a.value}/${a.value2}` : a.value })}</p>
      <p>{words[`${a.code}_do`]}</p>
    </div>
  );
  return (
    <section className="ht-danger" data-level={now ? "emergency" : "urgent"} role="alert">
      {onClose && <button type="button" className="ht-danger-x" aria-label={h.close} onClick={onClose}><X aria-hidden /></button>}
      <h2 className="ht-danger-h"><AlertTriangle aria-hidden />{now ? h.dangerNow : h.dangerToday}</h2>
      {item(alerts[0])}
      {/* the call comes right after the most serious reading, before any others, so it is never below the screen */}
      <div className="ht-actions">
        <a className="ht-danger-call" href="tel:108"><Phone aria-hidden />{fill(h.call, { n: 108 })}</a>
        <Link className="ht-btn ht-btn-out" href="/emergency"><MapPin aria-hidden />{t.nearestHospital}</Link>
      </div>
      {alerts.slice(1).map(item)}
      {onFix && <button type="button" className="ht-link" onClick={() => onFix(ALERT_MEASURE[alerts[0].type] ?? "bp")}>{h.wrongNumber}</button>}
    </section>
  );
}

const typesOf = (measure: string): VitalType[] => MEASURE_TYPES[measure] ?? [];

/** Says what is wrong with a typed number, beside its box, before anything is sent. */
function useCheck() {
  const { h } = useWords();
  return (type: VitalType, raw: string): string | null => {
    const v = Number(raw);
    if (!raw.trim() || Number.isNaN(v)) return h.needNumber;
    const [lo, hi] = LIMITS[type];
    return v > hi ? fill(h.tooHigh, { lo, hi }) : v < lo ? fill(h.tooLow, { lo, hi }) : null;
  };
}

function NumberField({ type, label, unit, value, error, onChange, autoFocus }: {
  type: string; label: string; unit: string; value: string; error: string | null; onChange: (v: string) => void; autoFocus?: boolean;
}) {
  const id = useId();
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => { if (autoFocus) ref.current?.focus({ preventScroll: true }); }, [autoFocus, type]);
  return (
    <div className="ht-field">
      <label htmlFor={id}>{label}</label>
      <span className="ht-field-box"><input ref={ref} id={id} inputMode="decimal" autoComplete="off" maxLength={6} value={value} aria-invalid={!!error || undefined}
        aria-describedby={error ? `${id}-e` : undefined} onChange={(e) => onChange(e.target.value.replace(",", ".").replace(/[^\d.]/g, ""))} /><span aria-hidden>{unit}</span></span>
      {error && <span id={`${id}-e`} role="alert" className="ht-field-err">{error}</span>}
    </div>
  );
}

const localNow = () => { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16); };

/** Add one reading: only the boxes that number needs, with today's time already filled in. */
export function AddPanel({ measure, onPick, onSaved, onFix }: {
  measure: string | null; onPick: (m: string) => void; onSaved: (ids: string[], measure: string, danger: boolean) => void; onFix: (m: string) => void;
}) {
  const { t } = useI18n();
  const { h, name } = useWords();
  const check = useCheck();
  const [vals, setVals] = useState<Record<string, string>>({});
  const [errs, setErrs] = useState<Record<string, string | null>>({});
  const [when, setWhen] = useState(localNow);
  const [busy, setBusy] = useState(false);
  const [fail, setFail] = useState<string | null>(null);
  const [alerts, setAlerts] = useState<VitalAlert[] | null>(null);
  const [touched, setTouched] = useState(false);
  useEffect(() => { setVals({}); setErrs({}); setFail(null); setAlerts(null); setTouched(false); setWhen(localNow()); }, [measure]);
  const types = measure ? typesOf(measure) : [];
  const label = (x: VitalType) => (x === "bp_sys" ? h.bpUpper : x === "bp_dia" ? h.bpLower : name(measure!, measure!));

  async function save(e: React.FormEvent) {
    e.preventDefault();
    const found: Record<string, string | null> = Object.fromEntries(types.map((x) => [x, check(x, vals[x] ?? "")]));
    if (measure === "bp" && !found.bp_sys && !found.bp_dia && Number(vals.bp_sys) <= Number(vals.bp_dia)) found.bp_dia = h.bpOrder;
    setErrs(found);
    if (Object.values(found).some(Boolean)) return;
    setBusy(true); setFail(null);
    try {
      const r = await saveReadings(types.map((type) => ({ type, value: Number(vals[type]), ...(touched ? { measured_at: new Date(when).toISOString() } : {}) })));
      const recent = Date.now() - +new Date(when) < 24 * 3600_000;
      const danger = recent && r.alerts.length > 0;
      if (danger) setAlerts(measure === "bp" ? r.alerts.map((a) => ({ ...a, value: Number(vals.bp_sys), value2: Number(vals.bp_dia) })) : r.alerts);
      onSaved(r.ids, measure!, danger);
    } catch (x: any) { setFail(x.message); } finally { setBusy(false); }
  }

  return (
    <div className="ht-addread">
      <h2 className="ht-ptitle">{measure ? name(measure) : h.addReading}</h2>
      {alerts ? <DangerCard alerts={alerts} onFix={onFix} /> : (
        <>
          <div role="group" aria-label={h.addWhich} className="ht-chips ht-which">
            {ADDABLE.map((m) => <button key={m} type="button" className="ht-qchip" aria-pressed={measure === m} onClick={() => onPick(m)}>{name(m)}</button>)}
          </div>
          {!measure ? <p className="ht-muted">{h.addWhich}</p> : (
            <form onSubmit={save} noValidate>
              <div className="ht-fields">
                {types.map((x, i) => <NumberField key={x} type={x} label={label(x)} unit={UNITS[measure] ?? ""} value={vals[x] ?? ""} error={errs[x] ?? null} autoFocus={i === 0}
                  onChange={(v) => { setVals((o) => ({ ...o, [x]: v })); setErrs((o) => ({ ...o, [x]: null })); }} />)}
              </div>
              <div className="ht-field">
                <label htmlFor="ht-when">{h.whenTaken}</label>
                <input id="ht-when" type="datetime-local" className="ht-when" value={when} max={localNow()} onChange={(e) => { if (e.target.value) { setWhen(e.target.value); setTouched(true); } }} />
              </div>
              {fail && <p role="alert" className="ht-field-err">{fail}</p>}
              <button type="submit" className="ht-btn ht-btn-fill ht-save" disabled={busy}>{t.save}</button>
            </form>
          )}
        </>
      )}
    </div>
  );
}

/** Every reading behind a chart, newest first. The ones typed in at home can be corrected or deleted; a report's
 *  values belong to the report. */
export function ReadingList({ p, onChanged }: { p: NumberPage; onChanged: () => void }) {
  const { t } = useI18n();
  const { h, day, time } = useWords();
  const check = useCheck();
  const [open, setOpen] = useState<{ id: string; mode: "edit" | "delete" } | null>(null);
  const [vals, setVals] = useState<string[]>([]);
  const [errs, setErrs] = useState<(string | null)[]>([]);
  const [busy, setBusy] = useState(false);
  const [fail, setFail] = useState<string | null>(null);
  const rows = [...p.points].reverse();
  const types = typesOf(p.key);
  const keyOf = (q: NumPoint) => q.ids?.[0] ?? q.time;
  const done = () => { setOpen(null); setFail(null); onChanged(); };
  const run = async (f: () => Promise<unknown>) => { setBusy(true); setFail(null); try { await f(); done(); } catch (e: any) { setFail(e.message); } finally { setBusy(false); } };
  const save = (q: NumPoint) => {
    const found = q.ids.map((_, i) => check(types[i] ?? types[0], vals[i] ?? ""));
    if (q.ids.length === 2 && !found[0] && !found[1] && Number(vals[0]) <= Number(vals[1])) found[1] = h.bpOrder;
    setErrs(found);
    if (!found.some(Boolean)) run(async () => { for (const [i, id] of q.ids.entries()) await editReading(id, Number(vals[i])); });
  };
  return (
    <section aria-labelledby="ht-list-h" className="ht-readings">
      <h3 id="ht-list-h" className="ht-kicker">{h.yourReadings}</h3>
      <ul>
        {rows.map((q) => {
          const id = keyOf(q), mode = open?.id === id ? open.mode : null, mine = !!q.ids?.length;
          return (
            <li key={id}>
              <div className="ht-reading">
                <span className="min-w-0 flex-1"><b>{fmt(q)} <small>{p.unit}</small></b><span>{day(q.time)}, {mine ? time(q.time) : h.fromReport}</span></span>
                {mine && !mode && <>
                  <button type="button" className="ht-bin" aria-label={`${h.correct}: ${fmt(q)}, ${day(q.time)}`} onClick={() => { setOpen({ id, mode: "edit" }); setErrs([]); setVals([String(q.value), ...(q.value2 != null ? [String(q.value2)] : [])]); }}><Pencil aria-hidden /></button>
                  <button type="button" className="ht-bin" aria-label={`${t.delete}: ${fmt(q)}, ${day(q.time)}`} onClick={() => setOpen({ id, mode: "delete" })}><Trash2 aria-hidden /></button>
                </>}
              </div>
              {mode === "edit" && (
                <form noValidate onSubmit={(e) => { e.preventDefault(); save(q); }}>
                  <div className="ht-fields">
                    {q.ids.map((_, i) => <NumberField key={i} type={types[i] ?? ""} label={q.ids.length === 2 ? (i ? h.bpLower : h.bpUpper) : h.correct} unit={p.unit} value={vals[i] ?? ""} error={errs[i] ?? null} autoFocus={i === 0}
                      onChange={(v) => setVals((o) => o.map((x, j) => (j === i ? v : x)))} />)}
                  </div>
                  <span className="ht-newacts"><button type="submit" className="ht-btn ht-btn-fill" disabled={busy}>{t.save}</button><button type="button" className="ht-link" onClick={() => setOpen(null)}>{t.cancel}</button></span>
                </form>
              )}
              {mode === "delete" && (
                <div role="group" aria-label={h.delReading}><p>{h.delReading}</p>
                  <span className="ht-newacts"><button type="button" className="ht-del-yes" disabled={busy} onClick={() => run(() => deleteReadings(q.ids))}>{t.delete}</button>
                    <button type="button" className="ht-link" autoFocus onClick={() => setOpen(null)}>{t.cancel}</button></span></div>
              )}
              {mode && fail && <p role="alert" className="ht-field-err">{fail}</p>}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** "Blood pressure saved · Undo", for a few seconds after a reading is added. */
export function SavedToast({ text, onUndo, onClose }: { text: string; onUndo?: () => Promise<void>; onClose: () => void }) {
  const { h } = useWords();
  const close = useRef(onClose);
  close.current = onClose;
  useEffect(() => { const id = setTimeout(() => close.current(), 10_000); return () => clearTimeout(id); }, [text]);
  return (
    <div className="ht-toast" role="status">
      <Check aria-hidden /><span>{text}</span>
      {onUndo && <button type="button" onClick={() => onUndo()}><Undo2 aria-hidden />{h.undo}</button>}
    </div>
  );
}
