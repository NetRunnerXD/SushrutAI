"use client";

import { useParams, useRouter } from "next/navigation";
import { useEffect } from "react";

/** History detail continues in Ask, keeping the consultation in one place. */
export default function HistoryDetail() {
  const { id } = useParams<{ id: string }>();
  const router = useRouter();
  useEffect(() => {
    if (id) router.replace(`/ask?session=${encodeURIComponent(id)}`);
  }, [id, router]);
  return <div className="skeleton h-40" aria-busy="true" />;
}
