"use client";

import { ArrowLeft } from "lucide-react";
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
      <p className="text-muted">108 · 112 · Tele-MANAS 14416</p>
    </div>
  );
}
