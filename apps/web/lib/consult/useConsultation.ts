"use client";
// Port of ConsultationViewModel (Android): the device engine decides safety, doctor, tests and the next question first
// (prepare); the server relay writes the words (streamed as a draft); the device composes the final reply and cards.
// Emergencies never wait for the AI. If the AI can't be used, the device answers and says why under the reply.
import { useCallback, useEffect, useRef, useState } from "react";
import { ConsultationEngine } from "@/lib/engine/conversation/consultationEngine";
import { Persona } from "@/lib/engine/conversation/persona";
import { Prompts, type AiFailure, type ModelAnswer } from "@/lib/engine/conversation/ai";
import { answer as serverAnswer, currentSession, useSession as bindSession } from "@/lib/engine/conversation/serverAi";
import { engineState, profileFacts, turnCards, type ChatTurn, type ConsultationSummary, type EngineState, type TurnCards } from "@/lib/engine/conversation/models";

export interface ConsultationUi {
  turns: ChatTurn[];
  busy: boolean;
  summary: ConsultationSummary | null;
  conclusion: ConsultationSummary | null;
  draft: string | null;
  draftId: string | null;
  draftCards: TurnCards | null;
  style: string;
  elderly: boolean;
}

interface Saved { turns: ChatTurn[]; state: EngineState; summary: ConsultationSummary | null; style: string; elderly: boolean; session: string | null; lang: string }

const KEY = "sushrut.consult.v1";
const AI_WAIT_MS = 90_000;
const uid = () => (globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`);

function load(): Saved | null {
  try { const s = localStorage.getItem(KEY); return s ? (JSON.parse(s) as Saved) : null; } catch { return null; }
}
function save(s: Saved) { try { localStorage.setItem(KEY, JSON.stringify(s)); } catch { /* full or private mode */ } }

/** History: finished consultations, newest first (the device keeps them, as on the phone). */
const HISTORY = "sushrut.consult.history.v1";
function archive(s: Saved) {
  if (!s.turns.length) return;
  try {
    const all = JSON.parse(localStorage.getItem(HISTORY) ?? "[]") as Saved[];
    localStorage.setItem(HISTORY, JSON.stringify([{ ...s, at: Date.now() }, ...all].slice(0, 30)));
  } catch { /* ignore */ }
}

function failureNote(reason: AiFailure, detail: string): string {
  switch (reason) {
    case "NO_CONSENT": return "Answered by the on-device engine — cloud AI is turned off in Settings.";
    case "NOT_CONFIGURED": return `Answered by the on-device engine — the AI engine isn't set up (${detail}).`;
    case "OFFLINE": return `Answered by the on-device engine — couldn't reach the AI engine (${detail}).`;
    case "UNTRUSTED_CERTIFICATE": return "Answered by the on-device engine — confirm the server's certificate in Settings first.";
    default: return `Answered by the on-device engine — the AI engine had a problem (${detail}).`;
  }
}

/** True on the turn the consultation reached its conclusion (the doctor, tests and care were given). */
const concludedNow = (before: EngineState, after: EngineState) =>
  before.phase !== "CONCLUDED" && before.phase !== "POST_CONCLUSION" && after.phase === "CONCLUDED";

export function useConsultation(lang: string) {
  const [ui, setUi] = useState<ConsultationUi>({ turns: [], busy: false, summary: null, conclusion: null, draft: null, draftId: null,
    draftCards: null, style: "direct", elderly: false });
  const [loaded, setLoaded] = useState(false);
  const state = useRef<EngineState>(engineState());
  const uiRef = useRef(ui); uiRef.current = ui;
  const abort = useRef<AbortController | null>(null);

  useEffect(() => {
    const s = load();
    if (s) {
      state.current = s.state;
      bindSession(s.session, s.lang);
      setUi((u) => ({ ...u, turns: s.turns, summary: s.summary, style: s.style ?? "direct", elderly: !!s.elderly }));
    }
    setLoaded(true);
  }, []);

  const persist = useCallback((u: ConsultationUi) => {
    save({ turns: u.turns, state: state.current, summary: u.summary, style: u.style, elderly: u.elderly, session: currentSession(), lang });
  }, [lang]);

  /** One turn; returns the assistant's turn, or null when it wasn't sent (empty, busy, still loading). */
  const send = useCallback(async (raw: string): Promise<ChatTurn | null> => {
    const text = raw.trim();
    const cur = uiRef.current;
    if (!text || cur.busy || !loaded) return null;
    const userTurn: ChatTurn = { id: uid(), role: "user", text, at: Date.now() };
    const replyId = uid();
    setUi((u) => ({ ...u, turns: [...u.turns, userTurn], busy: true, summary: null, conclusion: null, draftId: replyId, draftCards: null, draft: null }));
    const ctrl = new AbortController(); abort.current = ctrl;
    const fail = () => {
      const a: ChatTurn = { id: uid(), role: "assistant", at: Date.now(), cards: turnCards(),
        text: "Sorry, I couldn't process that message. Please say it again in a different way. If this is urgent, call 108." };
      setUi((u) => { const n = { ...u, turns: [...u.turns, a], busy: false, draft: null, draftCards: null, draftId: null }; persist(n); return n; });
      return a;
    };
    let prepared;
    try {
      prepared = ConsultationEngine.prepare({ text, lang, history: cur.turns, state: state.current, profile: profileFacts() });
    } catch (e) { console.error("consultation engine failed on a message", e); return fail(); }
    // The device's cards show at once (emergency, what you told us, doctor, tests, plan); the reply follows
    const previousCards = [...cur.turns].reverse().find((t) => t.role === "assistant" && t.cards)?.cards ?? null;
    try { const early = ConsultationEngine.early(prepared, previousCards); setUi((u) => ({ ...u, draftCards: early })); } catch { /* cards come with the answer */ }
    let model: ModelAnswer | null = null;
    let note: string | null = null;
    if (prepared.wantsAi) {
      let raw = "";
      const timer = setTimeout(() => ctrl.abort(), AI_WAIT_MS);
      const r = await serverAnswer(prepared.aiRequest(cur.style), (piece) => {
        // The server sends pieces; Gemini the text so far — both become the text so far
        raw = piece.startsWith(raw) ? piece : raw + piece;
        const shown = Prompts.guard(raw)[0];
        setUi((u) => (u.busy ? { ...u, draft: shown } : u));
      }, ctrl.signal);
      clearTimeout(timer);
      if (ctrl.signal.aborted && abort.current !== ctrl) return null; // stopped by the person
      if (r.ok) model = r.answer;
      else note = failureNote(r.reason, ctrl.signal.aborted ? `no answer in ${AI_WAIT_MS / 1000} s` : r.detail);
    }
    if (abort.current !== ctrl) return null;
    let out;
    try { out = ConsultationEngine.compose(prepared, model, note, true); }
    catch (e) { console.error("consultation engine failed on a message", e); return fail(); }
    const u2: ChatTurn = { ...userTurn, classification: out.patientClassification };
    const a: ChatTurn = { id: replyId, role: "assistant", text: Persona.plain(out.reply), at: Date.now(), cards: out.cards, classification: out.assistantClassification };
    const concluded = concludedNow(state.current, out.state);
    state.current = out.state;
    abort.current = null;
    setUi((u) => {
      const turns = [...u.turns.slice(0, -1), u2, a];
      const summary = ConsultationEngine.summarize(turns, lang);
      const n = { ...u, turns, busy: false, draft: null, draftCards: null, draftId: null,
        summary: prepared.closerTurn ? summary : u.summary, conclusion: concluded ? summary : null };
      persist(n);
      if (prepared.closerTurn) archive({ turns, state: state.current, summary, style: u.style, elderly: u.elderly, session: currentSession(), lang });
      return n;
    });
    return a;
  }, [lang, loaded, persist]);

  /** Stop the answer being written (the question stays; nothing is saved for the unfinished answer). */
  const stop = useCallback(() => {
    const c = abort.current; abort.current = null; c?.abort();
    setUi((u) => ({ ...u, busy: false, draft: null, draftCards: null, draftId: null }));
  }, []);

  /** End: show the summary; the consultation is kept in History. */
  const end = useCallback(() => {
    setUi((u) => {
      if (!u.turns.length) return u;
      const s = ConsultationEngine.summarize(u.turns, lang);
      const n = { ...u, summary: s, conclusion: null };
      persist(n);
      archive({ turns: u.turns, state: state.current, summary: s, style: u.style, elderly: u.elderly, session: currentSession(), lang });
      return n;
    });
  }, [lang, persist]);

  /** New chat: a fresh consultation (and a fresh server chat). */
  const reset = useCallback(() => {
    abort.current?.abort(); abort.current = null;
    state.current = engineState();
    bindSession(null, lang);
    try { localStorage.removeItem(KEY); } catch { /* ignore */ }
    setUi((u) => ({ ...u, turns: [], busy: false, summary: null, conclusion: null, draft: null, draftId: null, draftCards: null }));
  }, [lang]);

  const setStyle = useCallback((style: string) => setUi((u) => { const n = { ...u, style }; persist(n); return n; }), [persist]);
  const setElderly = useCallback((elderly: boolean) => setUi((u) => { const n = { ...u, elderly }; persist(n); return n; }), [persist]);

  return { ui, loaded, send, stop, end, reset, setStyle, setElderly };
}
