import React, { useEffect, useState } from 'react';
import { Gauge } from 'lucide-react';
import { flowtraceApi, UsageSummary } from '../lib/api';

export function UsagePage() {
  const [usage, setUsage] = useState<UsageSummary | null>(null);
  const [month, setMonth] = useState('');
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    setLoading(true);
    flowtraceApi
      .getUsage(month.trim() || undefined)
      .then(setUsage)
      .catch(() => setUsage(null))
      .finally(() => setLoading(false));
  }, [month]);

  const totalEvents = usage?.totalEvents ?? 0;
  const monthlyQuota = usage?.monthlyEventQuota ?? 1_000_000;
  const remainingEvents = Math.max(0, monthlyQuota - totalEvents);
  const pct = Math.min(usage?.utilizationPercent ?? (monthlyQuota > 0 ? (totalEvents / monthlyQuota) * 100 : 0), 100);

  return (
    <div className="space-y-6 max-w-4xl">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Event Quota &amp; Usage</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Track monthly event ingestion volume against your organization monthly event quota.
          </p>
        </div>

        <div className="flex items-center gap-2 text-xs">
          <label htmlFor="reporting-month" className="text-slate-400">
            Reporting Period
          </label>
          <input
            id="reporting-month"
            type="month"
            value={month}
            onChange={(e) => setMonth(e.target.value)}
            className="px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
          />
        </div>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
          <div className="text-xs text-slate-500">Quota Tier</div>
          <div className="text-xl font-semibold mt-1">{usage?.planTier ?? 'STARTER'}</div>
          {usage?.organizationName && (
            <div className="text-xs text-slate-400 mt-1 truncate">{usage.organizationName}</div>
          )}
        </div>
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
          <div className="text-xs text-slate-500">Reporting Period</div>
          <div className="text-xl font-semibold font-mono mt-1">{usage?.periodMonth ?? 'Current Month'}</div>
          <div className="text-xs text-slate-400 mt-1">UTC monthly rollup</div>
        </div>
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5">
          <div className="text-xs text-slate-500">Remaining Quota</div>
          <div className="text-xl font-semibold mt-1">{remainingEvents.toLocaleString()}</div>
          <div className="text-xs text-slate-400 mt-1">events available</div>
        </div>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-6 space-y-4">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2 font-semibold text-sm">
            <Gauge className="w-4 h-4 text-brand-500" />
            Monthly Event Quota Utilization
          </div>
          {loading && <span className="text-xs text-slate-400">Refreshing...</span>}
        </div>

        <div>
          <div className="flex justify-between text-xs mb-1.5">
            <span>{totalEvents.toLocaleString()} events ingested</span>
            <span>
              {monthlyQuota.toLocaleString()} Monthly Event Quota ({pct.toFixed(1)}%)
            </span>
          </div>
          <div className="h-3 rounded-full bg-slate-200 dark:bg-slate-800 overflow-hidden">
            <div
              className={`h-full rounded-full transition-all ${
                pct > 85 ? 'bg-red-500' : pct > 65 ? 'bg-amber-500' : 'bg-brand-500'
              }`}
              style={{ width: `${pct}%` }}
            />
          </div>
        </div>

        {usage?.byProject && usage.byProject.length > 0 ? (
          <div className="pt-4 border-t border-slate-200 dark:border-slate-800 space-y-3">
            <div className="text-xs font-medium text-slate-500">Per-Project Event Volume</div>
            <div className="space-y-2.5 text-xs">
              {usage.byProject.map((rec) => {
                const share = totalEvents > 0 ? (rec.eventCount / totalEvents) * 100 : 0;
                return (
                  <div key={rec.id} className="space-y-1">
                    <div className="flex items-center justify-between font-mono">
                      <span className="text-slate-300">{rec.projectId}</span>
                      <span>
                        {rec.eventCount.toLocaleString()} events ({share.toFixed(1)}%)
                      </span>
                    </div>
                    <div className="h-1.5 rounded-full bg-slate-800 overflow-hidden">
                      <div className="h-full bg-brand-500 rounded-full" style={{ width: `${Math.min(share, 100)}%` }} />
                    </div>
                  </div>
                );
              })}
            </div>
          </div>
        ) : (
          <div className="pt-4 border-t border-slate-200 dark:border-slate-800 text-xs text-slate-500">
            No project-level event usage recorded for this reporting period yet.
          </div>
        )}
      </div>
    </div>
  );
}
