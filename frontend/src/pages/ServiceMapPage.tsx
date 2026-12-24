import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Background,
  Controls,
  Edge,
  Handle,
  MarkerType,
  Node,
  NodeProps,
  Position,
  ReactFlow,
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { Server, X } from 'lucide-react';
import { apiFetch } from '../lib/api';
import { useProject } from '../context/ProjectContext';
import { EmptyState, ErrorBanner, useChartTheme } from '../components/ui/Primitives';

interface ServiceNodeMetrics {
  serviceName: string;
  requestCount: number;
  errorCount: number;
  errorRatePercent: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  p99LatencyMs: number;
}

interface ServiceMapResponse {
  nodes: ServiceNodeMetrics[];
  edges: Array<{
    sourceService: string;
    targetService: string;
    callCount: number;
    errorRatePercent: number;
    avgLatencyMs: number;
  }>;
}

type CustomNodeData = {
  metrics: ServiceNodeMetrics;
  selected: boolean;
};

function ServiceNodeCard({ data }: NodeProps<Node<CustomNodeData>>) {
  const { metrics, selected } = data;
  const health =
    metrics.errorRatePercent > 5 ? 'danger' : metrics.errorRatePercent > 1 ? 'warning' : 'healthy';
  const borderClass =
    health === 'danger'
      ? 'border-rose-500/80'
      : health === 'warning'
        ? 'border-amber-500/80'
        : 'border-indigo-500/60';
  const dotClass =
    health === 'danger' ? 'bg-rose-500' : health === 'warning' ? 'bg-amber-500' : 'bg-emerald-500';

  return (
    <div
      className={`w-[240px] rounded-xl bg-white dark:bg-slate-900 border-2 ${borderClass} ${
        selected ? 'ring-4 ring-indigo-500/25' : ''
      } shadow-lg p-3.5 text-slate-900 dark:text-slate-100`}
    >
      <Handle type="target" position={Position.Left} className="!w-2.5 !h-2.5 !bg-indigo-500 !border-0" />
      <div className="flex items-center justify-between gap-2 mb-2.5">
        <div className="flex items-center gap-2 min-w-0">
          <div className="p-1.5 rounded-lg bg-indigo-50 dark:bg-indigo-500/15 text-indigo-600 dark:text-indigo-400 shrink-0">
            <Server className="w-3.5 h-3.5" />
          </div>
          <span className="text-xs font-semibold truncate">{metrics.serviceName}</span>
        </div>
        <span className={`w-2.5 h-2.5 rounded-full shrink-0 ${dotClass}`} title={`Health: ${health}`} />
      </div>
      <div className="grid grid-cols-3 gap-2 pt-2 border-t border-slate-200 dark:border-slate-800 text-xs">
        <div>
          <div className="text-[11px] text-slate-500 dark:text-slate-400">Reqs</div>
          <div className="font-semibold tabular-nums">{metrics.requestCount.toLocaleString()}</div>
        </div>
        <div>
          <div className="text-[11px] text-slate-500 dark:text-slate-400">Err %</div>
          <div
            className={`font-semibold tabular-nums ${
              health === 'danger'
                ? 'text-rose-500'
                : health === 'warning'
                  ? 'text-amber-500'
                  : 'text-emerald-500'
            }`}
          >
            {metrics.errorRatePercent.toFixed(1)}%
          </div>
        </div>
        <div>
          <div className="text-[11px] text-slate-500 dark:text-slate-400">P95</div>
          <div className="font-semibold tabular-nums">{metrics.p95LatencyMs.toFixed(0)}ms</div>
        </div>
      </div>
      <Handle type="source" position={Position.Right} className="!w-2.5 !h-2.5 !bg-indigo-500 !border-0" />
    </div>
  );
}

const nodeTypes = { serviceCard: ServiceNodeCard };

export function ServiceMapPage() {
  const { activeProjectId, rangeHours } = useProject();
  const chart = useChartTheme();
  const [data, setData] = useState<ServiceMapResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [selectedName, setSelectedName] = useState<string | null>(null);

  const loadData = useCallback(() => {
    if (!activeProjectId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<ServiceMapResponse>(`/v1/projects/${activeProjectId}/service-map?from=${from}&to=${to}`)
      .then(setData)
      .catch((err) => {
        setData(null);
        setError(err instanceof Error ? err.message : 'Unable to load service map.');
      })
      .finally(() => setLoading(false));
  }, [activeProjectId, rangeHours]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  const nodes: Node<CustomNodeData>[] = useMemo(() => {
    if (!data) return [];
    return data.nodes.map((n, idx) => ({
      id: n.serviceName,
      type: 'serviceCard',
      position: { x: 60 + (idx % 3) * 330, y: 80 + Math.floor(idx / 3) * 180 },
      data: { metrics: n, selected: selectedName === n.serviceName },
    }));
  }, [data, selectedName]);

  const edges: Edge[] = useMemo(() => {
    if (!data) return [];
    return data.edges.map((e) => {
      const color = e.errorRatePercent > 5 ? chart.danger : e.errorRatePercent > 1 ? chart.warning : chart.primary;
      return {
        id: `${e.sourceService}->${e.targetService}`,
        source: e.sourceService,
        target: e.targetService,
        label: `${e.callCount} calls · ${e.avgLatencyMs.toFixed(1)} ms`,
        animated: true,
        style: { stroke: color, strokeWidth: 2 },
        markerEnd: { type: MarkerType.ArrowClosed, color },
      };
    });
  }, [data, chart.danger, chart.warning, chart.primary]);

  const selectedMetrics = useMemo(
    () => data?.nodes.find((n) => n.serviceName === selectedName) ?? null,
    [data, selectedName],
  );

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Service Map</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Interactive dependency topology · click any service node to inspect detailed latency &amp; error metrics.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3 text-xs text-slate-500 dark:text-slate-400">
          <span className="inline-flex items-center gap-1.5">
            <span className="w-2.5 h-2.5 rounded-full bg-emerald-500" /> Healthy (&le;1%)
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="w-2.5 h-2.5 rounded-full bg-amber-500" /> Elevated (1–5%)
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="w-2.5 h-2.5 rounded-full bg-rose-500" /> Critical (&gt;5%)
          </span>
        </div>
      </div>

      {error && <ErrorBanner message={error} onRetry={loadData} />}

      <div className="grid grid-cols-1 lg:grid-cols-4 gap-5">
        <div
          className={`${
            selectedMetrics ? 'lg:col-span-3' : 'lg:col-span-4'
          } h-[500px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950 overflow-hidden shadow-sm`}
        >
          {loading ? (
            <div className="h-full flex items-center justify-center text-sm text-slate-400 animate-pulse">
              Loading topology...
            </div>
          ) : nodes.length > 0 ? (
            <ReactFlow
              nodes={nodes}
              edges={edges}
              nodeTypes={nodeTypes}
              onNodeClick={(_, node) => setSelectedName(node.id)}
              onPaneClick={() => setSelectedName(null)}
              fitView
              fitViewOptions={{ padding: 0.25 }}
            >
              <Background color={chart.grid} gap={20} size={1.2} />
              <Controls showInteractive={false} />
            </ReactFlow>
          ) : (
            <div className="h-full flex items-center justify-center">
              <EmptyState
                title="No service-to-service traffic observed"
                description="Send distributed HTTP, OpenTelemetry, or Kafka traces in the selected time range to render the live dependency graph."
              />
            </div>
          )}
        </div>

        {selectedMetrics && (
          <aside className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4 shadow-sm h-fit">
            <div className="flex items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="text-xs uppercase tracking-wider text-slate-500 dark:text-slate-400">Selected Service</div>
                <h2 className="text-base font-semibold truncate mt-0.5">{selectedMetrics.serviceName}</h2>
              </div>
              <button
                type="button"
                aria-label="Close service details"
                onClick={() => setSelectedName(null)}
                className="p-1 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="grid grid-cols-2 gap-3 text-xs">
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">Requests</div>
                <div className="text-lg font-semibold tabular-nums mt-0.5">
                  {selectedMetrics.requestCount.toLocaleString()}
                </div>
              </div>
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">Errors</div>
                <div className="text-lg font-semibold tabular-nums text-rose-500 mt-0.5">
                  {selectedMetrics.errorCount.toLocaleString()}
                </div>
              </div>
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">Error Rate</div>
                <div className="text-lg font-semibold tabular-nums mt-0.5">
                  {selectedMetrics.errorRatePercent.toFixed(2)}%
                </div>
              </div>
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">Avg</div>
                <div className="text-lg font-semibold tabular-nums mt-0.5">
                  {selectedMetrics.avgLatencyMs.toFixed(1)} ms
                </div>
              </div>
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">P95</div>
                <div className="text-lg font-semibold tabular-nums text-amber-500 mt-0.5">
                  {selectedMetrics.p95LatencyMs.toFixed(1)} ms
                </div>
              </div>
              <div className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800">
                <div className="text-slate-500 dark:text-slate-400">P99</div>
                <div className="text-lg font-semibold tabular-nums text-rose-500 mt-0.5">
                  {selectedMetrics.p99LatencyMs.toFixed(1)} ms
                </div>
              </div>
            </div>
          </aside>
        )}
      </div>
    </div>
  );
}
