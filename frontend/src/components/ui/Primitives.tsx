import React, { useEffect, useState } from 'react';
import { AlertCircle, Inbox, RefreshCw } from 'lucide-react';

export function useIsDark(): boolean {
  const [dark, setDark] = useState(() =>
    typeof document !== 'undefined' ? document.documentElement.classList.contains('dark') : true,
  );

  useEffect(() => {
    const target = document.documentElement;
    const sync = () => setDark(target.classList.contains('dark'));
    sync();
    const obs = new MutationObserver(sync);
    obs.observe(target, { attributes: true, attributeFilter: ['class'] });
    return () => obs.disconnect();
  }, []);

  return dark;
}

export function useChartTheme() {
  const dark = useIsDark();
  return {
    dark,
    grid: dark ? '#1e293b' : '#e2e8f0',
    axis: dark ? '#94a3b8' : '#64748b',
    surface: dark ? '#0f172a' : '#ffffff',
    bg: dark ? '#020617' : '#f8fafc',
    border: dark ? '#1e293b' : '#e2e8f0',
    primary: '#6366f1',
    info: '#0ea5e9',
    success: '#10b981',
    warning: '#f59e0b',
    danger: '#ef4444',
    purple: '#a855f7',
  };
}

interface KpiCardProps {
  label: string;
  value: string;
  hint?: string;
  icon?: React.ComponentType<{ className?: string }>;
  tone?: 'default' | 'success' | 'warning' | 'danger' | 'brand';
  badge?: string;
}

const TONE_MAP = {
  default: { value: 'text-slate-900 dark:text-slate-100', icon: 'bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300', badge: 'bg-slate-100 dark:bg-slate-800 text-slate-600 dark:text-slate-300' },
  brand: { value: 'text-indigo-600 dark:text-indigo-400', icon: 'bg-indigo-50 dark:bg-indigo-500/15 text-indigo-600 dark:text-indigo-400', badge: 'bg-indigo-50 dark:bg-indigo-500/15 text-indigo-700 dark:text-indigo-300' },
  success: { value: 'text-emerald-600 dark:text-emerald-400', icon: 'bg-emerald-50 dark:bg-emerald-500/15 text-emerald-600 dark:text-emerald-400', badge: 'bg-emerald-50 dark:bg-emerald-500/15 text-emerald-700 dark:text-emerald-300' },
  warning: { value: 'text-amber-600 dark:text-amber-400', icon: 'bg-amber-50 dark:bg-amber-500/15 text-amber-600 dark:text-amber-400', badge: 'bg-amber-50 dark:bg-amber-500/15 text-amber-700 dark:text-amber-300' },
  danger: { value: 'text-rose-600 dark:text-rose-400', icon: 'bg-rose-50 dark:bg-rose-500/15 text-rose-600 dark:text-rose-400', badge: 'bg-rose-50 dark:bg-rose-500/15 text-rose-700 dark:text-rose-300' },
};

export function KpiCard({ label, value, hint, icon: Icon, tone = 'default', badge }: KpiCardProps) {
  const styles = TONE_MAP[tone];
  return (
    <div className="group bg-white dark:bg-slate-900/90 border border-slate-200 dark:border-slate-800 rounded-xl p-5 shadow-sm hover:border-indigo-400/50 dark:hover:border-indigo-500/40 transition-colors">
      <div className="flex items-start justify-between gap-3">
        <span className="text-xs font-medium uppercase tracking-wider text-slate-500 dark:text-slate-400">
          {label}
        </span>
        {Icon && (
          <span className={`p-2 rounded-lg shrink-0 ${styles.icon}`} aria-hidden="true">
            <Icon className="w-4 h-4" />
          </span>
        )}
      </div>
      <div className="mt-2.5 flex items-baseline justify-between gap-2">
        <span className={`text-2xl sm:text-3xl font-semibold tracking-tight tabular-nums ${styles.value}`}>
          {value}
        </span>
        {badge && (
          <span className={`px-2 py-0.5 rounded-full text-xs font-medium shrink-0 ${styles.badge}`}>
            {badge}
          </span>
        )}
      </div>
      {hint && <p className="mt-1.5 text-xs text-slate-500 dark:text-slate-400">{hint}</p>}
    </div>
  );
}

interface ChartTooltipProps {
  active?: boolean;
  label?: string;
  payload?: Array<{ name?: string; value?: number | string; color?: string; dataKey?: string }>;
  unit?: string;
  formatLabel?: (label: string) => string;
}

export function ChartTooltip({ active, label, payload, unit = '', formatLabel }: ChartTooltipProps) {
  if (!active || !payload || payload.length === 0) return null;
  const heading = label ? (formatLabel ? formatLabel(String(label)) : String(label)) : '';
  return (
    <div className="rounded-xl border border-slate-200 dark:border-slate-700 bg-white/95 dark:bg-slate-950/95 backdrop-blur-md shadow-xl px-3.5 py-2.5 text-xs text-slate-900 dark:text-slate-100 min-w-[160px]">
      {heading && (
        <div className="font-semibold text-slate-700 dark:text-slate-200 pb-1.5 mb-1.5 border-b border-slate-200 dark:border-slate-800 tabular-nums">
          {heading}
        </div>
      )}
      <div className="space-y-1">
        {payload.map((entry, idx) => {
          const val = typeof entry.value === 'number' ? entry.value.toLocaleString(undefined, { maximumFractionDigits: 2 }) : entry.value;
          return (
            <div key={entry.dataKey ?? idx} className="flex items-center justify-between gap-4">
              <span className="inline-flex items-center gap-1.5 text-slate-600 dark:text-slate-300">
                <span className="w-2 h-2 rounded-full shrink-0" style={{ backgroundColor: entry.color || '#6366f1' }} />
                {entry.name}
              </span>
              <span className="font-mono font-semibold tabular-nums">
                {val}
                {unit}
              </span>
            </div>
          );
        })}
      </div>
    </div>
  );
}

export function StatusBadge({ status }: { status: string }) {
  const isError = status === 'ERROR' || status === 'FAILED';
  return (
    <span
      className={`inline-flex items-center gap-1.5 px-2 py-0.5 rounded-full text-xs font-medium ${
        isError
          ? 'bg-rose-50 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300'
          : 'bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300'
      }`}
    >
      <span className={`w-1.5 h-1.5 rounded-full ${isError ? 'bg-rose-500' : 'bg-emerald-500'}`} />
      {status}
    </span>
  );
}

export function EmptyState({
  title,
  description,
  action,
}: {
  title: string;
  description: string;
  action?: React.ReactNode;
}) {
  return (
    <div className="py-12 px-6 flex flex-col items-center justify-center text-center">
      <div className="w-11 h-11 rounded-xl bg-slate-100 dark:bg-slate-800/80 border border-slate-200 dark:border-slate-700 flex items-center justify-center text-slate-400 mb-3">
        <Inbox className="w-5 h-5" />
      </div>
      <div className="text-sm font-semibold text-slate-800 dark:text-slate-200">{title}</div>
      <p className="mt-1 text-xs text-slate-500 dark:text-slate-400 max-w-md">{description}</p>
      {action && <div className="mt-4">{action}</div>}
    </div>
  );
}

export function ErrorBanner({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div
      role="alert"
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-rose-200 dark:border-rose-500/30 bg-rose-50 dark:bg-rose-500/10 px-4 py-3 text-xs text-rose-800 dark:text-rose-200"
    >
      <span className="inline-flex items-center gap-2">
        <AlertCircle className="w-4 h-4 shrink-0" />
        {message}
      </span>
      {onRetry && (
        <button
          type="button"
          onClick={onRetry}
          className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg bg-rose-600 hover:bg-rose-700 text-white font-medium"
        >
          <RefreshCw className="w-3 h-3" /> Retry
        </button>
      )}
    </div>
  );
}

export function SkeletonCard() {
  return (
    <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 animate-pulse">
      <div className="h-3 w-24 rounded bg-slate-200 dark:bg-slate-800" />
      <div className="h-8 w-28 rounded bg-slate-200 dark:bg-slate-800 mt-3" />
      <div className="h-3 w-36 rounded bg-slate-200 dark:bg-slate-800 mt-2.5" />
    </div>
  );
}

export function SkeletonChart() {
  return (
    <div className="h-72 rounded-lg bg-slate-100 dark:bg-slate-800/40 animate-pulse flex items-end gap-2 p-6">
      {[38, 62, 48, 78, 55, 86, 68, 72, 44, 60, 82, 52].map((h, i) => (
        <div key={i} className="flex-1 rounded-t bg-slate-200 dark:bg-slate-800" style={{ height: `${h}%` }} />
      ))}
    </div>
  );
}
