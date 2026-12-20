"use client";

import { Activity, Camera, Check, ChevronRight, FileText, FlaskConical, FolderOpen, NotebookPen, Pill, Plus, ScanLine, Share2,
  Sparkles, Syringe, UploadCloud, UserRound, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { discardDoc, ImageCheckBanner, READER_HREF, uploadDoc, type ImageIssue, type UploadResult } from "@/components/ImageCheck";
import { api } from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";
import { formatChatDate } from "@/lib/safe";
import { loadPapers, type Paper } from "@/lib/healthtab";

/* Records, as the Health concept video: one Add card (take a photo or choose a file; Sushrut works out what it is),
   filter chips, "My papers" (a new report reads in its own row, then opens its readout), and the links to share
   with a doctor, vaccines and check-ups, and what Sushrut knows about me. Under them, the health story the tab
   had before. */

type Filter = "all" | "prescription" | "lab" | "scan";
type Pending = { name: string; state: "reading" | "failed"; msg?: string; file?: File; started: number; id?: string };
const KIND_ICON: Record<Paper["kind"], LucideIcon> = { lab: FlaskConical, prescription: FileText, scan: ScanLine };

export function AddCard({ onFile }: { onFile: (f: File) => void }) {
  const { t } = useI18n();
  const h = t.htab;
  const [open, setOpen] = useState(false);
  const cam = useRef<HTMLInputElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const wrap = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const off = (e: MouseEvent) => { if (!wrap.current?.contains(e.target as Node)) setOpen(false); };
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape") setOpen(false); };
    document.addEventListener("pointerdown", off); document.addEventListener("keydown", esc);
    return () => { document.removeEventListener("pointerdown", off); document.removeEventListener("keydown", esc); };
  }, [open]);
  const take = (e: React.ChangeEvent<HTMLInputElement>) => { const f = e.target.files?.[0]; e.target.value = ""; setOpen(false); if (f) onFile(f); };
  return (
    <div className="ht-addwrap" ref={wrap}>
      <button type="button" className="ht-card ht-add" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
        <span className="ht-add-plus" aria-hidden><Plus /></span>
        <span className="min-w-0"><span className="ht-add-title">{h.addPaper}</span><span className="ht-add-sub">{h.addPaperHelp}</span></span>
      </button>
      {open && (
        <div className="ht-menu" role="menu">
          <button type="button" role="menuitem" onClick={() => cam.current?.click()}><Camera aria-hidden />{h.takePhoto}</button>
          <button type="button" role="menuitem" onClick={() => file.current?.click()}><FolderOpen aria-hidden />{h.chooseFile}</button>
        </div>
      )}
      <input ref={cam} type="file" accept="image/*" capture="environment" hidden onChange={take} />
      <input ref={file} type="file" accept="image/*,application/pdf" hidden onChange={take} />
    </div>
  );
}

function PaperRow({ p, open, onOpen }: { p: Paper; open: boolean; onOpen: (p: Paper, el: HTMLElement) => void }) {
  const Icon = KIND_ICON[p.kind];
  const inner = (
    <>
      <span className="ht-paper-ico" aria-hidden><Icon /></span>
      <span className="min-w-0 flex-1">
        <span className="ht-paper-title">{p.title}{p.place && <><span className="ht-sep" aria-hidden>·</span>{p.place}</>}</span>
        <span className="ht-paper-sub">{p.sub}</span>
      </span>
      {p.status && <span className="ht-chip" data-tone={p.status.tone}>{p.status.text}</span>}
    </>
  );
  if (p.kind === "lab") {
    return <button type="button" className={`ht-paper ${open ? "is-open" : ""}`} data-paper={p.id} aria-haspopup="dialog" aria-expanded={open}
      onClick={(e) => onOpen(p, e.currentTarget)}>{inner}</button>;
  }
  return <Link href={p.href ?? "#"} className="ht-paper" data-paper={p.id}>{inner}</Link>;
}

export function Papers({ refresh, openId, onOpen, onRead }: {
  refresh: number; openId: string | null; onOpen: (p: Paper, el: HTMLElement) => void; onRead: (docId: string) => void;
}) {
  const { t } = useI18n();
  const h = t.htab;
  const router = useRouter();
  const [papers, setPapers] = useState<Paper[] | null>(null);
  const [filter, setFilter] = useState<Filter>("all");
  const [pending, setPending] = useState<Pending | null>(null);
  const [check, setCheck] = useState<{ u: UploadResult; issue: ImageIssue; f: File } | null>(null);
  const [pct, setPct] = useState(0);
  const reload = () => loadPapers().then(setPapers).catch(() => setPapers([]));
  useEffect(() => { reload(); }, [refresh]);
  useEffect(() => {
    if (pending?.state !== "reading") return;
    // the read is one request: the bar moves on an estimate and fills when the answer comes
    const id = setInterval(() => setPct(Math.min(0.92, 1 - Math.exp(-(Date.now() - pending.started) / 7000))), 120);
    return () => clearInterval(id);
  }, [pending]);

  const read = async (u: UploadResult, f: File) => {
    if (u.kind === "prescription") { router.push(READER_HREF.prescription(u.id)); return; }
    if (u.kind === "scan" && u.scanType !== "ecg") { router.push(`/health?tab=images&doc=${u.id}`); return; }
    setPending({ name: f.name, state: "reading", file: f, started: Date.now(), id: u.id }); setPct(0);
    try {
      await api("/reports/parse", { method: "POST", body: JSON.stringify({ document_id: u.id }) });
      setPct(1);
      await new Promise((r) => setTimeout(r, 350));
      const list = await loadPapers();
      setPapers(list); setPending(null);
      onRead(u.id);
    } catch (e: any) {
      setPending({ name: f.name, state: "failed", msg: e.message, file: f, started: Date.now(), id: u.id });
      reload();
    }
  };
  const onFile = async (f: File) => {
    setPending({ name: f.name, state: "reading", file: f, started: Date.now() }); setPct(0);
    try {
      const u = await uploadDoc(f, "lab_report");
      if (u.issue) { setPending(null); setCheck({ u, issue: u.issue, f }); return; }
      await read(u, f);
    } catch (e: any) { setPending({ name: f.name, state: "failed", msg: e.message, file: f, started: Date.now() }); }
  };

  const shown = (papers ?? []).filter((p) => (filter === "all" || p.kind === filter) && p.id !== pending?.id);
  const chips: [Filter, string][] = [["all", h.all], ["prescription", h.prescriptions], ["lab", h.labReports], ["scan", h.scans]];
  return (
    <>
      <AddCard onFile={onFile} />
      {check && (
        <ImageCheckBanner issue={check.issue}
          onSend={() => { const c = check; setCheck(null); read(c.u, c.f); }}
          onRetake={(f) => { discardDoc(check.u.id); setCheck(null); onFile(f); }} />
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
                  <span className="ht-paper-title">{pending.state === "reading" ? h.reading : h.readFailed}</span>
                  {pending.state === "reading"
                    ? <span className="ht-progress" role="progressbar" aria-valuenow={Math.round(pct * 100)} aria-valuemin={0} aria-valuemax={100}><span style={{ width: `${pct * 100}%` }} /></span>
                    : <span className="ht-paper-sub">{pending.msg}</span>}
                </span>
                {pending.state === "failed" && (
                  <span className="ht-newacts">
                    {pending.file && <button type="button" className="ht-link"
                      onClick={() => (pending.id ? read({ id: pending.id, issue: null, kind: "lab_report", scanType: null }, pending.file!) : onFile(pending.file!))}>{h.tryAgain}</button>}
                    <button type="button" className="ht-link" onClick={() => { if (pending.id) discardDoc(pending.id); setPending(null); setTimeout(reload, 400); }}>{h.remove}</button>
                  </span>
                )}
              </div>
            )}
            {shown.map((p) => <PaperRow key={p.id} p={p} open={openId === p.id} onOpen={onOpen} />)}
            {!shown.length && !pending && <p className="ht-empty">{h.noPapers}</p>}
          </div>
        )}
        <Link href="/health?tab=library" className="ht-more">{h.allPapers}<ChevronRight aria-hidden className="rtl:-scale-x-100" /></Link>
      </section>
    </>
  );
}

export function MoreLinks({ visitOpen, onVisit }: { visitOpen: boolean; onVisit: (el: HTMLElement) => void }) {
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
      <Link href="/health?tab=status" className="ht-linkrow">
        <Sparkles aria-hidden className="ht-linkrow-ico" />
        <span className="min-w-0 flex-1"><span className="ht-linkrow-title">{h.knows}</span><span className="ht-linkrow-sub">{h.knowsSub}</span></span>
        <ChevronRight aria-hidden className="ht-row-go rtl:-scale-x-100" />
      </Link>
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
