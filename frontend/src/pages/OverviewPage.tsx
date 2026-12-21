import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { Activity, Plus, Sparkles, Tag } from 'lucide-react';
import { apiFetch, flowtraceApi, ReleaseMarker } from '../lib/api';
import { useProject } from '../context/ProjectContext';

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
  const [data, setData] = useState<PerformanceSummary | null>(null);
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [loading, setLoading] = useState(true);
  const [showReleaseForm, setShowReleaseForm] = useState(false);
  const [relService, setRelService] = useState('');
  const [relVersion, setRelVersion] = useState('');
  const [relSha, setRelSha] = useState('');

  useEffect(() => {
    if (!activeProjectId) {
      setLoading(false);
      return;
    }
    setLoading(true);
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<PerformanceSummary>(`/v1/projects/${activeProjectId}/performance/summary?from=${from}&to=${to}`)
      .then(setData)
      .catch(() => setData(null))
      .finally(() => setLoading(false));

    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId, rangeHours]);

  const handleRecordRelease = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !relService.trim() || !relVersion.trim()) return;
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
    } catch {
      // ignore error
    }
  };

  if (loading) {
    return <div className="text-sm text-slate-400">Loading telemetry overview...</div>;
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Overview</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Real-time distributed transaction health over the last {rangeHours}h.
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

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        <KpiCard label="Total Spans" value={(data?.totalRequests ?? 0).toLocaleString()} />
        <KpiCard
          label="Error Rate"
          value={`${(data?.errorRatePercent ?? 0).toFixed(2)}%`}
          accent={(data?.errorRatePercent ?? 0) > 1 ? 'text-red-400' : 'text-emerald-400'}
        />
        <KpiCard label="P95 Latency" value={`${(data?.p95LatencyMs ?? 0).toFixed(1)} ms`} />
        <KpiCard label="P99 Latency" value={`${(data?.p99LatencyMs ?? 0).toFixed(1)} ms`} />
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
        <h2 className="font-semibold text-sm mb-4">Throughput &amp; Errors (5-minute buckets)</h2>
        {data && data.timeSeries.length > 0 ? (
          <div className="h-64">
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={data.timeSeries}>
                <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" />
                <XAxis dataKey="bucket" tick={{ fontSize: 11 }} tickFormatter={(v) => v.slice(11, 16)} />
                <YAxis tick={{ fontSize: 11 }} />
                <Tooltip />
                <Area type="monotone" dataKey="requestCount" stroke="#6366f1" fill="#6366f1" fillOpacity={0.2} name="Requests" />
                <Area type="monotone" dataKey="errorCount" stroke="#ef4444" fill="#ef4444" fillOpacity={0.2} name="Errors" />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        ) : (
          <div className="py-12 text-center text-sm text-slate-500">
            No events ingested in this time window. Instrument a service via SDK &amp; Integration to begin tracing.
          </div>
        )}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3">
          <div className="flex items-center justify-between">
            <h2 className="font-semibold text-sm flex items-center gap-2">
              <Tag className="w-4 h-4 text-brand-500" />
              Recent Release Markers
            </h2>
            <button
              type="button"
              onClick={() => setShowReleaseForm((v) => !v)}
              className="inline-flex items-center gap-1 text-xs text-brand-400 hover:underline"
            >
              <Plus className="w-3.5 h-3.5" /> Record Release
            </button>
          </div>

          {showReleaseForm && (
            <form onSubmit={handleRecordRelease} className="p-3 rounded-lg bg-slate-950 border border-slate-800 flex flex-wrap gap-2 text-xs">
              <input
                type="text"
                required
                placeholder="serviceName"
                value={relService}
                onChange={(e) => setRelService(e.target.value)}
                className="px-2.5 py-1.5 rounded border border-slate-700 bg-slate-900 flex-1 min-w-[120px]"
              />
              <input
                type="text"
                required
                placeholder="version (e.g. v1.4.2)"
                value={relVersion}
                onChange={(e) => setRelVersion(e.target.value)}
                className="px-2.5 py-1.5 rounded border border-slate-700 bg-slate-900 w-32"
              />
              <input
                type="text"
                placeholder="commitSha"
                value={relSha}
                onChange={(e) => setRelSha(e.target.value)}
                className="px-2.5 py-1.5 rounded border border-slate-700 bg-slate-900 w-32 font-mono"
              />
              <button type="submit" className="px-3 py-1.5 rounded bg-brand-600 text-white font-medium">
                Save
              </button>
            </form>
          )}

          {releases.length === 0 ? (
            <div className="text-xs text-slate-500 py-4">
              No release markers recorded yet. Add one above or under Settings → Releases &amp; IDE Roots.
            </div>
          ) : (
            <div className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
              {releases.slice(0, 6).map((r) => (
                <div key={r.id} className="py-2.5 flex items-center justify-between gap-2">
                  <div>
                    <span className="font-semibold">{r.serviceName}</span>{' '}
                    <span className="px-1.5 py-0.5 rounded bg-brand-600/15 text-brand-400 font-mono">
                      {r.version}
                    </span>
                    {r.commitSha && (
                      <span className="ml-2 font-mono text-slate-400">{r.commitSha.slice(0, 7)}</span>
                    )}
                  </div>
                  <span className="text-slate-400">{new Date(r.deployedAt).toLocaleString()}</span>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3">
          <h2 className="font-semibold text-sm">Slowest Transactions</h2>
          {data?.slowestTransactions?.length ? (
            <div className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
              {data.slowestTransactions.slice(0, 6).map((t) => (
                <Link
                  key={t.traceId}
                  to={`/explorer?projectId=${encodeURIComponent(activeProjectId || '')}&traceId=${encodeURIComponent(t.traceId)}`}
                  className="py-2.5 flex items-center justify-between gap-2 hover:text-brand-400"
                >
                  <div className="truncate">
                    <span className="font-semibold">{t.rootService}</span>{' '}
                    <span className="text-slate-400">{t.rootOperation}</span>
                  </div>
                  <span className="font-mono shrink-0">
                    {(t.totalDurationMicros / 1000).toFixed(1)} ms
                  </span>
                </Link>
              ))}
            </div>
          ) : (
            <div className="text-xs text-slate-500 py-4">No slow transactions recorded in this window.</div>
          )}
        </div>
      </div>
    </div>
  );
}

function KpiCard({ label, value, accent = '' }: { label: string; value: string; accent?: string }) {
  return (
    <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
      <div className="text-xs font-medium text-slate-500 dark:text-slate-400">{label}</div>
      <div className={`text-2xl font-semibold mt-1.5 ${accent}`}>{value}</div>
    </div>
  );
}
