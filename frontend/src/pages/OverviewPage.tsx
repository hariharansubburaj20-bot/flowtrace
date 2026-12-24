import React, { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  Area,
  AreaChart,
  CartesianGrid,
  Legend,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Activity, AlertTriangle, ArrowUpRight, Gauge, Plus, Sparkles, Tag, Timer } from 'lucide-react';
import { apiFetch, flowtraceApi, ReleaseMarker } from '../lib/api';
import { useProject } from '../context/ProjectContext';
import {
  ChartTooltip,
  EmptyState,
  ErrorBanner,
  KpiCard,
  SkeletonCard,
  SkeletonChart,
  StatusBadge,
  useChartTheme,
} from '../components/ui/Primitives';

interface PerformanceSummary {
  totalRequests: number;
  errorRatePercent: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  p99LatencyMs: number;
  timeSeries: Array<{ bucket: string; requestCount: number; errorCount: number; p95LatencyMs: number }>;
  slowestTransactions: Array<{
    traceId: string;
    transactionId: string | null;
    rootService: string;
    rootOperation: string;
    status: string;
    totalDurationMicros: number;
  }>;
}

export function OverviewPage() {
  const { activeProjectId, rangeHours } = useProject();
  const chart = useChartTheme();
  const [data, setData] = useState<PerformanceSummary | null>(null);
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [showReleaseForm, setShowReleaseForm] = useState(false);
  const [relService, setRelService] = useState('');
  const [relVersion, setRelVersion] = useState('');
  const [relSha, setRelSha] = useState('');
  const [releaseError, setReleaseError] = useState<string | null>(null);

  const loadData = useCallback(() => {
    if (!activeProjectId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<PerformanceSummary>(`/v1/projects/${activeProjectId}/performance/summary?from=${from}&to=${to}`)
      .then(setData)
      .catch((err) => {
        setData(null);
        setError(err instanceof Error ? err.message : 'Unable to load telemetry overview.');
      })
      .finally(() => setLoading(false));

    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId, rangeHours]);

  useEffect(() => {
    loadData();
  }, [loadData]);

  const handleRecordRelease = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !relService.trim() || !relVersion.trim()) return;
    setReleaseError(null);
    try {
      const created = await flowtraceApi.createRelease(activeProjectId, {
        serviceName: relService.trim(),
        version: relVersion.trim(),
        commitSha: relSha.trim() || null,
      });
      setReleases((prev) => [created, ...prev]);
      setRelService('');
      setRelVersion('');
      setRelSha('');
      setShowReleaseForm(false);
    } catch (err) {
      setReleaseError(err instanceof Error ? err.message : 'Failed to save release marker.');
    }
  };

  const errRate = data?.errorRatePercent ?? 0;
  const maxSlowMs = Math.max(
    1,
    ...(data?.slowestTransactions ?? []).map((t) => t.totalDurationMicros / 1000),
  );

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Overview</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Real-time distributed transaction health over the last {rangeHours}h.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Link
            to="/live-tail"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
          >
            <Sparkles className="w-3.5 h-3.5 text-indigo-500" /> Live Tail
          </Link>
          <Link
            to="/explorer"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-700 text-white text-xs font-medium shadow-sm transition-colors"
          >
            <Activity className="w-3.5 h-3.5" /> Explorer &amp; Story
          </Link>
        </div>
      </div>

      {error && <ErrorBanner message={error} onRetry={loadData} />}

      {loading ? (
        <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
          <SkeletonCard />
          <SkeletonCard />
          <SkeletonCard />
          <SkeletonCard />
        </div>
      ) : (
        <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
          <KpiCard
            label="Total Spans"
            value={(data?.totalRequests ?? 0).toLocaleString()}
            hint={`Avg latency ${(data?.avgLatencyMs ?? 0).toFixed(1)} ms`}
            icon={Activity}
            tone="brand"
          />
          <KpiCard
            label="Error Rate"
            value={`${errRate.toFixed(2)}%`}
            badge={errRate > 5 ? 'Critical' : errRate > 1 ? 'Elevated' : 'Healthy'}
            hint="HTTP, Kafka & OTLP error spans"
            icon={AlertTriangle}
            tone={errRate > 5 ? 'danger' : errRate > 1 ? 'warning' : 'success'}
          />
          <KpiCard
            label="P95 Latency"
            value={`${(data?.p95LatencyMs ?? 0).toFixed(1)} ms`}
            hint="95th percentile end-to-end"
            icon={Gauge}
            tone={(data?.p95LatencyMs ?? 0) > 500 ? 'warning' : 'default'}
          />
          <KpiCard
            label="P99 Latency"
            value={`${(data?.p99LatencyMs ?? 0).toFixed(1)} ms`}
            hint="Tail latency bottleneck signal"
            icon={Timer}
            tone={(data?.p99LatencyMs ?? 0) > 1000 ? 'danger' : 'default'}
          />
        </div>
      )}

      <section className="bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 shadow-sm">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-4">
          <div>
            <h2 className="font-semibold text-sm">Throughput &amp; Errors</h2>
            <p className="text-xs text-slate-500 dark:text-slate-400">5-minute buckets · hover to inspect exact counts</p>
          </div>
          {data && data.timeSeries.length > 0 && (
            <span className="text-xs font-mono tabular-nums text-slate-500 dark:text-slate-400">
              {data.timeSeries.length} bucket{data.timeSeries.length === 1 ? '' : 's'}
            </span>
          )}
        </div>
        {loading ? (
          <SkeletonChart />
        ) : data && data.timeSeries.length > 0 ? (
          <div className="h-72 w-full">
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={data.timeSeries} margin={{ top: 8, right: 12, left: 0, bottom: 0 }}>
                <defs>
                  <linearGradient id="ftReqGrad" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stopColor={chart.primary} stopOpacity={0.32} />
                    <stop offset="95%" stopColor={chart.primary} stopOpacity={0.02} />
                  </linearGradient>
                  <linearGradient id="ftErrGrad" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stopColor={chart.danger} stopOpacity={0.35} />
                    <stop offset="95%" stopColor={chart.danger} stopOpacity={0.02} />
                  </linearGradient>
                </defs>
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
                  width={44}
                />
                <Tooltip content={<ChartTooltip formatLabel={(l) => `Window ${l.slice(11, 16)} UTC`} />} />
                <Legend wrapperStyle={{ fontSize: 12, paddingTop: 10 }} iconType="circle" />
                <Area
                  type="monotone"
                  dataKey="requestCount"
                  stroke={chart.primary}
                  strokeWidth={2}
                  fill="url(#ftReqGrad)"
                  activeDot={{ r: 5, strokeWidth: 0 }}
                  name="Requests"
                />
                <Area
                  type="monotone"
                  dataKey="errorCount"
                  stroke={chart.danger}
                  strokeWidth={2}
                  fill="url(#ftErrGrad)"
                  activeDot={{ r: 5, strokeWidth: 0 }}
                  name="Errors"
                />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        ) : (
          <EmptyState
            title="No telemetry in this time window"
            description="Instrument a Spring Boot or OpenTelemetry service via SDK & Integration to see live throughput and error trends."
            action={
              <Link
                to="/sdk"
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-700 text-white text-xs font-medium"
              >
                Open SDK Guide <ArrowUpRight className="w-3.5 h-3.5" />
              </Link>
            }
          />
        )}
      </section>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <section className="bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3 shadow-sm">
          <div className="flex items-center justify-between">
            <h2 className="font-semibold text-sm flex items-center gap-2">
              <Tag className="w-4 h-4 text-purple-500" />
              Recent Release Markers
            </h2>
            <button
              type="button"
              onClick={() => setShowReleaseForm((v) => !v)}
              className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg text-xs font-medium text-indigo-600 dark:text-indigo-400 hover:bg-indigo-50 dark:hover:bg-indigo-500/10"
            >
              <Plus className="w-3.5 h-3.5" /> Record Release
            </button>
          </div>

          {showReleaseForm && (
            <form
              onSubmit={handleRecordRelease}
              className="p-3 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 space-y-2 text-xs"
            >
              {releaseError && <div className="text-rose-500">{releaseError}</div>}
              <div className="flex flex-wrap gap-2">
                <input
                  type="text"
                  required
                  aria-label="Service name"
                  placeholder="Service name"
                  value={relService}
                  onChange={(e) => setRelService(e.target.value)}
                  className="px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 flex-1 min-w-[120px]"
                />
                <input
                  type="text"
                  required
                  aria-label="Release version"
                  placeholder="Version (e.g. v0.2.0)"
                  value={relVersion}
                  onChange={(e) => setRelVersion(e.target.value)}
                  className="px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 w-36"
                />
                <input
                  type="text"
                  aria-label="Commit SHA"
                  placeholder="Commit SHA"
                  value={relSha}
                  onChange={(e) => setRelSha(e.target.value)}
                  className="px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 w-32 font-mono"
                />
                <button
                  type="submit"
                  className="px-3 py-1.5 rounded-lg bg-indigo-600 hover:bg-indigo-700 text-white font-medium"
                >
                  Save
                </button>
              </div>
            </form>
          )}

          {releases.length === 0 ? (
            <EmptyState
              title="No release markers yet"
              description="Record deployments to correlate latency spikes and exceptions directly against releases."
            />
          ) : (
            <div className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
              {releases.slice(0, 6).map((r) => (
                <div key={r.id} className="py-3 flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <span className="font-semibold text-slate-800 dark:text-slate-100">{r.serviceName}</span>
                    <span className="px-2 py-0.5 rounded-md bg-purple-50 dark:bg-purple-500/15 text-purple-700 dark:text-purple-300 font-mono font-medium">
                      {r.version}
                    </span>
                    {r.commitSha && (
                      <span className="font-mono text-slate-500 dark:text-slate-400">{r.commitSha.slice(0, 7)}</span>
                    )}
                  </div>
                  <span className="text-slate-500 dark:text-slate-400 tabular-nums">
                    {new Date(r.deployedAt).toLocaleString()}
                  </span>
                </div>
              ))}
            </div>
          )}
        </section>

        <section className="bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3 shadow-sm">
          <div className="flex items-center justify-between">
            <h2 className="font-semibold text-sm flex items-center gap-2">
              <Timer className="w-4 h-4 text-amber-500" />
              Slowest Transactions
            </h2>
            <Link to="/performance" className="text-xs font-medium text-indigo-600 dark:text-indigo-400 hover:underline">
              View analytics →
            </Link>
          </div>
          {data?.slowestTransactions?.length ? (
            <div className="space-y-2.5 text-xs">
              {data.slowestTransactions.slice(0, 6).map((t) => {
                const ms = t.totalDurationMicros / 1000;
                const pct = Math.max(4, Math.round((ms / maxSlowMs) * 100));
                return (
                  <Link
                    key={t.traceId}
                    to={`/explorer?projectId=${encodeURIComponent(activeProjectId || '')}&traceId=${encodeURIComponent(t.traceId)}`}
                    className="block p-2.5 -mx-2 rounded-lg hover:bg-slate-50 dark:hover:bg-slate-800/60 transition-colors"
                  >
                    <div className="flex items-center justify-between gap-2 mb-1.5">
                      <div className="truncate flex items-center gap-2">
                        <StatusBadge status={t.status} />
                        <span className="font-semibold">{t.rootService}</span>
                        <span className="text-slate-500 dark:text-slate-400 truncate">{t.rootOperation}</span>
                      </div>
                      <span className="font-mono font-semibold tabular-nums shrink-0 text-slate-700 dark:text-slate-200">
                        {ms.toFixed(1)} ms
                      </span>
                    </div>
                    <div className="h-1.5 w-full rounded-full bg-slate-100 dark:bg-slate-800 overflow-hidden">
                      <div
                        className={`h-full rounded-full ${t.status === 'ERROR' ? 'bg-rose-500' : 'bg-gradient-to-r from-indigo-500 to-sky-400'}`}
                        style={{ width: `${pct}%` }}
                      />
                    </div>
                  </Link>
                );
              })}
            </div>
          ) : (
            <EmptyState
              title="No slow transactions recorded"
              description="Once requests complete in this window, the highest-latency traces appear here with one-click waterfall links."
            />
          )}
        </section>
      </div>
    </div>
  );
}
