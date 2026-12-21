"use client";

import { ArrowLeft } from "lucide-react";
import Link from "next/link";
import { useI18n } from "@/lib/i18n";

/** The way out of a sub-page: phones have no bottom bar there, and an installed app has no browser back button. */
export function BackLink({ href }: { href: string }) {
  const { t } = useI18n();
  return (
    <Link href={href} aria-label={t.back ?? "Back"} className="-ms-2 grid h-11 w-11 shrink-0 place-items-center rounded-full hover:bg-surface-2">
      <ArrowLeft aria-hidden className="h-5 w-5 rtl:rotate-180" />
    </Link>
  );
}
