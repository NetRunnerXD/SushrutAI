"use client";

import "../medicines.css";
import { AlarmClock, ArrowLeft, Camera, Check, CheckCircle2, Circle, ImageUp, Pencil, Tag, UtensilsCrossed } from "lucide-react";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useEffect, useRef, useState, type CSSProperties } from "react";
import { Banner } from "@/components/ui/Trust";
import { API, api, authFetch } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { discardDoc, ImageCheckBanner, KindMismatchBanner, mismatch, READER_HREF, uploadDoc, type ImageIssue, type UploadResult } from "@/components/ImageCheck";
import { PillAvatar, SLOT_ICON } from "@/components/medtab/Parts";
import { SmallOrb } from "@/components/medtab/SmallOrb";
import { RxNotes, RxStories, printedSalt, rxQuestions } from "@/components/medtab/RxExtras";
import { AskRecord } from "@/components/records/AskRecord";
import { AskAbout } from "@/components/AskAbout";
import { inr, takeHandOver, type Slot } from "@/lib/medtab";

/**
 * Reading a prescription, as the medicine concept video: the photo on one side with each line it read outlined,
 * and on the other side a card per medicine with its salt, the four parts of the day, food, and its price against
 * the same salt at Jan Aushadhi; then the course total and "Add N medicines and set reminders". Lines the reader is
 * unsure of carry a note, an edit and a "Checked" tick, and saving waits until each is ticked.
 */
function RxInner() {
  const { t } = useI18n();
  const params = useSearchParams();
  const fromHealth = params.get("from") === "health";
  const router = useRouter();
  const startedDoc = useRef<string | null>(null);
  const [rx, setRx] = useState<any>(null);
  const [img, setImg] = useState<string | null>(null);
  const [pdf, setPdf] = useState(false);
  const [stage, setStage] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [check, setCheck] = useState<{ u: UploadResult; issue: ImageIssue } | null>(null);
  const [wrong, setWrong] = useState<{ u: UploadResult; found: "lab_report" | "scan" | "prescription" } | null>(null);
  const [ticks, setTicks] = useState<Record<number, boolean>>({});
  const [saving, setSaving] = useState(false);
  const [together, setTogether] = useState<any>(null);
  const [readout, setReadout] = useState<any>(null);

  const lines = (rx?.medications ?? []).slice(0, 12).map((m: any) => ({
    name: [m.name, m.strength].filter(Boolean).join(" "), product_id: m.product_id || null }));
  const linesKey = JSON.stringify(lines);
  useEffect(() => {
    if (!lines.length) { setTogether(null); return; }
    const timer = setTimeout(() => {
      api<any>("/medicines/check-together", { method: "POST", body: JSON.stringify({ medicines: lines }) }).then(setTogether).catch(() => setTogether(null));
    }, 600);
    return () => clearTimeout(timer);
  }, [linesKey]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    setReadout(null);
    if (!rx?.id) return;
    api<any>(`/me/readout?ref=${encodeURIComponent(`rx:${rx.id}`)}`, {}, true, true).then(setReadout).catch(() => setReadout(null));
  }, [rx?.id, rx?.status]);

  async function open(r: any) {
    setStage(null);
    setRx(r);
    setTicks({});
    if (r.document_id) {
      const res = await authFetch(`${API}/documents/${r.document_id}/content`);
      if (res.ok) { const b = await res.blob(); setPdf(b.type === "application/pdf"); setImg(URL.createObjectURL(b)); }
    }
  }

  useEffect(() => {
    const id = params.get("id");
    if (id) { api(`/prescriptions/${id}`).then(open).catch((e) => setErr(e.message)); return; }
    const doc = params.get("doc");
    if (doc && startedDoc.current !== doc) { startedDoc.current = doc; parseDoc(doc); return; }
    const f = takeHandOver();
    if (f) pick(f);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [params]);

  async function parseDoc(documentId: string) {
    setErr(null);
    setStage("queued");
    try {
      const { job_id } = await api<{ job_id: string }>("/prescriptions/parse", { method: "POST", body: JSON.stringify({ document_id: documentId }) });
      for (;;) {
        await new Promise((r) => setTimeout(r, 1500));
        const j = await api<any>(`/jobs/${job_id}`);
        setStage(j.progress.at(-1));
        if (j.status === "done") { router.replace(`/medicines/rx?id=${j.result_id}${fromHealth ? "&from=health" : ""}`); break; }
        if (j.status === "error") throw new Error(j.error);
      }
    } catch (e: any) { setErr(e.message); setStage(null); }
  }

  async function pick(f: File) {
    setErr(null); setCheck(null); setWrong(null); setRx(null);
    setPdf(f.type === "application/pdf");
    setImg(URL.createObjectURL(f));
    setStage("queued");
    try {
      const doc = await uploadDoc(f, "prescription");
      if (doc.issue) { setCheck({ u: doc, issue: doc.issue }); setStage(null); return; }
      await proceed(doc);
    } catch (e: any) { setErr(e.message); setStage(null); }
  }

  async function proceed(u: UploadResult) {
    const found = mismatch("prescription", u);
    if (found) { setWrong({ u, found }); setStage(null); return; }
    await parseDoc(u.id);
  }

  function edit(i: number, k: string, v: string) {
    setRx((r: any) => ({ ...r, medications: r.medications.map((m: any, j: number) => (j === i ? { ...m, [k]: v } : m)) }));
  }
  function pickMatch(i: number, c: any | null) {
    setRx((r: any) => ({ ...r, medications: r.medications.map((m: any, j: number) => (j !== i ? m
      : c ? { ...m, product_id: c.id, composition: c.composition, match_band: "picked" } : { ...m, product_id: null, match_band: "declined" })) }));
  }

  const meds: any[] = rx?.medications ?? [];
  const needs = meds.map((m, i) => (m.needs_review ? i : -1)).filter((i) => i >= 0);
  const allTicked = needs.every((i) => ticks[i]);
  const confirmed = rx?.status === "confirmed";

  async function confirm() {
    setSaving(true);
    try {
      const fixed = meds.map((m, i) => (ticks[i] ? { ...m, needs_review: false, user_corrected: true } : m));
      await api(`/prescriptions/${rx.id}`, { method: "PATCH", body: JSON.stringify({ medications: fixed }) });
      await api(`/prescriptions/${rx.id}/confirm`, { method: "POST" });
      window.dispatchEvent(new Event("sushrut:data-changed"));
      router.push(`/medicines?saved=${rx.id}`);
    } catch (e: any) { setErr(e.message); setSaving(false); }
  }

  const reading = !!stage;
  const status = reading ? t.mtab.reading : confirmed ? t.mtab.saved
    : rx ? (meds.length === 1 ? t.mtab.foundOne : fill(t.mtab.found, { n: meds.length })) : null;
  const cost = readout?.cost;
  return (
    <div className="mt-root mt-read">
      <h1 className="sr-only">{t.rxTitle}</h1>
      <div className="mt-read-top">
        <button type="button" className="mt-back" onClick={() => router.push(fromHealth ? "/health?view=records" : "/medicines")} aria-label={fromHealth ? (t as any).backToRecords : t.mtab.back}><ArrowLeft aria-hidden /></button>
        {(reading || rx) && <SmallOrb state={reading ? "thinking" : "idle"} className="mt-read-orb" />}
        {status && <p className="mt-read-status" role="status">{status}{rx && !reading && <CheckCircle2 aria-hidden className="mt-ok-ico" />}</p>}
      </div>

      {!rx && !reading && !img && (
        <section className="mt-card mt-empty mt-pickcard">
          <p className="mt-empty-p">{t.rxTips}</p>
          <label className="mt-btn mt-btn-fill mt-btn-big"><Camera aria-hidden />{t.mtab.takePhoto}
            <input type="file" accept="image/*" capture="environment" className="sr-only" onChange={(e) => e.target.files?.[0] && pick(e.target.files[0])} /></label>
          <label className="mt-btn mt-btn-out mt-btn-big2"><ImageUp aria-hidden />{t.mtab.choosePhoto}
            <input type="file" accept="image/*,application/pdf" className="sr-only" onChange={(e) => e.target.files?.[0] && pick(e.target.files[0])} /></label>
        </section>
      )}

      {(img || rx) && (
        <div className="mt-read-grid">
          <figure className="mt-photo">
            {img && !pdf ? (
              <span className="mt-photo-in">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src={img} alt={t.mtab.photo} />
                {rx?.doctor_box && <i className="mt-ocr" style={boxStyle(rx.doctor_box, 0)} />}
                {meds.map((m, i) => m.box ? <i key={i} className="mt-ocr" style={boxStyle(m.box, i + 1)} /> : null)}
              </span>
            ) : img && pdf ? <object data={img} type="application/pdf" className="mt-photo-pdf" aria-label={t.mtab.photo} /> : null}
            <figcaption className="sr-only">{t.mtab.photo}</figcaption>
          </figure>

          <div className="mt-read-side">
            {check && !reading && (
              <ImageCheckBanner issue={check.issue} onSend={() => { const u = check.u; setCheck(null); setStage("queued"); proceed(u); }}
                onRetake={(f) => { discardDoc(check.u.id); pick(f); }} />
            )}
            {wrong && !reading && (
              <KindMismatchBanner found={wrong.found} onSwitch={() => router.push(READER_HREF[wrong.found](wrong.u.id))}
                onKeep={() => { const id = wrong.u.id; setWrong(null); parseDoc(id); }} />
            )}
            {err && <Banner tone="danger">{err}</Banner>}
            {rx?.alerts?.map((a: any, i: number) => <Banner key={i} tone={a.level === "high" ? "danger" : "warning"}>{a.text}</Banner>)}
            {reading && <div className="mt-read-wait" aria-hidden><span className="skeleton" /><span className="skeleton" /></div>}
            {rx && (
              <ol className="mt-readcards">
                {meds.map((m, i) => (
                  <ReadCard key={i} m={m} i={i} salt={together?.medicines?.[i]} price={readout?.medicines?.[i]?.price}
                    review={!!m.needs_review && !confirmed} ticked={!!ticks[i]} locked={confirmed}
                    onTick={(v) => setTicks((x) => ({ ...x, [i]: v }))} onEdit={(k, v) => edit(i, k, v)} onPick={(c) => pickMatch(i, c)}
                    onPrice={async (mrp, pack) => setReadout(await api<any>(`/me/readout/rx/${rx.id}/price`, { method: "PUT", body: JSON.stringify({ index: i, mrp_inr: mrp, pack_size: pack }) }))} />
                ))}
              </ol>
            )}
            {rx && cost?.course_total_inr != null && (
              <section className="mt-card mt-total">
                <p className="mt-total-h">{fill(t.mtab.course, { p: inr(cost.course_total_inr, true) })}</p>
                {cost.generic_total_inr != null && cost.generic_total_inr < cost.course_total_inr &&
                  <p className="mt-total-ja">{fill(t.mtab.courseJa, { p: inr(cost.generic_total_inr, true) })}</p>}
              </section>
            )}
            {rx && !confirmed && meds.length > 0 && (
              <div className="mt-addbar">
                <button type="button" className="mt-btn mt-btn-fill mt-add" onClick={confirm} disabled={!allTicked || saving}>
                  <AlarmClock aria-hidden />{meds.length === 1 ? t.mtab.addOne : fill(t.mtab.addN, { n: meds.length })}
                </button>
              </div>
            )}
            {rx && <RxNotes rx={rx} />}
            {rx && (
              <div className="mt-askrow">
                <AskAbout refId={`rx:${rx.id}`} label={`${t.rxTitle} ${new Date(rx.created_at ?? Date.now()).toLocaleDateString()}`} />
              </div>
            )}
            {confirmed && readout && <AskRecord refId={`rx:${rx.id}`} label={t.rxTitle} title={t.roAskRx} questions={rxQuestions(readout, t)} />}
            {confirmed && <RxStories names={meds.map((m) => [m.name, m.strength].filter(Boolean).join(" "))} printed={meds.map(printedSalt)} />}
          </div>
        </div>
      )}
    </div>
  );
}

/** Where a line sits on the photo ([x, y, w, h] shares of the page), with a little room around it. */
function boxStyle(b: number[], n: number): CSSProperties {
  const [x, y, w, h] = b;
  return { left: `${Math.max(0, x - 0.012) * 100}%`, top: `${Math.max(0, y - 0.008) * 100}%`,
    width: `${Math.min(1, w + 0.024) * 100}%`, height: `${(h + 0.016) * 100}%`, animationDelay: `${n * 0.45}s` };
}

const FOOD: Record<string, "beforeFood" | "afterFood" | "emptyStomach" | "atBedtime"> = {
  before_food: "beforeFood", after_food: "afterFood", empty_stomach: "emptyStomach", bedtime: "atBedtime" };
const SLOTS: Slot[] = ["morning", "afternoon", "night", "bedtime"];

function counts(freq: any, timing: string | null): Record<Slot, number> {
  const o: Record<Slot, number> = { morning: 0, afternoon: 0, night: 0, bedtime: 0 };
  if (!freq || typeof freq !== "object") return o;
  for (const s of ["morning", "afternoon", "night"] as const) o[s] = Number(freq[s] || 0);
  if (!o.morning && !o.afternoon && !o.night && freq.per_day) o.morning = 1;
  if (timing === "bedtime" && o.night) { o.bedtime = o.night; o.night = 0; }
  return o;
}

function saltText(m: any, salt: any): string | null {
  if (salt?.salts) return salt.salts;
  const c = Array.isArray(m.composition) ? m.composition : [];
  const s = c.filter((x: any) => x?.generic).map((x: any) =>
    `${String(x.generic).replace(/^./, (ch: string) => ch.toUpperCase())}${x.strength != null ? ` ${x.strength} ${x.unit ?? ""}`.trimEnd() : ""}`).join(" + ");
  return s || null;
}

function ReadCard({ m, i, salt, price, review, ticked, locked, onTick, onEdit, onPick, onPrice }: {
  m: any; i: number; salt?: any; price?: any; review: boolean; ticked: boolean; locked: boolean;
  onTick: (v: boolean) => void; onEdit: (k: string, v: string) => void; onPick: (c: any | null) => void;
  onPrice: (mrp: number, pack: number) => Promise<void>;
}) {
  const { t } = useI18n();
  const [editing, setEditing] = useState(false);
  const c = counts(m.frequency, m.timing);
  const f = m.frequency && typeof m.frequency === "object" && m.frequency.per_day != null
    ? ["morning", "afternoon", "night"].map((s) => `${Number(m.frequency[s] || 0)}`).join("-") : (m.frequency_raw && m.frequency?.raw) || null;
  const code = [f, m.duration_days ? fill(t.mtab.days, { n: m.duration_days }) : null].filter(Boolean).join("  ·  ");
  const st = saltText(m, salt);
  const food = FOOD[m.timing as string];
  const choices: any[] = !locked && !m.product_id && m.match_band === "confirm" ? (m.candidates ?? []) : [];
  const unit = price?.unit_price_inr, ja = price?.cheaper_generic?.per_unit_inr;
  return (
    <li className={`mt-card mt-readcard ${review ? (ticked ? "is-ticked" : "is-unsure") : ""}`} style={{ animationDelay: `${0.15 + i * 0.25}s` }}>
      <div className="mt-readcard-head">
        <PillAvatar i={i} size="lg" />
        <div className="min-w-0 flex-1">
          {editing ? (
            <div className="mt-edit">
              <label>{t.mtab.name}<input className="input" autoFocus value={m.name} onChange={(e) => onEdit("name", e.target.value)} /></label>
              <label>{t.mtab.strength}<input className="input" value={m.strength ?? ""} onChange={(e) => onEdit("strength", e.target.value)} /></label>
            </div>
          ) : (
            <h2 className="mt-readcard-name">{[m.name, m.strength].filter(Boolean).join(" ")}</h2>
          )}
          {st && <p className="mt-muted">{fill(t.mtab.contains, { salt: st })}</p>}
        </div>
        {code && <span className="mt-code">{code}</span>}
      </div>
      <ul className="mt-tiles">
        {SLOTS.map((s, k) => {
          const n = c[s];
          const Icon = SLOT_ICON[s];
          return (
            <li key={s} className={`mt-tile ${n ? "is-on" : ""}`} style={{ animationDelay: `${0.5 + i * 0.25 + k * 0.18}s` }}>
              <span className="mt-tile-h"><Icon aria-hidden />{t.mtab[s]}</span>
              <span className="mt-tile-n">{n ? n : "–"}</span>
            </li>
          );
        })}
      </ul>
      {(food || unit != null) && (
        <p className="mt-readcard-foot">
          {food && <span className="mt-food"><UtensilsCrossed aria-hidden />{t.mtab[food]}</span>}
          {unit != null && <span className="mt-priceline"><Tag aria-hidden /><b>{fill(t.mtab.each, { p: inr(unit) })}</b>
            {ja != null && ja < unit && <span className="mt-ja">{fill(t.mtab.jaEach, { p: inr(ja) })}</span>}</span>}
        </p>
      )}
      {price && unit == null && <TypePrice onPrice={onPrice} />}
      {choices.length > 0 && (
        <fieldset className="mt-which">
          <legend>{t.mtab.which}</legend>
          <div>
            {choices.map((ch: any) => <button type="button" key={ch.id} className="mt-btn mt-btn-out mt-btn-sm" onClick={() => onPick(ch)}>{ch.name}</button>)}
            <button type="button" className="mt-btn mt-btn-ghost mt-btn-sm" onClick={() => onPick(null)}>{t.mtab.noneOfThese}</button>
          </div>
        </fieldset>
      )}
      {review && (
        <div className="mt-unsure">
          {!ticked && <p>{t.mtab.checkLine}</p>}
          <button type="button" className="mt-btn mt-btn-ghost mt-btn-sm" onClick={() => setEditing((e) => !e)} aria-pressed={editing}>
            {editing ? <Check aria-hidden /> : <Pencil aria-hidden />}{editing ? t.mtab.done : t.mtab.edit}</button>
          <button type="button" className={`mt-btn mt-btn-sm ${ticked ? "mt-btn-ok" : "mt-btn-out"}`} onClick={() => onTick(!ticked)} aria-pressed={ticked}>
            {ticked ? <CheckCircle2 aria-hidden /> : <Circle aria-hidden />}{t.mtab.checked}</button>
        </div>
      )}
    </li>
  );
}

/** For a medicine no official list prices: the MRP printed on the person's own strip, and how many it holds. */
function TypePrice({ onPrice }: { onPrice: (mrp: number, pack: number) => Promise<void> }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const [mrp, setMrp] = useState("");
  const [pack, setPack] = useState("");
  const [busy, setBusy] = useState(false);
  const a = parseFloat(mrp.replace(",", ".")), b = parseFloat(pack.replace(",", "."));
  if (!open) return <button type="button" className="mt-btn mt-btn-ghost mt-btn-sm mt-typeprice" onClick={() => setOpen(true)}><Tag aria-hidden />{t.mtab.addPrice}</button>;
  return (
    <form className="mt-typeprice-form" onSubmit={async (e) => { e.preventDefault(); if (!(a > 0 && b > 0)) return; setBusy(true); try { await onPrice(a, b); } finally { setBusy(false); } }}>
      <label>{t.mtab.mrp}<input className="input" inputMode="decimal" value={mrp} onChange={(e) => setMrp(e.target.value)} /></label>
      <label>{t.mtab.pack}<input className="input" inputMode="numeric" value={pack} onChange={(e) => setPack(e.target.value)} /></label>
      <button className="mt-btn mt-btn-out mt-btn-sm" disabled={busy || !(a > 0 && b > 0)}>{t.mtab.savePrice}</button>
    </form>
  );
}

export default function Rx() {
  return <Suspense><RxInner /></Suspense>;
}
