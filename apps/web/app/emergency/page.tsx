"use client";

import { ArrowLeft, HeartHandshake, Phone } from "lucide-react";
import Link from "next/link";
import { useEffect } from "react";
import { useSOS } from "@/components/Emergency";
import { PageTitle } from "@/components/ui/Card";
import { useI18n } from "@/lib/i18n";

/** Pushed SOS screen: opens the existing emergency sheet and leaves Nearby inside it. */
export default function EmergencyPage() {
  const { t } = useI18n();
  const { openSOS } = useSOS();
  useEffect(() => { openSOS(); }, [openSOS]);
  return (
    <div className="stage-page mx-auto max-w-3xl space-y-4">
      <div className="flex items-center gap-2">
        <Link href="/" className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2" aria-label={t.back ?? "Back"}>
          <ArrowLeft className="h-5 w-5" />
        </Link>
        <PageTitle>{t.sosTitle ?? "SOS"}</PageTitle>
      </div>
      {/* the sheet opens by itself; once it is closed the page must still be able to call for help */}
      <div className="grid gap-3">
        <a href="tel:108" className="btn min-h-14 bg-emergency text-[1.125rem] font-bold text-white"><Phone aria-hidden className="h-6 w-6" />{t.call108}</a>
        <a href="tel:112" className="btn min-h-14 bg-emergency text-[1.125rem] font-bold text-white"><Phone aria-hidden className="h-6 w-6" />{t.call112}</a>
        <a href="tel:14416" className="btn min-h-14 bg-info-soft text-[1.0625rem] font-semibold text-info"><HeartHandshake aria-hidden className="h-6 w-6" />{t.teleManas}</a>
        <button type="button" onClick={openSOS} className="btn btn-outline min-h-14 text-[1.0625rem]">{t.sosOpen}</button>
      </div>
    </div>
  );
}
