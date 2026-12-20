"use client";
// Guided health consultation (the consultation concept, built for real):
//  - opening: "What's bothering you today?", the orb in the middle, speak or type; the words appear as you say them;
//  - the orb moves aside, a safety check comes first, then details, each with the control that fits it (chips, a
//    temperature slider, a multi-choice list), then a little about you;
//  - "What I've noted" fills in as you answer, with what is still to ask (on phones: a strip of short labels);
//  - a summary: what it could be, who to see and how soon, tests, what to do until then and when to get help sooner,
//    with Share with my doctor, Save to my records and Remind me tomorrow.
// The questions, notes and summary come from the server (/consultations/guided), which uses the app's clinical engines.
import "./consultation.css";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Check, ChevronRight, Heart, History, Mic, Phone, Send, Square, Thermometer, User } from "lucide-react";
import { useI18n, LANGS } from "@/lib/i18n";
import { useSOS } from "@/components/Emergency";
import { useVoiceCapture } from "@/components/Voice";
import { LanguageGrid } from "@/components/LanguagePicker";
import { Sheet } from "@/components/ui/Sheet";
import { mountOrb, type OrbHandle, type OrbVisualState } from "@/lib/neural-orb";
import { readOrbLevel } from "@/lib/orb-bus";
import { SPEECH_STATE_EVENT, speak, stopSpeaking, type SpeechStatus } from "@/lib/voice";
import { Guided, bandOf, fmtReading, type GAnswer, type GNote, type GQuestion, type GSummary, type GTurn, type GView } from "@/lib/consult/guided";

type Status = "ready" | "listening" | "thinking" | "speaking";
const STATUS_LABEL: Record<Status, string> = { ready: "Ready", listening: "Listening", thinking: "Thinking", speaking: "Speaking" };
const WORD_MS = 42;

function wordsIn(s: string | null | undefined) { return (s ?? "").split(/\s+/).filter(Boolean).length; }
function revealMs(t: GTurn) { return Math.min(2600, (wordsIn(t.lead) + wordsIn(t.ask)) * WORD_MS + 120); }

/** One orb canvas; it follows the consultation's state. */
function OrbCanvas({ state, className = "" }: { state: OrbVisualState; className?: string }) {
  const ref = useRef<HTMLCanvasElement>(null);
  const h = useRef<OrbHandle | null>(null);
  useEffect(() => {
    if (!ref.current) return;
    h.current = mountOrb(ref.current, { state, getLevel: readOrbLevel });
    return () => { h.current?.destroy(); h.current = null; };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { h.current?.setState(state); }, [state]);
  return <canvas ref={ref} className={className} aria-hidden />;
}

/** The small static orb mark beside each of the assistant's lines. */
function OrbMark() {
  return <span className="gc-mark" aria-hidden><span /></span>;
}

/** Words that appear one by one when the line is new (bold for the question). */
function Reveal({ lead, ask, animate }: { lead?: string | null; ask?: string | null; animate: boolean }) {
  let i = 0;
  const part = (s: string | null | undefined, bold: boolean) => (s ? s.split(/(\s+)/).map((w, j) => {
    if (/^\s+$/.test(w) || !w) return w;
    const el = animate ? <span key={`${bold}-${j}`} className="gc-word" style={{ animationDelay: `${i++ * WORD_MS}ms` }}>{w}</span> : w;
    return el;
  }) : null);
  return (
    <p className="gc-say">
      {part(lead, false)}{lead && ask ? " " : null}{ask ? <b>{part(ask, true)}</b> : null}
    </p>
  );
}

/** A chip with a tap ripple that stays inside it. */
function Chip({ children, selected, faded, disabled, onClick, className = "" }: {
  children: ReactNode; selected?: boolean; faded?: boolean; disabled?: boolean; onClick?: () => void; className?: string;
}) {
  const [rip, setRip] = useState<{ x: number; y: number; k: number } | null>(null);
  return (
    <button type="button" disabled={disabled} aria-pressed={selected}
      className={`gc-chip ${selected ? "is-on" : ""} ${faded ? "is-faded" : ""} ${className}`}
      onPointerDown={(e) => { const r = e.currentTarget.getBoundingClientRect(); setRip({ x: e.clientX - r.left, y: e.clientY - r.top, k: Date.now() }); }}
      onClick={onClick}>
      {selected && <Check aria-hidden className="gc-chip-tick" />}
      <span>{children}</span>
      {rip && <span key={rip.k} className="gc-ripple" style={{ left: rip.x, top: rip.y }} aria-hidden />}
    </button>
  );
}

const ICON = { heart: Heart, reading: Thermometer, person: User } as const;

/** The answer card under a question: chips, a multi-choice list or a slider. */
function QuestionCard({ q, answered, busy, onAnswer, delay }: {
  q: GQuestion; answered?: GTurn["answered"]; busy: boolean; onAnswer: (a: GAnswer, label: string) => void; delay: number;
}) {
  const Icon = ICON[q.icon] ?? Heart;
  const done = !!answered && !answered.skipped;
  const chosen = new Set(answered?.values ?? []);
  const [picked, setPicked] = useState<string[]>([]);
  const scale = q.scale;
  const [val, setVal] = useState<number>(scale?.start ?? 0);
  const [moved, setMoved] = useState(false);
  const noneAnswer = done && q.key === "safety" && chosen.has("none");
  const shown = done && answered?.number != null ? Number(answered.number) : val;
  const band = scale ? bandOf(scale, shown) : null;
  const skipped = done && !!scale && chosen.has(scale.skip.value);

  const send = (values: string[]) => {
    const label = values.map((v) => q.options.find((o) => o.value === v)?.label ?? v).join(", ");
    onAnswer({ key: q.key, values }, label);
  };
  const tap = (v: string, exclusive?: boolean) => {
    if (done || busy) return;
    if (q.kind === "single" || exclusive) { send([v]); return; }
    setPicked((p) => (p.includes(v) ? p.filter((x) => x !== v) : [...p.filter((x) => x !== "none"), v]));
  };

  return (
    <div className="gc-qwrap gc-rise" style={{ animationDelay: `${delay}ms` }}>
      <div className={`gc-card gc-q ${done ? "is-done" : ""}`}>
        <div className="gc-q-cap">
          <Icon aria-hidden className="gc-q-icon" />
          <span>{q.caption}</span>
          {noneAnswer ? <span className="gc-badge"><Check aria-hidden />No danger signs</span>
            : done ? <span className="gc-answered">Answered</span> : null}
        </div>
        {q.card_title && <p className="gc-q-title">{q.text}</p>}
        {scale ? (
          <div className="gc-scale">
            <div className="gc-scale-read">
              <span className="gc-scale-val">{skipped ? "—" : fmtReading(shown, scale.unit)}</span>
              {band && !skipped && (moved || done) && <span className={`gc-scale-band tone-${band.tone ?? "ok"}`}>{band.label}</span>}
            </div>
            <input type="range" min={scale.min} max={scale.max} step={scale.step} value={shown} disabled={done || busy}
              aria-label={q.text} aria-valuetext={`${fmtReading(shown, scale.unit)}${band ? `, ${band.label}` : ""}`}
              onChange={(e) => { setVal(Number(e.target.value)); setMoved(true); }} />
            <div className="gc-ticks" aria-hidden>{scale.ticks.map((t) => <span key={t}>{t}</span>)}</div>
          </div>
        ) : (
          <div className="gc-chips">
            {q.options.map((o) => {
              const on = done ? chosen.has(o.value) : picked.includes(o.value);
              return (
                <Chip key={o.value} selected={on} faded={done && !on} disabled={busy || done}
                  onClick={() => tap(o.value, o.exclusive)}>{o.label}</Chip>
              );
            })}
            {!done && q.kind === "multi" && picked.length > 0 && (
              <button type="button" className="gc-send-chip" disabled={busy} onClick={() => send(picked)}>
                <Send aria-hidden />Send
              </button>
            )}
          </div>
        )}
      </div>
      {scale && (
        // as in the video, the reading's two answers sit under its card
        <div className="gc-chips">
          <Chip selected={done && !skipped} faded={skipped} className={done ? "" : "is-cta"} disabled={busy || done}
            onClick={() => onAnswer({ key: q.key, number: Math.round(val * 10) / 10 }, fmtReading(val, scale.unit))}>
            Send {fmtReading(shown, scale.unit)}
          </Chip>
          <Chip selected={skipped} faded={done && !skipped} disabled={busy || done}
            onClick={() => onAnswer({ key: q.key, values: [scale.skip.value] }, scale.skip.label)}>{scale.skip.label}</Chip>
        </div>
      )}
    </div>
  );
}

function NotesRows({ notes, fresh }: { notes: GNote[]; fresh: Set<string> }) {
  return (
    <dl className="gc-rows">
      {notes.map((n) => (
        <div key={n.key} className={`gc-row ${fresh.has(n.key) ? "is-fresh" : ""}`}>
          <dt>{n.label}</dt>
          <dd className={n.tone ? `tone-${n.tone}` : ""}>{n.value}{n.tone === "ok" && n.key === "safety" ? <Check aria-hidden className="gc-ok-tick" /> : null}</dd>
        </div>
      ))}
    </dl>
  );
}

function NotesPanel({ view, fresh }: { view: GView; fresh: Set<string> }) {
  return (
    <section className="gc-card gc-notes" aria-label="What I've noted">
      <h2 className="gc-notes-h"><History aria-hidden />What I&apos;ve noted</h2>
      <p className="gc-notes-sub">Updates as we talk. Nothing is saved unless you choose.</p>
      <NotesRows notes={view.notes} fresh={fresh} />
      {view.still_to_ask.length > 0 && (
        <>
          <div className="gc-label">Still to ask</div>
          <ul className="gc-still">{view.still_to_ask.map((s) => <li key={s.key}>{s.label}</li>)}</ul>
        </>
      )}
    </section>
  );
}

/** Phones: the same notes as a strip of short labels with a count. */
function NotesStrip({ view, fresh }: { view: GView; fresh: Set<string> }) {
  const left = view.still_to_ask.length;
  return (
    <section className="gc-card gc-strip" aria-label="What I've noted">
      <div className="gc-strip-h">
        <h2 className="gc-notes-h"><History aria-hidden />What I&apos;ve noted</h2>
        {left > 0 && <span className="gc-strip-left">{left} still to ask</span>}
      </div>
      <ul className="gc-pills">
        {view.notes.map((n) => (
          <li key={n.key} className={`gc-pill ${n.tone ? `tone-${n.tone}` : ""} ${fresh.has(n.key) ? "is-fresh" : ""}`}>
            {n.tone === "ok" && <Check aria-hidden />}{n.pill}
          </li>
        ))}
      </ul>
    </section>
  );
}

function SummaryCard({ view, s, onShare, onSave, onRemind, saved, saving, onRestart }: {
  view: GView; s: GSummary; onShare: () => void; onSave: () => void; onRemind: () => void; saved: boolean; saving: boolean; onRestart: () => void;
}) {
  const em = view.emergency;
  const find = `https://www.google.com/maps/search/${encodeURIComponent(s.doctor.find)}`;
  let k = 0;
  const d = () => ({ animationDelay: `${150 + (k++) * 140}ms` });
  return (
    <section className="gc-card gc-summary" aria-labelledby="gc-sum-h">
      <header className="gc-sum-head">
        <OrbMark />
        <div>
          <h2 id="gc-sum-h">{s.heading}</h2>
          <p>{s.note}</p>
        </div>
      </header>
      {em?.kind === "urgent" && (
        <div className="gc-urgent gc-fade" style={d()} role="alert">
          <strong>See a doctor today.</strong> {em.messages[0]}
        </div>
      )}
      <div className="gc-sum-grid">
        <div className="gc-sum-col gc-fade" style={d()}>
          <div className="gc-label">What it could be</div>
          <ul className="gc-conds">
            {s.conditions.map((c) => <li key={c.name}><strong>{c.name}</strong><span>{c.plain}</span></li>)}
          </ul>
        </div>
        <div className="gc-sum-col">
          <div className="gc-fade" style={d()}>
            <div className="gc-label">Who to see</div>
            <div className="gc-doctor">
              <strong>{s.doctor.title}</strong>
              <span>{s.doctor.plain} · {s.doctor.timing}</span>
              <a href={find} target="_blank" rel="noopener noreferrer">Find one nearby <ChevronRight aria-hidden /></a>
            </div>
          </div>
          {s.tests.length > 0 && (
            <div className="gc-fade" style={d()}>
              <div className="gc-label">Tests they may suggest</div>
              <ul className="gc-tests">{s.tests.map((t) => <li key={t.name} title={t.why}>{t.name}</li>)}</ul>
            </div>
          )}
        </div>
        <div className="gc-sum-col">
          {s.until_then.length > 0 && (
            <div className="gc-fade" style={d()}>
              <div className="gc-label">Until then</div>
              <ul className="gc-care">{s.until_then.map((c) => <li key={c}>{c}</li>)}</ul>
            </div>
          )}
          {s.sooner && (
            <div className="gc-sooner gc-fade" style={d()}>
              <div className="gc-sooner-h"><Heart aria-hidden />Get help sooner if</div>
              <p>{s.sooner}</p>
            </div>
          )}
        </div>
      </div>
      <footer className="gc-sum-foot gc-fade" style={d()}>
        <div className="gc-actions">
          <button type="button" className="gc-btn is-primary" onClick={onShare}>Share with my doctor</button>
          <button type="button" className="gc-btn" onClick={onSave} disabled={saved || saving}>
            {saved ? <><Check aria-hidden />Saved to my records</> : saving ? "Saving…" : "Save to my records"}
          </button>
          <button type="button" className="gc-btn" onClick={onRemind}>Remind me tomorrow</button>
        </div>
        <div className="gc-stats">
          <span>Asked {s.asked} question{s.asked === 1 ? "" : "s"} · {s.minutes} minute{s.minutes === 1 ? "" : "s"}</span>
          <button type="button" className="gc-link" onClick={onRestart}>Start a new one</button>
        </div>
      </footer>
    </section>
  );
}

function EmergencyCard({ view }: { view: GView }) {
  const { openSOS } = useSOS();
  const em = view.emergency!;
  return (
    <section className="gc-card gc-emergency gc-rise" role="alert" aria-labelledby="gc-em-h">
      <h2 id="gc-em-h">This needs help now</h2>
      {em.signs.length > 0 && <p className="gc-em-signs">You told me: {em.signs.join(", ")}</p>}
      {em.messages.map((m) => <p key={m}>{m}</p>)}
      <div className="gc-actions">
        {em.call_numbers.map((n) => <a key={n} className="gc-btn is-danger" href={`tel:${n}`}><Phone aria-hidden />Call {n}</a>)}
        <button type="button" className="gc-btn" onClick={() => openSOS?.()}>Open SOS</button>
      </div>
    </section>
  );
}

function StageBar({ view }: { view: GView | null }) {
  const stages = view?.stages ?? [
    { key: "symptoms", label: "Symptoms", fill: 0, state: "active" as const }, { key: "safety", label: "Safety check", fill: 0, state: "todo" as const },
    { key: "details", label: "Details", fill: 0, state: "todo" as const }, { key: "about", label: "About you", fill: 0, state: "todo" as const },
    { key: "summary", label: "Summary", fill: 0, state: "todo" as const }];
  const cur = stages.findIndex((s) => s.state === "active");
  return (
    <ol className="gc-stages" aria-label={`Step ${Math.max(1, cur + 1)} of ${stages.length}: ${stages[Math.max(0, cur)].label}`}
      title={stages[Math.max(0, cur)].label}>
      {stages.map((s) => (
        <li key={s.key} className={`is-${s.state}`} aria-current={s.state === "active" ? "step" : undefined}>
          <span className="gc-stage-bar"><span style={{ width: `${Math.round(s.fill * 100)}%` }} /></span>
          <span className="sr-only">{s.label}{s.state === "done" ? " (done)" : ""}</span>
        </li>
      ))}
    </ol>
  );
}

function Levels({ levels }: { levels: number[] }) {
  const bars = levels.length ? levels : Array(28).fill(0.05);
  return <span className="gc-levels" aria-hidden>{bars.map((l, i) => <span key={i} style={{ height: `${Math.max(14, Math.min(100, l * 380))}%` }} />)}</span>;
}

function ConsultationInner() {
  const router = useRouter();
  const params = useSearchParams();
  const { lang } = useI18n();
  const { openSOS } = useSOS();
  const langInfo = LANGS.find((l) => l.code === lang) ?? LANGS[1];
  const [view, setView] = useState<GView | null>(null);
  const [busy, setBusy] = useState(false);
  const [optimistic, setOptimistic] = useState<{ text: string } | null>(null);
  const [input, setInput] = useState("");
  const [err, setErr] = useState<string | null>(null);
  const [toast, setToast] = useState<string | null>(null);
  const [langOpen, setLangOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [resume, setResume] = useState<GView | null>(null);
  const [speakingUntil, setSpeakingUntil] = useState(0);
  const [ttsOn, setTtsOn] = useState(false);
  const [fresh, setFresh] = useState<Set<string>>(new Set());
  const channel = useRef<"text" | "voice">("text");
  const [newFrom, setNewFrom] = useState(0);   // turns from this index on arrived just now (they are revealed)
  const [showSum, setShowSum] = useState(false);
  const listenAfter = useRef(false);
  const thread = useRef<HTMLDivElement>(null);
  const follow = useRef(true);
  const viewRef = useRef(view); viewRef.current = view;

  const flash = (s: string) => { setToast(s); window.setTimeout(() => setToast((x) => (x === s ? null : x)), 3200); };

  // ---- receiving a view from the server: reveal the new lines, speak them in a voice consultation
  const receive = useCallback((v: GView, fromServer = true) => {
    const prev = viewRef.current;
    const before = new Map((prev?.notes ?? []).map((n) => [n.key, n.value]));
    const changed = new Set(v.notes.filter((n) => before.get(n.key) !== n.value).map((n) => n.key));
    setFresh(changed);
    window.setTimeout(() => setFresh(new Set()), 1600);
    const from = prev && prev.id === v.id ? prev.turns.length : 0;
    const newTurns = fromServer ? v.turns.slice(from) : [];
    const last = [...newTurns].reverse().find((t) => t.role === "assistant");
    setNewFrom(fromServer ? from : v.turns.length);
    setView(v);
    if (v.status === "asking") setShowSum(false);
    else if (!fromServer) setShowSum(true);
    else window.setTimeout(() => setShowSum(true), last ? revealMs(last) + 900 : 0);
    setOptimistic(null);
    follow.current = true;
    Guided.remember(v.status === "asking" ? v.id : null);
    if (!last || !fromServer) return;
    setSpeakingUntil(Date.now() + revealMs(last));
    if (channel.current === "voice") {
      const words = v.status === "done" && v.summary
        ? `${last.lead ?? ""} ${v.summary.heading}. Please see a ${v.summary.doctor.title}, ${v.summary.doctor.timing}.`
        : `${last.lead ?? ""} ${last.ask ?? last.question?.text ?? ""}`;
      listenAfter.current = v.status === "asking" && !!v.pending;
      setTtsOn(true);
      void speak(words.trim(), lang);
    }
  }, [lang]);

  // speaking indicator clears itself
  useEffect(() => {
    if (!speakingUntil) return;
    const id = window.setTimeout(() => setSpeakingUntil(0), Math.max(0, speakingUntil - Date.now()));
    return () => window.clearTimeout(id);
  }, [speakingUntil]);

  // ---- voice: one capture for the opening and for answers (hands-free once the consultation was started by voice)
  const onHeard = useRef<(t: string) => void>(() => {});
  const voice = useVoiceCapture((t) => onHeard.current(t), { confirm: false });
  const listening = voice.state === "listening";
  useEffect(() => {
    const on = (e: Event) => {
      const d = (e as CustomEvent<SpeechStatus>).detail;
      if (d.speaking) return;
      setTtsOn(false);
      if (listenAfter.current && voice.state === "idle") { listenAfter.current = false; void voice.toggle(); }
    };
    window.addEventListener(SPEECH_STATE_EVENT, on);
    return () => window.removeEventListener(SPEECH_STATE_EVENT, on);
  }, [voice]);
  useEffect(() => () => stopSpeaking(), []);
  useEffect(() => {
    if (voice.error === "permission") flash("Allow the microphone to speak, or type instead.");
    else if (voice.error === "noSpeech") flash("I didn't catch that. Try again, or type.");
  }, [voice.error]);

  // ---- server calls
  const begin = useCallback(async (text: string, how: "text" | "voice") => {
    const t = text.trim();
    if (!t || busy) return;
    channel.current = how;
    setErr(null); setBusy(true); setOptimistic({ text: t });
    try { receive(await Guided.start(t, lang, how)); }
    catch (e: any) { setErr(e?.message ?? "Couldn't start the consultation"); setOptimistic(null); }
    finally { setBusy(false); }
  }, [busy, lang, receive]);

  const answer = useCallback(async (a: GAnswer, label: string) => {
    const v = viewRef.current;
    if (!v || busy) return;
    stopSpeaking(); listenAfter.current = false;
    setErr(null); setBusy(true); setOptimistic({ text: label });
    try { receive(await Guided.answer(v.id, a)); }
    catch (e: any) { setErr(e?.message ?? "That answer didn't go through. Try again."); setOptimistic(null); }
    finally { setBusy(false); }
  }, [busy, receive]);

  const askFollowUp = useCallback((text: string) => {
    const v = viewRef.current;
    if (!v || !text.trim()) return;
    router.push(`/ask?ref=${encodeURIComponent(`guided:${v.id}`)}&about=${encodeURIComponent(v.title ?? "My consultation")}&q=${encodeURIComponent(text.trim())}`);
  }, [router]);

  const submitText = useCallback((text: string, how: "text" | "voice") => {
    const v = viewRef.current;
    if (!v) { void begin(text, how); return; }
    if (v.status === "asking" && v.pending) void answer({ key: v.pending, text }, text);
    else askFollowUp(text);
  }, [begin, answer, askFollowUp]);
  onHeard.current = (t) => submitText(t, "voice");

  // ---- open a consultation from ?id=, or offer to carry on with the last unfinished one
  useEffect(() => {
    const id = params.get("id");
    const last = id ?? Guided.remembered();
    if (!last) return;
    Guided.get(last).then((v) => {
      if (id) receive(v, false);
      else if (v.status === "asking") setResume(v);
    }).catch(() => Guided.remember(null));
  }, [params]); // eslint-disable-line react-hooks/exhaustive-deps

  // ---- keep the newest line in view unless the person scrolled up
  useLayoutEffect(() => {
    const el = thread.current;
    if (el && follow.current) el.scrollTop = el.scrollHeight;
  });
  useEffect(() => {
    if (!view) return;
    const el = thread.current;
    if (!el) return;
    // cards appear after the words: keep following while they grow in
    const ids = [200, 900, 1800, 2800].map((ms) => window.setTimeout(() => { if (follow.current) el.scrollTo({ top: el.scrollHeight, behavior: "smooth" }); }, ms));
    return () => ids.forEach(window.clearTimeout);
  }, [view]);

  // ---- the orb moving from the middle into the side (or the top row on phones): one element, FLIP-animated
  const orbBox = useRef<HTMLDivElement>(null);
  const lastRect = useRef<DOMRect | null>(null);
  const placed = view ? "side" : "hero";
  useLayoutEffect(() => {
    const el = orbBox.current;
    if (!el) return;
    const now = el.getBoundingClientRect();
    const prev = lastRect.current;
    lastRect.current = now;
    if (!prev || prev.width === 0 || window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const dx = prev.left + prev.width / 2 - (now.left + now.width / 2);
    const dy = prev.top + prev.height / 2 - (now.top + now.height / 2);
    const s = prev.width / now.width;
    if (Math.abs(dx) < 1 && Math.abs(dy) < 1 && Math.abs(s - 1) < 0.01) return;
    el.animate([{ transform: `translate(${dx}px, ${dy}px) scale(${s})` }, { transform: "none" }],
      { duration: 720, easing: "cubic-bezier(.2,.7,.2,1)" });
  }, [placed]);
  useEffect(() => {
    const on = () => { if (orbBox.current) lastRect.current = orbBox.current.getBoundingClientRect(); };
    window.addEventListener("resize", on);
    return () => window.removeEventListener("resize", on);
  }, []);

  const speaking = ttsOn || speakingUntil > Date.now();
  const status: Status = listening ? "listening" : busy || voice.state === "transcribing" ? "thinking" : speaking ? "speaking" : "ready";
  const orbState: OrbVisualState = status === "ready" ? "idle" : status;
  const done = view && view.status !== "asking";
  const showSummary = !!(view?.summary && view.status === "done" && showSum);
  const placeholder = !view ? "Tell me, or tap to speak" : done ? "Ask a follow-up question…" : "Tap an answer, or just speak…";

  const send = () => { if (input.trim()) { submitText(input, "text"); setInput(""); } };
  const restart = () => { stopSpeaking(); Guided.remember(null); setShowSum(false); lastRect.current = null; setView(null); setResume(null); setInput(""); router.replace("/consultation"); };

  const share = async () => {
    const s = view?.summary;
    if (!s) return;
    const data = { title: `Health consultation: ${view?.title ?? ""}`, text: s.share_text };
    try {
      if (navigator.share) { await navigator.share(data); return; }
      await navigator.clipboard.writeText(s.share_text);
      flash("Copied. You can paste it to your doctor.");
    } catch (e: any) { if (e?.name !== "AbortError") flash("Couldn't share. Try again."); }
  };
  const save = async () => {
    if (!view) return;
    setSaving(true);
    try { await Guided.save(view.id); setView({ ...view, saved: true }); flash("Saved. You'll find it in Health, under visits."); }
    catch (e: any) { flash(e?.message ?? "Couldn't save. Try again."); }
    finally { setSaving(false); }
  };
  const remind = async () => {
    if (!view) return;
    try { await Guided.reminder(view.id); flash("Reminder for tomorrow at 9 AM. Open the file to add it to your calendar."); }
    catch { flash("Couldn't make the reminder. Try again."); }
  };

  // what's shown in the opening heading: the words as they're heard
  const heading = !view ? (listening && voice.interim ? voice.interim : optimistic?.text ?? "What's bothering you today?") : null;
  const headingWords = (heading ?? "").split(/\s+/);

  return (
    <div className={`gc ${view ? "is-running" : "is-opening"} ${showSummary ? "is-summary" : ""}`}>
      <div className="gc-bg" aria-hidden />
      <header className="gc-head">
        <Link href="/" className="gc-brand" aria-label="Sushrut AI home">
          <img src="/brand/logo-mark.png" alt="" width={28} height={28} />
          <span>Sushrut <em>AI</em></span>
        </Link>
        <h1 className="sr-only">Health consultation{view?.title ? `: ${view.title}` : ""}</h1>
        {/* during the consultation the assistant's name and state sit at the top (on phones the orb comes up beside them) */}
        {view && (
          <div className="gc-headwho">
            <OrbMark />
            <div><strong>Sushrut AI</strong><span className={`gc-status is-${status}`} aria-live="polite"><i />{STATUS_LABEL[status]} · {langInfo.english}</span></div>
          </div>
        )}
        <div className="gc-head-actions">
          <button type="button" className="gc-lang" onClick={() => setLangOpen(true)} aria-label={`Language: ${langInfo.english}`}>{langInfo.label}</button>
          <button type="button" className="gc-sos" onClick={() => openSOS?.()}>SOS</button>
        </div>
      </header>
      <div className="gc-stagewrap"><StageBar view={view} /></div>

      <main className="gc-body" id="main">
        <aside className={`gc-orbcol ${placed}`}>
          <div ref={orbBox} className="gc-orbbox">
            <OrbCanvas state={orbState} className="gc-orb" />
          </div>
          {view && (
            <div className="gc-who">
              <strong>Sushrut AI</strong>
              <span className={`gc-status is-${status}`} aria-live="polite"><i />{STATUS_LABEL[status]} · {langInfo.english}</span>
            </div>
          )}
        </aside>

        {!view && (
          <section className="gc-opening">
            <h2 className="gc-hero-h" aria-live="polite">
              {headingWords.map((w, i) => (
                <span key={`${i}-${w}`} className={listening && i === headingWords.length - 1 ? "is-last" : ""}>{w}{" "}</span>
              ))}
            </h2>
            {lang !== "en" && <p className="gc-lang-note">The questions are in English for now. You can answer in your language.</p>}
            {resume && !busy && (
              <button type="button" className="gc-resume" onClick={() => { receive(resume, false); setResume(null); }}>
                Carry on: {resume.title ?? "your last consultation"} <ChevronRight aria-hidden />
              </button>
            )}
          </section>
        )}

        {view && (
          <>
            <section className="gc-center">
              {showSummary ? null : (
                <div className="gc-thread" ref={thread} onScroll={(e) => {
                  const el = e.currentTarget; follow.current = el.scrollHeight - el.scrollTop - el.clientHeight < 60;
                }}>
                  {/* phones and upright tablets: the notes scroll with the conversation (not pinned) */}
                  <div className="gc-phone-notes"><NotesStrip view={view} fresh={fresh} /></div>
                  <Thread view={view} seenAt={newFrom} busy={busy} optimistic={optimistic} onAnswer={answer} />
                  {view.status === "emergency" && view.emergency && <EmergencyCard view={view} />}
                </div>
              )}
            </section>
            {!showSummary && <aside className="gc-notescol"><NotesPanel view={view} fresh={fresh} /></aside>}
            {showSummary && view.summary && (
              <section className="gc-sumwrap">
                <SummaryCard view={view} s={view.summary} onShare={share} onSave={save} onRemind={remind}
                  saved={view.saved} saving={saving} onRestart={restart} />
              </section>
            )}
          </>
        )}

        <div className="gc-composer-wrap">
          {err && <p className="gc-err" role="alert">{err}</p>}
          <form className={`gc-composer ${listening ? "is-listening" : ""}`} onSubmit={(e) => { e.preventDefault(); send(); }}>
            {listening ? (
              <>
                <span className="gc-listening"><i />{view && voice.interim ? voice.interim : "Listening"}</span>
                <Levels levels={voice.levels} />
                <button type="button" className="gc-mic is-stop" onClick={() => void voice.toggle()} aria-label="Stop listening"><Square aria-hidden /></button>
              </>
            ) : (
              <>
                <input value={input} onChange={(e) => setInput(e.target.value)} placeholder={placeholder} aria-label={placeholder}
                  disabled={busy && !view} enterKeyHint="send" />
                {input.trim() ? (
                  <button type="submit" className="gc-mic" aria-label="Send" disabled={busy}><Send aria-hidden /></button>
                ) : (
                  <button type="button" className="gc-mic" aria-label="Speak" disabled={busy || voice.state === "transcribing"}
                    onClick={() => { stopSpeaking(); if (!view) channel.current = "voice"; void voice.toggle(); }}><Mic aria-hidden /></button>
                )}
              </>
            )}
          </form>
          <p className="gc-disclaimer">Guidance, not a diagnosis. In an emergency call 108 or 112.</p>
        </div>
      </main>

      {toast && <div className="gc-toast" role="status">{toast}</div>}
      <Sheet open={langOpen} onClose={() => setLangOpen(false)} title="Choose language">
        <LanguageGrid onPick={() => setLangOpen(false)} />
      </Sheet>
    </div>
  );
}

/** The conversation: your words, the assistant's lines (new ones appear word by word) and their answer cards. */
function Thread({ view, seenAt, busy, optimistic, onAnswer }: {
  view: GView; seenAt: number; busy: boolean; optimistic: { text: string } | null; onAnswer: (a: GAnswer, label: string) => void;
}) {
  const items = useMemo(() => view.turns.map((t, i) => ({ t, i })), [view.turns]);
  const lastAssistant = view.turns.map((t) => t.role).lastIndexOf("assistant");
  return (
    <ol className="gc-turns">
      {items.map(({ t, i }) => {
        const isNew = i >= seenAt;
        if (t.role === "user") {
          return <li key={i} className="gc-user"><span>{t.text}</span></li>;
        }
        const pendingHere = i === lastAssistant && view.status === "asking" && !t.answered;
        const delay = isNew ? revealMs(t) : 0;
        return (
          <li key={i} className="gc-ai">
            <div className="gc-ai-line"><OrbMark /><Reveal lead={t.lead} ask={t.ask} animate={isNew} /></div>
            {t.question && (t.answered && !t.answered.skipped || pendingHere) && (
              <QuestionCard q={t.question} answered={t.answered} busy={busy || !pendingHere} onAnswer={onAnswer} delay={delay} />
            )}
          </li>
        );
      })}
      {optimistic && view.turns[view.turns.length - 1]?.text !== optimistic.text && (
        <li className="gc-user gc-rise"><span>{optimistic.text}</span></li>
      )}
      {busy && <li className="gc-ai"><div className="gc-ai-line"><OrbMark /><span className="gc-dots" aria-label="Thinking"><i /><i /><i /></span></div></li>}
    </ol>
  );
}

export default function ConsultationPage() {
  return <Suspense><ConsultationInner /></Suspense>;
}
