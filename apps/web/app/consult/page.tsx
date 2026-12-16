"use client";
// Port of Consultation.kt: a focused conversation canvas —
//  - a sticky header (orb, live status, SOS) with a stage hairline and a Care board rail;
//  - a bottom-anchored stream: your words, then each answer as short ink text with Tell me more, and the insight cards
//    it brings, born one by one from the answer's thread; older answers fold their cards into chips;
//  - a dock above the composer holding the next question and its one-tap answers;
//  - a composer that morphs mic → send → stop, with photo and answer settings one tap away.
import "./consult.css";
import { useRouter } from "next/navigation";
import { Fragment, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { ArrowLeft, ArrowDown, Check, ChevronDown, Copy, ImagePlus, Keyboard, LayoutDashboard, Mic, MoreVertical, Plus, Send, SlidersHorizontal, Square, History, X } from "lucide-react";
import { useI18n } from "@/lib/i18n";
import { useSOS } from "@/components/Emergency";
import { useVoiceCapture } from "@/components/Voice";
import { useConsultation } from "@/lib/consult/useConsultation";
import { STAGE_LABELS } from "@/lib/engine/clinical/data/classificationData";
import { CardDiff } from "@/lib/engine/conversation/liveTriage";
import type { ChatTurn, QuestionCard, TurnCards } from "@/lib/engine/conversation/models";
import { boardOf, cardKinds, InsightCard, Kinds, kindColor, kindLabel, SummaryCardView, updatedKinds, type CardActions } from "@/components/consult/Cards";

const SUGGESTIONS = ["I have a fever", "I have a headache", "My stomach hurts", "Cough and cold", "Pain in my knee or back",
  "What should I eat to stay healthy?", "How can I keep my blood pressure normal?", "I can't sleep well"];

/** The question is shown in the dock, so the answer doesn't repeat it. */
function visibleText(text: string | null | undefined, cards: TurnCards | null | undefined): string {
  const t = (text ?? "").trimEnd();
  const q = cards?.question?.text;
  const shown = q && t.endsWith(q) ? t.slice(0, -q.length).trimEnd() : t;
  return cards?.emergency?.messages.join(" ").trim() === shown.trim() ? "" : shown;
}

/** **bold** in the iris colour, word by word when it is new. */
function Ink({ text, reveal, className = "" }: { text: string; reveal?: boolean; className?: string }) {
  const parts = text.split(/(\*\*[^*]+\*\*)/g);
  let w = 0;
  return (
    <p className={`ink ${className}`}>
      {parts.map((p, i) => {
        const bold = p.startsWith("**") && p.endsWith("**");
        const body = bold ? p.slice(2, -2) : p;
        const words = body.split(/(\s+)/);
        const out = words.map((x, j) => (/^\s+$/.test(x) || !reveal ? <Fragment key={j}>{x}</Fragment>
          : <span key={j} className="word" style={{ animationDelay: `${Math.min(w++ * 28, 1400)}ms` }}>{x}</span>));
        return bold ? <b key={i}>{out}</b> : <Fragment key={i}>{out}</Fragment>;
      })}
    </p>
  );
}

type Status = "ready" | "thinking" | "answering" | "listening";
const STATUS_TEXT: Record<Status, string> = { ready: "Ready", thinking: "Thinking", answering: "Answering", listening: "Listening" };

function Orb({ state, size = 40 }: { state: Status | "idle"; size?: number }) {
  return <span className={`orb orb-${state}`} style={{ width: size, height: size }} aria-hidden />;
}

export default function ConsultPage() {
  const router = useRouter();
  const { lang } = useI18n();
  const { openSOS } = useSOS();
  const c = useConsultation(lang || "en");
  const { ui } = c;
  const [input, setInput] = useState("");
  const [board, setBoard] = useState(false);
  const [tune, setTune] = useState(false);
  const [confirmEnd, setConfirmEnd] = useState(false);
  const [menu, setMenu] = useState(false);
  const [open, setOpen] = useState<Record<string, boolean>>({});
  const field = useRef<HTMLTextAreaElement>(null);
  const send = useCallback((t: string) => { void c.send(t); }, [c]);
  const voice = useVoiceCapture((t) => send(t), { confirm: false });
  const voiceOn = voice.state !== "idle";
  const actions: CardActions = useMemo(() => ({ ask: send, emergency: () => openSOS?.() }), [send, openSOS]);

  // Answers that arrive while you watch are revealed; the ones loaded with the screen show at once
  const [seen, setSeen] = useState<Set<string> | null>(null);
  useEffect(() => { if (c.loaded && seen == null) setSeen(new Set(ui.turns.map((t) => t.id))); }, [c.loaded, seen, ui.turns]);

  const boardCards = useMemo(() => boardOf(ui.turns, ui.draftCards), [ui.turns, ui.draftCards]);
  const boardBefore = useMemo(() => boardOf(ui.turns), [ui.turns]);
  const status: Status = voice.state === "listening" ? "listening"
    : ui.busy && ui.draft != null ? "answering" : ui.busy || voice.state === "transcribing" ? "thinking" : "ready";
  const last = ui.turns[ui.turns.length - 1];
  const question: QuestionCard | null = last?.role === "assistant" && !ui.summary && !ui.busy && !voiceOn ? last.cards?.question ?? null : null;
  const emptyShown = ui.turns.length === 0 && c.loaded && !ui.busy;
  const endable = ui.turns.length > 0 && !ui.summary;
  const leave = () => { if (endable) c.end(); else router.back(); };

  // ---- follow the conversation (ChatFollow): pinned to the newest content unless the person scrolls away
  const list = useRef<HTMLDivElement>(null);
  const [following, setFollowing] = useState(true);
  const near = () => { const el = list.current; return !el || el.scrollHeight - el.scrollTop - el.clientHeight <= 48; };
  useLayoutEffect(() => { const el = list.current; if (el && following) el.scrollTop = el.scrollHeight; });
  const onScroll = () => setFollowing(near());
  const jump = () => { setFollowing(true); list.current?.scrollTo({ top: list.current.scrollHeight, behavior: "smooth" }); };

  const toggle = (key: string, def: boolean) => setOpen((o) => ({ ...o, [key]: !(o[key] ?? def) }));
  const doSend = () => { if (input.trim()) { send(input); setInput(""); setFollowing(true); } };

  // What was already on screen before each answer: the latest of every card so far
  const prevCards: (TurnCards | null)[] = [];
  { let prev: TurnCards | null = null; ui.turns.forEach((t, i) => { prevCards[i] = prev; if (t.role === "assistant" && t.cards) prev = CardDiff.board(prev, t.cards); }); }
  const lastAssistant = ui.turns.map((t) => t.role).lastIndexOf("assistant");

  return (
    <div className="consult">
      <header className="ch-head">
        <button type="button" className="ch-icon" onClick={leave} aria-label="Back"><ArrowLeft size={22} /></button>
        {!emptyShown && <Orb state={status === "ready" ? "idle" : status} />}
        <div className="ch-titles">
          <div className="ch-title">Sushrut AI</div>
          <div className="ch-status" aria-live="polite"><span className={status === "ready" ? "ok" : ""} />{STATUS_TEXT[status]}</div>
        </div>
        <button type="button" className="ch-sos" onClick={() => openSOS?.()}>SOS</button>
        <div className="ch-menu-wrap">
          <button type="button" className="ch-icon" onClick={() => setMenu(!menu)} aria-label="More"><MoreVertical size={22} /></button>
          {menu && (
            <div className="ch-menu" onMouseLeave={() => setMenu(false)}>
              <button type="button" onClick={() => { setMenu(false); router.push("/history"); }}><History size={18} /> History</button>
              {ui.turns.length > 0 && <button type="button" onClick={() => { setMenu(false); c.reset(); setOpen({}); }}><Plus size={18} /> New chat</button>}
              {endable && <button type="button" onClick={() => { setMenu(false); setConfirmEnd(true); }}><Check size={18} className="ok" /> End</button>}
            </div>
          )}
        </div>
      </header>
      <StageLine cards={boardCards} lang={lang} />
      {boardCards && <CareRail cards={boardCards} onOpen={() => setBoard(true)} />}

      <div className="ch-stream-wrap">
        <div className="ch-stream" ref={list} onScroll={onScroll}>
          {emptyShown && (
            <div className="ch-empty">
              <button type="button" className="ch-empty-orb" onClick={voice.toggle} aria-label="Talk to Sushrut AI"><Orb state={voiceOn ? "listening" : "idle"} size={168} /></button>
              <h2 className="rise" style={{ animationDelay: "60ms" }}>{voiceOn ? "I'm listening — tell me what's bothering you, or tap below." : "Tell me what is bothering you — for example \"I have had a headache for 3 days\"."}</h2>
              <div className="ic-section rise" style={{ animationDelay: "120ms" }}>Try saying or tapping</div>
              <div className="ch-sugg">
                {SUGGESTIONS.map((s, i) => <button type="button" key={s} className="chip rise" style={{ animationDelay: `${180 + i * 60}ms` }} onClick={() => send(s)}>{s}</button>)}
              </div>
            </div>
          )}
          {ui.turns.map((t, i) => t.role === "user"
            ? <UserBubble key={t.id} text={t.text} />
            : i === lastAssistant && !ui.busy
              ? <AnswerBlock key={t.id} id={t.id} text={t.text} cards={t.cards ?? null} before={prevCards[i]} writing={false}
                  reveal={!!seen && !seen.has(t.id)} open={open} toggle={toggle} actions={actions} />
              : <PastAnswer key={t.id} t={t} before={prevCards[i]} open={open} setOpen={setOpen} actions={actions} />)}
          {ui.busy && <AnswerBlock key={ui.draftId ?? "pending"} id={ui.draftId ?? "pending"} text={ui.draft} cards={ui.draftCards} before={boardBefore}
            writing reveal={false} open={open} toggle={toggle} actions={actions} />}
          {!ui.summary && ui.conclusion && <SummaryCardView s={ui.conclusion} onDone={() => setConfirmEnd(true)} />}
          {ui.summary && <SummaryCardView s={ui.summary} onDone={() => router.back()} />}
        </div>
        {!following && ui.turns.length > 0 && <button type="button" className="ch-latest" onClick={jump}><ArrowDown size={18} /> Latest</button>}
      </div>

      {voice.error && <p className="ch-voice-msg">{voice.error}</p>}
      {!ui.summary && (
        <div className="ch-bottom">
          {question && <QuestionDock q={question} onReply={send} onType={() => field.current?.focus()} />}
          {voiceOn ? (
            <div className="ch-voice glass">
              <Orb state="listening" size={56} />
              <div className="ch-voice-text">
                <div className="lbl" aria-live="polite">{voice.state === "transcribing" ? "Checking…" : "Listening"}</div>
                {voice.interim && <div className="interim">{voice.interim}</div>}
                <div className="wave">{(voice.levels.length ? voice.levels : Array(28).fill(0.1)).slice(-28).map((l: number, i: number) => <span key={i} style={{ height: `${Math.max(8, l * 100)}%` }} />)}</div>
              </div>
              <button type="button" className="dock-btn danger" onClick={voice.toggle} aria-label="End"><X size={22} /></button>
            </div>
          ) : (
            <Composer value={input} onChange={setInput} busy={ui.busy} field={field} onSend={doSend} onMic={voice.toggle} onStop={c.stop}
              onPhoto={() => router.push("/records")} onTune={() => setTune(true)} />
          )}
        </div>
      )}

      {board && boardCards && (
        <Sheet onClose={() => setBoard(false)}>
          <CareBoard cards={boardCards} actions={actions} onEnd={endable ? () => { setBoard(false); setConfirmEnd(true); } : undefined} />
        </Sheet>
      )}
      {tune && (
        <Sheet onClose={() => setTune(false)}>
          <h2 className="sheet-h">Answer settings</h2>
          <div className="ic-section">Who is it for</div>
          <div className="row-chips">
            <button type="button" className={`chip${!ui.elderly ? " on" : ""}`} onClick={() => c.setElderly(false)}>General</button>
            <button type="button" className={`chip${ui.elderly ? " on" : ""}`} onClick={() => c.setElderly(true)}>Elderly</button>
          </div>
          <div className="ic-section">How answers are written</div>
          <div className="row-chips">
            <button type="button" className={`chip${ui.style !== "detailed" ? " on" : ""}`} onClick={() => c.setStyle("direct")}>Direct</button>
            <button type="button" className={`chip${ui.style === "detailed" ? " on" : ""}`} onClick={() => c.setStyle("detailed")}>Detailed</button>
          </div>
        </Sheet>
      )}
      {confirmEnd && (
        <div className="dlg-scrim" onClick={() => setConfirmEnd(false)}>
          <div className="dlg" role="alertdialog" aria-labelledby="end-t" onClick={(e) => e.stopPropagation()}>
            <h2 id="end-t">End this consultation?</h2>
            <p>You will see a summary. It is saved in History on this device.</p>
            <div className="dlg-row">
              <button type="button" className="chip" onClick={() => setConfirmEnd(false)}>Cancel</button>
              <button type="button" className="chip on" onClick={() => { setConfirmEnd(false); c.end(); }}>End</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/** The consultation's stages as a segmented hairline: done ones lit, the current one half-lit. */
function StageLine({ cards, lang }: { cards: TurnCards | null; lang: string }) {
  const visited = cards?.stagesVisited ?? [];
  if (!visited.length) return null;
  const labelLang = ["en", "bn", "hi"].includes(lang) ? lang : "en";
  const active = cards?.activeStage ?? null;
  const label = `Stage: ${(active && STAGE_LABELS.get(active)?.get(labelLang)) ?? active ?? ""}`;
  const idx = active ? visited.indexOf(active) : -1;
  const a = idx < 0 ? visited.length - 1 : idx;
  return (
    <div className="ch-stage" role="img" aria-label={label} title={label}>
      {Array.from({ length: visited.length + 1 }, (_, i) => <span key={i}><i style={{ width: i < a ? "100%" : i === a ? "55%" : "0%" }} /></span>)}
    </div>
  );
}

/** What has been worked out so far, as pills; tap any for the Care board. */
function CareRail({ cards, onOpen }: { cards: TurnCards; onOpen: () => void }) {
  const pills: [string, string, string | null][] = [];
  cards.symptoms.slice(0, 3).forEach((s) => pills.push(["var(--brand)", s.label, s.detail ?? null]));
  if (cards.conditions[0]) pills.push(["var(--iris)", cards.conditions[0].name, null]);
  if (cards.doctor) pills.push(["var(--info)", cards.doctor.doctorTitle || cards.doctor.title, null]);
  if (cards.tests.length) pills.push(["var(--warn)", `${cards.tests.length} tests`, null]);
  const uniq = pills.filter((p, i) => pills.findIndex((q) => q[1] === p[1]) === i);
  return (
    <div className="ch-rail">
      <button type="button" className="rail-board" onClick={onOpen}><LayoutDashboard size={16} /> Care board</button>
      {uniq.map(([ac, label, detail]) => (
        <button type="button" key={label} className="rail-pill glass" onClick={onOpen}>
          <span className="dot" style={{ background: ac }} />{label}{detail && <span className="muted">{detail}</span>}
        </button>
      ))}
    </div>
  );
}

function UserBubble({ text }: { text: string }) {
  return <div className="ub-row rise"><div className="ub">{text}</div></div>;
}

/** Who is answering: a small orb mark (alive only while it writes) and the name. */
function AnswerMark({ writing }: { writing: boolean }) {
  return <div className="am">{writing ? <Orb state="thinking" size={28} /> : <span className="am-dot" />}<span>Sushrut AI</span></div>;
}

function AnswerBlock({ id, text, cards, before, writing, reveal, open, toggle, actions }: {
  id: string; text: string | null; cards: TurnCards | null; before: TurnCards | null; writing: boolean; reveal: boolean;
  open: Record<string, boolean>; toggle: (k: string, d: boolean) => void; actions: CardActions;
}) {
  const shown = visibleText(text, cards);
  const kinds = cardKinds(cards, before);
  const updated = updatedKinds(kinds, cards, before);
  const lead = kinds.includes(Kinds.EMERGENCY) ? Kinds.EMERGENCY : kinds.includes(Kinds.DOCTOR) ? Kinds.DOCTOR : kinds[0];
  return (
    <div className="ab">
      <AnswerMark writing={writing} />
      {shown.trim() ? <Ink text={shown} reveal={reveal} /> : writing ? <div className="shimmer" aria-label="Checking…"><span /><span /></div> : null}
      {cards?.aiNote && <p className="ab-note">{cards.aiNote}</p>}
      {!writing && shown.trim() && <AnswerTools id={id} text={shown} more={cards?.more ?? null} />}
      {kinds.length > 0 && cards && (
        <div className="thread">
          {kinds.map((k, i) => {
            const key = `${id}:${k}`;
            return (
              <div key={k} className="thread-item">
                {updated.has(k) && <div className="upd"><span />Updated</div>}
                <InsightCard kind={k} cards={cards} index={i} expanded={open[key] ?? k === lead} onToggle={() => toggle(key, k === lead)}
                  actions={actions} glow={writing && k === kinds[kinds.length - 1]} />
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

/** Tell me more (the fuller explanation, opened in place) and Copy. */
function AnswerTools({ text, more }: { id: string; text: string; more: string | null }) {
  const [expanded, setExpanded] = useState(false);
  const [copied, setCopied] = useState(false);
  return (
    <div className="tools">
      {expanded && more && <div className="more"><Ink text={more} reveal /><p className="ic-muted">Health information to discuss with a doctor.</p></div>}
      <div className="tools-row">
        {more && <button type="button" className="pill accent" onClick={() => setExpanded(!expanded)}>{expanded ? "Show less" : "Tell me more"}<ChevronDown size={18} className={expanded ? "flip" : ""} /></button>}
        <button type="button" className="pill" onClick={async () => { try { await navigator.clipboard.writeText(text.replaceAll("**", "")); setCopied(true); setTimeout(() => setCopied(false), 1500); } catch { /* ignore */ } }}>
          <Copy size={15} /> {copied ? "Copied" : "Copy"}
        </button>
      </div>
    </div>
  );
}

/** An earlier answer: muted text and its cards as chips; a chip opens that card right there. */
function PastAnswer({ t, before, open, setOpen, actions }: {
  t: ChatTurn; before: TurnCards | null; open: Record<string, boolean>; setOpen: (f: (o: Record<string, boolean>) => Record<string, boolean>) => void; actions: CardActions;
}) {
  const shown = visibleText(t.text, t.cards);
  const cards = t.cards ?? null;
  const kinds = cardKinds(cards, before);
  return (
    <div className="pa">
      {shown.trim() && <Ink text={shown} className="muted" />}
      {cards?.question && <p className="pa-q">{cards.question.text}</p>}
      {cards && kinds.length > 0 && (
        <>
          <div className="pa-chips">
            {kinds.map((k) => {
              const key = `${t.id}:${k}`; const on = open[key] === true;
              return (
                <button type="button" key={k} className={`pa-chip${on ? " on" : ""}`} onClick={() => setOpen((o) => ({ ...o, [key]: !on }))}>
                  <span className="dot" style={{ background: kindColor(k) }} />{kindLabel(k, cards)}
                </button>
              );
            })}
          </div>
          {kinds.filter((k) => open[`${t.id}:${k}`]).map((k) => (
            <InsightCard key={k} kind={k} cards={cards} expanded onToggle={() => setOpen((o) => ({ ...o, [`${t.id}:${k}`]: false }))} actions={actions} />
          ))}
        </>
      )}
    </div>
  );
}

/** The next question sits above the composer with its one-tap answers (and a keyboard to type one). */
function QuestionDock({ q, onReply, onType }: { q: QuestionCard; onReply: (s: string) => void; onType: () => void }) {
  return (
    <div className="qd glass">
      <div className="qd-k">Next question</div>
      <div className="qd-q" key={q.text}>{q.text}</div>
      {q.reason && <div className="ic-muted clamp2">Why I am asking: {q.reason}</div>}
      <div className="qd-replies">
        {q.quickReplies.map((r) => <button type="button" key={r} className="chip" onClick={() => onReply(r)}>{r}</button>)}
        <button type="button" className="qd-type" onClick={onType} aria-label="Type an answer"><Keyboard size={20} /></button>
      </div>
    </div>
  );
}

/** The composer: add a photo, the field, answer settings, and a control that morphs mic → send → stop. */
function Composer({ value, onChange, busy, field, onSend, onMic, onStop, onPhoto, onTune }: {
  value: string; onChange: (s: string) => void; busy: boolean; field: React.RefObject<HTMLTextAreaElement | null>;
  onSend: () => void; onMic: () => void; onStop: () => void; onPhoto: () => void; onTune: () => void;
}) {
  const mode = busy ? 2 : value.trim() ? 1 : 0;
  const [attach, setAttach] = useState(false);
  return (
    <div className="cmp glass">
      <div className="cmp-attach">
        <button type="button" className="cmp-btn sunken" onClick={() => setAttach(!attach)} aria-label="Add a photo"><Plus size={22} /></button>
        {attach && <div className="ch-menu up" onMouseLeave={() => setAttach(false)}><button type="button" onClick={() => { setAttach(false); onPhoto(); }}><ImagePlus size={18} /> Photo of a prescription or report</button></div>}
      </div>
      <textarea ref={field} rows={1} value={value} placeholder="Type how you feel…" onChange={(e) => onChange(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); if (value.trim() && !busy) onSend(); } }} />
      {mode === 0 && <button type="button" className="cmp-btn pop" onClick={onTune} aria-label="Answer settings"><SlidersHorizontal size={22} /></button>}
      <button type="button" className={`cmp-act m${mode}`} onClick={mode === 2 ? onStop : mode === 1 ? onSend : onMic}
        aria-label={mode === 2 ? "Stop answer" : mode === 1 ? "Send" : "Speak"}>
        <span key={mode} className="pop">{mode === 2 ? <Square size={20} /> : mode === 1 ? <Send size={22} /> : <Mic size={22} />}</span>
      </button>
    </div>
  );
}

/** The Care board: the latest of every card in one place, with their actions. */
function CareBoard({ cards, actions, onEnd }: { cards: TurnCards; actions: CardActions; onEnd?: () => void }) {
  const kinds = cardKinds(cards, null).filter((k) => k !== Kinds.SOURCES);
  const [open, setOpen] = useState<Record<string, boolean>>({});
  return (
    <>
      <h2 className="sheet-h">Care board</h2>
      <p className="ic-muted">Everything this consultation has worked out, kept up to date.</p>
      {kinds.map((k, i) => <InsightCard key={k} kind={k} cards={cards} index={i} expanded={open[k] ?? i < 2}
        onToggle={() => setOpen((o) => ({ ...o, [k]: !(o[k] ?? i < 2) }))} actions={actions} />)}
      {onEnd && <button type="button" className="sum-done secondary" onClick={onEnd}><Check size={18} /> End</button>}
    </>
  );
}

function Sheet({ onClose, children }: { onClose: () => void; children: ReactNode }) {
  useEffect(() => { const f = (e: KeyboardEvent) => e.key === "Escape" && onClose(); window.addEventListener("keydown", f); return () => window.removeEventListener("keydown", f); }, [onClose]);
  return (
    <div className="dlg-scrim sheet-scrim" onClick={onClose}>
      <div className="sheet" role="dialog" onClick={(e) => e.stopPropagation()}><div className="sheet-grip" />{children}</div>
    </div>
  );
}
