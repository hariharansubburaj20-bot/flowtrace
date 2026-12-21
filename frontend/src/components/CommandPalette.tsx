import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Activity,
  AlertTriangle,
  BarChart3,
  Bookmark,
  Code2,
  FolderKanban,
  Gauge,
  GitBranch,
  LayoutDashboard,
  Radio,
  Rocket,
  Search,
  Settings,
  ShieldCheck,
  Sparkles,
  SunMoon,
  Users,
  X,
} from 'lucide-react';
import { flowtraceApi, SavedView } from '../lib/api';

interface CommandPaletteProps {
  isOpen: boolean;
  onOpen: () => void;
  onClose: () => void;
  activeProjectId: string | null;
  onOpenOnboarding: () => void;
  onToggleTheme: () => void;
}

interface PaletteItem {
  id: string;
  group: 'Navigation' | 'Saved Views' | 'Quick Actions' | 'Trace Lookup';
  label: string;
  subtitle?: string;
  keywords?: string;
  icon: React.ComponentType<{ className?: string }>;
  onSelect: () => void;
}

export function CommandPalette({
  isOpen,
  onOpen,
  onClose,
  activeProjectId,
  onOpenOnboarding,
  onToggleTheme,
}: CommandPaletteProps) {
  const navigate = useNavigate();
  const inputRef = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState('');
  const [selectedIndex, setSelectedIndex] = useState(0);
  const [savedViews, setSavedViews] = useState<SavedView[]>([]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        if (isOpen) onClose();
        else onOpen();
      } else if (e.key === 'Escape' && isOpen) {
        e.preventDefault();
        onClose();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isOpen, onOpen, onClose]);

  useEffect(() => {
    if (!isOpen) {
      setQuery('');
      setSelectedIndex(0);
      return;
    }
    setTimeout(() => inputRef.current?.focus(), 0);
    if (activeProjectId) {
      flowtraceApi
        .listSavedViews(activeProjectId)
        .then(setSavedViews)
        .catch(() => setSavedViews([]));
    } else {
      setSavedViews([]);
    }
  }, [isOpen, activeProjectId]);

  const items = useMemo<PaletteItem[]>(() => {
    const go = (path: string) => {
      navigate(path);
      onClose();
    };

    const navItems: PaletteItem[] = [
      { id: 'nav-overview', group: 'Navigation', label: 'Overview', subtitle: '/', icon: LayoutDashboard, onSelect: () => go('/') },
      { id: 'nav-projects', group: 'Navigation', label: 'Projects & API Keys', subtitle: '/projects', icon: FolderKanban, onSelect: () => go('/projects') },
      { id: 'nav-explorer', group: 'Navigation', label: 'Transaction Explorer', subtitle: '/explorer', icon: Activity, onSelect: () => go('/explorer') },
      { id: 'nav-live-tail', group: 'Navigation', label: 'Live Tail Stream', subtitle: '/live-tail', icon: Sparkles, onSelect: () => go('/live-tail') },
      { id: 'nav-baselines', group: 'Navigation', label: 'Golden Baselines & CI Gate', subtitle: '/baselines', icon: ShieldCheck, onSelect: () => go('/baselines') },
      { id: 'nav-service-map', group: 'Navigation', label: 'Service Map', subtitle: '/service-map', icon: GitBranch, onSelect: () => go('/service-map') },
      { id: 'nav-kafka', group: 'Navigation', label: 'Kafka Monitoring & DLQ', subtitle: '/kafka', icon: Radio, onSelect: () => go('/kafka') },
      { id: 'nav-errors', group: 'Navigation', label: 'Errors', subtitle: '/errors', icon: AlertTriangle, onSelect: () => go('/errors') },
      { id: 'nav-performance', group: 'Navigation', label: 'Performance', subtitle: '/performance', icon: BarChart3, onSelect: () => go('/performance') },
      { id: 'nav-sdk', group: 'Navigation', label: 'SDK & Integration', subtitle: '/sdk', icon: Code2, onSelect: () => go('/sdk') },
      { id: 'nav-team', group: 'Navigation', label: 'Team Management', subtitle: '/team', icon: Users, onSelect: () => go('/team') },
      { id: 'nav-settings', group: 'Navigation', label: 'Settings & Integrations', subtitle: '/settings', icon: Settings, onSelect: () => go('/settings') },
      { id: 'nav-usage', group: 'Navigation', label: 'Quota & Usage', subtitle: '/usage', icon: Gauge, onSelect: () => go('/usage') },
    ];

    const actionItems: PaletteItem[] = [
      {
        id: 'action-onboarding',
        group: 'Quick Actions',
        label: 'Open Onboarding Setup Wizard',
        subtitle: '3-step SDK & OTLP setup guide',
        icon: Rocket,
        onSelect: () => {
          onClose();
          onOpenOnboarding();
        },
      },
      {
        id: 'action-theme',
        group: 'Quick Actions',
        label: 'Toggle Dark / Light Theme',
        subtitle: 'Switch appearance mode',
        icon: SunMoon,
        onSelect: () => {
          onToggleTheme();
          onClose();
        },
      },
    ];

    const viewItems: PaletteItem[] = savedViews.map((v) => ({
      id: `view-${v.id}`,
      group: 'Saved Views',
      label: v.name,
      subtitle: `Saved view (${v.pageKey})`,
      icon: Bookmark,
      onSelect: () => {
        const params = new URLSearchParams();
        if (activeProjectId) params.set('projectId', activeProjectId);
        try {
          const parsed = JSON.parse(v.filterStateJson) as Record<string, unknown>;
          if (typeof parsed.query === 'string' && parsed.query) params.set('q', parsed.query);
          if (typeof parsed.service === 'string' && parsed.service) params.set('service', parsed.service);
          if (typeof parsed.status === 'string' && parsed.status) params.set('status', parsed.status);
          if (parsed.qaMode) params.set('qaMode', 'true');
          if (typeof parsed.traceId === 'string' && parsed.traceId) params.set('traceId', parsed.traceId);
        } catch {
          // ignore malformed saved filter json
        }
        go(`/explorer?${params.toString()}`);
      },
    }));

    const trimmed = query.trim();
    const traceLookupItem: PaletteItem[] = trimmed
      ? [
          {
            id: 'trace-jump',
            group: 'Trace Lookup',
            label: `Inspect Trace / Transaction "${trimmed}"`,
            subtitle: 'Open in Transaction Explorer',
            icon: Search,
            onSelect: () => {
              const params = new URLSearchParams();
              if (activeProjectId) params.set('projectId', activeProjectId);
              if (/^[a-fA-F0-9]{16,64}$/.test(trimmed)) {
                params.set('traceId', trimmed);
              } else {
                params.set('q', trimmed);
              }
              go(`/explorer?${params.toString()}`);
            },
          },
        ]
      : [];

    const all = [...traceLookupItem, ...navItems, ...viewItems, ...actionItems];
    if (!trimmed) return all;
    const q = trimmed.toLowerCase();
    return all.filter(
      (item) =>
        item.group === 'Trace Lookup' ||
        item.label.toLowerCase().includes(q) ||
        (item.subtitle && item.subtitle.toLowerCase().includes(q)) ||
        (item.keywords && item.keywords.toLowerCase().includes(q)),
    );
  }, [query, savedViews, activeProjectId, navigate, onClose, onOpenOnboarding, onToggleTheme]);

  useEffect(() => {
    setSelectedIndex(0);
  }, [query, items.length]);

  if (!isOpen) return null;

  const handleInputKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setSelectedIndex((i) => (items.length ? (i + 1) % items.length : 0));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setSelectedIndex((i) => (items.length ? (i - 1 + items.length) % items.length : 0));
    } else if (e.key === 'Enter' && items[selectedIndex]) {
      e.preventDefault();
      items[selectedIndex].onSelect();
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center pt-20 bg-black/60 px-4"
      role="dialog"
      aria-modal="true"
      aria-label="Global Command Palette"
      onClick={onClose}
    >
      <div
        className="w-full max-w-xl rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 shadow-2xl overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="px-4 py-3 border-b border-slate-200 dark:border-slate-800 flex items-center gap-3">
          <Search className="w-4 h-4 text-slate-400 shrink-0" />
          <input
            ref={inputRef}
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={handleInputKeyDown}
            placeholder="Jump to page, saved view, action, or trace ID..."
            className="flex-1 bg-transparent text-sm outline-none text-slate-900 dark:text-slate-100 placeholder:text-slate-400"
          />
          <kbd className="px-1.5 py-0.5 rounded bg-slate-100 dark:bg-slate-800 text-[10px] font-mono text-slate-400">
            ESC
          </kbd>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close command palette"
            className="p-1 rounded hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="max-h-96 overflow-y-auto p-2 space-y-1">
          {items.length === 0 ? (
            <div className="py-8 text-center text-xs text-slate-400">No matching commands found.</div>
          ) : (
            items.map((item, idx) => {
              const Icon = item.icon;
              const active = idx === selectedIndex;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={item.onSelect}
                  onMouseEnter={() => setSelectedIndex(idx)}
                  className={`w-full flex items-center justify-between px-3 py-2.5 rounded-xl text-left text-xs transition-colors ${
                    active
                      ? 'bg-brand-600/15 text-brand-400'
                      : 'text-slate-700 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800/60'
                  }`}
                >
                  <div className="flex items-center gap-3 min-w-0">
                    <Icon className="w-4 h-4 shrink-0" />
                    <div className="min-w-0">
                      <div className="font-medium truncate">{item.label}</div>
                      {item.subtitle && (
                        <div className="text-[11px] text-slate-400 truncate font-mono">{item.subtitle}</div>
                      )}
                    </div>
                  </div>
                  <span className="text-[10px] uppercase tracking-wider text-slate-400 shrink-0 ml-2">
                    {item.group}
                  </span>
                </button>
              );
            })
          )}
        </div>
      </div>
    </div>
  );
}
