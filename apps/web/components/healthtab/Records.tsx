"use client";

import { Activity, Camera, Check, ChevronRight, FileText, FlaskConical, FolderOpen, NotebookPen, Pill, ScanLine, Share2,
  Sparkles, Syringe, Trash2, UploadCloud, UserRound, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { discardDoc, ImageCheckBanner, READER_HREF, uploadDoc, type ImageIssue, type UploadResult } from "@/components/ImageCheck";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { formatChatDate } from "@/lib/safe";
import { loadPapers, type Paper } from "@/lib/healthtab";
import { useWords } from "./words";

/* Records: one Add button each for a prescription, a lab report and an X-ray or scan (the person says which, nothing is
   guessed), filter chips, "My papers" (a new report reads in its own row, then opens its readout), and the links to share
   with a doctor, vaccines and check-ups, and what Sushrut knows about me. Under them, the health story the tab
   had before. */

type Filter = "all" | "prescription" | "lab" | "scan";
type PaperKind = Paper["kind"];
// "wrong": a lab report with no test results on it, so it was probably another kind of paper
type Pending = { state: "sending" | "reading" | "failed" | "wrong"; msg?: string; file: File; kind: PaperKind; started: number; id?: string };
const KIND_ICON: Record<Paper["kind"], LucideIcon> = { lab: FlaskConical, prescription: FileText, scan: ScanLine };

const ADD_KINDS: { kind: PaperKind; icon: LucideIcon; label: "addRx" | "addLab" | "addScan" }[] = [
  { kind: "prescription", icon: FileText, label: "addRx" },
  { kind: "lab", icon: FlaskConical, label: "addLab" },
  { kind: "scan", icon: ScanLine, label: "addScan" },
];
/** What the server files each kind under (its reader and its place in "My papers" follow from this). */
const DOC_KIND: Record<PaperKind, string> = { prescription: "prescription", lab: "lab_report", scan: "xray" };

/** One button per kind of paper: the person says what it is, so the right reader opens every time. */
export function AddCard({ onFile, disabled }: { onFile: (f: File, kind: PaperKind) => void; disabled?: boolean }) {
  const { t } = useI18n();
  const h = t.htab;
  const [open, setOpen] = useState<PaperKind | null>(null);
  const kind = useRef<PaperKind>("prescription");
  const cam = useRef<HTMLInputElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const wrap = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const off = (e: MouseEvent) => { if (!wrap.current?.contains(e.target as Node)) setOpen(null); };
    const esc = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      setOpen(null);
      wrap.current?.querySelector<HTMLElement>('[aria-expanded="true"]')?.focus();
    };
    document.addEventListener("pointerdown", off); document.addEventListener("keydown", esc);
    return () => { document.removeEventListener("pointerdown", off); document.removeEventListener("keydown", esc); };
  }, [open]);
  const take = (e: React.ChangeEvent<HTMLInputElement>) => {
    const f = e.target.files?.[0]; e.target.value = ""; setOpen(null);
    if (f) onFile(f, kind.current);
  };
  return (
    <section className="ht-addwrap" ref={wrap} aria-labelledby="ht-add-h">
      <h2 id="ht-add-h" className="ht-kicker">{h.addPaper}</h2>
      <div className="ht-kinds">
        {ADD_KINDS.map(({ kind: k, icon: Icon, label }) => (
          <div key={k} className="ht-kindwrap">
            <button type="button" className="ht-card ht-kind" disabled={disabled} aria-haspopup="menu" aria-expanded={open === k}
              onClick={() => { kind.current = k; setOpen((o) => (o === k ? null : k)); }}>
              <span className="ht-kind-ico" aria-hidden><Icon /></span>{h[label]}
            </button>
            {open === k && (
              <div className="ht-menu" role="menu" aria-label={h[label]}>
                <button type="button" role="menuitem" autoFocus onClick={() => cam.current?.click()}><Camera aria-hidden />{h.takePhoto}</button>
                <button type="button" role="menuitem" onClick={() => file.current?.click()}><FolderOpen aria-hidden />{h.chooseFile}</button>
              </div>
            )}
          </div>
        ))}
      </div>
      <input ref={cam} type="file" accept="image/*" capture="environment" hidden onChange={take} />
      <input ref={file} type="file" accept="image/*,application/pdf" hidden onChange={take} />
    </section>
  );
}

function PaperRow({ p, open, onOpen, onDelete }: {
  p: Paper; open: boolean; onOpen: (p: Paper, el: HTMLElement) => void; onDelete: (p: Paper) => Promise<void>;
}) {
  const { t } = useI18n();
  const { h, paper } = useWords();
  const words = paper(p);
  const [ask, setAsk] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const bin = useRef<HTMLButtonElement>(null);
  const Icon = KIND_ICON[p.kind];
  if (ask) {
    const cancel = () => { setAsk(false); setErr(null); requestAnimationFrame(() => bin.current?.focus()); };
    return (
      <div className="ht-paper is-asking" role="alertdialog" aria-labelledby={`del-${p.id}`} aria-describedby={`delb-${p.id}`}
        onKeyDown={(e) => { if (e.key === "Escape" && !busy) cancel(); }}>
        <span className="ht-paper-ico" aria-hidden><Trash2 /></span>
        <span className="min-w-0 flex-1">
          <span className="ht-paper-title" id={`del-${p.id}`}>{h.delAsk} {words.title}</span>
          <span className="ht-paper-sub" id={`delb-${p.id}`}>{p.kind === "lab" ? h.delLab : p.kind === "prescription" ? h.delRx : h.delScan}</span>
          {err && <span className="ht-del-err" role="alert">{err}</span>}
        </span>
        <span className="ht-newacts">
          <button type="button" className="ht-del-yes" disabled={busy}
            onClick={async () => { setBusy(true); setErr(null); try { await onDelete(p); } catch (e: any) { setErr(e.message); setBusy(false); } }}>{t.delete}</button>
          <button type="button" className="ht-link" autoFocus disabled={busy} onClick={cancel}>{t.cancel}</button>
        </span>
      </div>
    );
  }
  const inner = (
    <>
      <span className="ht-paper-ico" aria-hidden><Icon /></span>
      <span className="min-w-0 flex-1">
        <span className="ht-paper-title">{words.title}{p.place && <><span className="ht-sep" aria-hidden>·</span>{p.place}</>}</span>
        <span className="ht-paper-sub">{words.sub}</span>
      </span>
      {p.status && words.status && <span className="ht-chip" data-tone={p.status.tone}>{words.status}</span>}
    </>
  );
  return (
    <div className="ht-paperrow">
      {p.kind === "lab"
        ? <button type="button" className={`ht-paper ${open ? "is-open" : ""}`} data-paper={p.id} aria-haspopup="dialog" aria-expanded={open}
            onClick={(e) => onOpen(p, e.currentTarget)}>{inner}</button>
        : <Link href={p.kind === "prescription" && p.href ? `${p.href}&from=health` : p.href ?? "#"} className="ht-paper" data-paper={p.id}>{inner}</Link>}
      <button ref={bin} type="button" className="ht-bin" aria-label={`${t.delete}: ${words.title}, ${words.sub}`} onClick={() => setAsk(true)}><Trash2 aria-hidden /></button>
    </div>
  );
}

export function Papers({ refresh, openId, onOpen, onRead, onDeleted }: {
  refresh: number; openId: string | null; onOpen: (p: Paper, el: HTMLElement) => void; onRead: (docId: string) => void;
  onDeleted: (docId: string) => void;
}) {
  const { t } = useI18n();
  const h = t.htab;
  const router = useRouter();
  const [papers, setPapers] = useState<Paper[] | null>(null);
  const [filter, setFilter] = useState<Filter>("all");
  const [pending, setPending] = useState<Pending | null>(null);
  const [check, setCheck] = useState<{ u: UploadResult; issue: ImageIssue; f: File; kind: PaperKind } | null>(null);
  const [pct, setPct] = useState(0);
  const reload = () => loadPapers().then(setPapers).catch(() => setPapers([]));
  useEffect(() => { reload(); }, [refresh]);
  useEffect(() => {
    if (pending?.state !== "reading" && pending?.state !== "sending") return;
    // the read is one request: the bar moves on an estimate and fills when the answer comes
    const id = setInterval(() => setPct(Math.min(0.92, 1 - Math.exp(-(Date.now() - pending.started) / 7000))), 120);
    return () => clearInterval(id);
  }, [pending]);
  const working = pending?.state === "reading" || pending?.state === "sending";

  // The reader follows what the person chose, never the server's guess at what the picture is.
  const read = async (id: string, f: File, kind: PaperKind) => {
    if (kind === "prescription") { router.push(`${READER_HREF.prescription(id)}&from=health`); return; }
    if (kind === "scan") { router.push(`/health?tab=images&doc=${id}`); return; }
    setPending({ state: "reading", file: f, kind, started: Date.now(), id }); setPct(0);
    try {
      const r = await api<{ results?: unknown[] }>("/reports/parse", { method: "POST", body: JSON.stringify({ document_id: id }) });
      if (!r.results?.length) { setPending({ state: "wrong", file: f, kind, started: Date.now(), id }); return; }
      setPct(1);
      await new Promise((r) => setTimeout(r, 350));
      const list = await loadPapers();
      setPapers(list); setPending(null);
      onRead(id);
    } catch (e: any) {
      setPending({ state: "failed", msg: e.message, file: f, kind, started: Date.now(), id });
      reload();
    }
  };
  const onFile = async (f: File, kind: PaperKind) => {
    setCheck(null);
    setPending({ state: "sending", file: f, kind, started: Date.now() }); setPct(0);
    try {
      const u = await uploadDoc(f, DOC_KIND[kind]);
      // "not health-related" is another guess about what the picture is, so it is never asked. X-rays and scans are
      // dark and soft by nature: only a picture too small to read is worth a question there.
      if (u.issue && u.issue !== "not_health" && (kind !== "scan" || u.issue === "too_small")) { setPending(null); setCheck({ u, issue: u.issue, f, kind }); return; }
      await read(u.id, f, kind);
    } catch (e: any) { setPending({ state: "failed", msg: e.message, file: f, kind, started: Date.now() }); }
  };
  // Filed as the wrong kind: send it again as the right one, so it is also listed correctly in "My papers"
  const readAs = (p: Pending, kind: PaperKind) => { if (p.id) discardDoc(p.id); onFile(p.file, kind); };

  const remove = async (p: Paper) => {
    await api(`/reports/${p.id}`, { method: "DELETE" });
    setPapers((l) => (l ?? []).filter((x) => x.id !== p.id));
    onDeleted(p.id);
    window.dispatchEvent(new Event("sushrut:data-changed"));  // the numbers and the health story drop what came from it
  };

  const shown = (papers ?? []).filter((p) => (filter === "all" || p.kind === filter) && p.id !== pending?.id);
  const chips: [Filter, string][] = [["all", h.all], ["prescription", h.prescriptions], ["lab", h.labReports], ["scan", h.scans]];
  return (
    <>
      <AddCard onFile={onFile} disabled={working} />
      {check && (
        <ImageCheckBanner issue={check.issue}
          onSend={() => { const c = check; setCheck(null); read(c.u.id, c.f, c.kind); }}
          onRetake={(f) => { discardDoc(check.u.id); onFile(f, check.kind); }} />
      )}
      <div className="ht-filters" role="group" aria-label={h.myPapers}>
        {chips.map(([k, label]) => (
          <button key={k} type="button" className="ht-filter" aria-pressed={filter === k} onClick={() => setFilter(k)}>
            {filter === k && <Check aria-hidden />}{label}
          </button>
        ))}
      </div>
      <section aria-labelledby="ht-papers-h" className="ht-papers">
        <h2 id="ht-papers-h" className="ht-kicker">{h.myPapers}</h2>
        {papers === null ? <div className="skeleton h-40 rounded-[18px]" aria-busy="true" /> : (
          <div className="ht-card ht-paperlist">
            {pending && (
              <div className="ht-paper is-new" aria-live="polite">
                <span className="ht-paper-ico" aria-hidden><UploadCloud /></span>
                <span className="min-w-0 flex-1">
                  <span className="ht-paper-title">{pending.state === "sending" ? h.sending : pending.state === "reading" ? h.reading : pending.state === "wrong" ? h.noResults : h.readFailed}</span>
                  {working
                    ? <span className="ht-progress" role="progressbar" aria-valuenow={Math.round(pct * 100)} aria-valuemin={0} aria-valuemax={100}><span style={{ width: `${pct * 100}%` }} /></span>
                    : pending.msg && <span className="ht-paper-sub">{pending.msg}</span>}
                </span>
                {!working && (
                  <span className="ht-newacts">
                    {pending.state === "failed" && <button type="button" className="ht-link"
                      onClick={() => (pending.id ? read(pending.id, pending.file, pending.kind) : onFile(pending.file, pending.kind))}>{h.tryAgain}</button>}
                    {pending.state === "wrong" && <>
                      <button type="button" className="ht-link" onClick={() => readAs(pending, "prescription")}>{t.kindReadAsRx}</button>
                      <button type="button" className="ht-link" onClick={() => readAs(pending, "scan")}>{t.kindReadAsScan}</button>
                    </>}
                    <button type="button" className="ht-link" onClick={() => { if (pending.id) discardDoc(pending.id); setPending(null); setTimeout(reload, 400); }}>{h.remove}</button>
                  </span>
                )}
              </div>
            )}
            {shown.map((p) => <PaperRow key={p.id} p={p} open={openId === p.id} onOpen={onOpen} onDelete={remove} />)}
            {!shown.length && !pending && <p className="ht-empty">{h.noPapers}</p>}
          </div>
        )}
        <Link href="/health?tab=library" className="ht-more">{h.allPapers}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
      </section>
    </>
  );
}

export function MoreLinks({ visitOpen, onVisit, knowsOpen, onKnows }: {
  visitOpen: boolean; onVisit: (el: HTMLElement) => void; knowsOpen: boolean; onKnows: (el: HTMLElement) => void;
}) {
  const { t } = useI18n();
  const h = t.htab;
  const [due, setDue] = useState<number | null>(null);
  useEffect(() => {
    api<any>("/me/care-schedule").then((r) => {
      const y = new Date().getFullYear();
      setDue((r.items ?? []).filter((i: any) => i.status !== "done" && (!i.due_by || new Date(i.due_by).getFullYear() <= y)).length);
    }).catch(() => setDue(null));
  }, []);
  const vsub = due ? (due === 1 ? h.vaccinesOneDue : fill(h.vaccinesDue, { n: due })) : h.vaccinesNone;
  return (
    <nav className="ht-card ht-links" aria-label={t.healthMore}>
      <button type="button" className={`ht-linkrow ${visitOpen ? "is-open" : ""}`} aria-haspopup="dialog" aria-expanded={visitOpen}
        onClick={(e) => onVisit(e.currentTarget)}>
        <Share2 aria-hidden className="ht-linkrow-ico" />
        <span className="min-w-0 flex-1"><span className="ht-linkrow-title">{h.shareDoctor}</span><span className="ht-linkrow-sub">{h.shareDoctorSub}</span></span>
        <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
      </button>
      <Link href="/me/care" className="ht-linkrow">
        <Syringe aria-hidden className="ht-linkrow-ico" />
        <span className="min-w-0 flex-1"><span className="ht-linkrow-title">{h.vaccines}</span><span className="ht-linkrow-sub">{vsub}</span></span>
        <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
      </Link>
      <button type="button" className={`ht-linkrow ${knowsOpen ? "is-open" : ""}`} aria-haspopup="dialog" aria-expanded={knowsOpen} onClick={(e) => onKnows(e.currentTarget)}>
        <Sparkles aria-hidden className="ht-linkrow-ico" />
        <span className="min-w-0 flex-1"><span className="ht-linkrow-title">{h.knows}</span><span className="ht-linkrow-sub">{h.knowsSub}</span></span>
        <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
      </button>
    </nav>
  );
}

// ---------------------------------------------------------------- my health story (kept from the earlier Health tab)
type Story = { key: string; at: number; href: string; icon: LucideIcon; title: string; sub: string };
const STORY_ICON: Record<string, LucideIcon> = { prescription: Pill, lab: FlaskConical, episode: Activity, health: NotebookPen };

export function HealthStory() {
  const { t: tt, lang } = useI18n();
  const t = tt as any;
  const [rows, setRows] = useState<Story[] | null>(null);
  useEffect(() => {
    const short = (d: string) => new Date(d).toLocaleDateString(lang === "hi" ? "hi-IN" : "en-IN", { day: "numeric", month: "short" });
    Promise.all([
      api<any[]>("/chat/sessions").catch(() => [] as any[]),
      api<any[]>("/me/timeline").catch(() => [] as any[]),
    ]).then(([chats, events]) => {
      const out: Story[] = chats.map((c: any) => ({ key: `c-${c.id}`, at: +new Date(c.updated_at), href: `/ask?session=${c.id}`, icon: UserRound,
        title: c.title ? fill(t.storyTalked, { topic: c.title }) : t.navAsk, sub: formatChatDate(c, lang) }));
      for (const [i, e] of events.filter((e: any) => e.type !== "vital").entries()) {
        out.push({ key: `e-${i}`, at: +new Date(e.at), icon: STORY_ICON[e.type] ?? FileText,
          href: e.type === "prescription" && e.id ? `/medicines/rx?id=${e.id}` : e.type === "lab" ? "/health?tab=labs" : "/health?tab=timeline",
          title: e.summary || t[`event_${e.type}`] || e.type, sub: `${t[`event_${e.type}`] ?? ""} · ${short(e.at)}` });
      }
      setRows(out.sort((a, b) => b.at - a.at).slice(0, 5));
    });
  }, [lang]); // eslint-disable-line react-hooks/exhaustive-deps
  if (rows === null || !rows.length) return null;
  return (
    <section aria-labelledby="ht-story-h" className="ht-story">
      <h2 id="ht-story-h" className="ht-kicker">{t.htab.myStory}</h2>
      <ul className="ht-card ht-rows">
        {rows.map((r) => (
          <li key={r.key}>
            <Link href={r.href} className="ht-row">
              <span className="ht-row-ico" aria-hidden><r.icon /></span>
              <span className="min-w-0 flex-1"><span className="ht-row-title">{r.title}</span><span className="ht-row-sub">{r.sub}</span></span>
              <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
            </Link>
          </li>
        ))}
      </ul>
      <Link href="/health?tab=timeline" className="ht-more">{t.seeEverything}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
    </section>
  );
}
