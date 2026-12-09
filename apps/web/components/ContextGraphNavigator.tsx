"use client";

import { useI18n, tx } from "@/lib/i18n";
import {
  ChevronDown, ChevronUp, Cpu, Download, GitBranch, Layers, Maximize2, Minimize2, Network, RotateCcw,
  Search, Sliders, SlidersHorizontal, Sparkles, Zap, ZoomIn, ZoomOut,
} from "lucide-react";
import Link from "next/link";
import { useEffect, useMemo, useRef, useState } from "react";
import { Card } from "@/components/ui/Card";

export interface NeuralNode {
  id: string;
  label: string;
  kind: "symptom" | "medication" | "lab" | "vital" | "condition" | "family" | "customization" | string;
  base_weight?: number;
  score: number;
  detail?: string;
}

export interface NeuralEdge {
  source: string;
  target: string;
  weight: number;
  relation: string;
  explanation: string;
}

export interface NeuralGraphData {
  enabled: boolean;
  device: string;
  gpu_boosted: boolean;
  device_name: string;
  torch_version?: string;
  latency_ms: number;
  nodes: NeuralNode[];
  edges: NeuralEdge[];
  temporal_score: number;
  cnn_motif_score: number;
  customizations: string[];
}

const KIND_STYLE: Record<string, { label: string; fill: string; stroke: string; badge: string; text: string; col: number }> = {
  symptom: { label: "Symptom", fill: "#fff1f2", stroke: "#f43f5e", badge: "bg-rose-500/10 text-rose-700 border-rose-500/30", text: "#9f1239", col: 0 },
  family: { label: "Family / Relation", fill: "#ecfdf5", stroke: "#10b981", badge: "bg-emerald-500/10 text-emerald-700 border-emerald-500/30", text: "#065f46", col: 0 },
  lab: { label: "Lab Result", fill: "#ecfeff", stroke: "#06b6d4", badge: "bg-cyan-500/10 text-cyan-700 border-cyan-500/30", text: "#155e75", col: 1 },
  vital: { label: "Vital Sign", fill: "#eff6ff", stroke: "#3b82f6", badge: "bg-blue-500/10 text-blue-700 border-blue-500/30", text: "#1e40af", col: 1 },
  condition: { label: "Condition", fill: "#fffbeb", stroke: "#f59e0b", badge: "bg-amber-500/10 text-amber-700 border-amber-500/30", text: "#92400e", col: 2 },
  medication: { label: "Medication", fill: "#f5f3ff", stroke: "#8b5cf6", badge: "bg-violet-500/10 text-violet-700 border-violet-500/30", text: "#5b21b6", col: 2 },
  customization: { label: "Response Customization", fill: "#eef2ff", stroke: "#4f46e5", badge: "bg-indigo-500/10 text-indigo-700 border-indigo-500/30", text: "#312e81", col: 3 },
};

const COL_X = [105, 305, 505, 705];
const COL_TITLES = ["Signals & Relations", "Labs & Vitals", "History & Meds", "AI Customizations"];

function trunc(s: string, max = 20): string {
  return s.length > max ? `${s.slice(0, max - 1)}…` : s;
}

/** Split a name into at most two lines of about `max` characters, for "Full names". */
function twoLines(s: string, max = 22): [string, string] {
  if (s.length <= max) return [s, ""];
  const words = s.split(/\s+/);
  let a = "";
  while (words.length && (a ? a.length + 1 : 0) + words[0].length <= max) a = a ? `${a} ${words.shift()}` : words.shift()!;
  if (!a) a = words.shift()!.slice(0, max);
  return [a, trunc(words.join(" "), max)];
}

/** How the graph is drawn: kept on this device between visits. */
interface GraphPrefs { hidden: string[]; minWeight: number; showScores: boolean; edgeLabels: boolean; straight: boolean; fullLabels: boolean }
const DEFAULT_PREFS: GraphPrefs = { hidden: [], minWeight: 0, showScores: true, edgeLabels: false, straight: false, fullLabels: false };
const PREFS_KEY = "sushrut.graphPrefs";

export function ContextGraphNavigator({ graph, liveActive = false }: { graph?: NeuralGraphData | null; liveActive?: boolean }) {
  const { t } = useI18n();
  const [filterKind, setFilterKind] = useState<string>("all");
  const [search, setSearch] = useState("");
  const [isolateNeighborhood, setIsolateNeighborhood] = useState(false);
  const [zoom, setZoom] = useState(1);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedEdgeIdx, setSelectedEdgeIdx] = useState<number | null>(null);
  const [archOpen, setArchOpen] = useState(false);
  const [maximized, setMaximized] = useState(false);
  const [customOpen, setCustomOpen] = useState(false);
  const [prefs, setPrefsState] = useState<GraphPrefs>(DEFAULT_PREFS);
  const svgRef = useRef<SVGSVGElement>(null);
  const maxBtnRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    try { const saved = localStorage.getItem(PREFS_KEY); if (saved) setPrefsState({ ...DEFAULT_PREFS, ...JSON.parse(saved) }); } catch { /* ignore */ }
  }, []);
  const setPrefs = (patch: Partial<GraphPrefs>) => setPrefsState((p) => {
    const next = { ...p, ...patch };
    try { localStorage.setItem(PREFS_KEY, JSON.stringify(next)); } catch { /* ignore */ }
    return next;
  });

  // Full screen: Esc leaves it, and the page behind does not scroll.
  useEffect(() => {
    if (!maximized) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") setMaximized(false); };
    window.addEventListener("keydown", onKey);
    maxBtnRef.current?.focus();
    return () => { document.body.style.overflow = prev; window.removeEventListener("keydown", onKey); };
  }, [maximized]);

  const nodes = graph?.nodes ?? [];
  const edges = graph?.edges ?? [];

  const activeNode = useMemo(() => {
    if (selectedId) {
      const found = nodes.find((n) => n.id === selectedId);
      if (found) return found;
    }
    return nodes.find((n) => n.kind === "customization") ?? nodes[0] ?? null;
  }, [nodes, selectedId]);

  const activeEdges = useMemo(() => {
    if (!activeNode) return [];
    return edges.filter((e) => e.source === activeNode.id || e.target === activeNode.id);
  }, [edges, activeNode]);

  const connectedToActive = useMemo(() => {
    const s = new Set<string>();
    if (activeNode) s.add(activeNode.id);
    activeEdges.forEach((e) => {
      s.add(e.source);
      s.add(e.target);
    });
    return s;
  }, [activeNode, activeEdges]);

  const filteredNodes = useMemo(() => {
    let base = nodes.filter((n) => !prefs.hidden.includes(n.kind));
    if (filterKind !== "all") {
      const connectedIds = new Set<string>();
      nodes.filter((n) => n.kind === filterKind).forEach((n) => connectedIds.add(n.id));
      edges.forEach((e) => {
        if (connectedIds.has(e.source) || connectedIds.has(e.target)) {
          connectedIds.add(e.source);
          connectedIds.add(e.target);
        }
      });
      base = base.filter((n) => connectedIds.has(n.id));
    }
    const q = search.trim().toLowerCase();
    if (q) {
      const matchedIds = new Set<string>();
      base.filter((n) => n.label.toLowerCase().includes(q) || (n.detail || "").toLowerCase().includes(q))
        .forEach((n) => matchedIds.add(n.id));
      edges.forEach((e) => {
        if (matchedIds.has(e.source) || matchedIds.has(e.target)) {
          matchedIds.add(e.source);
          matchedIds.add(e.target);
        }
      });
      base = base.filter((n) => matchedIds.has(n.id));
    }
    if (isolateNeighborhood && activeNode) {
      base = base.filter((n) => connectedToActive.has(n.id));
    }
    return base;
  }, [nodes, edges, filterKind, search, isolateNeighborhood, activeNode, connectedToActive, prefs.hidden]);

  const layout = useMemo(() => {
    const buckets: NeuralNode[][] = [[], [], [], []];
    filteredNodes.forEach((n) => {
      const col = KIND_STYLE[n.kind]?.col ?? 1;
      buckets[col].push(n);
    });
    const maxRows = Math.max(1, ...buckets.map((b) => b.length));
    const svgHeight = Math.max(320, 88 + maxRows * (prefs.fullLabels ? 82 : 68));
    const pos = new Map<string, { x: number; y: number }>();

    buckets.forEach((colNodes, cIdx) => {
      const count = colNodes.length;
      if (count === 0) return;
      const span = svgHeight - 90;
      const step = span / (count + 1);
      colNodes.forEach((n, rIdx) => {
        pos.set(n.id, { x: COL_X[cIdx], y: 52 + step * (rIdx + 1) });
      });
    });

    return { pos, svgHeight };
  }, [filteredNodes, prefs.fullLabels]);
  const nodeH = prefs.fullLabels ? 60 : 46;

  // Save what is on screen as a picture: the graph drawn on white, with a title and the date.
  const downloadPng = async () => {
    const svg = svgRef.current;
    if (!svg) return;
    const { width: w, height: h } = svg.viewBox.baseVal;
    const font = getComputedStyle(document.body).fontFamily;
    const clone = svg.cloneNode(true) as SVGSVGElement;
    clone.setAttribute("xmlns", "http://www.w3.org/2000/svg");
    clone.setAttribute("width", String(w));
    clone.setAttribute("height", String(h));
    clone.setAttribute("font-family", font);
    clone.querySelectorAll("title").forEach((el) => el.remove());
    // The picture shows the whole graph clearly: no fading around the selected box, no faint links.
    clone.querySelectorAll<SVGGElement>("g[style]").forEach((el) => { el.style.opacity = "1"; });
    clone.querySelectorAll("path[stroke-opacity]").forEach((el) => {
      if (Number(el.getAttribute("stroke-opacity")) < 0.65) el.setAttribute("stroke-opacity", "0.65");
    });
    const img = new Image();
    await new Promise<void>((res, rej) => {
      img.onload = () => res(); img.onerror = () => rej(new Error("svg"));
      img.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(new XMLSerializer().serializeToString(clone))}`;
    });
    const scale = 2, head = 48;
    const canvas = document.createElement("canvas");
    canvas.width = w * scale; canvas.height = (h + head) * scale;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    ctx.scale(scale, scale);
    ctx.fillStyle = "#ffffff"; ctx.fillRect(0, 0, w, h + head);
    const now = new Date();
    ctx.fillStyle = "#0f172a"; ctx.font = `700 15px ${font}`;
    ctx.fillText(`SushrutAI · ${t.uiNeuralClinicalCorrelationGraph}`, 16, 24);
    ctx.fillStyle = "#64748b"; ctx.font = `500 11px ${font}`;
    ctx.fillText(now.toLocaleString(), 16, 40);
    ctx.drawImage(img, 0, head, w, h);
    canvas.toBlob((blob) => {
      if (!blob) return;
      const a = document.createElement("a");
      a.href = URL.createObjectURL(blob);
      a.download = `sushrutai-context-graph-${now.toISOString().slice(0, 10)}.png`;
      document.body.appendChild(a); a.click(); a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    }, "image/png");
  };

  const selectedEdge = selectedEdgeIdx !== null ? edges[selectedEdgeIdx] ?? null : null;
  const topScoredNodes = useMemo(
    () => [...nodes].sort((a, b) => (b.score ?? 0) - (a.score ?? 0)).slice(0, 5),
    [nodes],
  );

  if (!graph) return null;

  if (graph.enabled === false) {
    return (
      <Card className="border-dashed">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-surface-2 text-muted">
              <Network className="h-5 w-5" />
            </div>
            <div>
              <h2 className="text-[1.0625rem] font-bold">{t.uiNeuralCorrelationNavigatorIs}</h2>
              <p className="text-[0.875rem] text-muted">
                {t.uiTurnOnTheGnn}
              </p>
            </div>
          </div>
          <Link href="/me/settings" className="btn btn-secondary min-h-10 gap-2 text-sm">
            <Sliders className="h-4 w-4" /> {t.uiOpenSettings}
          </Link>
        </div>
      </Card>
    );
  }

  return (
    <>
    {maximized && <div aria-hidden className="fixed inset-0 z-[65] bg-black/50" onClick={() => setMaximized(false)} />}
    <Card
      role={maximized ? "dialog" : undefined}
      aria-modal={maximized ? true : undefined}
      aria-label={maximized ? t.uiNeuralContextCorrelationNavigator : undefined}
      className={`border-brand/25 bg-gradient-to-br from-surface via-surface to-brand-soft/20 p-0 ${
        maximized ? "fixed inset-2 z-[70] overflow-auto sm:inset-4" : "overflow-hidden"}`}>
      {/* Header + GPU/CPU & Model Telemetry + Architecture Expand Button */}
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-border/80 px-5 py-4">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand/10 text-brand">
            <Network className="h-5 w-5" />
          </div>
          <div>
            <h2 className="text-[1.0625rem] font-bold tracking-tight">{t.uiNeuralContextCorrelationNavigator}</h2>
            <p className="text-[0.8125rem] text-muted">
              {t.uiClickAnyNodeOr}
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2 text-[0.75rem] font-semibold">
          {liveActive && (
            <span className="inline-flex items-center gap-1.5 rounded-full border border-brand/40 bg-brand/10 px-2.5 py-1 text-brand">
              <span className="h-2 w-2 animate-ping rounded-full bg-brand" />
              {t.uiLiveSync}
            </span>
          )}
          <span
            className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 ${
              graph.gpu_boosted
                ? "border-emerald-500/40 bg-emerald-500/10 text-emerald-700"
                : "border-border bg-surface-2 text-text"
            }`}
            title={graph.device_name}
          >
            {graph.gpu_boosted ? <Zap className="h-3.5 w-3.5" /> : <Cpu className="h-3.5 w-3.5" />}
            {graph.gpu_boosted ? t.uiGpuBoosted : t.uiCpuEngine} · {graph.latency_ms} ms
          </span>
          <span className="rounded-full border border-border bg-surface-2 px-2.5 py-1">
            {t.uiRnnTemporal} {(graph.temporal_score * 100).toFixed(0)}%
          </span>
          <span className="rounded-full border border-border bg-surface-2 px-2.5 py-1">
            {t.ui1dCnnMotif} {(graph.cnn_motif_score * 100).toFixed(0)}%
          </span>
          <button
            type="button"
            onClick={() => setArchOpen((v) => !v)}
            aria-expanded={archOpen}
            className="inline-flex items-center gap-1.5 rounded-full border border-brand/40 bg-brand/10 px-3 py-1 text-brand transition hover:bg-brand/15"
          >
            <Layers className="h-3.5 w-3.5" />
            {t.uiArchitecture}
            {archOpen ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
          </button>
          <Link
            href="/me/settings"
            className="inline-flex items-center gap-1 rounded-full border border-border bg-surface px-2.5 py-1 text-muted hover:border-brand hover:text-brand"
          >
            <Sliders className="h-3 w-3" /> {t.settingsGear}
          </Link>
        </div>
      </div>

      {/* Expandable Neural Architecture Explorer */}
      {archOpen && (
        <div className="border-b border-border/80 bg-surface-2/70 px-5 py-4">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="text-[0.9375rem] font-bold">{t.uiMultiModalNeuralCorrelation}</h3>
              <p className="text-[0.8125rem] text-muted">
                {t.uiHardware} <span className="font-semibold text-text">{graph.device_name}</span> · Torch{" "}
                <span className="font-mono">{graph.torch_version || "2.x"}</span> {t.uiEndToEndLatency}{" "}
                <span className="font-semibold text-text">{graph.latency_ms} ms</span>
              </p>
            </div>
            <span className="rounded-full bg-indigo-500/10 px-3 py-1 text-[0.75rem] font-semibold text-indigo-700">
              {nodes.length} {t.uiNodes} {edges.length} {t.uiWeightedEdges}
            </span>
          </div>

          <div className="grid gap-3 md:grid-cols-3">
            {/* Stage 1: GNN */}
            <div className="rounded-2xl border border-border bg-surface p-3.5">
              <div className="flex items-center justify-between">
                <span className="text-[0.6875rem] font-bold uppercase tracking-wider text-indigo-600">{t.uiStage1SpatialGraph}</span>
                <span className="rounded-md bg-indigo-500/10 px-2 py-0.5 font-mono text-[0.7rem] font-semibold text-indigo-700">ClinicalGNN</span>
              </div>
              <p className="mt-1 text-[0.875rem] font-bold">{t.ui2LayerNormalizedMessage}</p>
              <p className="mt-1 text-[0.75rem] text-muted">
                {t.uiPropagatesClinicalWeightsAcross}{" "}
                <span className="font-mono">D⁻¹/²(A+I)D⁻¹/²</span> {t.uiWithReluResidualFusion}
              </p>
              {topScoredNodes.length > 0 && (
                <div className="mt-2.5 space-y-1.5">
                  {topScoredNodes.slice(0, 3).map((n) => (
                    <button
                      key={n.id}
                      type="button"
                      onClick={() => { setSelectedId(n.id); setSelectedEdgeIdx(null); }}
                      className="block w-full text-left"
                    >
                      <div className="flex justify-between text-[0.75rem]">
                        <span className="truncate font-medium">{n.label}</span>
                        <span className="font-bold text-brand">{Math.round(n.score * 100)}%</span>
                      </div>
                      <div className="mt-0.5 h-1.5 w-full overflow-hidden rounded-full bg-surface-2">
                        <div className="h-full rounded-full bg-indigo-500" style={{ width: `${Math.round(n.score * 100)}%` }} />
                      </div>
                    </button>
                  ))}
                </div>
              )}
            </div>

            {/* Stage 2: RNN */}
            <div className="rounded-2xl border border-border bg-surface p-3.5">
              <div className="flex items-center justify-between">
                <span className="text-[0.6875rem] font-bold uppercase tracking-wider text-emerald-600">{t.uiStage2Sequence}</span>
                <span className="rounded-md bg-emerald-500/10 px-2 py-0.5 font-mono text-[0.7rem] font-semibold text-emerald-700">TemporalRNN (GRU)</span>
              </div>
              <p className="mt-1 text-[0.875rem] font-bold">{t.uiChronologicalTrajectoryEncoder}</p>
              <p className="mt-1 text-[0.75rem] text-muted">
                {t.uiEncodes4DChronological} <span className="font-mono">[kind, severity, Δt, weight]</span> {t.uiThroughAGruHidden}
              </p>
              <div className="mt-3">
                <div className="flex justify-between text-[0.75rem] font-semibold">
                  <span>{t.uiTemporalTrajectoryScore}</span>
                  <span className="text-emerald-700">{(graph.temporal_score * 100).toFixed(1)}%</span>
                </div>
                <div className="mt-1 h-2 w-full overflow-hidden rounded-full bg-surface-2">
                  <div className="h-full rounded-full bg-emerald-500 transition-all" style={{ width: `${Math.round(graph.temporal_score * 100)}%` }} />
                </div>
              </div>
            </div>

            {/* Stage 3: 1D-CNN */}
            <div className="rounded-2xl border border-border bg-surface p-3.5">
              <div className="flex items-center justify-between">
                <span className="text-[0.6875rem] font-bold uppercase tracking-wider text-cyan-600">{t.uiStage3Biomarkers}</span>
                <span className="rounded-md bg-cyan-500/10 px-2 py-0.5 font-mono text-[0.7rem] font-semibold text-cyan-700">MotifCNN1D</span>
              </div>
              <p className="mt-1 text-[0.875rem] font-bold">{t.ui1dConvolutionalTrendScanner}</p>
              <p className="mt-1 text-[0.75rem] text-muted">
                {t.uiSlides1dKernels}<span className="font-mono">Conv1d → ReLU → MaxPool</span>{t.uiOverNumericVitalLab}
              </p>
              <div className="mt-3">
                <div className="flex justify-between text-[0.75rem] font-semibold">
                  <span>{t.uiBiomarkerMotifScore}</span>
                  <span className="text-cyan-700">{(graph.cnn_motif_score * 100).toFixed(1)}%</span>
                </div>
                <div className="mt-1 h-2 w-full overflow-hidden rounded-full bg-surface-2">
                  <div className="h-full rounded-full bg-cyan-500 transition-all" style={{ width: `${Math.round(graph.cnn_motif_score * 100)}%` }} />
                </div>
              </div>
            </div>
          </div>
        </div>
      )}

      {nodes.length === 0 ? (
        <div className="p-6 text-center text-[0.9375rem] text-muted">
          {t.uiNoClinicalEventsRecorded}
        </div>
      ) : (
        <>
          {/* Interactive Filter, Search & Canvas Controls Bar */}
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border/60 bg-surface-2/60 px-5 py-2.5">
            <div className="flex flex-wrap items-center gap-1.5">
              {[
                { id: "all", label: `${t.graphAll} (${nodes.length})` },
                { id: "symptom", label: t.graphSymptoms },
                { id: "lab", label: t.graphLabs },
                { id: "vital", label: t.graphVitals },
                { id: "condition", label: t.graphConditions },
                { id: "medication", label: t.graphMeds },
                { id: "family", label: t.uiFamilyRelations },
                { id: "customization", label: t.graphCustomizations },
              ].filter((tab) => tab.id === "all" || !prefs.hidden.includes(tab.id)).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setFilterKind(tab.id)}
                  className={`rounded-full px-3 py-1 text-[0.75rem] font-semibold transition ${
                    filterKind === tab.id
                      ? "bg-brand text-white shadow-sm"
                      : "bg-surface text-muted hover:bg-surface-2 hover:text-text"
                  }`}
                >
                  {tab.label}
                </button>
              ))}
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              <div className="relative">
                <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-muted" />
                <input
                  type="search"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder={t.uiFindNode}
                  aria-label={t.uiSearchGraphNodes}
                  className="h-8 w-36 rounded-full border border-border bg-surface pl-8 pr-3 text-[0.75rem] outline-none focus:border-brand"
                />
              </div>
              <button
                type="button"
                onClick={() => setIsolateNeighborhood((v) => !v)}
                aria-pressed={isolateNeighborhood}
                className={`rounded-full border px-2.5 py-1 text-[0.75rem] font-semibold transition ${
                  isolateNeighborhood
                    ? "border-brand bg-brand/10 text-brand"
                    : "border-border bg-surface text-muted hover:text-text"
                }`}
              >
                {t.uiIsolatePath}
              </button>
              <div className="inline-flex items-center rounded-full border border-border bg-surface">
                <button
                  type="button"
                  onClick={() => setZoom((z) => Math.max(0.75, +(z - 0.15).toFixed(2)))}
                  aria-label={t.zoomOut}
                  className="p-1.5 text-muted hover:text-text"
                >
                  <ZoomOut className="h-3.5 w-3.5" />
                </button>
                <span className="px-1 text-[0.7rem] font-semibold text-muted">{Math.round(zoom * 100)}%</span>
                <button
                  type="button"
                  onClick={() => setZoom((z) => Math.min(1.6, +(z + 0.15).toFixed(2)))}
                  aria-label={t.zoomIn}
                  className="p-1.5 text-muted hover:text-text"
                >
                  <ZoomIn className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  onClick={() => { setZoom(1); setFilterKind("all"); setSearch(""); setIsolateNeighborhood(false); setSelectedEdgeIdx(null); }}
                  aria-label={t.uiResetView}
                  className="p-1.5 text-muted hover:text-text"
                >
                  <RotateCcw className="h-3.5 w-3.5" />
                </button>
              </div>
              <button
                type="button"
                onClick={() => setCustomOpen((v) => !v)}
                aria-expanded={customOpen}
                className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[0.75rem] font-semibold transition ${
                  customOpen ? "border-brand bg-brand/10 text-brand" : "border-border bg-surface text-muted hover:text-text"
                }`}
              >
                <SlidersHorizontal className="h-3.5 w-3.5" /> {t.graphCustomize}
              </button>
              <button
                type="button"
                onClick={() => { void downloadPng(); }}
                className="inline-flex items-center gap-1.5 rounded-full border border-border bg-surface px-2.5 py-1 text-[0.75rem] font-semibold text-muted transition hover:text-text"
              >
                <Download className="h-3.5 w-3.5" /> {t.graphDownloadPng}
              </button>
              <button
                ref={maxBtnRef}
                type="button"
                onClick={() => setMaximized((v) => !v)}
                aria-pressed={maximized}
                aria-label={maximized ? t.graphRestore : t.graphMaximize}
                title={maximized ? t.graphRestore : t.graphMaximize}
                className="inline-flex items-center gap-1.5 rounded-full border border-border bg-surface px-2.5 py-1 text-[0.75rem] font-semibold text-muted transition hover:text-text"
              >
                {maximized ? <Minimize2 className="h-3.5 w-3.5" /> : <Maximize2 className="h-3.5 w-3.5" />}
                {maximized ? t.graphRestore : t.graphMaximize}
              </button>
            </div>
          </div>

          {customOpen && (
            <div className="grid gap-4 border-b border-border/60 bg-surface-2/40 px-5 py-3.5 text-[0.8125rem] md:grid-cols-[1.4fr_1fr_1fr]">
              <fieldset>
                <legend className="mb-1.5 font-semibold">{t.graphShowKinds}</legend>
                <div className="flex flex-wrap gap-1.5">
                  {Object.entries(KIND_STYLE).map(([kind, st]) => {
                    const on = !prefs.hidden.includes(kind);
                    return (
                      <button
                        key={kind}
                        type="button"
                        aria-pressed={on}
                        onClick={() => setPrefs({ hidden: on ? [...prefs.hidden, kind] : prefs.hidden.filter((k) => k !== kind) })}
                        className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[0.75rem] font-semibold transition ${
                          on ? "border-border bg-surface text-text" : "border-dashed border-border bg-transparent text-muted line-through"
                        }`}
                      >
                        <span aria-hidden className="h-2.5 w-2.5 rounded-full" style={{ background: on ? st.stroke : "transparent", border: `1.5px solid ${st.stroke}` }} />
                        {tx(t, st.label)}
                      </button>
                    );
                  })}
                </div>
              </fieldset>
              <div>
                <label htmlFor="graph-min-weight" className="mb-1.5 flex justify-between font-semibold">
                  <span>{t.graphMinLink}</span>
                  <span className="text-brand">{Math.round(prefs.minWeight * 100)}%</span>
                </label>
                <input
                  id="graph-min-weight"
                  type="range"
                  min={0}
                  max={0.9}
                  step={0.05}
                  value={prefs.minWeight}
                  onChange={(e) => setPrefs({ minWeight: Number(e.target.value) })}
                  className="w-full accent-[var(--brand)]"
                />
                <p className="mt-1 text-[0.75rem] text-muted">{t.graphMinLinkHelp}</p>
              </div>
              <div className="space-y-1.5">
                {([
                  ["showScores", t.graphShowScores],
                  ["edgeLabels", t.graphLinkLabels],
                  ["straight", t.graphStraight],
                  ["fullLabels", t.graphFullNames],
                ] as const).map(([k, label]) => (
                  <label key={k} className="flex cursor-pointer items-center gap-2">
                    <input type="checkbox" checked={prefs[k]} onChange={(e) => setPrefs({ [k]: e.target.checked })} className="h-4 w-4 accent-[var(--brand)]" />
                    {label}
                  </label>
                ))}
                <button type="button" onClick={() => setPrefsState(() => { try { localStorage.removeItem(PREFS_KEY); } catch { /* ignore */ } return DEFAULT_PREFS; })}
                  className="mt-1 text-[0.75rem] font-semibold text-brand hover:underline">
                  {t.graphDefaults}
                </button>
              </div>
            </div>
          )}

          {/* Interactive Graph + Inspector */}
          <div className="grid gap-0 lg:grid-cols-[1.65fr_1fr]">
            <div className="overflow-auto border-b border-border/70 bg-surface/70 p-3 lg:border-b-0 lg:border-e">
              <div style={{ transform: `scale(${zoom})`, transformOrigin: "top left", width: `${100 / zoom}%` }}>
                <svg
                  ref={svgRef}
                  viewBox={`0 0 810 ${layout.svgHeight}`}
                  className="h-auto w-full min-w-[640px] select-none"
                  role="img"
                  aria-label={t.uiNeuralClinicalCorrelationGraph}
                >
                  <defs>
                    <filter id="nodeGlow" x="-20%" y="-20%" width="140%" height="140%">
                      <feDropShadow dx="0" dy="2" stdDeviation="3" floodColor="#4f46e5" floodOpacity="0.22" />
                    </filter>
                  </defs>

                  {/* Column Headers */}
                  {COL_TITLES.map((title, i) => (
                    <text
                      key={title}
                      x={COL_X[i]}
                      y={24}
                      textAnchor="middle"
                      fill="#64748b"
                      fontSize={11}
                      fontWeight={700}
                      letterSpacing="0.06em"
                    >
                      {tx(t, title).toUpperCase()}
                    </text>
                  ))}

                  {/* Clickable Edges */}
                  {edges.map((e, idx) => {
                    const p1 = layout.pos.get(e.source);
                    const p2 = layout.pos.get(e.target);
                    if (!p1 || !p2 || e.weight < prefs.minWeight) return null;
                    const isEdgeSelected = selectedEdgeIdx === idx;
                    const isHighlighted =
                      isEdgeSelected ||
                      (activeNode && (e.source === activeNode.id || e.target === activeNode.id));
                    const dx = (p2.x - p1.x) * 0.45;
                    const d = prefs.straight
                      ? `M ${p1.x + 76} ${p1.y} L ${p2.x - 76} ${p2.y}`
                      : `M ${p1.x + 76} ${p1.y} C ${p1.x + 76 + dx} ${p1.y}, ${p2.x - 76 - dx} ${p2.y}, ${p2.x - 76} ${p2.y}`;
                    return (
                      <g key={`${e.source}-${e.target}-${idx}`} onClick={() => setSelectedEdgeIdx(idx)} className="cursor-pointer">
                        <path d={d} fill="none" stroke="transparent" strokeWidth={12} />
                        <path
                          d={d}
                          fill="none"
                          stroke={isEdgeSelected ? "#f59e0b" : isHighlighted ? "#4f46e5" : "#cbd5e1"}
                          strokeWidth={isEdgeSelected ? 3.5 : isHighlighted ? Math.max(2.2, e.weight * 3.2) : 1.4}
                          strokeOpacity={activeNode || isEdgeSelected ? (isHighlighted ? 0.95 : 0.3) : 0.65}
                          strokeDasharray={isHighlighted ? "6 4" : undefined}
                        />
                      </g>
                    );
                  })}

                  {/* Nodes */}
                  {filteredNodes.map((n) => {
                    const p = layout.pos.get(n.id);
                    if (!p) return null;
                    const style = KIND_STYLE[n.kind] ?? KIND_STYLE.symptom;
                    const isSelected = activeNode?.id === n.id;
                    const isDimmed = activeNode ? !connectedToActive.has(n.id) : false;
                    return (
                      <g
                        key={n.id}
                        transform={`translate(${p.x - 76}, ${p.y - nodeH / 2})`}
                        onClick={() => { setSelectedId(n.id); setSelectedEdgeIdx(null); }}
                        className="cursor-pointer"
                        style={{ opacity: isDimmed ? 0.45 : 1, transition: "opacity 160ms ease" }}
                        filter={isSelected ? "url(#nodeGlow)" : undefined}
                      >
                        <title>{`${n.label} (${Math.round((n.score ?? 0) * 100)}%)${n.detail ? ` — ${n.detail}` : ""}`}</title>
                        <rect
                          width={152}
                          height={nodeH}
                          rx={12}
                          fill={style.fill}
                          stroke={style.stroke}
                          strokeWidth={isSelected ? 2.5 : 1.3}
                        />
                        <text x={10} y={17} fontSize={9.5} fontWeight={700} fill={style.stroke}>
                          {trunc(tx(t, style.label).toUpperCase(), prefs.showScores ? 17 : 26)}
                        </text>
                        {prefs.showScores && (
                          <text x={142} y={17} textAnchor="end" fontSize={9.5} fontWeight={700} fill={style.text}>
                            {Math.round((n.score ?? 0) * 100)}%
                          </text>
                        )}
                        {prefs.fullLabels ? (
                          twoLines(n.label).map((line, i) => line && (
                            <text key={i} x={10} y={34 + i * 15} fontSize={11.5} fontWeight={600} fill={style.text}>{line}</text>
                          ))
                        ) : (
                          <text x={10} y={34} fontSize={11.5} fontWeight={600} fill={style.text}>
                            {trunc(n.label, 19)}
                          </text>
                        )}
                      </g>
                    );
                  })}

                  {/* Link names: drawn last, so boxes never cover them */}
                  {prefs.edgeLabels && edges.map((e, idx) => {
                    const p1 = layout.pos.get(e.source);
                    const p2 = layout.pos.get(e.target);
                    if (!p1 || !p2 || e.weight < prefs.minWeight) return null;
                    const isHighlighted = selectedEdgeIdx === idx || (activeNode && (e.source === activeNode.id || e.target === activeNode.id));
                    return (
                      <text
                        key={`lbl-${idx}`}
                        x={(p1.x + p2.x) / 2}
                        y={(p1.y + p2.y) / 2 - 4}
                        textAnchor="middle"
                        fontSize={9}
                        fontWeight={600}
                        fill={isHighlighted ? "#3730a3" : "#475569"}
                        stroke="#ffffff"
                        strokeWidth={3}
                        paintOrder="stroke"
                        pointerEvents="none"
                      >
                        {`${e.relation.replace(/_/g, " ")} · ${Math.round(e.weight * 100)}%`}
                      </text>
                    );
                  })}
                </svg>
              </div>
            </div>

            {/* Right Inspector & Customizations */}
            <div className="flex flex-col justify-between gap-4 bg-surface p-4">
              {selectedEdge ? (
                <div className="space-y-2.5 rounded-2xl border border-amber-500/30 bg-amber-500/5 p-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="rounded-full bg-amber-500/15 px-2.5 py-0.5 text-[0.7rem] font-bold uppercase text-amber-800">
                      {t.uiEdge} {selectedEdge.relation.replace(/_/g, " ")}
                    </span>
                    <button
                      type="button"
                      onClick={() => setSelectedEdgeIdx(null)}
                      className="text-[0.75rem] font-semibold text-muted hover:text-text"
                    >
                      {t.uiClear}
                    </button>
                  </div>
                  <p className="text-[0.875rem] font-bold">
                    {(nodes.find((n) => n.id === selectedEdge.source)?.label ?? selectedEdge.source)} →{" "}
                    {(nodes.find((n) => n.id === selectedEdge.target)?.label ?? selectedEdge.target)}
                  </p>
                  <p className="text-[0.8125rem] text-muted">{selectedEdge.explanation}</p>
                  <p className="text-[0.75rem] font-semibold text-brand">
                    {t.uiCorrelationWeight} {Math.round(selectedEdge.weight * 100)}%
                  </p>
                </div>
              ) : null}

              {activeNode && (
                <div className="space-y-3">
                  <div className="flex items-start justify-between gap-2">
                    <div>
                      <span
                        className={`inline-block rounded-full border px-2.5 py-0.5 text-[0.6875rem] font-bold uppercase tracking-wide ${
                          (KIND_STYLE[activeNode.kind] ?? KIND_STYLE.symptom).badge
                        }`}
                      >
                        {tx(t, (KIND_STYLE[activeNode.kind] ?? KIND_STYLE.symptom).label)}
                      </span>
                      <h3 className="mt-1.5 text-[1rem] font-bold leading-snug">{activeNode.label}</h3>
                    </div>
                    <div className="rounded-xl bg-surface-2 px-2.5 py-1 text-right">
                      <div className="text-[0.65rem] font-bold uppercase text-muted">{t.uiGnnScore}</div>
                      <div className="text-[0.9375rem] font-extrabold text-brand">
                        {Math.round((activeNode.score ?? 0) * 100)}%
                      </div>
                    </div>
                  </div>

                  {activeNode.detail && (
                    <p className="rounded-xl bg-surface-2 px-3 py-2 text-[0.8125rem] text-muted">
                      {activeNode.detail}
                    </p>
                  )}

                  <div>
                    <div className="mb-1.5 flex items-center gap-1.5 text-[0.75rem] font-bold uppercase tracking-wide text-muted">
                      <GitBranch className="h-3.5 w-3.5" /> {t.uiConnectedCorrelations}{activeEdges.length})
                    </div>
                    {activeEdges.length === 0 ? (
                      <p className="text-[0.8125rem] text-muted">{t.uiNoDirectEdgesFor}</p>
                    ) : (
                      <ul className="max-h-44 space-y-1.5 overflow-y-auto pr-1">
                        {activeEdges.map((e, i) => {
                          const otherId = e.source === activeNode.id ? e.target : e.source;
                          const other = nodes.find((n) => n.id === otherId);
                          return (
                            <li key={`${otherId}-${i}`}>
                              <button
                                type="button"
                                onClick={() => { setSelectedId(otherId); setSelectedEdgeIdx(null); }}
                                className="w-full rounded-xl border border-border bg-surface-2 p-2.5 text-left transition hover:border-brand"
                              >
                                <div className="flex items-center justify-between gap-2 text-[0.8125rem] font-semibold">
                                  <span className="truncate">{other?.label ?? otherId}</span>
                                  <span className="shrink-0 text-[0.75rem] text-brand">
                                    {Math.round(e.weight * 100)}%
                                  </span>
                                </div>
                                <p className="mt-0.5 text-[0.75rem] text-muted">{e.explanation}</p>
                              </button>
                            </li>
                          );
                        })}
                      </ul>
                    )}
                  </div>
                </div>
              )}

              {graph.customizations.length > 0 && (
                <div className="rounded-2xl border border-indigo-500/20 bg-indigo-500/5 p-3">
                  <div className="mb-1.5 flex items-center gap-1.5 text-[0.75rem] font-bold uppercase tracking-wide text-indigo-700">
                    <Sparkles className="h-3.5 w-3.5" /> {t.uiHowThisCustomizesResponses}
                  </div>
                  <ul className="space-y-1 text-[0.8125rem] text-text">
                    {graph.customizations.map((c, idx) => (
                      <li key={idx} className="flex items-start gap-1.5">
                        <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-indigo-600" />
                        <span>{c}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </div>
          </div>
        </>
      )}
    </Card>
    </>
  );
}
