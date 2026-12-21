import React, { useEffect, useState } from 'react';
import { Bug, CheckCircle2, ExternalLink, X } from 'lucide-react';
import { ApiError, ExportedTicket, flowtraceApi, IssueTrackerConfig } from '../lib/api';

interface ExportTicketModalProps {
  projectId: string;
  isOpen: boolean;
  onClose: () => void;
  traceId?: string;
  errorFingerprint?: string;
  defaultTitle?: string;
  defaultDescription?: string;
}

export function ExportTicketModal({
  projectId,
  isOpen,
  onClose,
  traceId,
  errorFingerprint,
  defaultTitle = '',
  defaultDescription = '',
}: ExportTicketModalProps) {
  const [provider, setProvider] = useState<'JIRA' | 'LINEAR' | 'GITHUB'>('JIRA');
  const [title, setTitle] = useState(defaultTitle);
  const [description, setDescription] = useState(defaultDescription);
  const [configs, setConfigs] = useState<IssueTrackerConfig[]>([]);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [exported, setExported] = useState<ExportedTicket | null>(null);

  useEffect(() => {
    if (!isOpen) return;
    setTitle(defaultTitle);
    setDescription(defaultDescription);
    setError(null);
    setExported(null);

    if (projectId) {
      flowtraceApi
        .listIssueTrackers(projectId)
        .then((list) => {
          setConfigs(list);
          const enabled = list.find((c) => c.enabled);
          if (enabled) {
            setProvider(enabled.provider);
          }
        })
        .catch(() => setConfigs([]));
    }
  }, [isOpen, projectId, defaultTitle, defaultDescription]);

  if (!isOpen) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!title.trim()) return;
    setSubmitting(true);
    setError(null);
    try {
      const result = await flowtraceApi.exportBugTicket(projectId, {
        provider,
        title: title.trim(),
        description: description.trim(),
        ...(traceId ? { traceId } : {}),
        ...(errorFingerprint ? { errorFingerprint } : {}),
      });
      setExported(result);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to export bug ticket');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4">
      <div className="w-full max-w-lg rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 shadow-2xl overflow-hidden">
        <div className="px-5 py-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
          <div className="flex items-center gap-2">
            <Bug className="w-4 h-4 text-brand-500" />
            <h3 className="font-semibold text-sm">Export Bug Ticket</h3>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close export ticket modal"
            className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="p-5 space-y-4">
          {configs.length === 0 && (
            <div className="p-3 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs">
              No issue tracker integration configured yet for this project. Configure Jira, Linear, or GitHub Issues under Settings → Issue Trackers.
            </div>
          )}

          {error && (
            <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
              {error}
            </div>
          )}

          {exported ? (
            <div className="p-4 rounded-xl bg-emerald-500/10 border border-emerald-500/30 space-y-3 text-xs">
              <div className="flex items-center gap-2 font-semibold text-emerald-400">
                <CheckCircle2 className="w-4 h-4" />
                Ticket Created in {exported.provider}
              </div>
              <div className="font-mono text-slate-300">
                Key: <span className="font-semibold text-white">{exported.externalTicketId}</span>
              </div>
              <a
                href={exported.externalUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-700 text-white font-medium"
              >
                Open Ticket <ExternalLink className="w-3.5 h-3.5" />
              </a>
            </div>
          ) : (
            <form onSubmit={handleSubmit} className="space-y-4">
              <div>
                <label className="block text-xs font-medium text-slate-400 mb-1">Provider</label>
                <div className="grid grid-cols-3 gap-2">
                  {(['JIRA', 'LINEAR', 'GITHUB'] as const).map((p) => {
                    const configured = configs.some((c) => c.provider === p && c.enabled);
                    return (
                      <button
                        key={p}
                        type="button"
                        onClick={() => setProvider(p)}
                        className={`px-3 py-2 rounded-lg border text-xs font-medium transition-colors ${
                          provider === p
                            ? 'border-brand-500 bg-brand-600/15 text-brand-400'
                            : 'border-slate-300 dark:border-slate-700 text-slate-400 hover:bg-slate-800/60'
                        }`}
                      >
                        {p} {configured ? '• Ready' : ''}
                      </button>
                    );
                  })}
                </div>
              </div>

              <div>
                <label className="block text-xs font-medium text-slate-400 mb-1">Ticket Title</label>
                <input
                  type="text"
                  required
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-xs"
                  placeholder="e.g., Timeout in payment-service settleOrder"
                />
              </div>

              <div>
                <label className="block text-xs font-medium text-slate-400 mb-1">Description / Context</label>
                <textarea
                  rows={4}
                  value={description}
                  onChange={(e) => setDescription(e.target.value)}
                  className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-xs"
                  placeholder="Masked trace summary, error message, and affected service..."
                />
              </div>

              {(traceId || errorFingerprint) && (
                <div className="text-[11px] font-mono text-slate-400 flex flex-wrap gap-3">
                  {traceId && <span>traceId: {traceId}</span>}
                  {errorFingerprint && <span>fingerprint: {errorFingerprint.slice(0, 12)}</span>}
                </div>
              )}

              <div className="flex justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={onClose}
                  className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={submitting || !title.trim()}
                  className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium disabled:opacity-50"
                >
                  {submitting ? 'Creating Ticket...' : `Create ${provider} Ticket`}
                </button>
              </div>
            </form>
          )}
        </div>
      </div>
    </div>
  );
}
