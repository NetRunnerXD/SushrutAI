"use client";

import { Storylines } from "@/components/answer/Storylines";
import { CalendarClock, CalendarDays, Camera, Check, CheckCircle2, Circle, ClipboardList, Eye, EyeOff, FlaskConical, ImageUp, Loader2, Minus, Pencil, Plus } from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/Button";
import { Card, PageTitle } from "@/components/ui/Card";
import { DosePictogram, Steps } from "@/components/ui/Medical";
import { Banner, DisclaimerChip } from "@/components/ui/Trust";
import { API, api, authFetch } from "@/lib/api";
import { tx, useI18n } from "@/lib/i18n";
import { AskAbout } from "@/components/AskAbout";
import { Together } from "@/components/medicine/Together";
import { discardDoc, ImageCheckBanner, KindMismatchBanner, mismatch, READER_HREF, uploadDoc, type ImageIssue, type UploadResult } from "@/components/ImageCheck";

const STAGE: Record<string, string> = { queued: "…", loading: "Opening photo…", ocr: "Reading text…", reading: "Reading medicines…",
  normalising: "Matching medicines…", checking: "Checking safety…" };

function RxInner() {
  const { t } = useI18n();
  const params = useSearchParams();
  const startedDoc = useRef<string | null>(null);
  const router = useRouter();
  const [rx, setRx] = useState<any>(null);
  const [img, setImg] = useState<string | null>(null);
  const [stage, setStage] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [check, setCheck] = useState<{ u: UploadResult; issue: ImageIssue } | null>(null);  // blurry / not health: ask first
  const [wrong, setWrong] = useState<{ u: UploadResult; found: "lab_report" | "scan" | "prescription" } | null>(null);  // a lab report or X-ray here
  const [ticks, setTicks] = useState<Record<number, boolean>>({});
  const [showImg, setShowImg] = useState(false);
  const [zoom, setZoom] = useState(1);
  const [saving, setSaving] = useState(false);
  const [together, setTogether] = useState<any>(null);  // each line's salts, and what the labels say about them together
  const lines = (rx?.medications ?? []).slice(0, 12).map((m: any) => ({
    name: [m.name, m.strength].filter(Boolean).join(" "), product_id: m.product_id || null, printed: printedSalt(m) }));
  const linesKey = JSON.stringify(lines);
  useEffect(() => {
    if (!lines.length) { setTogether(null); return; }
    const timer = setTimeout(() => {   // waits for a name being typed in
      api<any>("/medicines/check-together", { method: "POST", body: JSON.stringify({ medicines: lines }) })
        .then(setTogether).catch(() => setTogether(null));
    }, 600);
    return () => clearTimeout(timer);
  }, [linesKey]);  // eslint-disable-line react-hooks/exhaustive-deps

  async function open(r: any) {
    setRx(r);
    setTicks({});
    if (r.document_id) {
      const res = await authFetch(`${API}/documents/${r.document_id}/content`);
      if (res.ok) setImg(URL.createObjectURL(await res.blob()));
    }
  }

  useEffect(() => {
    const id = params.get("id");
    if (id) api(`/prescriptions/${id}`).then(open).catch((e) => setErr(e.message));
    const doc = params.get("doc"); // a photo already uploaded elsewhere (e.g. attached in chat)
    if (doc && !id && startedDoc.current !== doc) { startedDoc.current = doc; parseDoc(doc); }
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
        if (j.status === "done") { router.replace(`/medicines/rx?id=${j.result_id}`); break; }
        if (j.status === "error") throw new Error(j.error);
      }
    } catch (e: any) { setErr(e.message); } finally { setStage(null); }
  }

  async function pick(f: File) {
    setErr(null);
    setCheck(null);
    setWrong(null);
    setStage("queued");
    try {
      // the server checks the photo first (blur, darkness, size, health-related?) before the big model reads it
      const doc = await uploadDoc(f, "prescription");
      if (doc.issue) { setCheck({ u: doc, issue: doc.issue }); setStage(null); return; }
      await proceed(doc);
    } catch (e: any) { setErr(e.message); setStage(null); }
  }

  /** A lab report or an X-ray uploaded here: offer its own reader instead of reading it as a prescription. */
  async function proceed(u: UploadResult) {
    const found = mismatch("prescription", u);
    if (found) { setWrong({ u, found }); setStage(null); return; }
    await parseDoc(u.id);
  }

  function edit(i: number, k: string, v: string) {
    setRx((r: any) => ({ ...r, medications: r.medications.map((m: any, j: number) => (j === i ? { ...m, [k]: v } : m)) }));
  }

  /** The person picked which catalogue medicine a line is (or none of the offered ones). The written name stays. */
  function pickMatch(i: number, c: any | null) {
    setRx((r: any) => ({ ...r, medications: r.medications.map((m: any, j: number) => (j !== i ? m
      : c ? { ...m, product_id: c.id, composition: c.composition, match_band: "picked" }
        : { ...m, product_id: null, match_band: "declined" })) }));
  }

  const needs = (rx?.medications ?? []).map((m: any, i: number) => (m.needs_review ? i : -1)).filter((i: number) => i >= 0);
  const allTicked = needs.every((i: number) => ticks[i]);

  async function confirm() {
    setSaving(true);
    try {
      const meds = rx.medications.map((m: any, i: number) => (ticks[i] ? { ...m, needs_review: false, user_corrected: true } : m));
      await api(`/prescriptions/${rx.id}`, { method: "PATCH", body: JSON.stringify({ medications: meds }) });
      setRx(await api(`/prescriptions/${rx.id}/confirm`, { method: "POST" }));
    } catch (e: any) { setErr(e.message); } finally { setSaving(false); }
  }

  const stepIdx = rx?.status === "confirmed" ? 3 : rx ? 2 : stage ? 1 : 0;
  return (
    <div className="stage-page mx-auto max-w-5xl space-y-4 pb-24 desk:max-w-[1400px]">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <PageTitle>{t.rxTitle}</PageTitle>
        {rx?.id && <AskAbout refId={`rx:${rx.id}`} label={`${t.rxTitle} ${new Date(rx.created_at ?? Date.now()).toLocaleDateString()}`} />}
      </div>
      <Steps steps={[t.rxStepPhoto, t.rxStepReading, t.rxStepReview, t.rxStepDone]} current={stepIdx} />

      {!rx && !stage && (
        <Card className="space-y-4">
          <div className="grid gap-3 sm:grid-cols-2">
            <label className="flex min-h-36 cursor-pointer flex-col items-center justify-center gap-2 rounded-[20px] bg-brand p-5 text-center text-brand-ink shadow-[inset_0_1px_0_rgb(255_255_255/18%),var(--e2)] hover:bg-brand-strong">
              <Camera aria-hidden className="h-10 w-10" /><span className="text-[1.125rem] font-semibold">{t.rxUpload}</span>
              <input type="file" accept="image/*" capture="environment" className="sr-only" onChange={(e) => e.target.files?.[0] && pick(e.target.files[0])} />
            </label>
            <label className="flex min-h-36 cursor-pointer flex-col items-center justify-center gap-2 rounded-[20px] border-[1.5px] border-border-input bg-surface p-5 text-center shadow-[var(--rim)] hover:bg-surface-2">
              <ImageUp aria-hidden className="h-10 w-10 text-muted" /><span className="text-[1.125rem] font-semibold">{t.rxGallery}</span>
              <span className="text-[0.875rem] text-muted">JPG · PNG · PDF</span>
              <input type="file" accept="image/*,application/pdf" className="sr-only" onChange={(e) => e.target.files?.[0] && pick(e.target.files[0])} />
            </label>
          </div>
          <p className="text-muted">{t.rxTips}</p>
        </Card>
      )}

      {check && !stage && (
        <ImageCheckBanner issue={check.issue}
          onSend={() => { const u = check.u; setCheck(null); proceed(u); }}
          onRetake={(f) => { discardDoc(check.u.id); pick(f); }} />
      )}
      {wrong && !stage && (
        <KindMismatchBanner found={wrong.found}
          onSwitch={() => router.push(READER_HREF[wrong.found](wrong.u.id))}
          onKeep={() => { const id = wrong.u.id; setWrong(null); parseDoc(id); }} />
      )}

      {stage && (
        <Card className="flex items-center gap-3" role="status">
          <Loader2 aria-hidden className="h-6 w-6 animate-spin text-muted" />
          <div><p className="font-semibold">{t.rxReading}</p><p className="text-muted">{tx(t, STAGE[stage] ?? stage)}</p></div>
        </Card>
      )}
      {err && <Banner tone="danger">{err}</Banner>}

      {rx && (
        <>
          {rx.alerts?.map((a: any, i: number) => <Banner key={i} tone={a.level === "high" ? "danger" : "warning"}>{a.text}</Banner>)}

          <div className="grid gap-4 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] lg:items-start">
            {img && (
              <div className="lg:sticky lg:top-20">
                <button onClick={() => setShowImg((s) => !s)} aria-expanded={showImg}
                  className="inline-flex min-h-12 items-center gap-2 rounded-[12px] bg-surface-2 px-4 font-semibold lg:hidden">
                  {showImg ? <EyeOff aria-hidden className="h-5 w-5" /> : <Eye aria-hidden className="h-5 w-5" />}{showImg ? t.hidePrescription : t.showPrescription}
                </button>
                <figure className={`${showImg ? "block" : "hidden"} mt-2 overflow-hidden rounded-[16px] border-[1.5px] border-border bg-surface shadow-[var(--rim)] lg:mt-0 lg:block`}>
                  <figcaption className="flex items-center justify-between gap-2 border-b border-border px-3 py-1.5">
                    <span className="font-semibold">{t.rxOriginal}</span>
                    <span className="flex gap-1">
                      <button onClick={() => setZoom((z) => Math.max(1, z - 0.25))} aria-label={t.zoomOut} disabled={zoom <= 1}
                        className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2 disabled:opacity-40"><Minus aria-hidden className="h-5 w-5" /></button>
                      <button onClick={() => setZoom((z) => Math.min(3, z + 0.25))} aria-label={t.zoomIn} disabled={zoom >= 3}
                        className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2 disabled:opacity-40"><Plus aria-hidden className="h-5 w-5" /></button>
                    </span>
                  </figcaption>
                  <div className="max-h-[70dvh] overflow-auto bg-surface-2 lg:max-h-[calc(100dvh-13rem)]">
                    <img src={img} alt={t.rxOriginal} style={{ width: `${zoom * 100}%` }} className="max-w-none" />
                  </div>
                </figure>
              </div>
            )}

            <div className="min-w-0 space-y-3">
              <RxSummary rx={rx} checked={needs.filter((i: number) => ticks[i]).length} toCheck={rx.status === "confirmed" ? 0 : needs.length} />
              <ol className="space-y-2.5">
                {rx.medications.map((m: any, i: number) => (
                  <MedicineCard key={i} m={m} n={i + 1} locked={rx.status === "confirmed"} salt={together?.medicines?.[i]}
                    review={m.needs_review && rx.status !== "confirmed"} ticked={!!ticks[i]}
                    onTick={(v) => setTicks((x) => ({ ...x, [i]: v }))} onEdit={(k, v) => edit(i, k, v)}
                    onPick={(c) => pickMatch(i, c)} />
                ))}
              </ol>
              <RxNotes rx={rx} />
              {together && together.medicines?.some((x: any) => x.composition?.length) && <Together r={together} />}
            </div>
          </div>
          {rx.status === "confirmed" && <RxStories names={rx.medications.map((m: any) => [m.name, m.strength].filter(Boolean).join(" "))}
            printed={rx.medications.map(printedSalt)} />}
          <DisclaimerChip />

          <div className="fixed inset-x-0 bottom-[calc(4rem+env(safe-area-inset-bottom))] z-20 border-t border-border bg-surface p-3 shadow-[var(--e2)] md:bottom-0 md:start-[var(--sbw)]">
            <div className="mx-auto flex max-w-5xl flex-wrap items-center gap-3">
              {rx.status === "confirmed" ? (
                <>
                  <p className="flex flex-1 items-center gap-2 font-semibold text-ok"><CheckCircle2 aria-hidden className="h-6 w-6" />{t.rxConfirmed}</p>
                  <Link href="/me/settings?s=reminders" className="btn btn-outline">{t.remindersCalendar}</Link>
                </>
              ) : (
                <>
                  {!allTicked && <p className="flex-1 text-[0.9375rem] text-warn">{t.rxNeedsTicks}</p>}
                  <Button size="lg" className="ms-auto" loading={saving} disabled={!allTicked} onClick={confirm}>{t.rxConfirm}</Button>
                </>
              )}
            </div>
          </div>
        </>
      )}
    </div>
  );
}

export default function Rx() {
  return <Suspense><RxInner /></Suspense>;
}

const fill = (s: string, v: Record<string, string | number>) => s.replace(/\{(\w+)\}/g, (_, k) => String(v[k] ?? ""));

/** How much per dose, from the prescription line: "5 ml", "1 sachet", "2 tablets". Not a stored field. */
function doseAmount(raw?: string): string | null {
  const m = raw?.match(/(?<![(\d.])(\d+(?:\.\d+)?|½|1\/2)\s*(ml|sachets?|tabs?|tablets?|caps?|capsules?|drops?|puffs?|tsp|spoons?)\b(?!\s*\))/i);
  return m ? `${m[1]} ${m[2].toLowerCase()}` : null;
}

/** The salt as text for /medicines/storyline (`printed: list[str]`). `composition` is a list of {generic, strength,
 *  unit} and, for a medicine not found in the database, only the brand guessed as a salt ("tab allegra"), so the
 *  salt written on the prescription line ("Allegra: Fexofenadine(30 MG) 5 ml - …") comes first. */
function printedSalt(m: any): string {
  const line = typeof m.raw === "string" && m.raw.includes(":") ? m.raw.slice(m.raw.indexOf(":") + 1) : "";
  const salt = line.split(/\s+-\s+|\s\d+(?:\.\d+)?\s*(?:ml|sachets?|tabs?|tablets?|caps?|capsules?|drops?|puffs?)\b/i)[0]?.trim();
  if (salt && /[a-z]{4}/i.test(salt)) return salt;
  if (typeof m.composition === "string") return m.composition;
  if (m.product_id && Array.isArray(m.composition))
    return m.composition.map((c: any) => [c.generic, c.strength != null ? `${c.strength} ${c.unit ?? ""}`.trim() : ""].filter(Boolean).join(" ")).join(" + ");
  return "";
}

const same = (a?: string | null, b?: string | null) => !!a && !!b && a.replace(/\s/g, "").toLowerCase() === b.replace(/\s/g, "").toLowerCase();

/** The header of the review: how many medicines, what for, who wrote it, and how many are checked. */
function RxSummary({ rx, checked, toCheck }: { rx: any; checked: number; toCheck: number }) {
  const { t } = useI18n();
  const n = rx.medications.length;
  const doc = [rx.doctor?.name, rx.doctor?.qualification, rx.doctor?.clinic].filter(Boolean).join(", ");
  return (
    <section className="rounded-[16px] border-[1.5px] border-border bg-surface p-3 shadow-[var(--rim)] sm:p-4">
      <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
        <h2 className="display text-[1.3125rem] font-bold">{n === 1 ? t.rxMedCountOne : fill(t.rxMedCount, { n })}</h2>
        {(doc || rx.date) && <p className="text-[0.875rem] text-muted">{[doc, rx.date].filter(Boolean).join(" · ")}</p>}
      </div>
      {rx.diagnosis?.length > 0 && (
        <div className="mt-2 flex flex-wrap items-center gap-1.5">
          <span className="text-[0.875rem] text-muted">{t.rxFor}</span>
          {rx.diagnosis.map((d: string) => <span key={d} className="rounded-full bg-surface-2 px-2.5 py-0.5 text-[0.875rem] font-semibold">{d}</span>)}
        </div>
      )}
      {toCheck > 0 && (
        <div className="mt-3">
          <div className="flex items-center justify-between gap-2 text-[0.875rem]">
            <span className="text-muted">{t.rxCompare}</span>
            <span className={`shrink-0 font-semibold tabular-nums ${checked === toCheck ? "text-ok" : "text-warn"}`}>{fill(t.rxCheckedOf, { n: checked, m: toCheck })}</span>
          </div>
          <div aria-hidden className="mt-1.5 h-2 overflow-hidden rounded-full bg-surface-2">
            <div className={`h-full rounded-full transition-[width] duration-300 ${checked === toCheck ? "bg-ok" : "bg-warn"}`}
                 style={{ width: `${(100 * checked) / toCheck}%` }} />
          </div>
        </div>
      )}
    </section>
  );
}

/** One medicine as it reads: form, name and strength, how much and when, for how long. Editing is opt-in; one
 *  the reader is unsure of carries a margin rule until the person ticks it against the photo. */
function MedicineCard({ m, n, review, ticked, locked, onTick, onEdit, onPick, salt }: {
  m: any; n: number; review: boolean; ticked: boolean; locked: boolean; salt?: any;
  onTick: (v: boolean) => void; onEdit: (k: string, v: string) => void; onPick: (c: any | null) => void;
}) {
  const { t } = useI18n();
  const [editing, setEditing] = useState(false);
  const amount = doseAmount(m.raw);
  const form = m.form ? t.rxForm[m.form] ?? m.form : null;
  const match = m.product_id ? (m.candidates?.find((c: any) => c.id === m.product_id) ?? m.candidates?.[0]) : null;
  const choices: any[] = !locked && !m.product_id && m.match_band === "confirm" ? (m.candidates ?? []) : [];
  const days = m.duration_days ? (m.duration_days === 1 ? t.rxOneDay : fill(t.rxDays, { n: m.duration_days })) : null;
  const pending = review && !ticked;
  return (
    <li className={`relative overflow-hidden rounded-[16px] border-[1.5px] bg-surface p-3 shadow-[var(--rim)] sm:p-4
      ${pending ? "border-warn/60" : ticked && review ? "border-ok/60" : "border-border"}`}>
      {review && <span aria-hidden className={`absolute inset-y-0 start-0 w-1.5 ${ticked ? "bg-ok" : "bg-warn"}`} />}
      <div className="flex items-start gap-3">
        <span aria-hidden className="mt-0.5 grid h-7 w-7 shrink-0 place-items-center rounded-full bg-surface-2 text-[0.8125rem] font-bold tabular-nums">{n}</span>
        <div className="min-w-0 flex-1">
          {form && <p className="text-[0.8125rem] font-semibold text-muted">{form}</p>}
          {editing ? (
            <div className="mt-1 grid gap-2 sm:grid-cols-[2fr_1fr]">
              <label className="text-[0.875rem] text-muted">{t.rxName}
                <input autoFocus className="input mt-1 font-semibold text-text" value={m.name} onChange={(e) => onEdit("name", e.target.value)} /></label>
              <label className="text-[0.875rem] text-muted">{t.rxStrength}
                <input className="input mt-1 text-text" value={m.strength ?? ""} onChange={(e) => onEdit("strength", e.target.value)} /></label>
            </div>
          ) : (
            <h3 className="text-[1.125rem] font-bold leading-snug">
              {m.name}{m.strength && !same(m.strength, amount) && <span className="ms-2 font-mono text-[0.9375rem] font-semibold text-muted">{m.strength}</span>}
            </h3>
          )}
          {match && (
            <p className="mt-0.5 text-[0.875rem] text-muted">{t.rxMatched} <span className="font-semibold text-text">{match.name}</span>
              {match.is_janaushadhi && <span className="ms-1.5 rounded bg-accent px-1.5 text-[0.8125rem] font-semibold text-accent-ink">{t.janAushadhi}</span>}
              {match.salts && <span className="block text-text">{match.salts}</span>}</p>
          )}
          {!match && salt?.salts && (
            <p className="mt-0.5 text-[0.875rem] text-muted">{t.medsContains} <span className="font-semibold text-text">{salt.salts}</span>
              {!salt.verified && <span className="ms-1.5 rounded bg-warn-soft px-1.5 text-[0.8125rem] font-semibold text-warn">{t.medsUnverified}</span>}</p>
          )}
          {!match && !salt?.salts && m.match_band === "unknown" && !locked && <p className="mt-0.5 text-[0.875rem] text-muted">{t.rxNotInList}</p>}
          {(m.product_id || salt?.product_id) && (
            <Link href={`/medicines/${m.product_id || salt.product_id}`} className="mt-1 inline-flex min-h-11 items-center gap-1 text-[0.9375rem] font-semibold text-info underline">
              {t.medsDetails}</Link>
          )}
        </div>
        {!locked && (
          <button onClick={() => setEditing((e) => !e)} aria-pressed={editing}
            className="inline-flex min-h-11 shrink-0 items-center gap-1.5 rounded-[12px] px-3 text-[0.9375rem] font-semibold text-muted hover:bg-surface-2 hover:text-text">
            {editing ? <Check aria-hidden className="h-4 w-4" /> : <Pencil aria-hidden className="h-4 w-4" />}{editing ? t.rxEditDone : t.rxEdit}
          </button>
        )}
      </div>

      {choices.length > 0 && (
        <fieldset className="mt-3 rounded-[12px] border border-warn/40 bg-surface-2 p-3 sm:ms-10">
          <legend className="px-1 font-semibold">{t.rxWhich}</legend>
          <p className="text-[0.875rem] text-muted">{t.rxWhichHelp}</p>
          <div className="mt-2 flex flex-wrap gap-2">
            {choices.map((c: any) => (
              <button key={c.id} onClick={() => onPick(c)}
                className="inline-flex min-h-11 flex-wrap items-center gap-1.5 rounded-full border-[1.5px] border-border-input bg-surface px-3.5 text-start font-semibold hover:bg-surface-2">
                {c.name}
                {c.salts && <span className="text-[0.8125rem] font-normal text-muted">{c.salts}</span>}
                {c.is_janaushadhi && <span className="rounded bg-accent px-1.5 text-[0.75rem] font-semibold text-accent-ink">{t.janAushadhi}</span>}
              </button>
            ))}
            <button onClick={() => onPick(null)}
              className="inline-flex min-h-11 items-center rounded-full px-3.5 font-semibold text-muted hover:bg-surface hover:text-text">{t.rxNoneOfThese}</button>
          </div>
        </fieldset>
      )}

      <div className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-2 sm:ps-10">
        <DosePictogram frequency={m.frequency} timing={m.timing} compact />
        {(amount || days) && (
          <div className="flex flex-wrap gap-1.5">
            {amount && <span className="rounded-full border border-border px-3 py-1 font-mono text-[0.9375rem] font-semibold">{amount}</span>}
            {days && <span className="inline-flex items-center gap-1.5 rounded-full border border-border px-3 py-1 text-[0.9375rem] font-semibold">
              <CalendarDays aria-hidden className="h-4 w-4 text-muted" />{days}</span>}
          </div>
        )}
      </div>

      {review && (
        <div className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t border-border pt-3 sm:ms-10">
          {!ticked && <p className="text-[0.875rem] font-semibold text-warn">{t.rxReview}</p>}
          <button onClick={() => onTick(!ticked)} aria-pressed={ticked}
            className={`ms-auto inline-flex min-h-11 items-center gap-2 rounded-[12px] border-[1.5px] px-4 font-semibold transition-colors
              ${ticked ? "border-ok bg-ok-soft text-ok" : "border-border-input bg-surface hover:bg-surface-2"}`}>
            {ticked ? <CheckCircle2 aria-hidden className="h-5 w-5" /> : <Circle aria-hidden className="h-5 w-5 text-muted" />}{t.rxChecked}
          </button>
        </div>
      )}
    </li>
  );
}

/** What else the doctor wrote: advice, tests to get done, the next visit. */
function RxNotes({ rx }: { rx: any }) {
  const { t } = useI18n();
  const advice: string[] = rx.advice ?? [], tests: string[] = rx.tests ?? [];
  if (!advice.length && !tests.length && !rx.follow_up) return null;
  return (
    <section className="space-y-3 rounded-[16px] border-[1.5px] border-border bg-surface p-3 shadow-[var(--rim)] sm:p-4">
      {advice.length > 0 && (
        <div>
          <h2 className="flex items-center gap-2 font-bold"><ClipboardList aria-hidden className="h-5 w-5 text-muted" />{t.rxAdvice}</h2>
          <ul className="mt-1.5 list-disc space-y-1 ps-9 marker:text-muted">{advice.map((a) => <li key={a}>{a}</li>)}</ul>
        </div>
      )}
      {tests.length > 0 && (
        <div>
          <h2 className="flex items-center gap-2 font-bold"><FlaskConical aria-hidden className="h-5 w-5 text-muted" />{t.rxTests}</h2>
          <div className="mt-1.5 flex flex-wrap gap-1.5 ps-7">{tests.map((x) => <span key={x} className="rounded-full bg-surface-2 px-2.5 py-0.5 text-[0.9375rem]">{x}</span>)}</div>
        </div>
      )}
      {rx.follow_up && (
        <p className="flex items-center gap-2"><CalendarClock aria-hidden className="h-5 w-5 text-muted" /><b>{t.rxFollowUp}:</b> {rx.follow_up}</p>
      )}
    </section>
  );
}

/** After saving: each medicine's salt, a cheaper same-salt option and how it went before, as short stories. */
function RxStories({ names, printed }: { names: string[]; printed: string[] }) {
  const { lang } = useI18n();
  const [items, setItems] = useState<any[] | null>(null);
  const key = names.join("|");
  useEffect(() => {
    if (!names.length) return;
    api<any[]>("/medicines/storyline", { method: "POST", body: JSON.stringify({ names: names.slice(0, 8), printed, lang }) })
      .then(setItems).catch(() => setItems([]));
  }, [key, lang]);  // eslint-disable-line react-hooks/exhaustive-deps
  if (items === null) return <div className="skeleton h-24" />;
  return <Storylines items={items} />;
}
