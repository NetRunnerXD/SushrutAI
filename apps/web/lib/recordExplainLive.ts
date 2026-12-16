"use client";

import { API, getProfile, getTokens } from "./api";
import { createPcmPlayer, WORKLET } from "./geminiLive";

/** Events from /voice/explain (services/api/app/speech/record_explain.py). */
export type ExplainEvent = {
  type: string;
  text?: string;
  question?: string;
  message?: string;
  code?: string;
  kind?: string;
  title?: string;
  flagged?: string[];
};

export type ExplainHandle = {
  stop: () => void;
  /** Cut the spoken explanation so the person can ask a question straight away. */
  interrupt: () => void;
  level: () => number;
};

/** Gemini 4 Live explains one checked record aloud, then answers spoken questions about it. The page never sees the
 *  Gemini key, and only the record's checked values go to Google, never the photo. */
export async function startRecordExplain(opts: {
  refs: string[];
  lang: string;
  speechMode?: "general" | "elderly";
  onEvent: (ev: ExplainEvent) => void;
  onClose?: (code: number) => void;
}): Promise<ExplainHandle> {
  const tokens = getTokens();
  if (!tokens) throw new Error("Sign in first");
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: false, channelCount: 1 },
  });
  const Ctx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
  const audio = new Ctx();
  const url = URL.createObjectURL(new Blob([WORKLET], { type: "application/javascript" }));
  await audio.audioWorklet.addModule(url);
  URL.revokeObjectURL(url);
  const src = audio.createMediaStreamSource(stream);
  const node = new AudioWorkletNode(audio, "pcm-capture");
  const analyser = audio.createAnalyser();
  analyser.fftSize = 512;
  src.connect(analyser);
  src.connect(node);
  const levelBuf = new Float32Array(analyser.fftSize);

  const qs = new URLSearchParams({ token: tokens.access_token });
  const prof = getProfile()?.id;
  if (prof) qs.set("profile_id", prof);
  const ws = new WebSocket(`${API.replace(/^http/, "ws")}/voice/explain?${qs.toString()}`);
  ws.binaryType = "arraybuffer";
  const player = createPcmPlayer({ speechMode: opts.speechMode });
  let closed = false;

  ws.onopen = () => {
    ws.send(JSON.stringify({ type: "start", refs: opts.refs, lang: opts.lang, speech_mode: opts.speechMode ?? "general" }));
  };
  ws.onmessage = (e) => {
    if (e.data instanceof ArrayBuffer) { player.push(e.data); return; }
    let ev: ExplainEvent;
    try { ev = JSON.parse(e.data) as ExplainEvent; } catch { return; }
    if (ev.type === "turn_complete") player.resume();
    if (ev.type === "interrupted") { player.interrupt(); player.resume(); }
    opts.onEvent(ev);
  };
  ws.onclose = (e) => { if (!closed) opts.onClose?.(e.code); };
  // While the explanation plays, the mic stays with the page so the speaker's own voice is not sent back as a
  // question. Once it finishes, or the person taps to ask, their voice goes to Gemini.
  node.port.onmessage = (e) => {
    if (player.isPlayingOrTail(300)) return;
    if (ws.readyState === WebSocket.OPEN) ws.send(e.data as ArrayBuffer);
  };

  return {
    level: () => {
      analyser.getFloatTimeDomainData(levelBuf);
      let sum = 0;
      for (const v of levelBuf) sum += v * v;
      return Math.min(1, Math.sqrt(sum / levelBuf.length) * 6);
    },
    // Drops the rest of this spoken turn until Gemini hears the question and starts a new one.
    interrupt: () => { player.interrupt(true); },
    stop: () => {
      closed = true;
      try { if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: "stop" })); } catch { /* ignore */ }
      try { ws.close(); } catch { /* ignore */ }
      player.stop();
      stream.getTracks().forEach((t) => t.stop());
      audio.close().catch(() => {});
    },
  };
}
