"use client";

import { Home, MessageCircle } from "lucide-react";
import Link from "next/link";
import { useI18n } from "@/lib/i18n";

/** A mistyped or old link: say so in the person's language and give two ways on. */
export default function NotFound() {
  const { t } = useI18n();
  return (
    <div className="mx-auto flex max-w-md flex-col items-center gap-5 px-4 py-16 text-center">
      <h1 className="display text-[1.5rem] font-bold">{t.pageMissing}</h1>
      <div className="flex w-full flex-col gap-3">
        <Link href="/" className="btn btn-primary min-h-12"><Home aria-hidden className="h-5 w-5" />{t.uiSushrutAiHome}</Link>
        <Link href="/ask" className="btn btn-outline min-h-12"><MessageCircle aria-hidden className="h-5 w-5" />{t.askTitle}</Link>
      </div>
    </div>
  );
}
