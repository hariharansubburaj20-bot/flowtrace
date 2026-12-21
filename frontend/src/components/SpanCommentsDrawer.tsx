import React, { useEffect, useState } from 'react';
import { MessageSquare, Send, Trash2, X } from 'lucide-react';
import { ApiError, flowtraceApi, SpanComment } from '../lib/api';

interface SpanOption {
  spanId: string;
  serviceName: string;
  operationName: string;
}

interface SpanCommentsDrawerProps {
  projectId: string;
  traceId: string;
  initialSpanId?: string | null;
  spans?: SpanOption[];
  isOpen: boolean;
  onClose: () => void;
}

export function SpanCommentsDrawer({
  projectId,
  traceId,
  initialSpanId = null,
  spans = [],
  isOpen,
  onClose,
}: SpanCommentsDrawerProps) {
  const [comments, setComments] = useState<SpanComment[]>([]);
  const [selectedSpanId, setSelectedSpanId] = useState<string>(initialSpanId ?? '');
  const [body, setBody] = useState('');
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setSelectedSpanId(initialSpanId ?? '');
  }, [initialSpanId]);

  useEffect(() => {
    if (!isOpen || !projectId || !traceId) return;
    setLoading(true);
    setError(null);
    flowtraceApi
      .listSpanComments(projectId, traceId)
      .then(setComments)
      .catch((err) => {
        setComments([]);
        setError(err instanceof ApiError ? err.message : 'Failed to load comments');
      })
      .finally(() => setLoading(false));
  }, [isOpen, projectId, traceId]);

  if (!isOpen) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!body.trim()) return;
    setSubmitting(true);
    setError(null);
    try {
      const created = await flowtraceApi.createSpanComment(projectId, traceId, {
        spanId: selectedSpanId.trim() ? selectedSpanId.trim() : null,
        body: body.trim(),
      });
      setComments((prev) => [...prev, created]);
      setBody('');
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to post comment');
    } finally {
      setSubmitting(false);
    }
  };

  const handleDelete = async (commentId: string) => {
    try {
      await flowtraceApi.deleteSpanComment(projectId, traceId, commentId);
      setComments((prev) => prev.filter((c) => c.id !== commentId));
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to delete comment');
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex justify-end bg-black/60 backdrop-blur-xs">
      <div className="w-full max-w-md bg-white dark:bg-slate-900 border-l border-slate-200 dark:border-slate-800 h-full flex flex-col shadow-2xl">
        <div className="px-5 py-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
          <div className="flex items-center gap-2">
            <MessageSquare className="w-4 h-4 text-brand-500" />
            <div>
              <h3 className="font-semibold text-sm">Span &amp; Trace Comments</h3>
              <p className="text-[11px] font-mono text-slate-400 truncate max-w-[260px]">{traceId}</p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close comments drawer"
            className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto p-5 space-y-3">
          {error && (
            <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
              {error}
            </div>
          )}

          {loading ? (
            <div className="text-xs text-slate-400">Loading comments...</div>
          ) : comments.length === 0 ? (
            <div className="py-10 text-center text-xs text-slate-500">
              No collaborative notes yet. Add a comment below to annotate this trace or span.
            </div>
          ) : (
            comments.map((comment) => (
              <div
                key={comment.id}
                className="p-3 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950 space-y-1.5 text-xs"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2 min-w-0">
                    <span className="font-semibold truncate">{comment.authorEmail}</span>
                    {comment.spanId && (
                      <span className="px-1.5 py-0.5 rounded bg-brand-600/20 text-brand-400 font-mono text-[10px]">
                        span:{comment.spanId.slice(0, 8)}
                      </span>
                    )}
                  </div>
                  <button
                    type="button"
                    onClick={() => handleDelete(comment.id)}
                    title="Delete comment"
                    className="p-1 text-slate-400 hover:text-red-400"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
                <p className="text-slate-700 dark:text-slate-300 whitespace-pre-wrap">{comment.body}</p>
                <div className="text-[10px] text-slate-500">
                  {new Date(comment.createdAt).toLocaleString()}
                </div>
              </div>
            ))
          )}
        </div>

        <form onSubmit={handleSubmit} className="p-4 border-t border-slate-200 dark:border-slate-800 space-y-3">
          {spans.length > 0 && (
            <div>
              <label className="block text-[11px] font-medium text-slate-400 mb-1">
                Target Span (optional)
              </label>
              <select
                value={selectedSpanId}
                onChange={(e) => setSelectedSpanId(e.target.value)}
                className="w-full px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-xs"
              >
                <option value="">Whole Trace (General Note)</option>
                {spans.map((s) => (
                  <option key={s.spanId} value={s.spanId}>
                    {s.serviceName} · {s.operationName} ({s.spanId.slice(0, 8)})
                  </option>
                ))}
              </select>
            </div>
          )}

          <div className="flex gap-2">
            <textarea
              rows={2}
              value={body}
              onChange={(e) => setBody(e.target.value)}
              placeholder="Write an annotation or root-cause note..."
              className="flex-1 px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-xs resize-none"
              required
            />
            <button
              type="submit"
              disabled={submitting || !body.trim()}
              className="px-3 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium inline-flex items-center gap-1 disabled:opacity-50 self-end"
            >
              <Send className="w-3.5 h-3.5" />
              Post
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
