"use client";

import { AlertTriangle, Clock, CupSoda, ExternalLink, Info, Moon, PillBottle, ShieldAlert, Sun, Utensils, UtensilsCrossed } from "lucide-react";
import type { LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { Card } from "@/components/ui/Card";
import { Banner } from "@/components/ui/Trust";
import { fill, useI18n } from "@/lib/i18n";

/** One part of a medicine's details, quoted from each US FDA label that covers its salts (one label for a
 *  combination the FDA has, else one per salt). Every sentence is the label's own; nothing is filled in. */
export type Part = "overview" | "how" | "effects" | "warnings" | "interactions";

const TIMING_ICON: Record<string, LucideIcon> = {
  with_food: Utensils, with_or_without_food: Utensils, before_food: UtensilsCrossed, morning: Sun, night: Moon,
  same_time: Clock, water: CupSoda, swallow_whole: PillBottle,
};
const cap = (s: string) => (s ? s[0].toUpperCase() + s.slice(1) : s);

function Quotes({ items, tone }: { items?: string[]; tone?: "danger" }) {
  if (!items?.length) return null;
  return (
    <ul className={`list-disc space-y-1.5 ps-5 ${tone === "danger" ? "marker:text-danger" : "marker:text-muted"}`}>
      {items.map((x, i) => <li key={i}>{x}</li>)}
    </ul>
  );
}

function Section({ title, icon: Icon, children, tone }: { title: string; icon?: LucideIcon; children: ReactNode; tone?: "danger" }) {
  return (
    <div className="space-y-2">
      <h3 className={`flex items-center gap-2 text-[1rem] font-bold ${tone === "danger" ? "text-danger" : ""}`}>
        {Icon && <Icon aria-hidden className="h-5 w-5" />}{title}</h3>
      {children}
    </div>
  );
}

function LabelHead({ lab }: { lab: any }) {
  const { t } = useI18n();
  return (
    <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 border-b border-border pb-2">
      <p className="text-[0.875rem] text-muted">
        {fill(t.medsLabelFrom, { name: lab.us_name })}
        {lab.covers?.length > 0 && <> · {lab.covers.map(cap).join(" + ")}</>}
        {(lab.route || lab.kind) && <> · {[lab.route, lab.kind].filter(Boolean).join(", ")}</>}
      </p>
      {lab.url && (
        <a href={lab.url} target="_blank" rel="noreferrer" className="inline-flex min-h-11 items-center gap-1 text-[0.875rem] font-semibold text-info underline">
          {t.medsReadLabel}<ExternalLink aria-hidden className="h-4 w-4" /></a>
      )}
    </div>
  );
}

function One({ lab, part }: { lab: any; part: Part }) {
  const { t } = useI18n();
  const empty = <p className="text-muted">—</p>;
  if (part === "overview") return lab.overview?.length ? <Quotes items={lab.overview} /> : empty;
  if (part === "how") {
    const timing: any[] = lab.timing ?? [];
    return (
      <div className="space-y-4">
        {timing.length > 0 ? (
          <Section title={t.medsWhen}>
            <ul className="grid gap-2 sm:grid-cols-2">
              {timing.map((x) => {
                const Icon = TIMING_ICON[x.key] ?? Info;
                return (
                  <li key={x.key} className="rounded-[14px] bg-surface-2 p-3">
                    <p className="flex items-center gap-2 font-semibold"><Icon aria-hidden className="h-5 w-5 text-muted" />{t.medsTiming[x.key] ?? x.key}</p>
                    <p className="mt-1 text-[0.875rem] text-muted">“{x.quote}”</p>
                  </li>
                );
              })}
            </ul>
          </Section>
        ) : <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{t.medsNoTiming}</p>}
        {lab.how_to_take?.length > 0 && <Section title={t.medsMethod}><Quotes items={lab.how_to_take} /></Section>}
        {lab.storage?.length > 0 && <Section title={t.medsStorage}><Quotes items={lab.storage} /></Section>}
      </div>
    );
  }
  if (part === "effects") {
    return (
      <div className="grid gap-4 sm:grid-cols-2">
        <Section title={t.commonEffects}>
          {lab.common_side_effects?.length ? (
            <>
              <ul className="flex flex-wrap gap-1.5">{lab.common_side_effects.map((x: string) => (
                <li key={x} className="rounded-full bg-surface-2 px-3 py-1 text-[0.9375rem]">{cap(x)}</li>))}</ul>
              {lab.common_side_effects_quote && <p className="text-[0.875rem] text-muted">“{lab.common_side_effects_quote}”</p>}
            </>
          ) : empty}
        </Section>
        <Section title={t.seeDoctorIf} icon={ShieldAlert} tone="danger">
          {lab.see_doctor_if?.length ? <Quotes items={lab.see_doctor_if} tone="danger" /> : empty}
        </Section>
      </div>
    );
  }
  if (part === "warnings") {
    const any = lab.boxed_warning?.length || lab.do_not_use?.length || lab.ask_doctor_first?.length || lab.pregnancy?.length;
    if (!any) return empty;
    return (
      <div className="space-y-4">
        {lab.boxed_warning?.length > 0 && <Banner tone="danger" title={t.medsBoxed}>{lab.boxed_warning.map((x: string, i: number) => <p key={i}>{x}</p>)}</Banner>}
        {lab.do_not_use?.length > 0 && <Section title={t.medsDoNotUse} icon={AlertTriangle} tone="danger"><Quotes items={lab.do_not_use} tone="danger" /></Section>}
        {lab.ask_doctor_first?.length > 0 && <Section title={t.medsAskFirst}><Quotes items={lab.ask_doctor_first} /></Section>}
        {lab.pregnancy?.length > 0 && <Section title={t.medsPregnancy}><Quotes items={lab.pregnancy} /></Section>}
      </div>
    );
  }
  return (
    <div className="space-y-4">
      <Section title={t.medsInteractions}>{lab.interactions?.length ? <Quotes items={lab.interactions} /> : empty}</Section>
      {lab.avoid?.length > 0 && <Section title={t.medsAvoidTitle}><Quotes items={lab.avoid} /></Section>}
    </div>
  );
}

/** `d` is GET /medicines/{id}/details. */
export function LabelPart({ d, part }: { d: any; part: Part }) {
  const { t } = useI18n();
  if (!d) return null;
  return (
    <div className="space-y-3">
      {part === "how" && <Banner tone="info" icon={Info}>{t.medsDoseNote}</Banner>}
      {d.labels?.map((lab: any) => (
        <Card key={lab.set_id ?? lab.us_name} className="space-y-3">
          <LabelHead lab={lab} />
          <One lab={lab} part={part} />
        </Card>
      ))}
      {d.no_label_for?.length > 0 && (
        <p className="rounded-[12px] bg-surface-2 p-3 text-muted">{fill(t.medsNoLabel, { salts: d.no_label_for.map(cap).join(", ") })}</p>
      )}
      {d.service_unavailable && <Banner tone="warning">{t.medsLabelBusy}</Banner>}
    </div>
  );
}
