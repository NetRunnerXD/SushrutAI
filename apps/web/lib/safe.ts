/** Defensive wrappers for API payloads that are sometimes a bare list, or missing nested fields. */

export function asItems<T = unknown>(v: unknown): T[] {
  if (Array.isArray(v)) return v as T[];
  if (v && typeof v === "object" && Array.isArray((v as { items?: unknown }).items)) {
    return (v as { items: T[] }).items;
  }
  return [];
}

export function asSuggestions(v: unknown): { items: string[]; source: "model" | "rules"; ms: number } {
  const items = asItems<string>(v).filter((x) => typeof x === "string");
  const src = v && typeof v === "object" && !Array.isArray(v) ? (v as { source?: string; ms?: number }) : {};
  return { items, source: src.source === "model" ? "model" : "rules", ms: Number(src.ms) || 0 };
}

export function asCalendar(v: unknown, month: string): { month: string; today: string; days: Record<string, { taken: number; skipped: number; events: any[] }> } {
  if (v && typeof v === "object" && !Array.isArray(v) && (v as any).days && typeof (v as any).days === "object") {
    const d = v as any;
    return { month: d.month || month, today: d.today || "", days: d.days };
  }
  return { month, today: "", days: {} };
}

export function asDoses(v: unknown): { items: any[]; progress: { done: number; total: number } } {
  const items = asItems(v && typeof v === "object" && !Array.isArray(v) ? (v as any).items ?? v : v);
  const progress = (v && typeof v === "object" && !Array.isArray(v) ? (v as any).progress : null) ?? {};
  const total = Number(progress.total);
  const done = Number(progress.done);
  return {
    items,
    progress: {
      done: Number.isFinite(done) ? done : items.filter((i: any) => i?.status === "taken").length,
      total: Number.isFinite(total) ? total : items.length,
    },
  };
}

export function formatChatDate(row: { started_at?: string; updated_at?: string; created_at?: string }, loc?: string) {
  const raw = row.updated_at || row.started_at || row.created_at;
  if (!raw) return "";
  const d = new Date(raw);
  return Number.isNaN(+d) ? "" : d.toLocaleDateString(loc);
}
