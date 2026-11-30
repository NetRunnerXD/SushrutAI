"use client";

import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useEffect } from "react";

function Redirect() {
  const router = useRouter();
  const q = useSearchParams();
  useEffect(() => {
    const params = new URLSearchParams(q.toString());
    if (params.get("view") === "context" && !params.get("tab")) params.set("tab", "context");
    const qs = params.toString();
    router.replace(qs ? `/health?${qs}` : "/health");
  }, [router, q]);
  return <div className="skeleton h-40" aria-busy="true" />;
}

export default function RecordsRedirect() {
  return <Suspense fallback={<div className="skeleton h-40" aria-busy="true" />}><Redirect /></Suspense>;
}
