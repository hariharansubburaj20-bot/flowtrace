import React, { useEffect, useState } from 'react';
import { AlertCircle, Clock, Flame, Sparkles } from 'lucide-react';
import { ApiError, flowtraceApi, TransactionStoryResponse } from '../lib/api';

interface TransactionStoryPanelProps {
  projectId: string;
  traceId: string;
}

export function TransactionStoryPanel({ projectId, traceId }: TransactionStoryPanelProps) {
  const [story, setStory] = useState<TransactionStoryResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(null);
    flowtraceApi
      .getTransactionStory(projectId, traceId)
      .then((res) => {
        if (active) setStory(res);
      })
      .catch((err) => {
        if (active) {
          setStory(null);
          setError(err instanceof ApiError ? err.message : 'Failed to load transaction story');
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [projectId, traceId]);

  if (loading) {
    return (
      <div className="p-6 rounded-lg border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950 text-xs text-slate-400">
        Generating plain-English transaction story...
      </div>
    );
  }

  if (error) {
    return (
      <div className="p-4 rounded-lg border border-red-500/30 bg-red-500/10 text-xs text-red-400">
        {error}
      </div>
    );
  }

  if (!story) {
    return (
      <div className="p-6 rounded-lg border border-slate-200 dark:border-slate-800 text-xs text-slate-400">
        No story available for this trace.
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <div className="p-4 rounded-xl border border-brand-500/30 bg-brand-600/10 space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="inline-flex items-center gap-2 text-xs font-semibold text-brand-400">
            <Sparkles className="w-4 h-4" />
            Transaction Story
          </div>
          <div className="flex items-center gap-2 text-xs">
            {story.transactionId && (
              <span className="font-mono px-2 py-0.5 rounded bg-slate-900/70 text-slate-300">
                tx: {story.transactionId}
              </span>
            )}
            <span className="inline-flex items-center gap-1 font-mono text-slate-300">
              <Clock className="w-3.5 h-3.5 text-slate-400" />
              {story.totalDurationMs.toFixed(2)} ms
            </span>
            <span
              className={`px-2 py-0.5 rounded font-medium ${
                story.status === 'ERROR'
                  ? 'bg-red-500/20 text-red-400'
                  : 'bg-emerald-500/20 text-emerald-400'
              }`}
            >
              {story.status}
            </span>
          </div>
        </div>
        <p className="text-sm font-medium text-slate-900 dark:text-slate-100">{story.summary}</p>
      </div>

      {story.steps.length === 0 ? (
        <div className="text-xs text-slate-400 py-4 text-center">No narrative steps recorded for this trace.</div>
      ) : (
        <ol className="space-y-2.5">
          {story.steps.map((step) => (
            <li
              key={`${step.stepNumber}-${step.spanId}`}
              className={`p-3.5 rounded-xl border text-xs space-y-2 ${
                step.bottleneck
                  ? 'border-amber-500/50 bg-amber-500/5'
                  : step.status === 'ERROR'
                    ? 'border-red-500/40 bg-red-500/5'
                    : 'border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950'
              }`}
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="w-5 h-5 rounded-full bg-brand-600/20 text-brand-400 font-semibold inline-flex items-center justify-center">
                    {step.stepNumber}
                  </span>
                  <span className="font-semibold text-slate-900 dark:text-slate-100">
                    {step.serviceName}
                  </span>
                  <span className="text-slate-400 font-mono">{step.operationName}</span>
                  <span className="px-1.5 py-0.5 rounded bg-slate-200 dark:bg-slate-800 text-slate-600 dark:text-slate-300 font-mono text-[10px]">
                    {step.eventType}
                  </span>
                  {step.bottleneck && (
                    <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded bg-amber-500/20 text-amber-400 font-semibold">
                      <Flame className="w-3 h-3" /> Bottleneck
                    </span>
                  )}
                </div>

                <div className="flex items-center gap-2">
                  <span className="font-mono text-slate-400">{step.durationMs.toFixed(2)} ms</span>
                  <span
                    className={`px-1.5 py-0.5 rounded font-medium ${
                      step.status === 'ERROR'
                        ? 'bg-red-500/15 text-red-400'
                        : 'bg-emerald-500/15 text-emerald-400'
                    }`}
                  >
                    {step.status}
                  </span>
                </div>
              </div>

              <p className="text-slate-700 dark:text-slate-300 leading-relaxed">{step.narrative}</p>

              {step.errorHint && (
                <div className="flex items-start gap-2 p-2.5 rounded-lg bg-red-500/10 border border-red-500/30 text-red-300">
                  <AlertCircle className="w-4 h-4 shrink-0 mt-0.5 text-red-400" />
                  <div>
                    <span className="font-semibold">Error Hint: </span>
                    <span>{step.errorHint}</span>
                  </div>
                </div>
              )}
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}
