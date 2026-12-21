import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Bug, ExternalLink, Sparkles, X } from 'lucide-react';
import { apiFetch, ErrorGroupDetail, flowtraceApi, ReleaseMarker } from '../lib/api';
import { useProject } from '../context/ProjectContext';
import { ExportTicketModal } from '../components/ExportTicketModal';

interface ErrorGroup {
  fingerprint: string;
  serviceName: string;
  exceptionClass: string;
  sampleMessage: string | null;
  occurrenceCount: number;
  firstSeen: string;
  lastSeen: string;
  latestTraceId: string;
}

export function ErrorsPage() {
  const { activeProjectId, rangeHours } = useProject();
  const [errors, setErrors] = useState<ErrorGroup[]>([]);
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [selectedDetail, setSelectedDetail] = useState<ErrorGroupDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [ticketGroup, setTicketGroup] = useState<ErrorGroup | null>(null);

  useEffect(() => {
    if (!activeProjectId) return;
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<ErrorGroup[]>(`/v1/projects/${activeProjectId}/errors?from=${from}&to=${to}`)
      .then(setErrors)
      .catch(() => setErrors([]));
    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId, rangeHours]);

  const openDetail = async (fingerprint: string) => {
    if (!activeProjectId) return;
    setDetailLoading(true);
    try {
      const detail = await flowtraceApi.getErrorDetail(activeProjectId, fingerprint);
      setSelectedDetail(detail);
    } catch {
      setSelectedDetail(null);
    } finally {
      setDetailLoading(false);
    }
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Error Intelligence</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Deterministic exception grouping with stack traces, release correlation, and one-click bug ticket export.
          </p>
        </div>
        <Link
          to="/live-tail"
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
        >
          <Sparkles className="w-3.5 h-3.5 text-brand-500" /> Live Tail
        </Link>
      </div>

      {releases.length > 0 && (
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl px-4 py-3 flex flex-wrap items-center gap-2 text-xs">
          <span className="font-semibold text-slate-400">Recent Releases:</span>
          {releases.slice(0, 4).map((r) => (
            <span key={r.id} className="px-2 py-0.5 rounded-full bg-purple-500/15 text-purple-300 font-mono">
              {r.serviceName}@{r.version}
            </span>
          ))}
        </div>
      )}

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-3">Exception &amp; Message</th>
              <th className="px-4 py-3">Service</th>
              <th className="px-4 py-3">Occurrences</th>
              <th className="px-4 py-3">Last Seen</th>
              <th className="px-4 py-3 text-right">Actions</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {errors.length ? (
              errors.map((e) => (
                <tr
                  key={e.fingerprint}
                  onClick={() => void openDetail(e.fingerprint)}
                  className="hover:bg-slate-50 dark:hover:bg-slate-800/40 cursor-pointer"
                >
                  <td className="px-4 py-3">
                    <div className="font-mono text-xs text-red-400 font-semibold">{e.exceptionClass}</div>
                    <div className="text-xs text-slate-400 truncate max-w-md">{e.sampleMessage || 'No message'}</div>
                  </td>
                  <td className="px-4 py-3 font-medium text-xs">{e.serviceName}</td>
                  <td className="px-4 py-3 font-semibold">{e.occurrenceCount.toLocaleString()}</td>
                  <td className="px-4 py-3 text-xs text-slate-400">{new Date(e.lastSeen).toLocaleString()}</td>
                  <td className="px-4 py-3 text-right" onClick={(ev) => ev.stopPropagation()}>
                    <div className="inline-flex items-center gap-2">
                      <Link
                        to={`/explorer?projectId=${encodeURIComponent(activeProjectId || '')}&traceId=${encodeURIComponent(e.latestTraceId)}`}
                        className="inline-flex items-center gap-1 px-2 py-1 rounded border border-slate-700 text-xs hover:bg-slate-800"
                      >
                        Trace <ExternalLink className="w-3 h-3" />
                      </Link>
                      <button
                        type="button"
                        onClick={() => setTicketGroup(e)}
                        className="inline-flex items-center gap-1 px-2 py-1 rounded bg-brand-600/20 text-brand-400 hover:bg-brand-600/30 text-xs font-medium"
                      >
                        <Bug className="w-3 h-3" /> Export Ticket
                      </button>
                    </div>
                  </td>
                </tr>
              ))
            ) : (
              <tr><td colSpan={5} className="px-4 py-8 text-center text-slate-500">No grouped exceptions in this time range.</td></tr>
            )}
          </tbody>
        </table>
      </div>

      {(detailLoading || selectedDetail) && (
        <div className="fixed inset-0 z-50 flex justify-end bg-black/60">
          <div className="w-full max-w-xl bg-white dark:bg-slate-900 border-l border-slate-200 dark:border-slate-800 h-full flex flex-col shadow-2xl">
            <div className="px-5 py-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
              <div className="min-w-0">
                <h2 className="font-semibold text-sm text-red-400 truncate">
                  {selectedDetail?.summary.exceptionClass ?? 'Loading Error Detail...'}
                </h2>
                {selectedDetail && (
                  <p className="text-xs text-slate-400">
                    {selectedDetail.summary.serviceName} · {selectedDetail.summary.occurrenceCount} occurrences
                  </p>
                )}
              </div>
              <button
                type="button"
                onClick={() => setSelectedDetail(null)}
                aria-label="Close error drawer"
                className="p-1.5 rounded-lg hover:bg-slate-800 text-slate-400"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="flex-1 overflow-y-auto p-5 space-y-4 text-xs">
              {detailLoading ? (
                <div className="text-slate-400">Loading stack trace &amp; affected traces...</div>
              ) : selectedDetail ? (
                <>
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono text-slate-400">
                      Fingerprint: {selectedDetail.summary.fingerprint}
                    </span>
                    <button
                      type="button"
                      onClick={() => setTicketGroup(selectedDetail.summary)}
                      className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium"
                    >
                      <Bug className="w-3.5 h-3.5" /> Export Bug Ticket
                    </button>
                  </div>

                  {selectedDetail.summary.sampleMessage && (
                    <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-300">
                      {selectedDetail.summary.sampleMessage}
                    </div>
                  )}

                  <div>
                    <div className="font-semibold text-slate-300 mb-1.5">Sample Stack Trace</div>
                    <pre className="p-3 rounded-lg bg-slate-950 border border-slate-800 text-slate-300 font-mono overflow-x-auto max-h-64 whitespace-pre-wrap">
                      {selectedDetail.sampleStackTrace || 'No stack trace captured.'}
                    </pre>
                  </div>

                  <div>
                    <div className="font-semibold text-slate-300 mb-1.5">Affected Traces (Explorer / Story)</div>
                    <div className="space-y-1.5">
                      {selectedDetail.affectedTraceIds.map((tid) => (
                        <Link
                          key={tid}
                          to={`/explorer?projectId=${encodeURIComponent(activeProjectId || '')}&traceId=${encodeURIComponent(tid)}`}
                          className="flex items-center justify-between p-2.5 rounded-lg border border-slate-800 bg-slate-950 hover:border-brand-500 font-mono"
                        >
                          <span>{tid}</span>
                          <span className="text-brand-400 inline-flex items-center gap-1">
                            Open Story &amp; Waterfall <ExternalLink className="w-3 h-3" />
                          </span>
                        </Link>
                      ))}
                    </div>
                  </div>
                </>
              ) : null}
            </div>
          </div>
        </div>
      )}

      {activeProjectId && ticketGroup && (
        <ExportTicketModal
          projectId={activeProjectId}
          isOpen={Boolean(ticketGroup)}
          onClose={() => setTicketGroup(null)}
          traceId={ticketGroup.latestTraceId}
          errorFingerprint={ticketGroup.fingerprint}
          defaultTitle={`[${ticketGroup.serviceName}] ${ticketGroup.exceptionClass}`}
          defaultDescription={`Service: ${ticketGroup.serviceName}\nOccurrences: ${ticketGroup.occurrenceCount}\nMessage: ${ticketGroup.sampleMessage || 'N/A'}\nLatest Trace: ${ticketGroup.latestTraceId}`}
        />
      )}
    </div>
  );
}
