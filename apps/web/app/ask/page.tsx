"use client";

import {
  ArrowDown, Captions, Check, Copy, Headphones, History, PanelRight, Paperclip, Pencil, Plus, RotateCcw,
  Ellipsis, SendHorizonal, Square, Stethoscope, UserX, Volume2, VolumeX, X,
} from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { LanguageButton } from "@/components/LanguagePicker";
import { AnswerCard, plainText, RedFlagBanner, summaryOf, withoutWarning } from "@/components/AnswerCard";
import { ChatHistory } from "@/components/ChatHistory";
import { ClassificationChips, type TurnClassification } from "@/components/answer/Classification";
import { ModelSwitch, useChatModel } from "@/components/ModelSwitch";
import { ProfileStrip } from "@/components/ProfileStrip";
import { Inspector } from "@/components/desktop/Inspector";
import { useUiMode } from "@/lib/ui-mode";
import { Suggestions } from "@/components/Suggestions";
import { Sheet } from "@/components/ui/Sheet";
import { useSOS } from "@/components/Emergency";
import { GeminiLiveButtons, GeminiLiveStatus } from "@/components/GeminiLive";
import { useLiveTalk } from "@/components/LiveTalkProvider";
import { PageTitle } from "@/components/ui/Card";
import { ReadPageButton } from "@/components/ReadPage";
import { Banner } from "@/components/ui/Trust";
import { ActionCard, HeardConfirm, VoiceWell, VoiceError, VoiceOrb, Waveform, useVoiceCapture, useVoiceCommands } from "@/components/Voice";
import { ApiError, api, postSSE } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { usePrefs } from "@/lib/prefs";
import { clearHeardMeta, heard, isSpeaking, langOfText, normalizeChatText, playAudioCue, setVoicePrefs, speak, SPEECH_STATE_EVENT, spokenRoute, stopSpeaking, voicePrefs, type SpeechStatus } from "@/lib/voice";
import { FrontendConversationOrchestrator } from "@/lib/orchestrator";
import { useVoiceLoop, VOICE_INTENT_EVENT } from "@/components/VoiceLoop";
import { discardDoc, ImageCheckBanner, uploadDoc, type ImageIssue } from "@/components/ImageCheck";
import { WordStream } from "@/components/ask/WordStream";
import { ToolBorn, NextDock, cardFromAnswer } from "@/components/ask/ToolBorn";
import { RecordCard, RecordChips, RecordsPanel, recordOf, type RecCard, type RecFocus } from "@/components/ask/RecordCards";
import { RecordPicker } from "@/components/ask/RecordPicker";
import { RecordStarters } from "@/components/ask/RecordStarters";
import { OrbSlot } from "@/components/orb/OrbStage";
import { publishOrb } from "@/lib/orb-bus";

type Turn = {
  role: "user" | "assistant"; text: string; answer?: any; redFlag?: any; error?: string; photos?: string[];
  stopped?: boolean;
  classification?: TurnClassification | null;  // a patient turn's category · stage · response type (from the server)
};

/** Attach the server's classification of the patient turn to the latest user bubble, then add the answer. */
/** The same emergency rules as the server, run on this device when the server can't be reached. */
async function localRedFlag(text: string, lang: string) {
  try {
    const { RedFlags } = await import("@/lib/engine/clinical/safety");
    const r = RedFlags.check(text, lang);
    return r.triggered ? { triggered: true, kind: r.kind, messages: r.messages, call_numbers: r.callNumbers, rules: r.rules } : null;
  } catch { return null; }
}

function withAnswer(prev: Turn[], answerTurn: Turn): Turn[] {
  const pc = answerTurn.answer?.classification?.patient;
  const out = [...prev];
  if (pc) {
    for (let i = out.length - 1; i >= 0; i--) {
      if (out[i].role === "user") { out[i] = { ...out[i], classification: pc }; break; }
    }
  }
  return [...out, answerTurn];
}
const turnClassification = (x: Turn): TurnClassification | null | undefined =>
  x.role === "user" ? x.classification : x.answer?.classification?.assistant;
type Attached = { id: string; name: string; preview?: string; issue?: ImageIssue | null };  // issue: waiting for Retake / Send anyway
const MAX_FILES = 3;
const THINKING_KEYS = ["checkingSources", "thinking"] as const;

function AskInner() {
  const { t, lang } = useI18n();
  const rt = (k: string, fb: string) => ((t as any)[k] as string | undefined) ?? fb;
  const { prefs } = usePrefs();
  const isV2 = (prefs.chatUi ?? "v2") === "v2";
  const [narrowAsk, setNarrowAsk] = useState(false);
  useEffect(() => {
    const mq = window.matchMedia("(max-width: 479px)");
    const sync = () => setNarrowAsk(mq.matches);
    sync();
    mq.addEventListener("change", sync);
    return () => mq.removeEventListener("change", sync);
  }, []);
  const askPh = narrowAsk ? t.askPlaceholderShort : t.askPlaceholder;
  const params = useSearchParams();
  const autoLiveStarted = useRef(false);
  const router = useRouter();
  const { openSOS: triggerSOS } = useSOS();
  const [sosEnabled, setSosEnabled] = useState(true);
  const [liveFlag, setLiveFlag] = useState<any>(null);  // a warning that arrived while the answer is still being written
  const [moreOpen, setMoreOpen] = useState(false);
  const [askMenuOpen, setAskMenuOpen] = useState(false);
  const [speechMode] = useState<"elderly">("elderly");
  const [responseStyle, setResponseStyle] = useState<"direct" | "detailed">("direct");
  const [liveVoice, setLiveVoice] = useState<string>("Aoede");
  useEffect(() => {
    try {
      const v = window.localStorage.getItem(`sushrut.liveVoice.${lang}`);
      setLiveVoice(v || "Aoede");
    } catch { setLiveVoice("Aoede"); }
  }, [lang]);
  const changeLiveVoice = (next: string) => {
    setLiveVoice(next);
    try { window.localStorage.setItem(`sushrut.liveVoice.${lang}`, next); } catch { /* ignore */ }
  };
  useEffect(() => {
    try {
      window.localStorage.setItem("sushrut.speechMode", "elderly");
      const savedStyle = window.localStorage.getItem("sushrut.responseStyle");
      if (savedStyle === "direct" || savedStyle === "detailed") setResponseStyle(savedStyle);
    } catch { /* ignore */ }
    api<{ sos_enabled?: boolean; response_style?: "direct" | "detailed" }>("/me/settings")
      .then((r) => {
        setSosEnabled(r.sos_enabled !== false);
        if (r.response_style === "direct" || r.response_style === "detailed") setResponseStyle(r.response_style);
      })
      .catch(() => { });
  }, []);
  const toggleResponseStyle = (next: "direct" | "detailed") => {
    setResponseStyle(next);
    try { window.localStorage.setItem("sushrut.responseStyle", next); } catch { /* ignore */ }
    api("/me/settings", { method: "PUT", body: JSON.stringify({ response_style: next }) }).catch(() => { });
  };
  const openSOS = useCallback(() => {
    if (sosEnabled) triggerSOS();
  }, [sosEnabled, triggerSOS]);
  const [sessionId, setSessionId] = useState<string | null>(null);
  const openedPast = useRef(false);  // set when a past chat is loaded, so it opens at its last answer
  const [turns, setTurns] = useState<Turn[]>([]);
  // "Use my records" (scope "record"): answers may read the person's readings, reports and prescriptions, and the
  // chat may add to the record. Off by default, as before; the choice is kept, and Live Talk reads the same key.
  const [scope, setScope] = useState<"chat" | "record">("chat");
  useEffect(() => {
    try {
      const saved = window.localStorage.getItem("sushrut.askScope");
      if (saved === "chat" || saved === "record") setScope(saved);
    } catch { /* ignore */ }
  }, []);
  const saveScope = (next: "chat" | "record") => {
    setScope(next);
    try { window.localStorage.setItem("sushrut.askScope", next); } catch { /* ignore */ }
  };
  const toggleRecords = () => saveScope(scope === "record" ? "chat" : "record");
  // The record reading on screen: "and before that?" steps from it. It is the newest answer's card (moved when the
  // person steps through that card); when the newest answer has no card there is none, as on the server.
  const [stepped, setStepped] = useState<{ turn: number; focus: RecFocus } | null>(null);
  const [pickerOpen, setPickerOpen] = useState(false);
  const fileInput = useRef<HTMLInputElement>(null);
  const liveHistory = useMemo(
    () => turns.map((m) => ({ role: m.role, content: m.text })),
    [turns],
  );
  const { live, getCachedTurns, setCachedTurns, clearCachedTurns, setContextBridge } = useLiveTalk();
  const onLiveAnswer = useCallback(({ question, answer }: { question?: string; answer: any }) => {
    setTurns((p) => withAnswer(
      [...p, ...(question ? [{ role: "user" as const, text: question }] : [])],
      {
        role: "assistant" as const,
        text: answer.reply || answer.text || "",
        answer,
        redFlag: answer.red_flag?.triggered ? answer.red_flag : undefined,
      },
    ));
  }, []);
  useEffect(() => {
    if (!sessionId) return;
    if (turns.length > 0) setCachedTurns(sessionId, turns);
    setContextBridge({
      sessionId,
      useRecord: scope === "record",
      speechMode,
      responseStyle,
      voiceName: liveVoice,
      history: liveHistory,
      onAnswer: onLiveAnswer,
    });
  }, [sessionId, turns, scope, speechMode, responseStyle, liveVoice, liveHistory, onLiveAnswer, setCachedTurns, setContextBridge]);
  const [text, setText] = useState("");
  // "Ask about this": a record attached from another tab (?ref=lab:<id>&about=HbA1c 9.5 %)
  const [about, setAbout] = useState<{ ref: string; label: string } | null>(null);
  useEffect(() => {
    const ref = params.get("ref");
    if (ref) setAbout({ ref, label: params.get("about") ?? ref });
    const q = params.get("q");   // a follow-up question carried from another page (e.g. the consultation summary)
    if (q) setText(q);
  }, [params]);
  const [busy, setBusy] = useState(false);
  const [thinkIdx, setThinkIdx] = useState(0);
  const [files, setFiles] = useState<Attached[]>([]);
  const [draft, setDraft] = useState<string | null>(null);   // reply text while the model is still writing
  const abort = useRef<AbortController | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);     // the chats window
  useEffect(() => { if (params.get("chats")) setHistoryOpen(true); }, [params]);
  const [model, setModel, modelOptions] = useChatModel();
  const desktop = useUiMode() === "desktop";
  const [inspector, setInspector] = useState(false);
  const [showAll, setShowAll] = useState(false);              // long chats: earlier turns are folded
  const KEEP_TURNS = 6;
  const [listKey, setListKey] = useState(0);                 // bump to refresh the chat list
  const [profileCleared, setProfileCleared] = useState(false);
  const clearPatientProfile = async () => {
    if (!window.confirm(t.askClearYourSavedPatient)) return;
    try {
      await api("/me/profile", { method: "DELETE" });
      setProfileCleared(true);
      setTimeout(() => setProfileCleared(false), 2500);
    } catch { /* ignore */ }
  };
  const [copied, setCopied] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [attachErr, setAttachErr] = useState<string | null>(null);
  const [stage, setStage] = useState<string>("thinking");
  const [speech, setSpeech] = useState<SpeechStatus>({ speaking: false });
  const [bargeInHint, setBargeInHint] = useState("");
  const bargeInTimer = useRef<number | null>(null);
  const [cuesOn, setCuesOn] = useState(true);
  const [captionsOn, setCaptionsOn] = useState(true);
  useEffect(() => {
    const vp = voicePrefs();
    setCuesOn(vp.audioCues !== false);
    setCaptionsOn(vp.captions !== false);
    setSpeech({ speaking: isSpeaking() });
    const onSpeech = (e: Event) => setSpeech((e as CustomEvent<SpeechStatus>).detail ?? { speaking: isSpeaking() });
    window.addEventListener(SPEECH_STATE_EVENT, onSpeech);
    return () => window.removeEventListener(SPEECH_STATE_EVENT, onSpeech);
  }, []);
  const toggleCues = () => {
    const next = !cuesOn;
    setCuesOn(next);
    setVoicePrefs({ audioCues: next });
  };
  const toggleCaptions = () => {
    const next = !captionsOn;
    setCaptionsOn(next);
    setVoicePrefs({ captions: next });
  };
  const loop = useVoiceLoop();  // the app-wide hands-free conversation (components/VoiceLoop.tsx)
  const handsFree = !!loop?.on;
  const handsFreeRef = useRef(handsFree);
  handsFreeRef.current = handsFree;
  const hfState = loop?.state ?? "idle";
  const orch = useRef(new FrontendConversationOrchestrator());
  useEffect(() => { orch.current.bindSession(sessionId); }, [sessionId]);
  useEffect(() => {
    const onVis = () => {
      if (document.hidden && orch.current.state !== "IDLE") orch.current.pauseSession();
      else if (!document.hidden && orch.current.state === "SESSION_PAUSED") orch.current.resumeSession();
    };
    document.addEventListener("visibilitychange", onVis);
    return () => document.removeEventListener("visibilitychange", onVis);
  }, []);
  const bottom = useRef<HTMLDivElement>(null);
  const composer = useRef<HTMLFormElement>(null);
  // The composer sticks to the bottom over the conversation: keep focused buttons and scroll targets clear of it
  // (answer buttons under the composer on phones; WCAG 2.4.11 focus not obscured).
  useEffect(() => {
    const el = composer.current;
    if (!el) return;
    const root = document.documentElement;
    const fit = () => {
      const stuckAt = parseFloat(getComputedStyle(el).bottom) || 0;  // the bottom nav on phones, a margin on desktop
      root.style.scrollPaddingBottom = `${Math.min(el.offsetHeight + stuckAt + 12, window.innerHeight / 2)}px`;
    };
    fit();
    const ro = new ResizeObserver(fit);
    ro.observe(el);
    window.addEventListener("resize", fit);
    return () => { ro.disconnect(); window.removeEventListener("resize", fit); root.style.scrollPaddingBottom = ""; };
  }, []);
  const sendRef = useRef<(m: string, spoken?: boolean) => void>(() => { });

  // session: resume ?session=… or start a new one. Changing language keeps the chat: each message carries its
  // language, so the next reply simply comes in the new one.
  const langRef = useRef(lang);
  langRef.current = lang;
  const createSessRef = useRef<Promise<{ id: string }> | null>(null);
  const startNew = useCallback(() => {
    abort.current?.abort();
    createSessRef.current = null;
    try {
      const prevSid = window.sessionStorage.getItem("sushrut.activeSessionId");
      if (prevSid) clearCachedTurns(prevSid);
      window.sessionStorage.removeItem("sushrut.activeSessionId");
    } catch { /* ignore */ }
    setTurns([]); setDraft(null); setFiles([]); setText(""); setStepped(null);
    api<{ id: string }>("/chat/sessions", { method: "POST", body: JSON.stringify({ lang: langRef.current }) })
      .then((s) => {
        setSessionId(s.id);
        try { window.sessionStorage.setItem("sushrut.activeSessionId", s.id); } catch { /* ignore */ }
      }).catch(() => { });
  }, [clearCachedTurns]);
  const resumeId = params.get("session");
  useEffect(() => {
    let ignore = false;
    let targetId = resumeId;
    if (!targetId) {
      try { targetId = window.sessionStorage.getItem("sushrut.activeSessionId"); } catch { /* ignore */ }
    }
    if (targetId) {
      const cached = getCachedTurns(targetId) as Turn[] | null;
      if (cached?.length) {
        setSessionId(targetId);
        setTurns(cached);
      }
      api<any>(`/chat/sessions/${targetId}`, {}, true, !resumeId).then((s) => {
        if (ignore) return;
        setSessionId(s.id);
        try { window.sessionStorage.setItem("sushrut.activeSessionId", s.id); } catch { /* ignore */ }
        openedPast.current = true;
        const latestCached = getCachedTurns(s.id) as Turn[] | null;
        if (latestCached?.length && latestCached.length >= s.messages.length) {
          setTurns(latestCached);
        } else {
          const loaded: Turn[] = s.messages.map((m: any) => m.role === "user"
            ? { role: "user", text: m.content, classification: m.classification ?? null }
            : { role: "assistant", text: m.content, answer: { reply: m.content, structured: m.structured, citations: m.citations,
                classification: m.classification ? { assistant: m.classification } : undefined } });
          setTurns(loaded);
          if (loaded.length) setCachedTurns(s.id, loaded);
        }
      }).catch((e) => {
        if (ignore) return;
        // no signal: keep what this device saved. Deleted, or someone else's: it must not stay on the screen.
        if (!cached?.length || (e instanceof ApiError && [403, 404].includes(e.status))) startNew();
      });
      return () => { ignore = true; };
    }
    if (!createSessRef.current) {
      createSessRef.current = api<{ id: string }>("/chat/sessions", { method: "POST", body: JSON.stringify({ lang: langRef.current }) });
    }
    createSessRef.current.then((s) => {
      if (ignore) return;
      setSessionId(s.id);
      try { window.sessionStorage.setItem("sushrut.activeSessionId", s.id); } catch { /* ignore */ }
    }).catch(() => { createSessRef.current = null; });
    return () => { ignore = true; };
  }, [resumeId, startNew]);
  const newChat = () => { setHistoryOpen(false); if (resumeId) router.push("/ask"); else startNew(); };

  // Follow new messages only when the reader is already near the end; otherwise offer a "new reply" / scroll button.
  const nearEnd = useRef(true);
  const [newReply, setNewReply] = useState(false);
  const [scrolledUp, setScrolledUp] = useState(false);
  useEffect(() => {
    const onScroll = () => {
      const dist = document.documentElement.scrollHeight - (window.innerHeight + window.scrollY);
      nearEnd.current = dist <= 200;
      setScrolledUp(dist > 360);
      if (nearEnd.current) setNewReply(false);
    };
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, []);
  const toEnd = () => { bottom.current?.scrollIntoView({ behavior: "smooth", block: "end" }); setNewReply(false); };
  useEffect(() => {
    const opened = openedPast.current && turns.length > 0;  // a past chat was just opened: show its last answer
    if (opened) openedPast.current = false;
    if (!turns.length) return;
    const last = turns[turns.length - 1];
    if (last?.role === "assistant" && (nearEnd.current || opened)) {
      setNewReply(false);
      requestAnimationFrame(() => document.querySelector("[data-last-answer]")?.scrollIntoView({ behavior: opened ? "auto" : "smooth", block: "start" }));
    } else if (nearEnd.current || last?.role === "user") toEnd();
    else setNewReply(true);
  }, [turns, busy]);
  useEffect(() => { if (draft && nearEnd.current) bottom.current?.scrollIntoView({ block: "end" }); }, [draft]);
  // the message box grows with its text, up to about five lines
  const box = useRef<HTMLTextAreaElement>(null);
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    el.style.height = "36px";
    if (text) el.style.height = `${Math.min(el.scrollHeight, 140)}px`;
  }, [text]);
  useEffect(() => {
    if (!busy) return;
    const id = setInterval(() => setThinkIdx((i) => (i + 1) % THINKING_KEYS.length), 3000);
    return () => clearInterval(id);
  }, [busy]);

  // prior: the conversation to send with (for Retry / Answer again / Edit, the turns before the replaced question)
  const send = useCallback(async (rawMsg: string, spoken = false, prior?: Turn[], withFiles: Attached[] = files,
                                  scopeNow: "chat" | "record" = scope, focusNow?: RecFocus | null) => {
    let msg = normalizeChatText(rawMsg);
    if (msg && !sessionId && !uploading) {
      // The server could not be reached when the chat opened. Silence is the worst answer to an emergency:
      // check the words on this device, say what is wrong, and try the server again for the next message.
      const L = /[\u0900-\u0DFF]/.test(msg) ? langOfText(msg, lang) : lang;
      const local = sosEnabled ? await localRedFlag(msg, L) : null;
      if (local && local.kind !== "urgent") openSOS();
      setText("");
      setTurns([...(prior ?? turns), { role: "user", text: msg }, { role: "assistant", text: "", error: t.errServer, redFlag: local ?? undefined }]);
      api<{ id: string }>("/chat/sessions", { method: "POST", body: JSON.stringify({ lang: langRef.current }) })
        .then((x) => setSessionId(x.id)).catch(() => { });
      return;
    }
    if ((!msg && !withFiles.length) || !sessionId || uploading || withFiles.some((f) => f.issue)) return;
    let base = prior ?? turns;
    if (busy) {
      // Patient spoke/typed extra input while a prompt is processing: cancel in-flight turn, append & re-send
      if (!msg || prior !== undefined) return;
      abort.current?.abort();
      const idx = (() => { for (let i = turns.length - 1; i >= 0; i--) if (turns[i].role === "user") return i; return -1; })();
      if (idx >= 0) {
        const prevTxt = turns[idx].text.startsWith("📎") ? "" : turns[idx].text;
        msg = prevTxt ? `${prevTxt} ${msg}`.trim() : msg;
        base = turns.slice(0, idx);
      }
    }
    playAudioCue("send");
    // answer in the language actually used: what the voice was heard in, or the script typed (Hindi typed in the
    // English app gets a Hindi answer)
    const L = spoken && heard.lang ? heard.lang : /[ऀ-෿]/.test(msg) ? langOfText(msg, lang) : lang;
    const voiceMeta = spoken ? {
      raw_transcript: heard.rawTranscript ?? msg,
      normalized_transcript: heard.normalizedTranscript ?? msg,
      lang: heard.lang ?? L,
      asr_confidence: heard.confidence || null,
      asr_engine: heard.engine ?? null,
      code_switched: !!heard.codeSwitched,
      segments: heard.segments ?? null,
    } : null;
    if (spoken) clearHeardMeta();
    const history = base.filter((x) => !x.error && !x.stopped)
      .map((x) => ({ role: x.role, content: x.role === "user" ? x.text : x.answer?.reply ?? "",
        ...(turnClassification(x) ? { classification: turnClassification(x) } : {}) }));
    const photos = withFiles.map((f) => f.preview).filter((x): x is string => !!x);
    // Retry / Edit send the turns before the replaced question: the focus is that conversation's newest card.
    const lastAi = (() => { for (let k = base.length - 1; k >= 0; k--) if (base[k].role === "assistant" && !base[k].error) return k; return -1; })();
    const sendFocus: RecFocus | null = focusNow !== undefined ? focusNow : lastAi < 0 ? null
      : stepped?.turn === lastAi ? stepped.focus : recordOf(base[lastAi].answer)?.focus ?? null;
    setTurns([...base, { role: "user", text: msg.trim() || "📎 " + withFiles.map((f) => f.name).join(", "), photos }]);
    setStage(withFiles.length ? "readingAttachment" : "thinking");
    setText("");
    setFiles([]);
    setBusy(true);
    setDraft(null);
    const { generationId, controller: ctrl } = orch.current.beginGeneration();
    abort.current = ctrl;
    let redFlag: any = null;
    let written = "";
    let settled = false;
    try {
      await postSSE(`/chat/sessions/${sessionId}/messages`, {
        text: msg, lang: L, history,
        image_document_ids: withFiles.map((f) => f.id), context_refs: about ? [about.ref] : [], model_pref: model,
        replace_history: true, channel: spoken ? "voice" : "text", voice_meta: voiceMeta,
        force_english: spoken && spokenRoute() && (!L || L === "auto" || L === "app"), context_scope: scopeNow,
        generation_id: generationId, spoken_prefix: orch.current.spokenPrefix || null,
        record_focus: scopeNow === "record" ? sendFocus : null
      },
        (ev, data) => {
          if (!orch.current.isCurrent(generationId)) return;
          if (ev === "cancelled") {
            if (settled) return;
            settled = true;
            setDraft(null);
            if (written) setTurns((p) => [...p, { role: "assistant", text: written, answer: { reply: written }, stopped: true }]);
            return;
          }
          if (ev === "status" && data.stage === "thinking") setStage("thinking");
          if (ev === "delta") { written = data.text; setDraft(data.text); }
          if (ev === "red_flag") {
            redFlag = data;
            setLiveFlag(data);
            if (data.kind === "emergency" || data.kind === "mental_health") openSOS();
          }
          if (ev === "answer") {
            settled = true;
            setDraft(null);
            playAudioCue("receive");
            setTurns((p) => withAnswer(p, { role: "assistant", text: data.reply, answer: data, redFlag }));
            if (spoken || handsFreeRef.current) {  // a question is read whole; an answer reads its summary + follow-up question
              const top = data.structured?.possible_conditions?.[0]?.likelihood;
              const confidence = !top ? undefined : top === "high" ? "high" : top === "moderate" ? "medium" : "low";
              const cleanReply = plainText(data.reply, t);
              const fq = String(data.clinical?.followup_question?.question || data.structured?.follow_up_questions?.[0] || "").trim();
              // Read the whole reply (it now names the specialist and key tests) and the follow-up question once
              const toSpeak = data.structured?.kind === "clarify"
                ? cleanReply
                : [cleanReply, fq && !cleanReply.includes(fq) ? fq : ""].filter(Boolean).join(" ");
              speak(toSpeak, L, undefined, { confidence });
            }
          }
          if (ev === "error") {
            settled = true;
            playAudioCue("error");
            setTurns((p) => [...p, { role: "assistant", text: "", redFlag, error: t.thinking.replace("…", "") + " — " + (data.hint ?? data.message) }]);
          }
        }, ctrl.signal);
      if (!settled && orch.current.isCurrent(generationId)) throw new Error(t.errServer);  // the server stopped mid-answer
    } catch (e: any) {
      if (e?.name === "AbortError") {
        // Stopped by the person: keep what was written, clearly marked as incomplete.
        // The cancelled event may already have saved that bubble.
        if (!settled && written) setTurns((p) => [...p, { role: "assistant", text: written, answer: { reply: written }, stopped: true }]);
      } else {
        playAudioCue("error");
        if (!redFlag && sosEnabled && !(e?.status >= 400 && e.status < 500)) {  // the server never saw it: check on this device
          redFlag = await localRedFlag(msg, L);
          if (redFlag && redFlag.kind !== "urgent") openSOS();
        }
        setTurns((p) => [...p, { role: "assistant", text: "", redFlag, error: e?.status ? e.message : navigator.onLine ? t.errServer : t.errOffline }]);
      }
    } finally { setBusy(false); setDraft(null); setLiveFlag(null); abort.current = null; setListKey((k) => k + 1); }
  }, [sessionId, busy, uploading, turns, lang, files, about, openSOS, sosEnabled, t, model, scope, stepped]);
  const stop = () => abort.current?.abort();
  useEffect(() => () => abort.current?.abort(), []);

  // Retry / Answer again: ask the last question again, replacing the answer (or error) after it
  const lastUser = (() => { for (let i = turns.length - 1; i >= 0; i--) if (turns[i].role === "user") return i; return -1; })();
  const askAgain = () => {
    if (lastUser < 0) return;
    send(turns[lastUser].text, false, turns.slice(0, lastUser), []);
  };
  // Edit: put the last question back in the box and remove it (and its answer) from the conversation
  const editLast = () => {
    if (lastUser < 0) return;
    setText(turns[lastUser].text.startsWith("📎") ? "" : turns[lastUser].text);
    setTurns(turns.slice(0, lastUser));
    box.current?.focus();
  };
  const copyAnswer = async (s: string) => {
    try { await navigator.clipboard.writeText(s); setCopied(true); setTimeout(() => setCopied(false), 1800); } catch { /* ignore */ }
  };
  sendRef.current = send;

  useEffect(() => {
    let next: "idle" | "listening" | "thinking" | "speaking" | "interrupted" | "error" = "idle";
    if (busy && !draft) next = "thinking";
    else if (busy && draft) next = "speaking";
    else if (isSpeaking()) next = "speaking";
    publishOrb({ state: next, placement: "dock" });
  }, [busy, draft]);
  useEffect(() => {
    const on = () => voiceToggle.current?.();
    window.addEventListener("sushrut:orb-tap", on);
    return () => window.removeEventListener("sushrut:orb-tap", on);
  }, []);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const typing = e.target instanceof HTMLElement && (e.target.closest("input, textarea, [contenteditable]") !== null);
      if (e.key === "/" && !typing && !e.ctrlKey && !e.metaKey) { e.preventDefault(); box.current?.focus(); }
      if (e.key === "i" && !typing && !e.ctrlKey && !e.metaKey && !e.altKey && document.documentElement.dataset.ui === "desktop") setInspector((o) => !o);
      if (e.key === "Escape") { stopSpeaking(); if (abort.current) abort.current.abort(); }
      if (e.altKey && (e.key === "m" || e.key === "M")) { e.preventDefault(); voiceToggle.current(); }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  const foldAt = !showAll && turns.length > KEEP_TURNS + 2 ? turns.length - KEEP_TURNS : 0;
  const editSuggestion = (q: string) => { setText(q); requestAnimationFrame(() => box.current?.focus()); };

  // question handed over from Home / floating mic
  useEffect(() => {
    if (!sessionId) return;
    try {
      const pending = sessionStorage.getItem("sushrut.pendingAsk");
      if (pending) { sessionStorage.removeItem("sushrut.pendingAsk"); sendRef.current(pending, true); }
    } catch { /* ignore */ }
  }, [sessionId]);

  const voice = useVoiceCapture((said) => send(said, true));
  const voiceToggle = useRef(voice.toggle);
  voiceToggle.current = voice.toggle;
  const commands = useVoiceCommands();
  const actionsRef = useRef(voice.actions);
  actionsRef.current = voice.actions;

  useEffect(() => {
    if (autoLiveStarted.current) return;
    if (params.get("live") !== "1") return;
    if (!live.voices.length || live.active) return;
    autoLiveStarted.current = true;
    live.start("talk");
  }, [params, live]);

  async function toggleHandsFree() { await loop?.toggle(); }
  // While Ask is open, spoken questions and barge-in interruptions are orchestrated in place
  useEffect(() => {
    loop?.setQuestionHandler((said) => sendRef.current(said, true));
    loop?.setBargeInHandler((spokenSoFar) => {
      stopSpeaking();
      abort.current?.abort();
      orch.current.bargeIn(spokenSoFar, "");
      setBusy(false);
      setDraft(null);
      playAudioCue("barge_in_ack");
      setBargeInHint(t.askListeningToYou);
      if (bargeInTimer.current) window.clearTimeout(bargeInTimer.current);
      bargeInTimer.current = window.setTimeout(() => setBargeInHint(""), 2500);
    });
    return () => {
      loop?.setQuestionHandler(null);
      loop?.setBargeInHandler(null);
    };
  }, [loop]);
  const turnsRef = useRef(turns);
  turnsRef.current = turns;
  useEffect(() => {
    const on = (e: Event) => {
      const intent = (e as CustomEvent).detail;
      const last = [...turnsRef.current].reverse().find((x) => x.role === "assistant" && x.text);
      if (!last) return;
      if (intent === "simpler") sendRef.current(t.askSimpler, true);
      if (intent === "more") speak(last.text, langOfText(last.text, lang));
    };
    window.addEventListener(VOICE_INTENT_EVENT, on);
    return () => window.removeEventListener(VOICE_INTENT_EVENT, on);
  }, [t, lang]);

  async function attach(list: File[]) {
    setAttachErr(null);
    const ok = list.filter((f) => f.type.startsWith("image/") || f.type === "application/pdf");
    const room = MAX_FILES - files.length;
    if (ok.length > room) setAttachErr(t.maxAttachments);
    if (room <= 0 || !ok.length) return;
    setUploading(true);
    try {
      for (const f of ok.slice(0, room)) {
        const d = await uploadDoc(f, "other");  // also checked: blurry, dark, tiny or not health-related?
        setFiles((cur) => [...cur, {
          id: d.id, name: f.name || "photo", issue: d.issue,
          preview: f.type.startsWith("image/") ? URL.createObjectURL(f) : undefined
        }]);
      }
    } catch (e: any) {
      setAttachErr(`${t.attachFailed}: ${e.message}`);
    } finally {
      setUploading(false);
    }
  }
  const flagged = files.find((f) => f.issue);
  const unattach = (id: string) => setFiles((cur) => {
    const f = cur.find((x) => x.id === id);
    if (f?.preview) URL.revokeObjectURL(f.preview);
    return cur.filter((x) => x.id !== id);
  });

  // What the assistant is doing right now, shown beside its name in the header
  const listening = voice.state === "listening" || live.active === "talk" || live.active === "flash";
  const presence: { key: string; label: string } = listening ? { key: "listening", label: String(t.listening).split("…")[0] }
    : busy ? { key: draft ? "writing" : "thinking", label: String(draft ? t.writingDraft : t.thinking).replace(/…$/, "") }
    : speech.speaking ? { key: "speaking", label: "Speaking" }
    : { key: "ready", label: t.ready };
  const empty = turns.length === 0 && !busy;
  const recItems = turns.flatMap((x, i) => { const c = x.role === "assistant" && !x.stopped ? recordOf(x.answer) : null;
    return c && c.kind !== "none" ? [{ turn: i, c }] : []; });
  const showRecPanel = desktop && recItems.length > 0;
  // the reading on screen for an answer's card: where the person stepped to, else where the answer put it
  const focusOf = (i: number): RecFocus | null => stepped?.turn === i ? stepped.focus : recordOf(turns[i]?.answer)?.focus ?? null;
  const askFromCard = (i: number, q: string) => send(q, false, undefined, undefined, "record", focusOf(i));
  const lastRec = recItems.length ? recItems[recItems.length - 1].turn : -1;
  const jumpTo = (i: number) => { setShowAll(true); requestAnimationFrame(() => document.querySelector(`[data-turn="${i}"]`)?.scrollIntoView({ behavior: "smooth", block: "start" })); };

  return (
    <div className={`ask-page ask2 ${empty ? "is-empty" : ""} ${showRecPanel ? "has-recpanel" : ""}`}>
      <div className="ask-top min-w-0">
        <InTopBar className={`ask2 ask-bar ${empty ? "is-empty" : ""}`}>
        <div className="ask-title-row">
          {/* the assistant's presence: once a chat starts, the orb lives here, beside its name and what it is doing */}
          {!empty && <OrbSlot placement="dock" className="ask-orb-mini" />}
          <div className="ask-ident">
            <h1 className="ask-title">{t.askTitle}</h1>
            <p className="ask-state" data-state={presence.key} role="status">
              <span aria-hidden className="ask-state-dot" />{presence.label}
            </p>
          </div>
          <button type="button" role="switch" aria-checked={scope === "record"} onClick={toggleRecords}
            title={scope === "record" ? rt("recUseRecordsOn", "Answers can use and add to your health record")
              : rt("recUseRecordsOff", "This chat will not look at your records")}
            className="rc-switch">
            <span aria-hidden className="rc-switch-track"><span className="rc-switch-knob" /></span>
            <span className="rc-switch-label">{scope === "record" ? rt("recUsingRecords", "Using your records") : rt("recUseRecords", "Use my records")}</span>
          </button>
          <span className="ask-read"><ReadPageButton compact /></span>
          <div className="ask-tools-mobile">
            <button type="button" onClick={() => setHistoryOpen(true)} aria-haspopup="dialog" aria-label={t.chatHistory} className="ask-tool is-icon">
              <History aria-hidden className="h-5 w-5" /></button>
            {turns.length > 0 && (
              <button type="button" onClick={newChat} aria-label={t.newChat} className="ask-tool is-icon">
                <Plus aria-hidden className="h-5 w-5" /></button>
            )}
            <button type="button" onClick={() => setAskMenuOpen(true)} aria-haspopup="dialog" aria-label={t.askMoreChatTools} className="ask-tool is-icon">
              <Ellipsis aria-hidden className="h-5 w-5" /></button>
          </div>
          <div className="ask-tools">
            {/* chats live in a floating window (no side column), so the conversation always has the full width */}
            <button type="button" onClick={() => setHistoryOpen(true)} aria-haspopup="dialog" className="ask-tool">
              <History aria-hidden className="h-[1.1rem] w-[1.1rem]" /><span>{t.chatHistory}</span></button>
            {turns.length > 0 && (
              <button type="button" onClick={newChat} className="ask-tool is-primary">
                <Plus aria-hidden className="h-[1.1rem] w-[1.1rem]" /><span>{t.newChat}</span></button>
            )}
            <Link href="/records?view=context" className="ask-tool">{t.navContext}</Link>
            {desktop && (
              <button type="button" onClick={() => setInspector(!inspector)} aria-pressed={inspector} title={`${t.inspector} (i)`} className="ask-tool">
                <PanelRight aria-hidden className="h-[1.1rem] w-[1.1rem]" /><span className="max-[1279px]:sr-only">{t.inspector}</span></button>
            )}
            <button type="button" onClick={clearPatientProfile} title={t.askClearSavedPatientProfile}
              aria-label={profileCleared ? t.askProfileCleared : t.askClearProfile} className="ask-tool is-icon is-quiet">
              {profileCleared ? <Check aria-hidden className="h-4 w-4 text-ok" /> : <UserX aria-hidden className="h-4 w-4" />}
            </button>
          </div>
        </div>
        </InTopBar>
        <Sheet open={askMenuOpen} onClose={() => setAskMenuOpen(false)} title={t.askChatTools}>
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-2 sm:hidden"><ReadPageButton /><LanguageButton /></div>
            <ProfileStrip />
            <div className="flex flex-col gap-2">
              <Link href="/records?view=context" onClick={() => setAskMenuOpen(false)}
                className="inline-flex min-h-12 items-center gap-2 rounded-[14px] border border-border-input bg-surface px-4 font-semibold hover:bg-surface-2">
                {t.navContext}</Link>
              <button type="button" onClick={() => { clearPatientProfile(); setAskMenuOpen(false); }}
                className="inline-flex min-h-12 items-center gap-2 rounded-[14px] border border-border-input bg-surface px-4 font-semibold text-muted hover:bg-danger-soft/40 hover:text-danger">
                <UserX aria-hidden className="h-4 w-4" />{t.askClearProfile}</button>
            </div>
          </div>
        </Sheet>
        <Inspector open={desktop && inspector} onClose={() => setInspector(false)} profile={<ProfileStrip />}
          questions={turns.flatMap((x, i) => (x.role === "user" ? [{ i, text: x.text }] : []))}
          onJump={(i) => { setShowAll(true); requestAnimationFrame(() => document.querySelector(`[data-turn="${i}"]`)?.scrollIntoView({ behavior: "smooth", block: "start" })); }}
          sources={(() => { const a = [...turns].reverse().find((x) => x.answer)?.answer; return [...(a?.citations ?? []), ...(a?.structured?.consulted ?? [])]; })()} />
        <Sheet open={historyOpen} onClose={() => setHistoryOpen(false)} title={t.chatHistory} closeLabel={t.close} placement="left">
          {historyOpen && (
            <div className="space-y-4">
              {turns.filter((x) => x.role === "user").length > 1 && (
                <section aria-label={t.inThisChat}>
                  <h3 className="mb-1.5 text-[0.875rem] font-semibold text-muted">{t.inThisChat}</h3>
                  <ol className="space-y-1">
                    {turns.map((x, i) => x.role === "user" && (
                      <li key={i}>
                        <button type="button" onClick={() => {
                          setHistoryOpen(false); setShowAll(true);
                          requestAnimationFrame(() => document.querySelector(`[data-turn="${i}"]`)?.scrollIntoView({ behavior: "smooth", block: "start" }));
                        }}
                          className="w-full truncate rounded-[10px] px-2 py-1.5 text-start text-[0.9375rem] hover:bg-surface-2">{x.text}</button>
                      </li>
                    ))}
                  </ol>
                </section>
              )}
              <ChatHistory current={sessionId} onNew={newChat} onPick={() => setHistoryOpen(false)} refreshKey={listKey} />
            </div>
          )}
        </Sheet>
      </div>

      <div className="ask-thread">
        {empty && (
          <div className="ask-welcome">
            <div className="ask-welcome-orb">
              <span aria-hidden className="ask-welcome-halo" />
              <OrbSlot placement="dock" className="ask-orb-big" />
            </div>
            <h2 className="ask-welcome-q" dir="auto">{(t as any).howFeeling || t.askTitle}</h2>
            <p className="ask-welcome-sub"><MicIcon />{t.tapToSpeak}</p>
            <RecordStarters onAsk={(q) => { if (scope !== "record") saveScope("record"); send(q, false, undefined, undefined, "record"); }} />
            <div className="ask-welcome-chips">
              <Suggestions sessionId={sessionId} refreshKey={listKey} onSend={(q) => send(q)} onEdit={editSuggestion} fallbackSymptoms />
            </div>
          </div>
        )}
        <section aria-live="polite" aria-label={t.askConversation} className="ask-conv">
          {foldAt > 0 && (
            <div className="rounded-[16px] border border-dashed border-border p-3">
              <p className="mb-1.5 text-[0.875rem] font-semibold text-muted">{t.earlierInChat}</p>
              <ol className="space-y-1">
                {turns.slice(0, foldAt).map((x, i) => x.role === "user" && (
                  <li key={i}>
                    <button type="button" onClick={() => {
                      setShowAll(true); requestAnimationFrame(() =>
                        document.querySelector(`[data-turn="${i}"]`)?.scrollIntoView({ block: "start" }));
                    }}
                      className="flex w-full min-w-0 items-baseline gap-2 rounded-[10px] px-2 py-1.5 text-start hover:bg-surface-2">
                      <span className="shrink-0 font-semibold">{x.text.slice(0, 70)}{x.text.length > 70 ? "…" : ""}</span>
                      <span className="min-w-0 truncate text-[0.875rem] text-muted">{summaryOf(turns[i + 1]?.answer?.reply ?? turns[i + 1]?.text ?? "")}</span>
                    </button>
                  </li>
                ))}
              </ol>
              <button type="button" onClick={() => setShowAll(true)} className="mt-1.5 min-h-10 text-[0.875rem] font-semibold text-info underline">
                {fill(t.showEarlier, { n: foldAt })}</button>
            </div>
          )}
          {(voice.interim || voice.heard) && (voice.state === "listening" || voice.state === "transcribing" || voice.state === "confirm") && (
            <div className="ask-you is-interim"><div className="ask-bubble">{voice.interim || voice.heard}</div></div>
          )}
          {turns.map((m, i) => i < foldAt ? null :
            m.role === "user" ? (
              <div key={i} data-turn={i} className="ask-you msg-in scroll-mt-20">
                <div className="ask-bubble">
                  {!!m.photos?.length && (
                    <div className="ask-bubble-photos">{m.photos.map((p) => <img key={p} src={p} alt="" />)}</div>
                  )}{m.text}</div>
              </div>
            ) : m.error ? (
              <div key={i} className="space-y-3">
                {m.redFlag && <RedFlagBanner rf={m.redFlag} />}
                <Banner tone="warning" action={i === turns.length - 1 && !busy ? (
                  <button type="button" onClick={askAgain} className="btn btn-outline"><RotateCcw aria-hidden className="h-5 w-5" />{t.retry}</button>
                ) : undefined}>{m.error}</Banner>
              </div>
            ) : (
              <div key={i} data-turn={i} data-last-answer={i === turns.length - 1 ? "" : undefined}
                className="ask-ai msg-in scroll-mt-20">
                <p className="ask-who"><span aria-hidden className="ask-who-mark" />SushrutAI
                  {recordOf(m.answer) && recordOf(m.answer)!.kind !== "none" && <span className="ask-who-rec">{rt("recFromRecords", "From your records")}</span>}</p>
                {m.redFlag && <RedFlagBanner rf={m.redFlag} />}
                {m.stopped ? (
                  <>
                    <p className="whitespace-pre-wrap text-[1.0625rem] leading-relaxed text-muted">{m.text}</p>
                    <Banner tone="warning">{t.answerStopped}</Banner>
                  </>
                ) : m.answer?.structured || !m.redFlag?.triggered || withoutWarning(m.answer, m.redFlag)?.reply ? <AnswerCard a={withoutWarning(m.answer, m.redFlag)} onFollowUp={(q) => editSuggestion(q ? q + " " : "")} onAsk={(q) => send(q)} question={turns[i - 1]?.role === "user" ? turns[i - 1].text : undefined}
                  answered={i < turns.length - 1 || busy} /> : null}
                {!m.stopped && recordOf(m.answer) && (
                  <div className="rc-wrap">
                    <RecordCard c={recordOf(m.answer)!} onAsk={(q) => askFromCard(i, q)} onFocus={(f) => setStepped({ turn: i, focus: f })} />
                    {!busy && <RecordChips c={recordOf(m.answer)!} onAsk={(q) => askFromCard(i, q)} />}
                  </div>
                )}
                {i === turns.length - 1 && !busy && !m.error && !recordOf(m.answer) && cardFromAnswer(m.answer) && (
                  <div className="space-y-3 border-t border-border pt-3">
                    <ToolBorn card={cardFromAnswer(m.answer)!} onMore={() => send(t.askSimpler ? "Tell me more about that." : "Tell me more about that.")} />
                  </div>
                )}
              </div>
            ),
          )}
          {busy && liveFlag && <RedFlagBanner rf={liveFlag} />}
          {busy && (draft ? (
            <div className="ask-ai">
              <p className="ask-who"><span aria-hidden className="ask-who-mark is-live" />SushrutAI<span className="ask-who-note">{t.writingDraft}</span></p>
              {/* the draft is not announced word by word; the finished answer is (aria-live on the conversation) */}
              <div aria-hidden className="ask-draft"><WordStream text={draft} live /><span className="ask-caret" /></div>
            </div>
          ) : (
            <div className="ask-ai">
              <p className="ask-who"><span aria-hidden className="ask-who-mark is-live" />SushrutAI</p>
              <div role="status" className="ask-thinking">
                <Simmer />{stage === "readingAttachment" ? t.readingAttachment : t[THINKING_KEYS[thinkIdx]]}
              </div>
            </div>
          ))}
          <div ref={bottom} />
        </section>
      </div>
      {showRecPanel && <RecordsPanel items={recItems} onJump={jumpTo} currentAt={stepped?.turn === lastRec ? stepped.focus.at : undefined} />}
      <RecordPicker open={pickerOpen} onClose={() => setPickerOpen(false)} onPick={(p) => setAbout(p)}
        onPhoto={files.length >= MAX_FILES ? undefined : () => fileInput.current?.click()} photoLabel={t.attachImage}
        onMore={desktop ? undefined : () => setMoreOpen(true)} moreLabel={t.askMoreOptions} />

        {/* Composer — in the Ask column, never over the thread */}
        <form ref={composer} className="composer ask-compose" onSubmit={(e) => { e.preventDefault(); send(text); }}
          onDragOver={(e) => { if (e.dataTransfer.types.includes("Files")) { e.preventDefault(); setDragging(true); } }}
          onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setDragging(false); }}
          onDrop={(e) => { e.preventDefault(); setDragging(false); attach(Array.from(e.dataTransfer.files)); }}>
          {(newReply || (scrolledUp && turns.length > 2)) && (
            <div className="pointer-events-none mb-2 flex justify-center">
              <button type="button" onClick={toEnd}
                className="pop-in pointer-events-auto inline-flex min-h-10 items-center gap-1.5 rounded-full bg-brand px-4 text-[0.875rem] font-semibold text-brand-ink shadow-[var(--e2)] transition-transform hover:brightness-110 active:scale-95">
                <ArrowDown aria-hidden className="h-4 w-4" />{newReply ? (t.newReply ?? "Latest") : "Latest"}</button>
            </div>
          )}
          <div className={`ask-box ${dragging ? "is-dragging" : ""}`}>
            {dragging && (
              <p aria-hidden className="pointer-events-none absolute inset-0 z-10 grid place-items-center rounded-[20px] bg-brand-soft/95 font-bold text-text">{t.dropToAttach}</p>
            )}
            {(files.length > 0 || uploading) && (
              <ul className="mb-1.5 flex flex-wrap gap-1.5 px-0.5">
                {files.map((f) => (
                  <li key={f.id} className="flex max-w-full items-center gap-1.5 rounded-[12px] border border-border/60 bg-surface-2 py-0.5 ps-1 pe-0.5">
                    {f.preview ? <img src={f.preview} alt="" className="h-8 w-8 rounded-[8px] object-cover" />
                      : <span aria-hidden className="grid h-8 w-8 place-items-center rounded-[8px] bg-surface"><Paperclip className="h-3.5 w-3.5" /></span>}
                    <span className="max-w-[9rem] truncate text-[0.8125rem] font-medium">{f.name}</span>
                    <button type="button" aria-label={`${t.removeAttachment}: ${f.name}`} onClick={() => { discardDoc(f.id); unattach(f.id); }}
                      className="grid h-7 w-7 place-items-center rounded-full text-muted transition-colors hover:bg-surface hover:text-text"><X aria-hidden className="h-3.5 w-3.5" /></button>
                  </li>
                ))}
                {uploading && <li className="flex min-h-8 items-center px-2 text-[0.8125rem] text-muted">{t.uploading}</li>}
              </ul>
            )}
            {about && (
              <div className="mb-1.5 space-y-1.5 px-0.5">
                <p className="flex items-center gap-2 rounded-full bg-info-soft py-0.5 ps-3 pe-1 text-[0.875rem] font-semibold text-info">
                  <span className="min-w-0 flex-1 truncate">{t.askingAbout}: {about.label}</span>
                  <button type="button" aria-label={t.removeAttachment} onClick={() => setAbout(null)}
                    className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-surface"><X aria-hidden className="h-3.5 w-3.5" /></button></p>
                {turns.length === 0 && (
                  <div className="flex flex-wrap gap-1.5">
                    {[t.qExplainThis, t.qIsThisNormal, t.qWhatShouldIDo].map((q) => (
                      <button key={q} type="button" onClick={() => send(q)}
                        className="min-h-9 rounded-full border border-border-input bg-surface px-3 text-[0.875rem] font-semibold transition-colors hover:bg-surface-2">{q}</button>))}
                  </div>
                )}
              </div>
            )}
            {attachErr && <p role="alert" className="mb-1 px-1 text-[0.875rem] font-semibold text-danger">{attachErr}</p>}
            {flagged?.issue && (
              <div className="mb-1.5 px-0.5">
                <ImageCheckBanner issue={flagged.issue}
                  onSend={() => setFiles((cur) => cur.map((f) => (f.id === flagged.id ? { ...f, issue: null } : f)))}
                  onRetake={(f) => { discardDoc(flagged.id); unattach(flagged.id); attach([f]); }} />
              </div>
            )}
            {!(live.active === "talk" || live.active === "flash") && <GeminiLiveStatus live={live} />}
            <ActionCard a={voice.actions} className="mb-1.5" />
            <HeardConfirm v={voice} className="mb-1.5" />
            {(voice.state === "listening" || voice.state === "transcribing") && (
              <div role="status" aria-live="polite" className="pop-in voice-active-ring mb-1.5 flex items-center justify-between gap-2 rounded-[14px] border border-brand/35 bg-brand-soft/45 px-3 py-1.5">
                <div className="flex min-w-0 items-center gap-2">
                  {voice.state === "listening" ? (
                    <>
                      <Waveform levels={voice.levels} className="w-24 shrink-0" />
                      <span className="truncate text-[0.875rem] font-semibold text-text">
                        {voice.interim || (voice.quietMic ? t.askSpeakALittleCloser : t.listening)}
                      </span>
                    </>
                  ) : (
                    <span className="flex items-center gap-2 text-[0.875rem] font-semibold text-brand">
                      <Simmer />{t.uxProcessing}
                    </span>
                  )}
                </div>
                <span className="hidden shrink-0 rounded-full bg-surface/80 px-2 py-0.5 text-[0.7rem] font-semibold text-muted sm:inline">
                  {t.askAltMEsc}
                </span>
              </div>
            )}
            {(voice.notice || commands.notice) && <p aria-live="polite" className="px-1 pb-1 text-[0.875rem] font-semibold text-text">{voice.notice || commands.notice}</p>}
            {bargeInHint && (
              <div role="status" aria-live="polite" className="pop-in mb-1.5 flex items-center justify-between gap-2 rounded-[14px] border border-brand/35 bg-gradient-to-r from-brand-soft/85 via-brand-soft/60 to-surface/90 px-3 py-2 text-[0.8125rem] font-semibold text-brand shadow-sm backdrop-blur-sm">
                <div className="flex items-center gap-2.5">
                  <span aria-hidden className="relative flex h-2.5 w-2.5 shrink-0">
                    <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-brand opacity-75" />
                    <span className="relative inline-flex h-2.5 w-2.5 rounded-full bg-brand" />
                  </span>
                  <span>{bargeInHint}</span>
                </div>
                <span aria-hidden className="eq-bars shrink-0 text-brand/80">
                  <span /><span /><span /><span />
                </span>
              </div>
            )}
            {voice.error && <div className="flex justify-center pb-1"><VoiceError v={voice} /></div>}
            {speech.speaking && (
              <div role="status" aria-live="polite" className="pop-in voice-active-ring mb-1.5 space-y-1.5 rounded-[14px] border border-brand/35 bg-brand-soft/60 px-3 py-1.5 text-[0.8125rem]">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex min-w-0 items-center gap-2">
                    <span aria-hidden className="eq-bars shrink-0 text-brand">
                      <span /><span /><span /><span /><span />
                    </span>
                    <span className="truncate font-semibold text-brand">
                      {t.askSpeakingAloud}{speech.gender ? ` · ${speech.gender === "male" ? "Male" : "Female"}` : ""}
                    </span>
                    {speech.engine && (
                      <span className="hidden truncate rounded-full bg-surface/80 px-2 py-0.5 text-[0.75rem] text-muted sm:inline">
                        {speech.engine}
                      </span>
                    )}
                  </div>
                  <div className="flex shrink-0 items-center gap-1.5">
                    <button type="button" onClick={toggleCaptions} aria-pressed={captionsOn}
                      aria-label={captionsOn ? t.askHideLiveCaptions : t.askShowLiveCaptions}
                      title={captionsOn ? t.askLiveCaptionsOn : t.askLiveCaptionsOff}
                      className={`grid h-7 w-7 place-items-center rounded-full transition-colors ${captionsOn ? "bg-brand text-brand-ink" : "bg-surface/80 text-muted hover:bg-surface hover:text-text"}`}>
                      <Captions aria-hidden className="h-3.5 w-3.5" />
                    </button>
                    <button type="button" onClick={toggleCues} aria-pressed={cuesOn}
                      aria-label={cuesOn ? t.askMuteVoiceAudioChimes : t.askEnableVoiceAudioChimes}
                      title={cuesOn ? t.askAudioCuesOn : t.askAudioCuesMuted}
                      className="grid h-7 w-7 place-items-center rounded-full bg-surface/80 text-muted transition-colors hover:bg-surface hover:text-text">
                      {cuesOn ? <Volume2 aria-hidden className="h-3.5 w-3.5" /> : <VolumeX aria-hidden className="h-3.5 w-3.5" />}
                    </button>
                    <button type="button" onClick={stopSpeaking}
                      className="inline-flex h-7 items-center gap-1 rounded-full bg-surface px-2.5 text-[0.75rem] font-semibold text-text shadow-[var(--rim)] transition-colors hover:bg-surface-2">
                      <Square aria-hidden className="h-2.5 w-2.5 fill-current" />{t.stop}
                    </button>
                  </div>
                </div>
                {captionsOn && speech.caption && (
                  <div className="space-y-1 border-t border-brand/20 pt-1">
                    <p className="line-clamp-2 text-[0.8125rem] font-medium leading-snug text-text">
                      {speech.caption}
                    </p>
                    <div aria-hidden className="h-1 w-full overflow-hidden rounded-full bg-surface/70">
                      <div className="caption-progress h-full w-full rounded-full bg-brand"
                        style={{ transform: `scaleX(${Math.max(0.04, speech.progress ?? 0)})` }} />
                    </div>
                  </div>
                )}
              </div>
            )}

            {live.active === "talk" || live.active === "flash" ? (
              <div className="flex items-center justify-between gap-2.5 px-1 py-1">
                <div className="flex min-w-0 flex-1 items-center gap-2.5">
                  <span className="grid h-9 w-9 shrink-0 place-items-center rounded-full bg-brand-soft text-brand">
                    <span aria-hidden className="eq-bars text-brand"><span /><span /><span /></span>
                  </span>
                  <div className="min-w-0 flex-1">
                    <p className="truncate text-[0.875rem] font-semibold text-text">
                      {live.heard || (live.processing ? t.uxProcessing : t.uxListening)}
                    </p>
                    {live.err && <p className="truncate text-[0.75rem] text-danger">{live.err}</p>}
                  </div>
                </div>
                <button type="button" onClick={live.stop} aria-label={t.stop}
                  className="inline-flex h-9 shrink-0 items-center gap-1.5 rounded-full bg-danger-soft px-3.5 text-[0.8125rem] font-semibold text-danger transition-colors hover:bg-danger/20">
                  <Square aria-hidden className="h-3 w-3 fill-current" />{t.stop}
                </button>
              </div>
            ) : (
              <>
            {/* One row, as in the previews: + (a photo, a file or a saved record), the message, then talk and send */}
            <div className="ask-row">
              <button type="button" onClick={() => setPickerOpen(true)} aria-haspopup="dialog" className="ask-plus"
                title={rt("recPlus", "Add a photo or a saved record")} aria-label={rt("recPlus", "Add a photo or a saved record")}>
                <Plus aria-hidden className="h-5 w-5" /></button>
              <input ref={fileInput} id="ask-attach" name="attachments" type="file" multiple accept="image/*,application/pdf" className="sr-only"
                tabIndex={-1} aria-hidden disabled={files.length >= MAX_FILES}
                onChange={(e) => { const l = Array.from(e.target.files ?? []); e.target.value = ""; if (l.length) attach(l); }} />
              <div className="ask-field">
                <label htmlFor="ask-text" className="sr-only">{t.askPlaceholder}</label>
                <textarea id="ask-text" name="prompt" ref={box} rows={1} value={text} onChange={(e) => setText(e.target.value)} placeholder={askPh}
                  maxLength={4000}
                  className="ask-prompt w-full min-h-[28px] max-h-[140px] resize-none bg-transparent px-0 py-0.5 text-[1rem] leading-snug text-text placeholder:text-muted focus:outline-none"
                  onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); send(text); } }}
                  onPaste={(e) => { const l = Array.from(e.clipboardData.files); if (l.length) { e.preventDefault(); attach(l); } }} />
                {text.length > 240 && (
                  <span className={`hidden self-end text-[0.7rem] font-medium sm:inline ${text.length > 3600 ? "text-warn" : "text-muted"}`}>
                    {text.length}/4000
                  </span>
                )}
                {text.trim().length > 0 && (
                  <button type="button" onClick={() => { setText(""); box.current?.focus(); }} aria-label={t.askClearText} title={t.askClearText}
                    className="grid h-8 w-8 shrink-0 place-items-center self-end rounded-full text-muted transition-colors hover:bg-surface-2 hover:text-text">
                    <X aria-hidden className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
                <button type="button"
                  onClick={() => live.active === "talk" || live.active === "flash" ? live.stop() : live.start("talk")}
                  aria-label={live.active === "talk" || live.active === "flash" ? t.stop : t.liveTalk}
                  aria-pressed={live.active === "talk" || live.active === "flash"}
                  title={t.liveTalk}
                  className="shrink-0 rounded-full">
                  <VoiceWell state={live.active === "talk" || live.active === "flash" ? "listening" : "idle"} className="h-9 w-9">
                    {live.active === "talk" || live.active === "flash" ? <span className="h-3 w-3 rounded-sm bg-current" /> : <MicIcon />}
                  </VoiceWell>
                </button>
                {busy ? (
                  <button type="button" onClick={stop} aria-label={t.stopAnswer} title={t.stopAnswer}
                    className="ask-send is-stop">
                    <Square aria-hidden className="h-3.5 w-3.5 fill-current" /></button>
                ) : (
                  <button type="submit" disabled={uploading || !!flagged || (!text.trim() && !files.length)} aria-label={t.send}
                    className="ask-send">
                    <SendHorizonal aria-hidden className="h-4 w-4" /></button>
                )}
            </div>
              </>
            )}

            
            <Sheet open={moreOpen} onClose={() => setMoreOpen(false)} title={t.askChatOptions}>
              <div className="space-y-3">
                <GeminiLiveButtons live={live} />
                <p className="text-sm text-muted">{t.askLiveVoiceOptionsLive}</p>
              </div>
            </Sheet>
          </div>
        </form>
    </div>
  );
}

/** Thinking: three katoris simmering in turn. */
function Simmer() {
  return (
    <span aria-hidden className="simmer flex shrink-0 gap-1.5"><span /><span /><span /></span>
  );
}

function MicIcon() {
  return <svg aria-hidden viewBox="0 0 24 24" className="h-6 w-6" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><rect x="9" y="2" width="6" height="12" rx="3" /><path d="M19 10v1a7 7 0 0 1-14 0v-1M12 18v4" /></svg>;
}

export default function Ask() {
  return <Suspense><AskInner /></Suspense>;
}

/** Puts the chat's header into the app's one top bar (#stage-top-slot in Shell), so Ask has a single bar. Where the
 *  shell has no slot (the framed phone preview) the header stays in the page. */
function InTopBar({ className, children }: { className: string; children: ReactNode }) {
  const [slot, setSlot] = useState<HTMLElement | null>(null);
  const [missing, setMissing] = useState(false);
  useEffect(() => {
    const el = document.getElementById("stage-top-slot");
    if (el) setSlot(el); else setMissing(true);
  }, []);
  if (slot) return createPortal(<div className={className}>{children}</div>, slot);
  return missing ? <div className={className}>{children}</div> : null;
}
