"use client";

import { ArrowLeft } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { ChatHistory } from "@/components/ChatHistory";
import { PageTitle } from "@/components/ui/Card";
import { useI18n } from "@/lib/i18n";

export default function HistoryPage() {
  const { t } = useI18n();
  const router = useRouter();
  return (
    <div className="stage-page mx-auto max-w-3xl space-y-4">
      <div className="flex items-center gap-2">
        <Link href="/" className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2" aria-label={t.back ?? "Back"}>
          <ArrowLeft className="h-5 w-5" />
        </Link>
        <PageTitle>{t.chatHistory}</PageTitle>
      </div>
      <ChatHistory current={null} onNew={() => router.push("/ask")} />
    </div>
  );
}
