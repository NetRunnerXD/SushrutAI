"use client";

import { Download, FileText, RotateCw, X } from "lucide-react";
import { useEffect, useId, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { API, apiRoot, authFetch } from "@/lib/api";
import { useI18n } from "@/lib/i18n";

/* PDFs open in a preview first; Download saves the same file. Any button calls previewPdf(path, name) and the one
   PdfPreviewHost (mounted by the Shell) shows it. The server answers `${path}/preview` with the pages drawn as
   pictures and the PDF itself, so the pages show like the patient card does, the same on every browser (no PDF
   viewer needed, no viewer toolbar). */

const EVENT = "sushrut:pdf-preview";
type Req = { path: string; name: string; title?: string };

export function previewPdf(path: string, name: string, title?: string) {
  window.dispatchEvent(new CustomEvent<Req>(EVENT, { detail: { path, name, title } }));
}

/* Why it failed, in words the person can act on: the server's own reason (consent, too many requests), or that it
   can't be reached at all. */
async function failure(r: Response | null, t: any): Promise<string> {
  if (!r) {
    // The request never got an answer. If the server is up, something in the browser stopped it (an ad or privacy
    // blocker, usually): say that, not "server down".
    const up = await fetch(`${apiRoot()}/healthz`, { cache: "no-store" }).then((h) => h.ok, () => false);
    return up
      ? (t.pdfBlocked ?? "Your browser stopped the download. If you use an ad or privacy blocker, allow this site in it, then try again.")
      : (t.pdfOffline ?? "Can't reach the SushrutAI server. Check that it is running, then try again.");
  }
  if (r.status === 429) return t.pdfBusy ?? "Too many requests just now. Wait a minute, then try again.";
  const detail = await r.json().then((j) => (typeof j?.detail === "string" ? j.detail : ""), () => "");
  return detail ? `${t.pdfFailed ?? "Couldn't load the report."} ${detail}` : `${t.pdfFailed ?? "Couldn't load the report."} (${r.status})`;
}

export function PdfPreviewHost() {
  const { t: tt } = useI18n();
  const t = tt as any;
  const [req, setReq] = useState<Req | null>(null);
  const [url, setUrl] = useState<string | null>(null);
  const [pages, setPages] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [root, setRoot] = useState<HTMLElement | null>(null);
  const ref = useRef<HTMLDivElement>(null);
  const titleId = useId();

  useEffect(() => {
    setRoot(document.body);
    const on = (e: Event) => setReq((e as CustomEvent<Req>).detail);
    window.addEventListener(EVENT, on);
    return () => window.removeEventListener(EVENT, on);
  }, []);

  // fetch the file (it needs the sign-in header, so it can't be a plain link)
  useEffect(() => {
    if (!req) return;
    let u = "";
    let live = true;
    setUrl(null); setPages([]); setError(null);
    (async () => {
      let r: Response | null = null;
      try { r = await authFetch(`${API}${req.path}/preview`); } catch { /* the server can't be reached */ }
      if (!r || !r.ok) { const why = await failure(r, t); if (live) setError(why); return; }
      const j: { pages: string[]; pdf: string } = await r.json();
      if (!live) return;
      const bytes = Uint8Array.from(atob(j.pdf), (c) => c.charCodeAt(0));
      u = URL.createObjectURL(new Blob([bytes], { type: "application/pdf" }));
      setPages(j.pages.map((p) => `data:image/png;base64,${p}`));
      setUrl(u);
    })();
    return () => { live = false; if (u) URL.revokeObjectURL(u); };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- t only words the message
  }, [req, attempt]);

  // Esc closes, focus stays inside, and goes back to the button that opened it
  useEffect(() => {
    if (!req) return;
    const prev = document.activeElement as HTMLElement | null;
    ref.current?.querySelector<HTMLElement>("[data-autofocus]")?.focus();
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") { e.preventDefault(); setReq(null); }
      if (e.key === "Tab") {
        const f = Array.from(ref.current?.querySelectorAll<HTMLElement>("a[href],button:not([disabled]),iframe") ?? []);
        if (!f.length) return;
        const first = f[0], last = f[f.length - 1];
        if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
        else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
      }
    };
    document.addEventListener("keydown", onKey);
    document.body.style.overflow = "hidden";
    return () => { document.removeEventListener("keydown", onKey); document.body.style.overflow = ""; prev?.focus(); };
  }, [req]);

  if (!req || !root) return null;
  const save = () => {
    if (!url) return;
    const a = document.createElement("a");
    a.href = url; a.download = req.name; a.click();
  };
  const title = req.title ?? t.pdfReportTitle ?? "Medical report";

  return createPortal(
    <div className="fixed inset-0 z-50 flex items-stretch justify-center sm:items-center sm:p-6" role="presentation">
      <div className="sheet-scrim absolute inset-0 bg-[rgb(12_16_20/60%)]" onClick={() => setReq(null)} aria-hidden />
      <div ref={ref} role="dialog" aria-modal="true" aria-labelledby={titleId}
        className="sheet-in relative z-10 flex h-[100dvh] w-full flex-col gap-3 bg-surface p-3 shadow-[var(--rim),var(--e3)] sm:h-[min(92dvh,60rem)] sm:max-w-5xl sm:rounded-[22px] sm:border sm:border-border sm:p-4">
        <header className="flex flex-wrap items-center gap-2 sm:gap-3">
          <span aria-hidden className="grid h-11 w-11 shrink-0 place-items-center rounded-full bg-brand-soft text-brand"><FileText className="h-5 w-5" /></span>
          <div className="min-w-0 flex-1">
            <p id={titleId} role="heading" aria-level={2} className="truncate text-[1.125rem] font-bold">{title}</p>
            <p className="truncate text-[0.8125rem] text-muted">{req.name}</p>
          </div>
          <div className="flex items-center gap-2">
            <button type="button" onClick={save} disabled={!url}
              className="inline-flex min-h-11 min-w-11 items-center justify-center gap-1.5 rounded-full bg-brand px-3 font-semibold text-brand-ink disabled:opacity-50 sm:px-4">
              <Download aria-hidden className="h-4 w-4" /><span className="max-sm:sr-only">{t.downloadPdf ?? "Download"}</span></button>
            <button type="button" onClick={() => setReq(null)} aria-label={t.close} data-autofocus
              className="grid h-11 w-11 shrink-0 place-items-center rounded-full bg-surface-2 hover:bg-border"><X aria-hidden className="h-5 w-5" /></button>
          </div>
        </header>
        <div className="relative min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-[14px] bg-surface-2 shadow-[var(--well)]">
          {error ? (
            <div role="alert" className="grid h-full place-items-center p-6 text-center">
              <div className="flex max-w-sm flex-col items-center gap-4">
                <p className="text-danger">{error}</p>
                <button type="button" onClick={() => setAttempt((n) => n + 1)}
                  className="inline-flex min-h-11 items-center gap-1.5 rounded-full border-[1.5px] border-border-input bg-surface px-4 font-semibold">
                  <RotateCw aria-hidden className="h-4 w-4" />{t.tryAgain ?? "Try again"}</button>
              </div>
            </div>
          ) : !url ? (
            <p role="status" className="grid h-full place-items-center p-6 text-center text-muted">
              <span className="flex flex-col items-center gap-3"><span className="skeleton h-40 w-32 rounded-[10px]" />{t.pdfPreparing ?? "Preparing your report…"}</span></p>
          ) : (
            // the pages as pictures, framed like the patient card
            <ol className="flex flex-col items-center gap-4 p-3 sm:gap-6 sm:p-6">
              {pages.map((src, i) => (
                <li key={i} className="w-full max-w-[720px]">
                  {/* eslint-disable-next-line @next/next/no-img-element */}
                  <img src={src} alt={`${title}, ${t.pdfPage ?? "page"} ${i + 1} / ${pages.length}`}
                    className="block w-full rounded-[20px] bg-white shadow-[var(--e2)]" />
                </li>
              ))}
            </ol>
          )}
        </div>
      </div>
    </div>,
    root,
  );
}
