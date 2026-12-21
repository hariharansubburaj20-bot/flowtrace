import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Background, Controls, Edge, Node, ReactFlow } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import {
  Bookmark,
  Bug,
  Check,
  Database,
  Download,
  GitCompare,
  Link2,
  MessageSquare,
  Search,
  Sparkles,
  Trash2,
} from 'lucide-react';
import { apiFetch, flowtraceApi, getToken, ReleaseMarker, SavedView } from '../lib/api';
import { useProject } from '../context/ProjectContext';
import { TransactionStoryPanel } from '../components/TransactionStoryPanel';
import { SpanCommentsDrawer } from '../components/SpanCommentsDrawer';
import { IdeDeepLink } from '../components/IdeDeepLink';
import { ExportTicketModal } from '../components/ExportTicketModal';

interface TransactionSummary {
  traceId: string;
  transactionId: string | null;
  correlationId: string | null;
  rootService: string;
  rootOperation: string;
  status: string;
  startTime: string;
  totalDurationMicros: number;
  spanCount: number;
  errorCount: number;
}

interface SpanDetail {
  eventId: string;
  spanId: string;
  parentSpanId: string | null;
  serviceName: string;
  operationName: string;
  eventType: string;
  status: string;
  durationMicros: number;
  offsetFromTraceStartMicros: number;
  depth: number;
  kafkaTopic: string | null;
  kafkaPartition: number | null;
  kafkaOffset: number | null;
  kafkaRetryCount: number;
  errorClass: string | null;
  errorMessage: string | null;
  attributes?: Record<string, string>;
}

interface TraceDetail {
  traceId: string;
  transactionId: string | null;
  status: string;
  totalDurationMicros: number;
  spans: SpanDetail[];
  nodes: Array<{ id: string; label: string; eventType: string; status: string; durationMicros: number }>;
  edges: Array<{ id: string; source: string; target: string; label: string; error: boolean }>;
}

interface QaComparison {
  baselineTraceId: string;
  targetTraceId: string;
  baselineStatus: string;
  targetStatus: string;
  diffs: Array<{
    serviceName: string;
    operationName: string;
    baselineStatus: string;
    targetStatus: string;
    deltaDurationMicros: number;
    targetErrorMessage: string | null;
    diffType: string;
  }>;
}

export function TransactionExplorerPage() {
  const { projects, activeProjectId, setActiveProjectId, rangeHours } = useProject();
  const [searchParams, setSearchParams] = useSearchParams();

  const [query, setQuery] = useState(() => searchParams.get('q') ?? '');
  const [serviceFilter, setServiceFilter] = useState(() => searchParams.get('service') ?? '');
  const [statusFilter, setStatusFilter] = useState(() => searchParams.get('status') ?? '');
  const [qaMode, setQaMode] = useState(() => searchParams.get('qaMode') === 'true');
  const [viewMode, setViewMode] = useState<'waterfall' | 'graph' | 'story'>('waterfall');

  const [transactions, setTransactions] = useState<TransactionSummary[]>([]);
  const [selectedTrace, setSelectedTrace] = useState<TraceDetail | null>(null);
  const [expandedSpanId, setExpandedSpanId] = useState<string | null>(null);
  const [compareBaseline, setCompareBaseline] = useState('');
  const [comparison, setComparison] = useState<QaComparison | null>(null);
  const [loading, setLoading] = useState(false);

  // Stage 2 & 3 integrations
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [savedViews, setSavedViews] = useState<SavedView[]>([]);
  const [newViewName, setNewViewName] = useState('');
  const [commentsOpen, setCommentsOpen] = useState(false);
  const [commentSpanId, setCommentSpanId] = useState<string | null>(null);
  const [ticketModalOpen, setTicketModalOpen] = useState(false);
  const [copiedLink, setCopiedLink] = useState(false);

  const urlProjectId = searchParams.get('projectId');
  const urlTraceId = searchParams.get('traceId');
  const prevUrlProjectIdRef = useRef<string | null | undefined>(undefined);

  useEffect(() => {
    if (projects.length === 0) return;
    if (urlProjectId !== prevUrlProjectIdRef.current) {
      prevUrlProjectIdRef.current = urlProjectId;
      if (urlProjectId && projects.some((p) => p.id === urlProjectId) && urlProjectId !== activeProjectId) {
        setActiveProjectId(urlProjectId);
      }
    }
  }, [urlProjectId, projects, activeProjectId, setActiveProjectId]);

  const syncUrlParams = useCallback(
    (overrides?: {
      traceId?: string | null;
      q?: string;
      service?: string;
      status?: string;
      qaMode?: boolean;
    }) => {
      const next = new URLSearchParams();
      if (activeProjectId) next.set('projectId', activeProjectId);
      const qVal = overrides?.q !== undefined ? overrides.q : query;
      const svcVal = overrides?.service !== undefined ? overrides.service : serviceFilter;
      const stVal = overrides?.status !== undefined ? overrides.status : statusFilter;
      const qaVal = overrides?.qaMode !== undefined ? overrides.qaMode : qaMode;
      const traceVal =
        overrides?.traceId !== undefined
          ? overrides.traceId
          : (selectedTrace?.traceId ?? urlTraceId ?? undefined);

      if (qVal.trim()) next.set('q', qVal.trim());
      if (svcVal.trim()) next.set('service', svcVal.trim());
      if (stVal) next.set('status', stVal);
      if (qaVal) next.set('qaMode', 'true');
      if (traceVal) next.set('traceId', traceVal);

      if (next.toString() !== searchParams.toString()) {
        setSearchParams(next, { replace: true });
      }
    },
    [
      activeProjectId,
      query,
      serviceFilter,
      statusFilter,
      qaMode,
      selectedTrace?.traceId,
      urlTraceId,
      searchParams,
      setSearchParams,
    ],
  );

  const search = useCallback(
    async (overrideFilters?: { q?: string; service?: string; status?: string }) => {
      if (!activeProjectId) return;
      setLoading(true);
      const qVal = (overrideFilters?.q !== undefined ? overrideFilters.q : query).trim();
      const svcVal = (overrideFilters?.service !== undefined ? overrideFilters.service : serviceFilter).trim();
      const stVal = overrideFilters?.status !== undefined ? overrideFilters.status : statusFilter;

      const params = new URLSearchParams();
      params.set('from', new Date(Date.now() - rangeHours * 3600_000).toISOString());
      params.set('to', new Date().toISOString());
      if (qVal) {
        if (/^[a-fA-F0-9]{32}$/.test(qVal)) params.set('traceId', qVal);
        else params.set('transactionId', qVal);
      }
      if (svcVal) params.set('service', svcVal);
      if (stVal) params.set('status', stVal);

      try {
        const list = await apiFetch<TransactionSummary[]>(`/v1/projects/${activeProjectId}/transactions?${params}`);
        setTransactions(list);
      } catch {
        setTransactions([]);
      } finally {
        setLoading(false);
      }
    },
    [activeProjectId, rangeHours, query, serviceFilter, statusFilter],
  );

  const inspectTrace = useCallback(
    async (traceId: string) => {
      if (!activeProjectId || !traceId) return;
      setComparison(null);
      try {
        const detail = await apiFetch<TraceDetail>(`/v1/projects/${activeProjectId}/transactions/${encodeURIComponent(traceId)}`);
        setSelectedTrace(detail);
        setExpandedSpanId(null);
      } catch {
        setSelectedTrace(null);
      }
    },
    [activeProjectId],
  );

  useEffect(() => {
    void search();
  }, [activeProjectId, rangeHours]);

  useEffect(() => {
    if (!activeProjectId) return;
    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
    flowtraceApi.listSavedViews(activeProjectId).then(setSavedViews).catch(() => setSavedViews([]));
  }, [activeProjectId]);

  useEffect(() => {
    if (activeProjectId && urlTraceId && selectedTrace?.traceId !== urlTraceId) {
      void inspectTrace(urlTraceId);
    }
  }, [activeProjectId, urlTraceId, selectedTrace?.traceId, inspectTrace]);

  useEffect(() => {
    syncUrlParams();
  }, [activeProjectId, selectedTrace?.traceId, serviceFilter, statusFilter, qaMode]);

  const handleSaveView = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !newViewName.trim()) return;
    try {
      const created = await flowtraceApi.createSavedView(activeProjectId, {
        name: newViewName.trim(),
        pageKey: 'explorer',
        filterStateJson: JSON.stringify({
          query,
          service: serviceFilter,
          status: statusFilter,
          qaMode,
          traceId: selectedTrace?.traceId ?? null,
        }),
      });
      setSavedViews((prev) => [created, ...prev]);
      setNewViewName('');
    } catch {
      // ignore error
    }
  };

  const handleApplySavedView = (view: SavedView) => {
    try {
      const parsed = JSON.parse(view.filterStateJson) as {
        query?: string;
        service?: string;
        status?: string;
        qaMode?: boolean;
        traceId?: string | null;
      } | null;
      if (!parsed || typeof parsed !== 'object') {
        return;
      }
      const nextQ = parsed.query ?? '';
      const nextSvc = parsed.service ?? '';
      const nextStatus = parsed.status ?? '';
      const nextQa = Boolean(parsed.qaMode);
      setQuery(nextQ);
      setServiceFilter(nextSvc);
      setStatusFilter(nextStatus);
      setQaMode(nextQa);
      syncUrlParams({
        q: nextQ,
        service: nextSvc,
        status: nextStatus,
        qaMode: nextQa,
        traceId: parsed.traceId ?? null,
      });
      void search({ q: nextQ, service: nextSvc, status: nextStatus });
      if (parsed.traceId) {
        void inspectTrace(parsed.traceId);
      }
    } catch {
      // ignore malformed filter JSON
    }
  };

  const handleDeleteSavedView = async (viewId: string) => {
    if (!activeProjectId) return;
    try {
      await flowtraceApi.deleteSavedView(activeProjectId, viewId);
      setSavedViews((prev) => prev.filter((v) => v.id !== viewId));
    } catch {
      // ignore
    }
  };

  const runCompare = async () => {
    if (!activeProjectId || !selectedTrace || !compareBaseline.trim()) return;
    const res = await apiFetch<QaComparison>(
      `/v1/projects/${activeProjectId}/qa/compare?baselineTraceId=${encodeURIComponent(compareBaseline.trim())}&targetTraceId=${encodeURIComponent(selectedTrace.traceId)}`,
    );
    setComparison(res);
  };

  const exportTrace = async (format: 'json' | 'csv') => {
    if (!activeProjectId || !selectedTrace) return;
    const res = await fetch(`/v1/projects/${activeProjectId}/qa/export?traceId=${selectedTrace.traceId}&format=${format}`, {
      headers: { Authorization: `Bearer ${getToken()}` },
    });
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `trace-${selectedTrace.traceId}.${format}`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const copyShareLink = () => {
    syncUrlParams();
    if (navigator.clipboard) {
      void navigator.clipboard.writeText(window.location.href);
    }
    setCopiedLink(true);
    setTimeout(() => setCopiedLink(false), 1800);
  };

  const flowNodes: Node[] = useMemo(() => {
    if (!selectedTrace) return [];
    return selectedTrace.nodes.map((n, idx) => ({
      id: n.id,
      position: { x: 80 + (idx % 3) * 260, y: 40 + Math.floor(idx / 3) * 120 },
      data: { label: `${n.label} (${(n.durationMicros / 1000).toFixed(1)}ms)` },
      style: {
        background: n.status === 'ERROR' ? '#450a0a' : '#0f172a',
        color: '#f8fafc',
        border: `1px solid ${n.status === 'ERROR' ? '#ef4444' : '#6366f1'}`,
        borderRadius: 10,
        fontSize: 12,
        padding: 10,
      },
    }));
  }, [selectedTrace]);

  const flowEdges: Edge[] = useMemo(() => {
    if (!selectedTrace) return [];
    return selectedTrace.edges.map((e) => ({
      id: e.id,
      source: e.source,
      target: e.target,
      label: e.label,
      animated: true,
      style: { stroke: e.error ? '#ef4444' : '#6366f1' },
    }));
  }, [selectedTrace]);

  const firstErrorSpan = selectedTrace?.spans.find((s) => s.status === 'ERROR' || s.errorMessage);

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Transaction Explorer</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Trace business transactions across microservices, Kafka topics, and parameterized SQL queries.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={copyShareLink}
            className="inline-flex items-center gap-1.5 text-xs font-medium px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            {copiedLink ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Link2 className="w-3.5 h-3.5" />}
            {copiedLink ? 'Link Copied' : 'Share Deep Link'}
          </button>
          <label className="inline-flex items-center gap-2 text-xs font-medium px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 cursor-pointer">
            <input type="checkbox" checked={qaMode} onChange={(e) => setQaMode(e.target.checked)} />
            QA Simplified Mode
          </label>
        </div>
      </div>

      <div className="flex flex-wrap gap-3">
        <div className="relative flex-1 min-w-[220px]">
          <Search className="w-4 h-4 absolute left-3 top-2.5 text-slate-400" />
          <input
            type="text"
            placeholder="Search by Transaction ID or Trace ID..."
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                syncUrlParams();
                void search();
              }
            }}
            className="w-full pl-9 pr-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-sm"
          />
        </div>
        <input
          type="text"
          placeholder="Service filter..."
          value={serviceFilter}
          onChange={(e) => setServiceFilter(e.target.value)}
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-sm w-44"
        />
        <select
          value={statusFilter}
          onChange={(e) => setStatusFilter(e.target.value)}
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-sm"
        >
          <option value="">All Statuses</option>
          <option value="OK">OK</option>
          <option value="ERROR">ERROR</option>
        </select>
        <button
          onClick={() => {
            syncUrlParams();
            void search();
          }}
          className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-sm font-medium"
        >
          Search
        </button>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-3.5 flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2 text-xs">
          <span className="inline-flex items-center gap-1 font-medium text-slate-400">
            <Bookmark className="w-3.5 h-3.5 text-brand-500" />
            Saved Views:
          </span>
          {savedViews.length === 0 ? (
            <span className="text-slate-500">None saved yet</span>
          ) : (
            savedViews.map((view) => (
              <span
                key={view.id}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-slate-100 dark:bg-slate-800 text-xs"
              >
                <button
                  type="button"
                  onClick={() => handleApplySavedView(view)}
                  className="hover:text-brand-400 font-medium"
                >
                  {view.name}
                </button>
                <button
                  type="button"
                  onClick={() => handleDeleteSavedView(view.id)}
                  title="Delete saved view"
                  className="text-slate-400 hover:text-red-400"
                >
                  <Trash2 className="w-3 h-3" />
                </button>
              </span>
            ))
          )}
        </div>
        <form onSubmit={handleSaveView} className="flex items-center gap-2">
          <input
            type="text"
            value={newViewName}
            onChange={(e) => setNewViewName(e.target.value)}
            placeholder="Save current view as..."
            className="px-2.5 py-1 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent text-xs"
          />
          <button
            type="submit"
            disabled={!newViewName.trim()}
            className="px-2.5 py-1 rounded-lg bg-slate-800 hover:bg-slate-700 text-white text-xs disabled:opacity-50"
          >
            Save View
          </button>
        </form>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-3">Transaction / Trace</th>
              <th className="px-4 py-3">Entry Service &amp; Operation</th>
              <th className="px-4 py-3">Status</th>
              <th className="px-4 py-3">Duration</th>
              <th className="px-4 py-3">Spans</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {loading ? (
              <tr><td colSpan={5} className="px-4 py-8 text-center text-slate-400">Searching traces...</td></tr>
            ) : transactions.length === 0 ? (
              <tr><td colSpan={5} className="px-4 py-8 text-center text-slate-400">No matching transactions found.</td></tr>
            ) : (
              transactions.map((t) => (
                <tr
                  key={t.traceId}
                  onClick={() => void inspectTrace(t.traceId)}
                  className={`hover:bg-slate-50 dark:hover:bg-slate-800/40 cursor-pointer ${
                    selectedTrace?.traceId === t.traceId ? 'bg-brand-600/10' : ''
                  }`}
                >
                  <td className="px-4 py-3 font-mono text-xs">
                    <div className="font-semibold text-brand-500">{t.transactionId || t.traceId.slice(0, 16)}</div>
                    {!qaMode && <div className="text-slate-500">{t.traceId}</div>}
                  </td>
                  <td className="px-4 py-3">
                    <div className="font-medium">{t.rootService}</div>
                    <div className="text-xs text-slate-500">{t.rootOperation}</div>
                  </td>
                  <td className="px-4 py-3">
                    <span className={`px-2 py-0.5 rounded text-xs font-medium ${t.status === 'ERROR' ? 'bg-red-500/15 text-red-400' : 'bg-emerald-500/15 text-emerald-400'}`}>
                      {t.status}
                    </span>
                  </td>
                  <td className="px-4 py-3 font-mono text-xs">{(t.totalDurationMicros / 1000).toFixed(1)} ms</td>
                  <td className="px-4 py-3 text-xs">{t.spanCount} ({t.errorCount} err)</td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>

      {selectedTrace && activeProjectId && (
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <h2 className="font-semibold">
                Trace Lifecycle: {selectedTrace.transactionId || selectedTrace.traceId}
              </h2>
              <p className="text-xs text-slate-500">
                Total duration: {(selectedTrace.totalDurationMicros / 1000).toFixed(2)} ms · {selectedTrace.spans.length} operations
              </p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={() => setViewMode('waterfall')}
                className={`px-3 py-1 rounded text-xs font-medium ${viewMode === 'waterfall' ? 'bg-brand-600 text-white' : 'bg-slate-800 text-slate-300'}`}
              >
                Waterfall
              </button>
              <button
                type="button"
                onClick={() => setViewMode('graph')}
                className={`px-3 py-1 rounded text-xs font-medium ${viewMode === 'graph' ? 'bg-brand-600 text-white' : 'bg-slate-800 text-slate-300'}`}
              >
                Service Graph
              </button>
              <button
                type="button"
                onClick={() => setViewMode('story')}
                className={`inline-flex items-center gap-1 px-3 py-1 rounded text-xs font-medium ${viewMode === 'story' ? 'bg-brand-600 text-white' : 'bg-slate-800 text-slate-300'}`}
              >
                <Sparkles className="w-3.5 h-3.5" /> Transaction Story
              </button>
              <button
                type="button"
                onClick={() => {
                  setCommentSpanId(null);
                  setCommentsOpen(true);
                }}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-slate-700 text-xs hover:bg-slate-800"
              >
                <MessageSquare className="w-3.5 h-3.5" /> Comments
              </button>
              <button
                type="button"
                onClick={() => setTicketModalOpen(true)}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-slate-700 text-xs hover:bg-slate-800"
              >
                <Bug className="w-3.5 h-3.5" /> Export Ticket
              </button>
              <button
                type="button"
                onClick={() => exportTrace('json')}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-slate-700 text-xs hover:bg-slate-800"
              >
                <Download className="w-3.5 h-3.5" /> JSON
              </button>
              <button
                type="button"
                onClick={() => exportTrace('csv')}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded border border-slate-700 text-xs hover:bg-slate-800"
              >
                <Download className="w-3.5 h-3.5" /> CSV
              </button>
            </div>
          </div>

          {viewMode === 'story' ? (
            <TransactionStoryPanel projectId={activeProjectId} traceId={selectedTrace.traceId} />
          ) : viewMode === 'waterfall' ? (
            <div className="space-y-2">
              {selectedTrace.spans.map((s) => {
                const total = Math.max(selectedTrace.totalDurationMicros, 1);
                const leftPct = Math.min((s.offsetFromTraceStartMicros / total) * 100, 96);
                const widthPct = Math.max((s.durationMicros / total) * 100, 2);
                const attrs = s.attributes || {};
                const dbStatement = attrs['db.statement'];
                const dbSystem = attrs['db.system'];
                const isSql = s.eventType === 'DB' || Boolean(dbStatement);
                const isExpanded = expandedSpanId === s.spanId;

                return (
                  <div key={s.eventId} className="border-b border-slate-800/50 py-2 space-y-2">
                    <div className="grid grid-cols-12 items-center gap-3 text-xs">
                      <div
                        className="col-span-5 cursor-pointer"
                        style={{ paddingLeft: `${s.depth * 14}px` }}
                        onClick={() => setExpandedSpanId(isExpanded ? null : s.spanId)}
                      >
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className="font-semibold">{s.serviceName}</span>
                          <span className="text-slate-400">{s.operationName}</span>
                          {s.kafkaTopic && (
                            <span className="px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-400">
                              Kafka:{s.kafkaTopic}
                            </span>
                          )}
                          {isSql && (
                            <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-sky-500/15 text-sky-400 font-mono text-[10px]">
                              <Database className="w-3 h-3" />
                              SQL{dbSystem ? ` (${dbSystem})` : ''}
                            </span>
                          )}
                        </div>
                        {dbStatement && (
                          <div className="mt-1 font-mono text-[11px] text-sky-300 bg-slate-950 px-2 py-1 rounded border border-slate-800 truncate">
                            {dbStatement}{' '}
                            <span className="text-slate-500">[parameters masked]</span>
                          </div>
                        )}
                        {s.errorMessage && (
                          <div className="text-red-400 truncate mt-0.5">
                            {s.errorClass}: {s.errorMessage}
                          </div>
                        )}
                      </div>
                      <div className="col-span-5 relative h-5 bg-slate-950 rounded overflow-hidden">
                        <div
                          className={`absolute top-1 bottom-1 rounded ${s.status === 'ERROR' ? 'bg-red-500' : 'bg-brand-500'}`}
                          style={{ left: `${leftPct}%`, width: `${widthPct}%` }}
                        />
                      </div>
                      <div className="col-span-2 flex items-center justify-end gap-2 font-mono text-slate-400">
                        <span>{(s.durationMicros / 1000).toFixed(2)} ms</span>
                        <button
                          type="button"
                          onClick={() => {
                            setCommentSpanId(s.spanId);
                            setCommentsOpen(true);
                          }}
                          title="Comment on span"
                          className="p-1 rounded hover:bg-slate-800 text-slate-400 hover:text-brand-400"
                        >
                          <MessageSquare className="w-3.5 h-3.5" />
                        </button>
                      </div>
                    </div>

                    {(isExpanded || attrs['code.filepath'] || attrs['code.file']) && (
                      <div className="pl-4 space-y-2">
                        <IdeDeepLink attributes={attrs} releases={releases} serviceName={s.serviceName} />
                        {isExpanded && Object.keys(attrs).length > 0 && (
                          <div className="p-3 rounded-lg bg-slate-950 border border-slate-800 text-[11px] font-mono grid grid-cols-1 md:grid-cols-2 gap-1.5">
                            {Object.entries(attrs).map(([k, v]) => (
                              <div key={k} className="truncate">
                                <span className="text-slate-400">{k}:</span>{' '}
                                <span className={v === '[MASKED]' ? 'text-amber-400 font-semibold' : 'text-slate-200'}>
                                  {v}
                                </span>
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          ) : (
            <div className="h-80 rounded-lg border border-slate-800 bg-slate-950">
              <ReactFlow nodes={flowNodes} edges={flowEdges} fitView>
                <Background color="#1e293b" gap={16} />
                <Controls />
              </ReactFlow>
            </div>
          )}

          <div className="pt-3 border-t border-slate-800 flex flex-wrap items-center gap-2">
            <GitCompare className="w-4 h-4 text-brand-500" />
            <input
              type="text"
              placeholder="Compare with baseline Trace ID (QA diff)..."
              value={compareBaseline}
              onChange={(e) => setCompareBaseline(e.target.value)}
              className="px-3 py-1.5 rounded-lg bg-slate-950 border border-slate-700 text-xs flex-1 max-w-sm"
            />
            <button onClick={runCompare} className="px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-xs font-medium">
              Compare Traces
            </button>
          </div>

          {comparison && (
            <div className="p-3 rounded-lg bg-slate-950 border border-slate-800 space-y-2 text-xs">
              <div className="font-semibold">
                QA Diff: Baseline ({comparison.baselineStatus}) vs Target ({comparison.targetStatus})
              </div>
              {comparison.diffs.map((d, i) => (
                <div key={i} className="flex items-center justify-between py-1 border-b border-slate-800/60">
                  <span>{d.serviceName} · {d.operationName}</span>
                  <span className={d.diffType === 'MATCHED' ? 'text-emerald-400' : 'text-amber-400'}>
                    {d.diffType} ({d.baselineStatus} → {d.targetStatus})
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {selectedTrace && activeProjectId && (
        <>
          <SpanCommentsDrawer
            projectId={activeProjectId}
            traceId={selectedTrace.traceId}
            initialSpanId={commentSpanId}
            spans={selectedTrace.spans.map((s) => ({
              spanId: s.spanId,
              serviceName: s.serviceName,
              operationName: s.operationName,
            }))}
            isOpen={commentsOpen}
            onClose={() => setCommentsOpen(false)}
          />
          <ExportTicketModal
            projectId={activeProjectId}
            isOpen={ticketModalOpen}
            onClose={() => setTicketModalOpen(false)}
            traceId={selectedTrace.traceId}
            defaultTitle={
              firstErrorSpan
                ? `[FlowTrace] ${firstErrorSpan.serviceName}: ${firstErrorSpan.errorClass || firstErrorSpan.operationName}`
                : `[FlowTrace] Trace ${selectedTrace.transactionId || selectedTrace.traceId.slice(0, 12)}`
            }
            defaultDescription={
              `Trace ID: ${selectedTrace.traceId}\nStatus: ${selectedTrace.status}\nDuration: ${(selectedTrace.totalDurationMicros / 1000).toFixed(2)} ms` +
              (firstErrorSpan?.errorMessage ? `\nError: ${firstErrorSpan.errorClass}: ${firstErrorSpan.errorMessage}` : '')
            }
          />
        </>
      )}
    </div>
  );
}
