"use client";

import { useI18n } from "@/lib/i18n";
import { previewPdf } from "@/components/PdfPreview";
import { Bell, Download, Network, Search, ShieldCheck, Sparkles, Trash2, Users } from "lucide-react";
import Link from "next/link";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/Button";
import { Card, CardHeader } from "@/components/ui/Card";
import { api, switchProfile } from "@/lib/api";
import { flushOfflineQueue, getOfflineSyncStatus } from "@/lib/offlineSync";

export function FamilyNetworkPanel() {
  const { t } = useI18n();
  const [graph, setGraph] = useState<any>(null);
  const [members, setMembers] = useState<any[]>([]);
  const [err, setErr] = useState<string | null>(null);

  useEffect(() => {
    api<any[]>("/family").then(setMembers).catch(() => {});
    api<any>("/family/graph").then(setGraph).catch((e) => setErr(e?.message || t.recUnableToLoadFamily));
  }, []);

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader icon={Users} title={t.recFamilyMemberProfilesSwitching} level={2} />
        <p className="mb-3 text-[0.9375rem] text-muted">
          {t.recSwitchProfilesToView}
        </p>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" onClick={() => switchProfile(null, "/records?tab=family")}>
            {t.recSelfAccountHolder}
          </Button>
          {members.map((m) => (
            <Button
              key={m.id}
              variant="secondary"
              onClick={() => switchProfile({ id: m.id, name: m.name, relation: m.relation }, "/records?tab=family")}
            >
              {m.name} ({m.relation}{m.age != null ? `, ${m.age}y` : ""})
            </Button>
          ))}
          <Link href="/me/family" className="btn btn-outline">{t.recManageFamilyPermissions}</Link>
        </div>
      </Card>

      <Card>
        <CardHeader icon={Network} title={t.recFamilyHealthKnowledgeGraph} level={2} />
        {err && <p className="text-[0.875rem] text-muted">{err}</p>}
        {graph && (
          <div className="space-y-3">
            <div className="flex flex-wrap gap-3 text-[0.875rem]">
              <span className="rounded-full bg-surface-2 px-3 py-1 font-semibold">{t.recNodes} {graph.stats?.node_count ?? 0}</span>
              <span className="rounded-full bg-surface-2 px-3 py-1 font-semibold">{t.recEdges} {graph.stats?.edge_count ?? 0}</span>
              <span className="rounded-full bg-surface-2 px-3 py-1 font-semibold">{t.recMembers} {graph.stats?.family_members ?? 0}</span>
            </div>
            {(graph.familial_patterns || []).length > 0 ? (
              <ul className="space-y-1.5 text-[0.9375rem]">
                {graph.familial_patterns.map((p: any, i: number) => (
                  <li key={i} className="rounded-[12px] bg-surface-2 p-2.5">
                    <span className="font-semibold">{p.source_member} ({p.relationship})</span> → {p.reported_condition}
                    <span className="block text-[0.8125rem] text-muted">{p.clinical_interpretation}</span>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="text-[0.9375rem] text-muted">{t.recNoFamilyMedicalPatterns}</p>
            )}
            <p className="text-[0.8125rem] text-muted">{graph.gnn_status?.architecture}: {graph.gnn_status?.note}</p>
          </div>
        )}
      </Card>
    </div>
  );
}

export function InsightsAndSummariesPanel() {
  const { t } = useI18n();
  const [summaries, setSummaries] = useState<any[]>([]);
  const [query, setQuery] = useState("");
  const [plan, setPlan] = useState<any>(null);
  const [consents, setConsents] = useState<string[]>([]);
  const [syncState, setSyncState] = useState(() => getOfflineSyncStatus());

  const loadSummaries = (q = "") => {
    api<{ summaries: any[] }>(`/memory/summaries?q=${encodeURIComponent(q)}`)
      .then((r) => setSummaries(r.summaries || []))
      .catch(() => setSummaries([]));
  };

  useEffect(() => {
    loadSummaries();
    api<any>("/followup/plan").then(setPlan).catch(() => {});
    api<{ active: string[] }>("/consents").then((r) => setConsents(r.active || [])).catch(() => {});
  }, []);

  const deleteSummary = async (encounterId: string) => {
    await api(`/memory/summaries/${encounterId}`, { method: "DELETE" });
    loadSummaries(query);
  };

  const syncNow = async () => {
    try {
      const next = await flushOfflineQueue();
      setSyncState(next);
    } catch { /* ignore */ }
  };

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader icon={Download} title={t.recDoctorFriendlyPdfReport} level={2} />
        <div className="flex flex-wrap items-center gap-3">
          <Button icon={Download} onClick={() => previewPdf("/records/history-export", "sushrutai-medical-report.pdf")}>
            {t.recDownloadDoctorPdfReport}
          </Button>
          <span className="rounded-full bg-surface-2 px-3 py-1.5 text-[0.875rem] font-semibold">
            {t.recSync} {syncState.state === "unsynced_pending" ? `${syncState.unsyncedCount} unsynced offline items` : t.recAllRecordsSynced}
          </span>
          {syncState.unsyncedCount > 0 && (
            <Button variant="secondary" onClick={syncNow}>{t.recSyncNow}</Button>
          )}
        </div>
      </Card>

      <Card>
        <CardHeader icon={Bell} title={t.recAiHealthInsightsProactive} level={2} />
        {(plan?.items || []).length > 0 ? (
          <ul className="space-y-2">
            {plan.items.map((it: any) => (
              <li key={it.id} className="rounded-[12px] bg-surface-2 p-3 text-[0.9375rem]">
                <span className="font-semibold">{it.title}</span>
                <span className="ml-2 text-[0.75rem] uppercase text-muted">[{it.priority}]</span>
                <p className="text-muted">{it.message}</p>
              </li>
            ))}
          </ul>
        ) : (
          <p className="text-[0.9375rem] text-muted">{t.recNoPendingFollowUps}</p>
        )}
      </Card>

      <Card>
        <CardHeader icon={Sparkles} title={t.recAutomaticConversationSummaries} level={2} />
        <div className="mb-3 flex gap-2">
          <input
            className="input flex-1"
            placeholder={t.recSearchConversationsBySymptom}
            value={query}
            onChange={(e) => { setQuery(e.target.value); loadSummaries(e.target.value); }}
          />
          <Button variant="secondary" icon={Search} onClick={() => loadSummaries(query)}>{t.searchLabel}</Button>
        </div>
        {summaries.length === 0 ? (
          <p className="text-[0.9375rem] text-muted">{t.recNoSavedConversationSummaries}</p>
        ) : (
          <ul className="space-y-2.5">
            {summaries.map((s) => (
              <li key={s.encounter_id} className="rounded-[12px] border border-border bg-surface-2 p-3 text-[0.9375rem]">
                <div className="flex items-start justify-between gap-2">
                  <div>
                    <p className="font-semibold">{s.main_complaint}</p>
                    <p className="text-[0.8125rem] text-muted">
                      {s.date_and_time} {t.recChannel} {s.channel} {t.recSpecialist} {s.suggested_specialist || "Pending"}
                    </p>
                  </div>
                  <button
                    type="button"
                    aria-label={t.recDeleteSummary}
                    onClick={() => deleteSummary(s.encounter_id)}
                    className="rounded-full p-2 text-muted hover:bg-danger-soft hover:text-danger"
                  >
                    <Trash2 className="h-4 w-4" />
                  </button>
                </div>
                {(s.symptoms || []).length > 0 && (
                  <p className="mt-1 text-[0.875rem]">{t.recSymptoms} {s.symptoms.join(", ")}</p>
                )}
              </li>
            ))}
          </ul>
        )}
      </Card>

      <Card>
        <CardHeader icon={ShieldCheck} title={t.recPrivacyActiveConsents} level={2} />
        <p className="text-[0.9375rem] text-muted">
          {t.recActiveConsents} {consents.length ? consents.join(", ") : "None"}.{" "}
          <Link href="/me/settings" className="underline">{t.recManagePrivacyDataExport}</Link>.
        </p>
      </Card>
    </div>
  );
}
