import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  CartesianGrid,
  Legend,
  Line,
  LineChart,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Activity, Clock, Gauge, Sparkles, Tag, Timer } from 'lucide-react';
import { apiFetch, flowtraceApi, ReleaseMarker } from '../lib/api';
import { useProject } from '../context/ProjectContext';
import {
  ChartTooltip,
  EmptyState,
  ErrorBanner,
  KpiCard,
  SkeletonCard,
  SkeletonChart,
  useChartTheme,
} from '../components/ui/Primitives';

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
  const chart = useChartTheme();
  const [data, setData] = useState<PerfResponse | null>(null);
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [showSeries, setShowSeries] = useState({ avg: true, p95: true, p99: true });

  const loadData = useCallback(() => {
    if (!activeProjectId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<PerfResponse>(`/v1/projects/${activeProjectId}/performance/summary?from=${from}&to=${to}`)
      .then(setData)
      .catch((err) => {
        setData(null);
        setError(err instanceof Error ? err.message : 'Unable to load performance metrics.');
      })
      .finally(() => setLoading(false));

    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId, rangeHours]);

  useEffect(() => {
    loadData();
  }, [loadData]);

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

  const maxSvcP99 = Math.max(1, ...(data?.slowestServices ?? []).map((s) => s.p99LatencyMs));

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Performance Analytics</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Latency percentiles (Avg / P50 / P95 / P99), slowest services, and release marker correlation.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Link
            to="/live-tail"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            <Sparkles className="w-3.5 h-3.5 text-indigo-500" /> Live Tail
          </Link>
          <Link
            to="/explorer"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-700 text-white text-xs font-medium"
          >
            <Activity className="w-3.5 h-3.5" /> Explorer &amp; Story
          </Link>
        </div>
      </div>

      {error && <ErrorBanner message={error} onRetry={loadData} />}

      {loading ? (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
          <SkeletonCard />
          <SkeletonCard />
          <SkeletonCard />
          <SkeletonCard />
        </div>
      ) : (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
          <KpiCard label="Average" value={`${(data?.avgLatencyMs ?? 0).toFixed(1)} ms`} icon={Clock} tone="success" />
          <KpiCard label="P50 Median" value={`${(data?.p50LatencyMs ?? 0).toFixed(1)} ms`} icon={Activity} tone="brand" />
          <KpiCard
            label="P95 Latency"
            value={`${(data?.p95LatencyMs ?? 0).toFixed(1)} ms`}
            icon={Gauge}
            tone={(data?.p95LatencyMs ?? 0) > 500 ? 'warning' : 'default'}
          />
          <KpiCard
            label="P99 Tail"
            value={`${(data?.p99LatencyMs ?? 0).toFixed(1)} ms`}
            icon={Timer}
            tone={(data?.p99LatencyMs ?? 0) > 1000 ? 'danger' : 'warning'}
          />
        </div>
      )}

      <section className="bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 shadow-sm">
        <div className="flex flex-wrap items-center justify-between gap-3 mb-4">
          <div>
            <h2 className="font-semibold text-sm">Latency Percentiles (ms) with Release Markers</h2>
            <p className="text-xs text-slate-500 dark:text-slate-400">Toggle percentile series to isolate tail spikes</p>
          </div>
          <div className="flex flex-wrap items-center gap-1.5 text-xs">
            {(
              [
                { key: 'avg', label: 'Avg', color: 'bg-emerald-500' },
                { key: 'p95', label: 'P95', color: 'bg-amber-500' },
                { key: 'p99', label: 'P99', color: 'bg-rose-500' },
              ] as const
            ).map((item) => {
              const active = showSeries[item.key];
              return (
                <button
                  key={item.key}
                  type="button"
                  aria-pressed={active}
                  onClick={() => setShowSeries((s) => ({ ...s, [item.key]: !s[item.key] }))}
                  className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full border font-medium transition-colors ${
                    active
                      ? 'border-slate-300 dark:border-slate-600 bg-slate-100 dark:bg-slate-800 text-slate-900 dark:text-slate-100'
                      : 'border-transparent text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800/50'
                  }`}
                >
                  <span className={`w-2 h-2 rounded-full ${active ? item.color : 'bg-slate-400/50'}`} />
                  {item.label}
                </button>
              );
            })}
          </div>
        </div>

        {loading ? (
          <SkeletonChart />
        ) : data && data.timeSeries.length > 0 ? (
          <div className="h-72 w-full">
            <ResponsiveContainer width="100%" height="100%">
              <LineChart data={data.timeSeries} margin={{ top: 18, right: 16, left: 0, bottom: 0 }}>
                <CartesianGrid strokeDasharray="3 3" stroke={chart.grid} vertical={false} />
                <XAxis
                  dataKey="bucket"
                  tick={{ fontSize: 12, fill: chart.axis }}
                  tickLine={false}
                  axisLine={{ stroke: chart.grid }}
                  tickFormatter={(v) => String(v).slice(11, 16)}
                />
                <YAxis
                  tick={{ fontSize: 12, fill: chart.axis }}
                  tickLine={false}
                  axisLine={false}
                  width={52}
                  tickFormatter={(v) => `${v}ms`}
                />
                <Tooltip content={<ChartTooltip unit=" ms" formatLabel={(l) => `Window ${l.slice(11, 16)} UTC`} />} />
                <Legend wrapperStyle={{ fontSize: 12, paddingTop: 10 }} iconType="circle" />
                {matchedChartReleases.map(({ release, bucket }) => (
                  <ReferenceLine
                    key={release.id}
                    x={bucket}
                    stroke={chart.purple}
                    strokeDasharray="4 4"
                    strokeWidth={1.5}
                    label={{
                      value: `${release.serviceName}@${release.version}`,
                      fill: chart.purple,
                      fontSize: 11,
                      position: 'top',
                    }}
                  />
                ))}
                {showSeries.avg && (
                  <Line type="monotone" dataKey="avgLatencyMs" stroke={chart.success} strokeWidth={2} dot={false} name="Avg" />
                )}
                {showSeries.p95 && (
                  <Line type="monotone" dataKey="p95LatencyMs" stroke={chart.warning} strokeWidth={2} dot={false} name="P95" />
                )}
                {showSeries.p99 && (
                  <Line type="monotone" dataKey="p99LatencyMs" stroke={chart.danger} strokeWidth={2.5} dot={false} name="P99" />
                )}
              </LineChart>
            </ResponsiveContainer>
          </div>
        ) : (
          <EmptyState
            title="No latency time-series data"
            description="Send traffic over the selected time range to visualize Avg, P95, and P99 latency trends."
          />
        )}
      </section>

      <div className="grid grid-cols-1 xl:grid-cols-3 gap-6">
        <section className="xl:col-span-2 bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden shadow-sm">
          <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
            Slowest Services
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 dark:text-slate-400 uppercase tracking-wider">
                <tr>
                  <th className="px-4 py-3">Service</th>
                  <th className="px-4 py-3 text-right">Requests</th>
                  <th className="px-4 py-3 text-right">Avg (ms)</th>
                  <th className="px-4 py-3 text-right">P95 (ms)</th>
                  <th className="px-4 py-3 text-right">P99 (ms)</th>
                  <th className="px-4 py-3 w-32">Tail Spread</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
                {data?.slowestServices.length ? (
                  data.slowestServices.map((s) => (
                    <tr key={s.serviceName} className="hover:bg-slate-50 dark:hover:bg-slate-800/40 transition-colors">
                      <td className="px-4 py-3 font-medium">{s.serviceName}</td>
                      <td className="px-4 py-3 text-right tabular-nums">{s.requestCount.toLocaleString()}</td>
                      <td className="px-4 py-3 text-right font-mono text-xs tabular-nums">{s.avgLatencyMs.toFixed(2)}</td>
                      <td className="px-4 py-3 text-right font-mono text-xs tabular-nums text-amber-600 dark:text-amber-400">
                        {s.p95LatencyMs.toFixed(2)}
                      </td>
                      <td className="px-4 py-3 text-right font-mono text-xs font-semibold tabular-nums text-rose-600 dark:text-rose-400">
                        {s.p99LatencyMs.toFixed(2)}
                      </td>
                      <td className="px-4 py-3">
                        <div className="h-2 w-full rounded-full bg-slate-100 dark:bg-slate-800 overflow-hidden">
                          <div
                            className="h-full rounded-full bg-gradient-to-r from-emerald-500 via-amber-500 to-rose-500"
                            style={{ width: `${Math.max(6, Math.round((s.p99LatencyMs / maxSvcP99) * 100))}%` }}
                          />
                        </div>
                      </td>
                    </tr>
                  ))
                ) : (
                  <tr>
                    <td colSpan={6} className="px-4 py-8 text-center text-xs text-slate-500">
                      No services recorded yet in this window.
                    </td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </section>

        <section className="bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3 shadow-sm">
          <div className="font-semibold text-sm flex items-center gap-2">
            <Tag className="w-4 h-4 text-purple-500" />
            Release Markers Timeline
          </div>
          {releases.length === 0 ? (
            <EmptyState title="No releases recorded" description="Tag deployments to see dashed markers overlaid on the latency chart." />
          ) : (
            <div className="space-y-3 text-xs">
              {releases.map((r) => (
                <div
                  key={r.id}
                  className="relative pl-4 border-l-2 border-purple-400/50 dark:border-purple-500/40 space-y-0.5"
                >
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-semibold">{r.serviceName}</span>
                    <span className="px-1.5 py-0.5 rounded bg-purple-50 dark:bg-purple-500/15 text-purple-700 dark:text-purple-300 font-mono">
                      {r.version}
                    </span>
                  </div>
                  <div className="text-slate-500 dark:text-slate-400 flex flex-wrap gap-2">
                    {r.branch && <span>{r.branch}</span>}
                    {r.commitSha && <span className="font-mono">{r.commitSha.slice(0, 7)}</span>}
                    <span className="tabular-nums">{new Date(r.deployedAt).toLocaleString()}</span>
                  </div>
                </div>
              ))}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
