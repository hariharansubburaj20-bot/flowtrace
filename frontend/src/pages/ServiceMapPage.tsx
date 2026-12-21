import React, { useEffect, useMemo, useState } from 'react';
import { Background, Controls, Edge, Node, ReactFlow } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { apiFetch } from '../lib/api';
import { useProject } from '../context/ProjectContext';

interface ServiceMapResponse {
  nodes: Array<{
    serviceName: string;
    requestCount: number;
    errorCount: number;
    errorRatePercent: number;
    avgLatencyMs: number;
    p95LatencyMs: number;
    p99LatencyMs: number;
  }>;
  edges: Array<{
    sourceService: string;
    targetService: string;
    callCount: number;
    errorRatePercent: number;
    avgLatencyMs: number;
  }>;
}

export function ServiceMapPage() {
  const { activeProjectId, rangeHours } = useProject();
  const [data, setData] = useState<ServiceMapResponse | null>(null);

  useEffect(() => {
    if (!activeProjectId) return;
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<ServiceMapResponse>(`/v1/projects/${activeProjectId}/service-map?from=${from}&to=${to}`)
      .then(setData)
      .catch(() => setData(null));
  }, [activeProjectId, rangeHours]);

  const nodes: Node[] = useMemo(() => {
    if (!data) return [];
    return data.nodes.map((n, idx) => ({
      id: n.serviceName,
      position: { x: 80 + (idx % 3) * 280, y: 60 + Math.floor(idx / 3) * 140 },
      data: {
        label: `${n.serviceName}\n${n.requestCount} req · ${n.errorRatePercent.toFixed(1)}% err · P95 ${n.p95LatencyMs.toFixed(1)}ms`,
      },
      style: {
        background: '#0f172a',
        color: '#f8fafc',
        border: `1px solid ${n.errorRatePercent > 2 ? '#ef4444' : '#6366f1'}`,
        borderRadius: 10,
        fontSize: 11,
        whiteSpace: 'pre-line',
        padding: 12,
      },
    }));
  }, [data]);

  const edges: Edge[] = useMemo(() => {
    if (!data) return [];
    return data.edges.map((e) => ({
      id: `${e.sourceService}->${e.targetService}`,
      source: e.sourceService,
      target: e.targetService,
      label: `${e.callCount} calls · ${e.avgLatencyMs.toFixed(1)}ms`,
      animated: true,
      style: { stroke: e.errorRatePercent > 2 ? '#ef4444' : '#6366f1' },
    }));
  }, [data]);

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">Service Map</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Dynamic service dependency topology with request volume, error rates, and P95/P99 latency.
        </p>
      </div>

      <div className="h-[460px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-950 overflow-hidden">
        {nodes.length > 0 ? (
          <ReactFlow nodes={nodes} edges={edges} fitView>
            <Background color="#1e293b" gap={16} />
            <Controls />
          </ReactFlow>
        ) : (
          <div className="h-full flex items-center justify-center text-sm text-slate-500">
            No service-to-service traffic observed in the selected time range.
          </div>
        )}
      </div>
    </div>
  );
}
