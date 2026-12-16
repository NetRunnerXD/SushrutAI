"use client";

import { AlertTriangle, CircleAlert, ExternalLink, Layers } from "lucide-react";
import { Card, CardHeader } from "@/components/ui/Card";
import { Banner } from "@/components/ui/Trust";
import { fill, useI18n } from "@/lib/i18n";

const cap = (s: string) => (s ? s[0].toUpperCase() + s.slice(1) : s);

function Finding({ f }: { f: any }) {
  const { t } = useI18n();
  const avoid = f.severity === "avoid";
  const head = f.kind === "same_salt" ? fill(t.medsSameSaltText, { a: f.a, b: f.b, salt: cap(f.salt_a) })
    : f.kind === "same_kind" ? fill(t.medsSameKindText, { a: f.a, b: f.b, sa: f.salt_a, sb: f.salt_b, kind: f.kind_name })
    : f.kind === "listed_interaction" ? fill(t.medsListedInteraction, { a: f.a, b: f.b, sa: f.salt_a, sb: f.salt_b, level: String(f.level).toLowerCase() })
    : `${f.a} + ${f.b}`;
  return (
    <li className={`rounded-[14px] border-[1.5px] p-3 ${avoid ? "border-danger/60 bg-danger-soft" : "border-warn/50 bg-warn-soft"}`}>
      <p className={`flex items-start gap-2 font-semibold ${avoid ? "text-danger" : "text-warn"}`}>
        {avoid ? <CircleAlert aria-hidden className="mt-0.5 h-5 w-5 shrink-0" /> : <AlertTriangle aria-hidden className="mt-0.5 h-5 w-5 shrink-0" />}
        <span>{avoid ? t.medsAvoidTogether : t.medsCheckFirst}</span>
      </p>
      <p className="mt-1 font-semibold text-text">{head}</p>
      {f.quote && (
        <p className="mt-1 text-[0.9375rem] text-text">
          {fill(t.medsLabelSays, { label: f.label })} <span className="text-muted">“{f.quote}”</span>
          {f.url && <a href={f.url} target="_blank" rel="noreferrer" className="ms-1 inline-flex items-center gap-0.5 text-[0.875rem] font-semibold text-info underline">
            {t.medsReadLabel}<ExternalLink aria-hidden className="h-3.5 w-3.5" /></a>}
        </p>
      )}
      {f.kind === "listed_interaction" && f.licence && (
        <p className="mt-1 text-[0.875rem] text-muted">
          {fill(t.medsInteractionFrom, { source: f.source, licence: f.licence })}
          {f.url && <a href={f.url} target="_blank" rel="noreferrer" className="ms-1 inline-flex items-center gap-0.5 font-semibold text-info underline">
            DDInter<ExternalLink aria-hidden className="h-3.5 w-3.5" /></a>}
        </p>
      )}
    </li>
  );
}

/** The credit and licence for interaction pairs, shown whenever they were checked (DDInter: CC BY-NC-SA 4.0). */
function InteractionCredit({ src }: { src: any }) {
  const { t } = useI18n();
  if (!src) return null;
  return (
    <p className="text-[0.8125rem] text-muted">
      {fill(t.medsInteractionCredit, { credit: src.credit, licence: src.licence })}{" "}
      <a href={src.url} target="_blank" rel="noreferrer" className="font-semibold text-info underline">ddinter.scbdd.com</a>
      {" · "}
      <a href={src.licence_url} target="_blank" rel="noreferrer" className="font-semibold text-info underline">CC BY-NC-SA 4.0</a>
    </p>
  );
}

/** `r` is POST /medicines/check-together or GET /medicines/mine/check. */
export function Together({ r, title, sub }: { r: any; title?: string; sub?: string }) {
  const { t } = useI18n();
  if (!r) return null;
  const findings: any[] = r.findings ?? [];
  const checked = (r.medicines ?? []).filter((m: any) => m.composition?.length).length;
  return (
    <Card className="space-y-3">
      <CardHeader icon={Layers} title={title ?? t.medsTogetherTitle} sub={sub ?? t.medsTogetherSub} />
      {r.banned_fdc?.map((b: any, i: number) => (
        <Banner key={i} tone={b.status === "in_force" ? "danger" : "warning"} title={t.medsBannedFdc}>{b.description}</Banner>
      ))}
      {findings.length > 0 ? (
        <ul className="space-y-2">{findings.map((f, i) => <Finding key={i} f={f} />)}</ul>
      ) : checked > 1 && !r.service_unavailable ? (
        <p className="rounded-[12px] bg-surface-2 p-3">{t.medsTogetherNone}</p>
      ) : null}
      {r.avoid?.length > 0 && (
        <div className="space-y-1.5">
          <h3 className="font-bold">{t.medsAvoidTitle}</h3>
          <ul className="list-disc space-y-1.5 ps-5 marker:text-muted">
            {r.avoid.map((a: any, i: number) => (
              <li key={i}><span className="font-semibold">{a.medicine}:</span> <span className="text-muted">“{a.quote}”</span></li>
            ))}
          </ul>
        </div>
      )}
      {r.unknown?.length > 0 && <p className="text-[0.9375rem] text-muted">{fill(t.medsUnknownSalts, { names: r.unknown.join(", ") })}</p>}
      {r.no_label_for?.length > 0 && <p className="text-[0.9375rem] text-muted">{fill(t.medsNoLabel, { salts: r.no_label_for.map(cap).join(", ") })}</p>}
      {r.service_unavailable && <Banner tone="warning">{t.medsLabelBusy}</Banner>}
      {r.note && <p className="text-[0.875rem] text-muted">{r.note}</p>}
      <InteractionCredit src={r.interaction_source} />
    </Card>
  );
}
