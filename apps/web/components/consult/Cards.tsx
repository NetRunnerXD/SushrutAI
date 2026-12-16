"use client";
// Port of Cards.kt: the consultation's insight cards. Each is born from the answer it belongs to (a springy drop from
// the thread), starts as a one-line summary and opens in place with its details and actions. Colours say what a card
// is: sage what you told us, iris possibilities, sky the doctor, amber tests, green care, coral an emergency.
import { useState, type ReactNode } from "react";
import {
  AlertTriangle, BookOpen, Brain, CalendarPlus, Check, ChevronDown, ClipboardList, Clock, FlaskConical, Hospital, Leaf, MapPin,
  Phone, Share2, Stethoscope, User,
} from "lucide-react";
import { CardDiff } from "@/lib/engine/conversation/liveTriage";
import type { ChatTurn, ConditionDto, ConsultationSummary, DoctorCard, EmergencyCard, SourceDto, SymptomChip, TestDto, TurnCards } from "@/lib/engine/conversation/models";
import { turnCards } from "@/lib/engine/conversation/models";

export const Kinds = {
  EMERGENCY: "emergency", SYMPTOMS: "symptoms", CONDITIONS: "conditions", DOCTOR: "doctor", TESTS: "tests", PLAN: "plan",
  CARE: "care", PROHIBITED_FOOD: "prohibited_food", SOURCES: "sources",
} as const;

const sameNames = (a?: { name: string }[], b?: { name: string }[]) => !!a && !!b && a.length === b.length && a.every((x, i) => x.name === b[i].name);
const sameList = (a: string[], b?: string[]) => !!b && a.length === b.length && a.every((x, i) => x === b[i]);

/** Which cards a turn shows: each card on the turn where it first appears or changes, so the stream stays short. */
export function cardKinds(cards: TurnCards | null | undefined, before: TurnCards | null | undefined): string[] {
  if (!cards) return [];
  const out: string[] = [];
  if (cards.emergency) out.push(Kinds.EMERGENCY);
  if (cards.conditions.length && !sameNames(cards.conditions, before?.conditions)) out.push(Kinds.CONDITIONS);
  if (CardDiff.doctorNews(cards.doctor, before?.doctor ?? null)) out.push(Kinds.DOCTOR);
  if (CardDiff.testsNews(cards.tests, before?.tests ?? [])) out.push(Kinds.TESTS);
  if (cards.selfCare.length || cards.watchFor.length) out.push(Kinds.CARE);
  if (cards.prohibitedFood.length) out.push(Kinds.PROHIBITED_FOOD);
  if (cards.symptoms.length && !sameNames(cards.symptoms, before?.symptoms)) out.push(Kinds.SYMPTOMS);
  if (cards.carePlan.length && !sameList(cards.carePlan, before?.carePlan) && !cards.doctor && !before?.doctor) out.push(Kinds.PLAN);
  if (cards.sources.length) out.push(Kinds.SOURCES);
  return out;
}

/** The kinds that replace a card shown earlier (they carry a soft "Updated" mark). */
export function updatedKinds(kinds: string[], cards: TurnCards | null | undefined, before: TurnCards | null | undefined): Set<string> {
  const s = new Set<string>();
  if (!cards || !before) return s;
  if (kinds.includes(Kinds.DOCTOR) && CardDiff.isUpdate(cards, before, true)) s.add(Kinds.DOCTOR);
  if (kinds.includes(Kinds.TESTS) && CardDiff.isUpdate(cards, before, false)) s.add(Kinds.TESTS);
  return s;
}

/** Everything the consultation has worked out so far: the latest of each card (the Care board). */
export function boardOf(turns: ChatTurn[], extra?: TurnCards | null): TurnCards | null {
  const all = [...turns.map((t) => t.cards).filter((c): c is TurnCards => !!c), ...(extra ? [extra] : [])];
  if (!all.length) return null;
  const last = <T,>(f: (c: TurnCards) => T | null | undefined): T | null => { for (let i = all.length - 1; i >= 0; i--) { const v = f(all[i]); if (v != null) return v; } return null; };
  const ne = <T,>(xs: T[]) => (xs.length ? xs : null);
  const seen = new Map<string, SymptomChip>();
  for (const c of all) for (const s of c.symptoms) { seen.delete(s.name); seen.set(s.name, s); }
  return turnCards({
    emergency: all[all.length - 1].emergency,
    symptoms: [...seen.values()],
    conditions: last((c) => ne(c.conditions)) ?? [],
    doctor: last((c) => c.doctor),
    tests: last((c) => ne(c.tests)) ?? [],
    carePlan: last((c) => ne(c.carePlan)) ?? [],
    selfCare: last((c) => ne(c.selfCare)) ?? [],
    watchFor: last((c) => ne(c.watchFor)) ?? [],
    prohibitedFood: last((c) => ne(c.prohibitedFood)) ?? [],
    stagesVisited: last((c) => ne(c.stagesVisited)) ?? [],
    activeStage: last((c) => c.activeStage),
  });
}

export interface CardActions { ask: (text: string) => void; emergency: () => void }

type Look = { accent: string; icon: ReactNode; kicker: string };
function look(kind: string, cards: TurnCards): Look {
  const I = (C: typeof User) => <C size={20} aria-hidden />;
  switch (kind) {
    case Kinds.EMERGENCY: return cards.emergency?.kind === "mental_health"
      ? { accent: "var(--info)", icon: I(Brain), kicker: "You don't have to go through this alone" }
      : { accent: "var(--danger)", icon: I(AlertTriangle), kicker: "This needs urgent care" };
    case Kinds.SYMPTOMS: return { accent: "var(--brand)", icon: I(User), kicker: "What you have told me" };
    case Kinds.CONDITIONS: return { accent: "var(--iris)", icon: I(Brain), kicker: "Possibilities so far" };
    case Kinds.DOCTOR: return { accent: urgencyColor(cards.doctor?.urgency), icon: I(Stethoscope), kicker: "Doctor to see" };
    case Kinds.TESTS: return { accent: "var(--warn)", icon: I(FlaskConical), kicker: "Tests that may help" };
    case Kinds.PLAN: return { accent: "var(--ok)", icon: I(ClipboardList), kicker: "What to do next" };
    case Kinds.CARE: return { accent: "var(--ok)", icon: I(Leaf), kicker: cards.selfCare.length ? "What you can do at home" : "See a doctor urgently if" };
    case Kinds.PROHIBITED_FOOD: return { accent: "var(--warn)", icon: I(AlertTriangle), kicker: "Foods to avoid" };
    default: return { accent: "var(--muted)", icon: I(BookOpen), kicker: "Sources" };
  }
}
const urgencyColor = (u?: string) => (u === "emergency" ? "var(--danger)" : u === "priority" ? "var(--warn)" : "var(--info)");

/** The doctor's plain title: "Neurologist", never "Neurologist — DM Neurology". */
export const doctorName = (d: DoctorCard) => d.doctorTitle.trim() || d.title.split(" — ")[0];
/** How soon, short enough for a pill. */
export const doctorWhen = (d: DoctorCard) => (d.urgency === "emergency" ? "Now — emergency" : d.urgency === "priority" ? "Within 24–48 hours" : "Within a week");
/** One short reason: the symptom pattern the rules matched. */
export function doctorReason(d: DoctorCard): string {
  const cuts = [" — this fits", " points clearly to", ". A "].map((s) => d.why.indexOf(s)).filter((i) => i > 0);
  const cut = cuts.length ? Math.min(...cuts) : null;
  const r = (cut != null ? d.why.slice(0, cut) : d.why.split(". ")[0]).trim().replace(/[.;]+$/, "").replaceAll("; ", ", ");
  return r.charAt(0).toUpperCase() + r.slice(1);
}

/** The one-line summary a folded card shows. */
function summaryOf(kind: string, c: TurnCards): [string, string | null] {
  switch (kind) {
    case Kinds.EMERGENCY: return [c.emergency?.messages[0] ?? "", null];
    case Kinds.SYMPTOMS: { const s = c.symptoms[0]; return [s ? s.label + (s.detail ? ` · ${s.detail}` : "") : "", c.symptoms.length > 1 ? `+${c.symptoms.length - 1}` : null]; }
    case Kinds.CONDITIONS: return [c.conditions[0]?.name ?? "", c.conditions[1]?.name ?? null];
    case Kinds.DOCTOR: return [c.doctor ? doctorName(c.doctor) : "", c.doctor ? doctorWhen(c.doctor) : null];
    case Kinds.TESTS: return [`${c.tests.length} tests`, c.tests.slice(0, 2).map((t) => t.name).join(", ")];
    case Kinds.PLAN: return [`${c.carePlan.length} steps`, c.carePlan[0] ?? null];
    case Kinds.CARE: return c.selfCare.length ? [`${c.selfCare.length} steps`, c.selfCare[0]] : [`${c.watchFor.length} warning signs`, c.watchFor[0] ?? null];
    case Kinds.PROHIBITED_FOOD: return [`${c.prohibitedFood.length} items`, c.prohibitedFood[0] ?? null];
    default: return [c.sources[0]?.title ?? "", c.sources.length > 1 ? `+${c.sources.length - 1}` : null];
  }
}

export function kindColor(kind: string) {
  switch (kind) {
    case Kinds.EMERGENCY: return "var(--danger)"; case Kinds.SYMPTOMS: return "var(--brand)"; case Kinds.CONDITIONS: return "var(--iris)";
    case Kinds.DOCTOR: return "var(--info)"; case Kinds.TESTS: case Kinds.PROHIBITED_FOOD: return "var(--warn)";
    case Kinds.PLAN: case Kinds.CARE: return "var(--ok)"; default: return "var(--muted)";
  }
}
export function kindLabel(kind: string, c: TurnCards) {
  switch (kind) {
    case Kinds.SYMPTOMS: return c.symptoms.map((s) => s.label).join(", ");
    case Kinds.CONDITIONS: return c.conditions[0]?.name ?? "Possibilities so far";
    case Kinds.DOCTOR: return c.doctor ? doctorName(c.doctor) : "Doctor to see";
    case Kinds.TESTS: return `${c.tests.length} tests`;
    case Kinds.EMERGENCY: return "This needs urgent care";
    case Kinds.CARE: return "What you can do at home";
    case Kinds.PROHIBITED_FOOD: return "Foods to avoid";
    case Kinds.PLAN: return "What to do next";
    default: return "Sources";
  }
}

/** One insight card: a medallion, the kicker and a one-line summary; tap to open it in place. */
export function InsightCard({ kind, cards, expanded, onToggle, actions, index = 0, glow = false, born = true }: {
  kind: string; cards: TurnCards; expanded: boolean; onToggle: () => void; actions: CardActions; index?: number; glow?: boolean; born?: boolean;
}) {
  const lk = look(kind, cards);
  const [title, sub] = summaryOf(kind, cards);
  return (
    <div className={`ic${born ? " ic-born" : ""}${glow ? " ic-glow" : ""}`} style={{ ["--ac" as string]: lk.accent, animationDelay: `${index * 90}ms` }}>
      <button type="button" className="ic-head" onClick={onToggle} aria-expanded={expanded}>
        <span className="ic-medal">{lk.icon}</span>
        <span className="ic-titles">
          <span className="ic-kicker">{lk.kicker}</span>
          <span className="ic-line"><span className="ic-title">{title}</span>{sub && <span className="ic-sub"> · {sub}</span>}</span>
        </span>
        {kind === Kinds.CONDITIONS && <MiniLikelihood conditions={cards.conditions} />}
        <span className={`ic-chev${expanded ? " on" : ""}`}><ChevronDown size={20} aria-hidden /></span>
      </button>
      {expanded && (
        <div className="ic-body">
          {kind === Kinds.EMERGENCY && cards.emergency && <EmergencyBody card={cards.emergency} actions={actions} />}
          {kind === Kinds.SYMPTOMS && <SymptomsBody symptoms={cards.symptoms} />}
          {kind === Kinds.CONDITIONS && <ConditionsBody conditions={cards.conditions} actions={actions} />}
          {kind === Kinds.DOCTOR && cards.doctor && <DoctorBody d={cards.doctor} tests={cards.tests} />}
          {kind === Kinds.TESTS && <TestsBody tests={cards.tests} />}
          {kind === Kinds.PLAN && <Checklist steps={cards.carePlan} accent="var(--ok)" />}
          {kind === Kinds.CARE && <CareBody selfCare={cards.selfCare} watchFor={cards.watchFor} />}
          {kind === Kinds.PROHIBITED_FOOD && <Checklist steps={cards.prohibitedFood} accent="var(--warn)" />}
          {kind === Kinds.SOURCES && <SourcesBody sources={cards.sources} />}
        </div>
      )}
    </div>
  );
}

/** Three tiny bars: how the top possibilities compare, readable while the card is folded. */
function MiniLikelihood({ conditions }: { conditions: ConditionDto[] }) {
  return (
    <span className="ic-mini" aria-hidden>
      {conditions.slice(0, 3).map((k, i) => (
        <span key={k.name} style={{ height: `${(k.status === "less_likely" ? 0.3 : Math.max(0.3, 1 - i * 0.28)) * 100}%`, opacity: i === 0 ? 1 : 0.45 }} />
      ))}
    </span>
  );
}

const Bullet = ({ text, dot }: { text: string; dot: string }) => (
  <div className="ic-bullet"><span style={{ background: dot }} />{text}</div>
);
const SectionLabel = ({ children }: { children: ReactNode }) => <div className="ic-section">{children}</div>;
function Action({ text, icon, primary, onClick }: { text: string; icon: ReactNode; primary?: boolean; onClick: () => void }) {
  return <button type="button" className={`ic-act${primary ? " primary" : ""}`} onClick={onClick}>{icon}<span>{text}</span></button>;
}

function EmergencyBody({ card, actions }: { card: EmergencyCard; actions: CardActions }) {
  const mental = card.kind === "mental_health";
  return (
    <>
      {card.messages.map((m) => <p key={m} className="ic-big">{m}</p>)}
      {card.callNumbers.map((n) => (
        <a key={n} href={`tel:${n}`} className={`ic-call${mental ? "" : " danger"}`}><Phone size={18} aria-hidden /> Call {n}</a>
      ))}
      {!mental && <button type="button" className="ic-call secondary" onClick={actions.emergency}><Hospital size={18} aria-hidden /> Hospitals near me</button>}
    </>
  );
}

function SymptomsBody({ symptoms }: { symptoms: SymptomChip[] }) {
  return (
    <div className="ic-flow">
      {symptoms.map((s) => {
        const severe = !!s.severity && /sev|high/i.test(s.severity);
        const extra = [s.detail, s.severity].filter(Boolean).join(" · ");
        return (
          <div key={s.name} className={`ic-sym${severe ? " severe" : ""}`}>
            <span className="dot" />
            <span><span className="lbl">{s.label}</span>{extra && <span className="ext">{extra}</span>}</span>
          </div>
        );
      })}
    </div>
  );
}

/** Possibilities, most likely first, with springy likelihood bars; tap one to ask about it. */
function ConditionsBody({ conditions, actions }: { conditions: ConditionDto[]; actions: CardActions }) {
  return (
    <>
      {conditions.map((k, i) => {
        const less = k.status === "less_likely";
        const target = less ? 0.22 : Math.min(0.9, Math.max(0.3, 0.9 - i * 0.17));
        const arrow = k.trend === "up" ? "↑" : k.trend === "down" ? "↓" : "";
        return (
          <button type="button" key={k.name} className="ic-cond" onClick={() => actions.ask(`Tell me more about ${k.name}`)}>
            <span className="row">
              <span className={`name${less ? " less" : ""}`}>{k.name}</span>
              {arrow && <span className={`arrow${k.trend === "down" ? " down" : ""}`}>{arrow}</span>}
              <span className="ask">Ask</span>
            </span>
            <span className="bar"><span style={{ width: `${target * 100}%`, animationDelay: `${80 + 70 * i}ms` }} /></span>
            {k.supporting.length > 0 && <span className="sup">{k.supporting.slice(0, 3).join(" · ")}</span>}
          </button>
        );
      })}
    </>
  );
}

function remind(title: string, notes: string, urgency: string) {
  const d = new Date(); d.setDate(d.getDate() + (urgency === "routine" ? 2 : 1)); d.setHours(10, 0, 0, 0);
  const e = new Date(d.getTime() + 3_600_000);
  const f = (x: Date) => x.toISOString().replace(/[-:]/g, "").replace(/\.\d{3}/, "");
  window.open(`https://calendar.google.com/calendar/render?action=TEMPLATE&text=${encodeURIComponent(title)}&details=${encodeURIComponent(notes)}&dates=${f(d)}/${f(e)}`, "_blank", "noopener");
}
const nearby = (what: string) => window.open(`https://www.google.com/maps/search/${encodeURIComponent(`${what} near me`)}`, "_blank", "noopener");
async function shareText(subject: string, text: string) {
  try { if (navigator.share) { await navigator.share({ title: subject, text: text.trim() }); return; } } catch { return; }
  try { await navigator.clipboard.writeText(text.trim()); } catch { /* ignore */ }
}

/** Who to see, how soon and why — with Remind me (calendar), Nearby (maps) and Share. */
function DoctorBody({ d, tests }: { d: DoctorCard; tests: TestDto[] }) {
  const [more, setMore] = useState(false);
  const accent = urgencyColor(d.urgency);
  const name = doctorName(d);
  const tier = d.tier === "dm_mch" ? "Super-specialist" : d.tier === "md_ms_dnb" ? "Specialist" : "General physician";
  const qual = (d.qualification.trim() || d.department).replaceAll(" / ", " or ");
  const visit = `Visit a ${name}`;
  const share = [visit, `${qual} · ${tier}`, d.timing, d.why,
    tests.length ? `Tests: ${tests.map((t) => t.name).join(", ")}` : "", d.carry.length ? `Carry: ${d.carry.join(", ")}` : ""].filter(Boolean).join("\n");
  return (
    <>
      <div><div className="ic-doc">{name}</div><div className="ic-muted">{qual} · {tier}</div></div>
      <span className="ic-when" style={{ ["--ac" as string]: accent }}><Clock size={16} aria-hidden /> {doctorWhen(d)}</span>
      <p className="ic-text clamp3">Why: {doctorReason(d)}</p>
      <div className="ic-actions">
        <Action primary text="Remind me" icon={<CalendarPlus size={18} aria-hidden />} onClick={() => remind(visit, share, d.urgency)} />
        <Action text="Nearby" icon={<MapPin size={18} aria-hidden />} onClick={() => nearby(name)} />
        <Action text="Share" icon={<Share2 size={18} aria-hidden />} onClick={() => shareText("From my Sushrut AI consultation", share)} />
      </div>
      {(d.alternative || d.carry.length > 0) && (
        <>
          <button type="button" className="ic-details" onClick={() => setMore(!more)}>{more ? "Hide details" : "Details"}</button>
          {more && (
            <div className="ic-more">
              <p className="ic-muted">{d.timing}</p>
              {d.alternative && <p className="ic-muted">If not available: {d.alternative}</p>}
              {d.carry.length > 0 && <><SectionLabel>Take with you</SectionLabel>{d.carry.slice(0, 4).map((c) => <Bullet key={c} text={c} dot={accent} />)}</>}
            </div>
          )}
        </>
      )}
    </>
  );
}

function TestsBody({ tests }: { tests: TestDto[] }) {
  const names = tests.map((t) => t.name).join(", ");
  const title = `Get tests done: ${names}`;
  return (
    <>
      {([["Urgent", "Urgent"], ["Routine", "First tests"], ["Conditional", "Only if needed"]] as const).map(([p, label]) => {
        const group = tests.filter((t) => t.priority === p);
        if (!group.length) return null;
        return (
          <div key={p} className="ic-group">
            <SectionLabel>{label}</SectionLabel>
            {group.map((t) => (
              <div key={t.name} className="ic-test">
                <div className={`name${p === "Urgent" ? " urgent" : ""}`}>{t.name}</div>
                <div className="ic-text">{t.why}</div>
                <div className="ic-muted">Read by: {t.interpretedBy}</div>
                {t.note && <div className="note">{t.note}</div>}
              </div>
            ))}
          </div>
        );
      })}
      <div className="ic-actions">
        <Action primary text="Remind me" icon={<CalendarPlus size={18} aria-hidden />} onClick={() => remind(title, tests.map((t) => `${t.name}: ${t.why}`).join("\n"), "routine")} />
        <Action text="Share" icon={<Share2 size={18} aria-hidden />} onClick={() => shareText("From my Sushrut AI consultation", `${title}\n${tests.map((t) => `• ${t.name}`).join("\n")}`)} />
      </div>
    </>
  );
}

/** Steps to tick off; a personal aid on this screen, not part of the record. */
function Checklist({ steps, accent }: { steps: string[]; accent: string }) {
  const [done, setDone] = useState<Record<string, boolean>>({});
  return (
    <>
      {steps.map((s, i) => {
        const on = !!done[s];
        return (
          <button type="button" role="checkbox" aria-checked={on} key={s} className={`ic-step${on ? " done" : ""}`} style={{ ["--ac" as string]: accent }}
            onClick={() => setDone({ ...done, [s]: !on })}>
            <span className="num">{on ? <Check size={16} aria-hidden /> : i + 1}</span>
            <span className="txt">{s}</span>
          </button>
        );
      })}
    </>
  );
}

function CareBody({ selfCare, watchFor }: { selfCare: string[]; watchFor: string[] }) {
  return (
    <>
      {selfCare.length > 0 && <Checklist steps={selfCare} accent="var(--ok)" />}
      {watchFor.length > 0 && <>{selfCare.length > 0 && <SectionLabel>See a doctor urgently if</SectionLabel>}{watchFor.map((w) => <Bullet key={w} text={w} dot="var(--danger)" />)}</>}
    </>
  );
}

function SourcesBody({ sources }: { sources: SourceDto[] }) {
  return (
    <>
      {sources.map((s) => {
        const label = (s.n > 0 ? `[${s.n}] ` : "") + s.title;
        return s.url ? <a key={label} className="ic-src" href={s.url} target="_blank" rel="noopener noreferrer">{label}</a>
          : <span key={label} className="ic-muted">{label}</span>;
      })}
    </>
  );
}

/** End-of-visit summary: a calm green card to keep. */
export function SummaryCardView({ s, onDone }: { s: ConsultationSummary; onDone?: () => void }) {
  return (
    <div className="sum-card">
      <div className="sum-head"><span>Consultation summary</span><ClipboardList size={18} aria-hidden /></div>
      {s.emergency && <div className="sum-emg">Emergency advised</div>}
      {s.symptoms.length > 0 && <><SectionLabel>Symptoms</SectionLabel>{s.symptoms.map((x) => <Bullet key={x.name} text={x.label + (x.detail ? ` (${x.detail})` : "")} dot="var(--brand)" />)}</>}
      {s.doctor && <><SectionLabel>Doctor</SectionLabel><Bullet text={s.doctor + (s.timing ? ` — ${s.timing}` : "")} dot="var(--info)" /></>}
      {s.tests.length > 0 && <><SectionLabel>Tests</SectionLabel>{s.tests.map((t) => <Bullet key={t} text={t} dot="var(--warn)" />)}</>}
      <p className="ic-muted strong">Health information and guidance. In an emergency call 108 / 112.</p>
      {onDone && <button type="button" className="sum-done" onClick={onDone}>Done</button>}
    </div>
  );
}
