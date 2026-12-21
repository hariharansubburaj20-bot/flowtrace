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
  Moon,
  Radio,
  Rocket,
  Search,
  Settings,
  ShieldCheck,
  Sparkles,
  Sun,
  Users,
} from 'lucide-react';
import { apiFetch } from '../lib/api';
import { useAuth } from '../context/AuthContext';
import { useProject } from '../context/ProjectContext';
import { CommandPalette } from './CommandPalette';
import { OnboardingWizard } from './OnboardingWizard';

const NAV_ITEMS = [
  { to: '/', label: 'Overview', icon: LayoutDashboard },
  { to: '/projects', label: 'Projects', icon: FolderKanban },
  { to: '/explorer', label: 'Transaction Explorer', icon: Activity },
  { to: '/live-tail', label: 'Live Tail', icon: Sparkles },
  { to: '/baselines', label: 'Golden Baselines', icon: ShieldCheck },
  { to: '/service-map', label: 'Service Map', icon: GitBranch },
  { to: '/kafka', label: 'Kafka Monitoring', icon: Radio },
  { to: '/errors', label: 'Errors', icon: AlertTriangle },
  { to: '/performance', label: 'Performance', icon: BarChart3 },
  { to: '/sdk', label: 'SDK & Integration', icon: Code2 },
  { to: '/team', label: 'Team Management', icon: Users },
  { to: '/settings', label: 'Settings', icon: Settings },
  { to: '/usage', label: 'Quota & Usage', icon: Gauge },
];

export function Layout() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();
  const { projects, activeProjectId, setActiveProjectId, rangeHours, setRangeHours, refreshProjects } = useProject();
  const [dark, setDark] = useState(true);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [onboardingOpen, setOnboardingOpen] = useState(false);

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

  return (
    <div className="min-h-screen flex bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100">
      <aside className="w-64 border-r border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 flex flex-col">
        <div className="h-14 px-5 flex items-center gap-2.5 border-b border-slate-200 dark:border-slate-800">
          <div className="w-7 h-7 rounded-lg bg-brand-600 flex items-center justify-center text-white font-bold text-sm">
            FT
          </div>
          <span className="font-semibold tracking-tight text-base">FlowTrace</span>
        </div>

        <nav className="flex-1 p-3 space-y-1 overflow-y-auto">
          {NAV_ITEMS.map(({ to, label, icon: Icon }) => (
            <NavLink
              key={to}
              to={to}
              end={to === '/'}
              className={({ isActive }) =>
                `flex items-center gap-3 px-3 py-2 rounded-lg text-sm font-medium transition-colors ${
                  isActive
                    ? 'bg-brand-50 text-brand-700 dark:bg-brand-600/20 dark:text-brand-500'
                    : 'text-slate-600 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800/60'
                }`
              }
            >
              <Icon className="w-4 h-4 shrink-0" />
              <span>{label}</span>
            </NavLink>
          ))}
        </nav>

        <div className="p-3 border-t border-slate-200 dark:border-slate-800 flex items-center justify-between text-xs">
          <div className="truncate">
            <div className="font-medium truncate">{user?.email}</div>
            <div className="text-slate-500 dark:text-slate-400">{user?.role}</div>
          </div>
          <button
            onClick={logout}
            title="Sign out"
            className="p-1.5 rounded-md hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-500"
          >
            <LogOut className="w-4 h-4" />
          </button>
        </div>
      </aside>

      <div className="flex-1 flex flex-col min-w-0">
        <header className="h-14 px-6 border-b border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 flex items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <select
              value={activeProjectId ?? ''}
              onChange={(e) => setActiveProjectId(e.target.value)}
              className="px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent text-xs font-medium"
            >
              {projects.map((p) => (
                <option key={p.id} value={p.id} className="bg-slate-900">
                  {p.name} ({p.environment})
                </option>
              ))}
            </select>
            <select
              value={rangeHours}
              onChange={(e) => setRangeHours(Number(e.target.value))}
              className="px-2.5 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent text-xs"
            >
              <option value={1} className="bg-slate-900">Last 1h</option>
              <option value={6} className="bg-slate-900">Last 6h</option>
              <option value={24} className="bg-slate-900">Last 24h</option>
              <option value={168} className="bg-slate-900">Last 7d</option>
            </select>
          </div>

          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => setPaletteOpen(true)}
              className="inline-flex items-center gap-2 px-3 py-1.5 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs text-slate-400"
              aria-label="Open command palette"
            >
              <Search className="w-3.5 h-3.5" />
              <span className="hidden sm:inline">Search / Jump...</span>
              <kbd className="px-1.5 py-0.5 rounded bg-slate-100 dark:bg-slate-800 text-[10px] font-mono">
                ⌘K
              </kbd>
            </button>

            <button
              type="button"
              onClick={() => setOnboardingOpen(true)}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs font-medium"
            >
              <Rocket className="w-3.5 h-3.5 text-brand-500" />
              <span className="hidden sm:inline">Setup Guide</span>
            </button>

            <button
              onClick={toggleTheme}
              className="p-2 rounded-lg border border-slate-200 dark:border-slate-700 hover:bg-slate-100 dark:hover:bg-slate-800"
              aria-label="Toggle theme"
            >
              {dark ? <Sun className="w-4 h-4" /> : <Moon className="w-4 h-4" />}
            </button>
          </div>
        </header>

        <main className="flex-1 p-6 overflow-y-auto">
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
