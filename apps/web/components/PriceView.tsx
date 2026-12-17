"use client";

import { BadgeIndianRupee, ExternalLink, Info } from "lucide-react";
import Link from "next/link";
import { bcp47, fill, useI18n, type Messages } from "@/lib/i18n";

/** The price block the server attaches to a medicine (services/api/app/medicine/prices.py `view`). */
export type PriceViewData = {
  status: "own" | "cap" | "generic" | "none";
  own: { mrp_inr: number; per_unit_inr: number | null; pack: string | null; source: string | null; source_url: string | null; as_of: string | null } | null;
  cap: { per_unit_inr: number; unit: string; so_number: string; list: string; formulation: string; effective_from: string;
    source: string; source_url: string; gst_note: string } | null;
  generic: { id: string | null; name: string; mrp_inr: number; per_unit_inr: number | null; pack: string | null; same_release: boolean;
    source: string; source_url: string; as_of: string | null } | null;
  headline_inr: number | null; unit_word: string;
  how_to_check: { text: string; url: string } | null;
};

export const rupees = (n: number | null | undefined) =>
  n == null ? "—" : `${n >= 100 ? Math.round(n).toLocaleString("en-IN") : n.toFixed(2).replace(/\.00$/, "")}`;

/** "tablet", "ml or g" … from the server, in the person's language. */
export function unitWord(t: Messages, w: string | null | undefined): string {
  const v = (t as unknown as Record<string, unknown>)[`roUnit_${w ?? "unit"}`];
  return typeof v === "string" ? v : (w ?? "unit");
}

export function useDate() {
  const { lang } = useI18n();
  return (d?: string | null) => {
    if (!d) return "";
    const x = new Date(d.length === 10 ? `${d}T00:00:00` : d);
    return Number.isNaN(+x) ? d : x.toLocaleDateString(bcp47(lang), { day: "numeric", month: "short", year: "numeric" });
  };
}

function Source({ name, url, asOf }: { name?: string | null; url?: string | null; asOf?: string | null }) {
  const { t } = useI18n();
  const date = useDate();
  if (!name) return null;
  return (
    <p className="text-[0.8125rem] text-muted">
      {fill(t.priceSourceLine, { s: name })}{asOf ? ` · ${fill(t.priceAsOf, { d: date(asOf) })}` : ""}
      {url && <> · <a href={url} target="_blank" rel="noreferrer noopener" className="inline-flex items-center gap-0.5 font-semibold text-info underline">
        {t.priceSourceLink}<ExternalLink aria-hidden className="h-3 w-3" /></a></>}
    </p>
  );
}

/** One medicine's price, every figure with where it comes from: its own MRP, the government ceiling price, the same
 *  medicine at Jan Aushadhi, or how to find the price when no official list covers it. */
export function PriceView({ view, compact = false, bare = compact }: { view: PriceViewData | null | undefined; compact?: boolean; bare?: boolean }) {
  const { t } = useI18n();
  const date = useDate();
  if (!view) return null;
  const u = unitWord(t, view.unit_word);
  const { own, cap, generic } = view;
  const showGeneric = generic && (view.status === "generic" || (generic.per_unit_inr != null && view.headline_inr != null && generic.per_unit_inr < view.headline_inr));
  return (
    <div className={`space-y-2 ${bare ? "" : "rounded-[16px] border-[1.5px] border-border bg-surface p-3 shadow-[var(--rim)] sm:p-4"}`}>
      {!bare && <h2 className="flex items-center gap-2 font-bold"><BadgeIndianRupee aria-hidden className="h-5 w-5 text-muted" />{t.priceTitle}</h2>}
      {own && (
        <div>
          <p className="text-[0.8125rem] font-semibold text-muted">{/jan aushadhi|pmbjp/i.test(own.source ?? "") ? t.priceOwn : t.priceTitle}</p>
          <p><span className="font-mono text-[1.25rem] font-bold">{own.per_unit_inr != null ? fill(t.pricePer, { p: rupees(own.per_unit_inr), u }) : `₹${rupees(own.mrp_inr)}`}</span>
            {own.pack && <span className="ms-2 text-[0.875rem] text-muted">{fill(t.priceMrpPack, { p: rupees(own.mrp_inr), pack: own.pack })}</span>}</p>
          {!compact && <Source name={own.source} url={own.source_url} asOf={own.as_of} />}
        </div>
      )}
      {cap && (
        <div>
          <p className="text-[0.8125rem] font-semibold text-muted">{t.priceCap}</p>
          <p className="font-mono text-[1.125rem] font-bold">{fill(t.pricePer, { p: rupees(cap.per_unit_inr), u: cap.unit || u })}</p>
          <p className="text-[0.8125rem] text-muted">{fill(t.priceCapNote, { so: cap.so_number, d: date(cap.effective_from) })}</p>
          {!compact && <Source name={cap.source} url={cap.source_url} />}
        </div>
      )}
      {showGeneric && generic && (
        <div>
          <p className="text-[0.8125rem] font-semibold text-muted">{generic.same_release ? t.priceGeneric : t.priceGenericOther}</p>
          <p>{generic.id ? <Link href={`/medicines/${generic.id}`} className="font-semibold text-info underline">{generic.name}</Link>
            : <span className="font-semibold">{generic.name}</span>}
            <span className="ms-2 font-mono font-bold">{generic.per_unit_inr != null ? fill(t.pricePer, { p: rupees(generic.per_unit_inr), u }) : `₹${rupees(generic.mrp_inr)}`}</span>
            {generic.pack && <span className="ms-2 text-[0.875rem] text-muted">{fill(t.priceMrpPack, { p: rupees(generic.mrp_inr), pack: generic.pack })}</span>}</p>
          {!compact && <Source name={generic.source} url={generic.source_url} asOf={generic.as_of} />}
        </div>
      )}
      {view.status === "none" && (
        <div className="flex gap-2">
          <Info aria-hidden className="mt-0.5 h-4 w-4 shrink-0 text-muted" />
          <div>
            <p className="font-semibold">{t.priceNone}</p>
            <p className="text-[0.875rem] text-muted">{t.priceNoneHelp}
              {view.how_to_check?.url && <> <a href={view.how_to_check.url} target="_blank" rel="noreferrer noopener" className="font-semibold text-info underline">Pharma Sahi Daam</a></>}</p>
          </div>
        </div>
      )}
      {!bare && <p className="text-[0.8125rem] text-muted"><Link href="/medicines/prices" className="font-semibold text-info underline">{t.plOpenList}</Link></p>}
    </div>
  );
}
