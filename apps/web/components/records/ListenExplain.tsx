"use client";

import { Hand, Square, Volume2 } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { api } from "@/lib/api";
import { useI18n } from "@/lib/i18n";
import { startRecordExplain, type ExplainHandle } from "@/lib/recordExplainLive";
import { listenStrings } from "./listenStrings";

type Phase = "idle" | "connecting" | "speaking" | "listening" | "checking";

function speechMode(): "general" | "elderly" {
  try { return window.localStorage.getItem("sushrut.speechMode") === "elderly" ? "elderly" : "general"; }
  catch { return "general"; }
}

/** "Listen" on a checked record: Gemini 4 Live explains its checked values aloud in the person's language, and
 *  answers spoken questions about it through Sushrut's checked answer path. */
export function ListenExplain({ refId, compact = false }: { refId: string; compact?: boolean }) {
  const { lang } = useI18n();
  const s = listenStrings(lang);
  const [phase, setPhase] = useState<Phase>("idle");
  const [open, setOpen] = useState(false);
  const [caption, setCaption] = useState("");
  const [heard, setHeard] = useState("");
  const [flagged, setFlagged] = useState<string[]>([]);
  const [msg, setMsg] = useState("");
  const [alert, setAlert] = useState("");
  const handle = useRef<ExplainHandle | null>(null);
  const turnDone = useRef(true);

  const stop = () => { handle.current?.stop(); handle.current = null; setPhase("idle"); };
  useEffect(() => () => { handle.current?.stop(); }, []);

  const start = async () => {
    stop();
    setOpen(true); setCaption(""); setHeard(""); setFlagged([]); setMsg(""); setAlert("");
    try {
      const c = await api<{ active: string[] }>("/consents").catch(() => ({ active: [] as string[] }));
      if (!c.active.includes("cloud_llm_live")) {
        if (!window.confirm(s.consent)) { setOpen(false); return; }
        await api("/consents", { method: "POST", body: JSON.stringify({ purposes: ["cloud_llm_live"] }) });
      }
      setPhase("connecting");
      handle.current = await startRecordExplain({
        refs: [refId], lang, speechMode: speechMode(),
        onEvent: (ev) => {
          if (ev.type === "brief") setFlagged(ev.flagged ?? []);
          else if (ev.type === "output_transcript" && ev.text) {
            if (turnDone.current) { setCaption(""); turnDone.current = false; }
            setCaption((c) => `${c}${c && !c.endsWith(" ") ? " " : ""}${ev.text}`.slice(-1200));
            setPhase("speaking");
          } else if (ev.type === "turn_complete" || ev.type === "interrupted") {
            turnDone.current = true; setPhase("listening");
          } else if (ev.type === "final" && ev.text) setHeard(ev.text);
          else if (ev.type === "processing") setPhase("checking");
          else if (ev.type === "red_flag" && ev.text) setAlert(ev.text);
          else if (ev.type === "error") {
            setMsg(ev.code === "not_checked" ? s.notChecked : ev.message || s.failed);
            stop();
          }
        },
        onClose: (code) => {
          handle.current?.stop(); handle.current = null; setPhase("idle");
          setMsg((m) => m || (code === 4403 ? s.noConsent : code === 1000 || code === 1005 ? s.ended : s.failed));
        },
      });
    } catch (e) {
      stop();
      setMsg(e instanceof DOMException && e.name === "NotAllowedError" ? s.micBlocked : s.failed);
    }
  };

  const status = phase === "connecting" ? s.connecting : phase === "speaking" ? s.speaking
    : phase === "listening" ? s.listening : phase === "checking" ? s.checking : "";

  const button = compact
    ? "inline-flex min-h-12 items-center gap-1 rounded-full bg-surface-2 px-3 text-[0.875rem] font-semibold"
    : "btn btn-outline";

  return (
    <>
      <button type="button" aria-label={s.listenAria} onClick={phase === "idle" ? start : stop} className={button}>
        {phase === "idle" ? <Volume2 aria-hidden className="h-4 w-4" /> : <Square aria-hidden className="h-4 w-4" />}
        {phase === "idle" ? s.listen : s.stop}
      </button>
      {open && (
        <div role="region" aria-label={s.title} aria-live="polite" className="basis-full space-y-2 rounded-2xl border border-border bg-surface p-3 text-[0.9375rem]">
          {alert && <p role="alert" className="whitespace-pre-line rounded-xl bg-danger-soft p-2 font-semibold text-danger">{alert}</p>}
          {flagged.length > 0 && <p className="text-[0.8125rem]"><span className="font-semibold text-danger">{s.flagged}:</span> {flagged.join(", ")}</p>}
          {status && <p className="text-[0.8125rem] font-semibold text-muted">{status}</p>}
          {heard && <p className="text-muted">“{heard}”</p>}
          {caption && <p className="whitespace-pre-line">{caption}</p>}
          {msg && <p className="font-semibold">{msg}</p>}
          <div className="flex flex-wrap gap-2">
            {phase === "speaking" && (
              <button type="button" onClick={() => { handle.current?.interrupt(); setPhase("listening"); }} className={button}>
                <Hand aria-hidden className="h-4 w-4" />{s.ask}</button>)}
            {phase !== "idle" && (
              <button type="button" onClick={stop} className={button}><Square aria-hidden className="h-4 w-4" />{s.stop}</button>)}
          </div>
        </div>
      )}
    </>
  );
}
