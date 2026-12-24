import React, { useEffect, useState } from 'react';
import { NavLink, Outlet, useNavigate } from 'react-router-dom';
import {
  Activity,
  AlertTriangle,
  BarChart3,
  Code2,
  FolderKanban,
  Gauge,
  GitBranch,
  LayoutDashboard,
  LogOut,
  Menu,
  Moon,
  Radio,
  Rocket,
  Search,
  Settings,
  ShieldCheck,
  Sparkles,
  Sun,
  Users,
  X,
} from 'lucide-react';
import { apiFetch } from '../lib/api';
import { useAuth } from '../context/AuthContext';
import { useProject } from '../context/ProjectContext';
import { CommandPalette } from './CommandPalette';
import { OnboardingWizard } from './OnboardingWizard';

const NAV_GROUPS = [
  {
    label: 'Observability',
    items: [
      { to: '/', label: 'Overview', icon: LayoutDashboard },
      { to: '/explorer', label: 'Transaction Explorer', icon: Activity },
      { to: '/live-tail', label: 'Live Tail', icon: Sparkles },
      { to: '/service-map', label: 'Service Map', icon: GitBranch },
      { to: '/kafka', label: 'Kafka Monitoring', icon: Radio },
      { to: '/errors', label: 'Errors', icon: AlertTriangle },
      { to: '/performance', label: 'Performance', icon: BarChart3 },
    ],
  },
  {
    label: 'Quality & Onboarding',
    items: [
      { to: '/baselines', label: 'Golden Baselines', icon: ShieldCheck },
      { to: '/sdk', label: 'SDK & Integration', icon: Code2 },
      { to: '/projects', label: 'Projects', icon: FolderKanban },
    ],
  },
  {
    label: 'Platform',
    items: [
      { to: '/team', label: 'Team Management', icon: Users },
      { to: '/usage', label: 'Quota & Usage', icon: Gauge },
      { to: '/settings', label: 'Settings', icon: Settings },
    ],
  },
];

export function Layout() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();
  const { projects, activeProjectId, setActiveProjectId, rangeHours, setRangeHours, refreshProjects } = useProject();
  const [dark, setDark] = useState(() =>
    typeof document !== 'undefined' ? document.documentElement.classList.contains('dark') : true,
  );
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [onboardingOpen, setOnboardingOpen] = useState(false);
  const [mobileNavOpen, setMobileNavOpen] = useState(false);

  const toggleTheme = () => {
    const next = !dark;
    setDark(next);
    document.documentElement.classList.toggle('dark', next);
  };

  useEffect(() => {
    if (!activeProjectId) return;
    let dismissed = false;
    try {
      dismissed = localStorage.getItem(`flowtrace_onboarding_dismissed_${activeProjectId}`) === '1';
    } catch {
      dismissed = false;
    }
    if (dismissed) return;

    const to = new Date().toISOString();
    const from = new Date(Date.now() - 24 * 3600_000).toISOString();
    apiFetch<unknown[]>(`/v1/projects/${activeProjectId}/transactions?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`)
      .then((list) => {
        if (Array.isArray(list) && list.length === 0) {
          setOnboardingOpen(true);
        }
      })
      .catch(() => {
        // ignore if backend unavailable
      });
  }, [activeProjectId]);

  const closeOnboarding = () => {
    setOnboardingOpen(false);
    if (activeProjectId) {
      try {
        localStorage.setItem(`flowtrace_onboarding_dismissed_${activeProjectId}`, '1');
      } catch {
        // ignore storage errors
      }
    }
  };

  const renderSidebarContent = (onNavigate?: () => void) => (
    <>
      <div className="h-14 px-5 flex items-center justify-between border-b border-slate-200 dark:border-slate-800">
        <div className="flex items-center gap-2.5">
          <div className="w-8 h-8 rounded-xl bg-gradient-to-br from-indigo-500 to-sky-500 flex items-center justify-center text-white font-bold text-xs shadow-sm">
            FT
          </div>
          <div className="leading-tight">
            <div className="font-semibold tracking-tight text-sm text-slate-900 dark:text-slate-100">FlowTrace</div>
            <div className="text-[11px] text-slate-500 dark:text-slate-400">Observability</div>
          </div>
        </div>
        {onNavigate && (
          <button
            type="button"
            onClick={onNavigate}
            aria-label="Close navigation"
            className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-500 lg:hidden"
          >
            <X className="w-4 h-4" />
          </button>
        )}
      </div>

      <nav aria-label="Primary navigation" className="flex-1 p-3 space-y-5 overflow-y-auto">
        {NAV_GROUPS.map((group) => (
          <div key={group.label} className="space-y-1">
            <div className="px-3 pb-1 text-[11px] font-semibold uppercase tracking-wider text-slate-400 dark:text-slate-500">
              {group.label}
            </div>
            {group.items.map(({ to, label, icon: Icon }) => (
              <NavLink
                key={to}
                to={to}
                end={to === '/'}
                onClick={onNavigate}
                className={({ isActive }) =>
                  `flex items-center gap-3 px-3 py-2 rounded-lg text-sm font-medium transition-colors ${
                    isActive
                      ? 'bg-indigo-50 text-indigo-700 dark:bg-indigo-500/15 dark:text-indigo-300'
                      : 'text-slate-600 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800/70 hover:text-slate-900 dark:hover:text-slate-100'
                  }`
                }
              >
                <Icon className="w-4 h-4 shrink-0" />
                <span className="truncate">{label}</span>
              </NavLink>
            ))}
          </div>
        ))}
      </nav>

      <div className="p-3 border-t border-slate-200 dark:border-slate-800 flex items-center justify-between gap-2 text-xs">
        <div className="flex items-center gap-2.5 min-w-0">
          <div className="w-8 h-8 rounded-full bg-indigo-100 dark:bg-indigo-500/20 text-indigo-700 dark:text-indigo-300 font-semibold flex items-center justify-center shrink-0">
            {(user?.email || 'U').charAt(0).toUpperCase()}
          </div>
          <div className="truncate">
            <div className="font-medium truncate text-slate-800 dark:text-slate-200">{user?.email}</div>
            <div className="text-slate-500 dark:text-slate-400 text-[11px]">{user?.role}</div>
          </div>
        </div>
        <button
          onClick={logout}
          title="Sign out"
          aria-label="Sign out"
          className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-500 hover:text-rose-500 transition-colors"
        >
          <LogOut className="w-4 h-4" />
        </button>
      </div>
    </>
  );

  return (
    <div className="min-h-screen flex bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:fixed focus:top-2 focus:left-2 focus:z-50 focus:px-3 focus:py-2 focus:rounded-lg focus:bg-indigo-600 focus:text-white focus:text-xs"
      >
        Skip to content
      </a>

      {/* Desktop Sidebar */}
      <aside className="hidden lg:flex w-64 shrink-0 border-r border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 flex-col sticky top-0 h-screen">
        {renderSidebarContent()}
      </aside>

      {/* Mobile Drawer */}
      {mobileNavOpen && (
        <div className="fixed inset-0 z-50 lg:hidden flex" role="dialog" aria-modal="true" aria-label="Navigation menu">
          <div className="fixed inset-0 bg-slate-950/60 backdrop-blur-xs" onClick={() => setMobileNavOpen(false)} />
          <aside className="relative z-10 w-72 max-w-[85vw] bg-white dark:bg-slate-900 border-r border-slate-200 dark:border-slate-800 flex flex-col shadow-2xl">
            {renderSidebarContent(() => setMobileNavOpen(false))}
          </aside>
        </div>
      )}

      <div className="flex-1 flex flex-col min-w-0">
        <header className="sticky top-0 z-30 h-14 px-3 sm:px-6 border-b border-slate-200 dark:border-slate-800 bg-white/90 dark:bg-slate-900/90 backdrop-blur-md flex items-center justify-between gap-2 sm:gap-4">
          <div className="flex items-center gap-2 min-w-0">
            <button
              type="button"
              onClick={() => setMobileNavOpen(true)}
              aria-label="Open navigation"
              className="p-2 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800 lg:hidden shrink-0"
            >
              <Menu className="w-4 h-4" />
            </button>

            <select
              aria-label="Select project"
              value={activeProjectId ?? ''}
              onChange={(e) => setActiveProjectId(e.target.value)}
              className="max-w-[165px] sm:max-w-xs truncate px-2.5 sm:px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs font-medium"
            >
              {projects.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} ({p.environment})
                </option>
              ))}
            </select>
            <select
              aria-label="Select time range"
              value={rangeHours}
              onChange={(e) => setRangeHours(Number(e.target.value))}
              className="px-2 sm:px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs shrink-0"
            >
              <option value={1}>Last 1h</option>
              <option value={6}>Last 6h</option>
              <option value={24}>Last 24h</option>
              <option value={168}>Last 7d</option>
            </select>
          </div>

          <div className="flex items-center gap-1.5 sm:gap-2 shrink-0">
            <button
              type="button"
              onClick={() => setPaletteOpen(true)}
              className="inline-flex items-center gap-2 px-2.5 sm:px-3 py-1.5 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs text-slate-500 dark:text-slate-400"
              aria-label="Open command palette"
            >
              <Search className="w-3.5 h-3.5" />
              <span className="hidden md:inline">Search / Jump...</span>
              <kbd className="hidden md:inline px-1.5 py-0.5 rounded bg-slate-100 dark:bg-slate-800 text-[11px] font-mono">
                ⌘K
              </kbd>
            </button>

            <button
              type="button"
              onClick={() => setOnboardingOpen(true)}
              className="inline-flex items-center gap-1.5 px-2.5 sm:px-3 py-1.5 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs font-medium"
            >
              <Rocket className="w-3.5 h-3.5 text-indigo-500" />
              <span className="hidden sm:inline">Setup Guide</span>
            </button>

            <button
              onClick={toggleTheme}
              className="p-2 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800"
              aria-label="Toggle theme"
            >
              {dark ? <Sun className="w-4 h-4 text-amber-400" /> : <Moon className="w-4 h-4 text-slate-600" />}
            </button>
          </div>
        </header>

        <main id="main-content" className="flex-1 p-4 sm:p-6 overflow-y-auto max-w-[1600px] w-full mx-auto">
          <Outlet />
        </main>
      </div>

      <CommandPalette
        isOpen={paletteOpen}
        onOpen={() => setPaletteOpen(true)}
        onClose={() => setPaletteOpen(false)}
        activeProjectId={activeProjectId}
        onOpenOnboarding={() => setOnboardingOpen(true)}
        onToggleTheme={toggleTheme}
      />

      <OnboardingWizard
        isOpen={onboardingOpen}
        onClose={closeOnboarding}
        projects={projects}
        activeProjectId={activeProjectId}
        onSelectProject={setActiveProjectId}
        onRefreshProjects={refreshProjects}
        onNavigateToTrace={(projId, traceId) =>
          navigate(`/explorer?projectId=${encodeURIComponent(projId)}&traceId=${encodeURIComponent(traceId)}`)
        }
      />
    </div>
  );
}
