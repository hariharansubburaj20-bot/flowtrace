import React, { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  CartesianGrid,
  Line,
  LineChart,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Activity, Sparkles, Tag } from 'lucide-react';
import { apiFetch, flowtraceApi, ReleaseMarker } from '../lib/api';
import { useProject } from '../context/ProjectContext';

interface PerfResponse {
  avgLatencyMs: number;
  p50LatencyMs: number;
  p95LatencyMs: number;
  p99LatencyMs: number;
  timeSeries: Array<{ bucket: string; avgLatencyMs: number; p95LatencyMs: number; p99LatencyMs: number }>;
  slowestServices: Array<{
    serviceName: string;
    requestCount: number;
    avgLatencyMs: number;
    p95LatencyMs: number;
    p99LatencyMs: number;
  }>;
}

export function PerformancePage() {
  const { activeProjectId, rangeHours } = useProject();
  const [data, setData] = useState<PerfResponse | null>(null);
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);

  useEffect(() => {
    if (!activeProjectId) return;
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<PerfResponse>(`/v1/projects/${activeProjectId}/performance/summary?from=${from}&to=${to}`)
      .then(setData)
      .catch(() => setData(null));

    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId, rangeHours]);

  const matchedChartReleases = useMemo(() => {
    if (!data?.timeSeries?.length || releases.length === 0) return [];
    return releases
      .map((r) => {
        const relTime = new Date(r.deployedAt).getTime();
        let closestBucket = '';
        let bestDiff = Infinity;
        for (const pt of data.timeSeries) {
          const ptTime = new Date(pt.bucket).getTime();
          const diff = Math.abs(ptTime - relTime);
          if (diff < bestDiff) {
            bestDiff = diff;
            closestBucket = pt.bucket;
          }
        }
        return closestBucket && bestDiff <= rangeHours * 3600_000 ? { release: r, bucket: closestBucket } : null;
      })
      .filter((x): x is { release: ReleaseMarker; bucket: string } => x !== null);
  }, [data, releases, rangeHours]);

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Performance Analytics</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Latency percentiles (P50 / P95 / P99), slowest services, and release marker correlation.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Link
            to="/live-tail"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            <Sparkles className="w-3.5 h-3.5 text-brand-500" /> Live Tail
          </Link>
          <Link
            to="/explorer"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium"
          >
            <Activity className="w-3.5 h-3.5" /> Explorer &amp; Story
          </Link>
        </div>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
        <h2 className="font-semibold text-sm mb-4">Latency Percentiles (ms) with Release Markers</h2>
        {data && data.timeSeries.length > 0 ? (
          <div className="h-64">
            <ResponsiveContainer width="100%" height="100%">
              <LineChart data={data.timeSeries}>
                <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                <XAxis dataKey="bucket" tick={{ fontSize: 11 }} tickFormatter={(v) => v.slice(11, 16)} />
                <YAxis tick={{ fontSize: 11 }} />
                <Tooltip />
                {matchedChartReleases.map(({ release, bucket }) => (
                  <ReferenceLine
                    key={release.id}
                    x={bucket}
                    stroke="#a855f7"
                    strokeDasharray="4 4"
                    label={{ value: `${release.serviceName}@${release.version}`, fill: '#c084fc', fontSize: 10 }}
                  />
                ))}
                <Line type="monotone" dataKey="avgLatencyMs" stroke="#22c55e" dot={false} name="Avg" />
                <Line type="monotone" dataKey="p95LatencyMs" stroke="#f59e0b" dot={false} name="P95" />
                <Line type="monotone" dataKey="p99LatencyMs" stroke="#ef4444" dot={false} name="P99" />
              </LineChart>
            </ResponsiveContainer>
          </div>
        ) : (
          <div className="py-10 text-center text-sm text-slate-500">No latency time-series data in this window.</div>
        )}
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
          Slowest Services
        </div>
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-2.5">Service</th>
              <th className="px-4 py-2.5">Requests</th>
              <th className="px-4 py-2.5">Avg (ms)</th>
              <th className="px-4 py-2.5">P95 (ms)</th>
              <th className="px-4 py-2.5">P99 (ms)</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {data?.slowestServices.length ? (
              data.slowestServices.map((s) => (
                <tr key={s.serviceName}>
                  <td className="px-4 py-2.5 font-medium">{s.serviceName}</td>
                  <td className="px-4 py-2.5">{s.requestCount.toLocaleString()}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{s.avgLatencyMs.toFixed(2)}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{s.p95LatencyMs.toFixed(2)}</td>
                  <td className="px-4 py-2.5 font-mono text-xs text-amber-400">{s.p99LatencyMs.toFixed(2)}</td>
                </tr>
              ))
            ) : (
              <tr><td colSpan={5} className="px-4 py-6 text-center text-slate-500">No services recorded yet.</td></tr>
            )}
          </tbody>
        </table>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3">
        <div className="font-semibold text-sm flex items-center gap-2">
          <Tag className="w-4 h-4 text-purple-400" />
          Release Markers Timeline
        </div>
        {releases.length === 0 ? (
          <div className="text-xs text-slate-500">No releases recorded yet.</div>
        ) : (
          <div className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
            {releases.map((r) => (
              <div key={r.id} className="py-2 flex flex-wrap items-center justify-between gap-2">
                <div>
                  <span className="font-semibold">{r.serviceName}</span>{' '}
                  <span className="px-1.5 py-0.5 rounded bg-purple-500/15 text-purple-400 font-mono">
                    {r.version}
                  </span>
                  {r.branch && <span className="ml-2 text-slate-400">branch: {r.branch}</span>}
                  {r.commitSha && <span className="ml-2 font-mono text-slate-400">{r.commitSha.slice(0, 7)}</span>}
                </div>
                <span className="text-slate-400">{new Date(r.deployedAt).toLocaleString()}</span>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
