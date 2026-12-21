import React, { useEffect, useState } from 'react';
import { Key, Plus, Trash2 } from 'lucide-react';
import { apiFetch, ApiError } from '../lib/api';

interface Project {
  id: string;
  name: string;
  environment: string;
  retentionDays: number;
  createdAt: string;
}

interface ApiKeySummary {
  id: string;
  name: string;
  keyPrefix: string;
  active: boolean;
  createdAt: string;
}

export function ProjectsPage() {
  const [projects, setProjects] = useState<Project[]>([]);
  const [selectedProject, setSelectedProject] = useState<Project | null>(null);
  const [apiKeys, setApiKeys] = useState<ApiKeySummary[]>([]);
  const [newKeyPlaintext, setNewKeyPlaintext] = useState<string | null>(null);
  const [newProjectName, setNewProjectName] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const loadProjects = async () => {
    setLoading(true);
    setError(null);
    try {
      const data = await apiFetch<Project[]>('/v1/projects');
      setProjects(data);
      if (data.length > 0 && !selectedProject) {
        setSelectedProject(data[0]);
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to load projects');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadProjects();
  }, []);

  useEffect(() => {
    if (!selectedProject) return;
    apiFetch<ApiKeySummary[]>(`/v1/projects/${selectedProject.id}/api-keys`)
      .then(setApiKeys)
      .catch(() => setApiKeys([]));
  }, [selectedProject]);

  const handleCreateProject = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newProjectName.trim()) return;
    try {
      const created = await apiFetch<Project>('/v1/projects', {
        method: 'POST',
        body: JSON.stringify({ name: newProjectName, environment: 'PRODUCTION', retentionDays: 30 }),
      });
      setProjects((prev) => [...prev, created]);
      setSelectedProject(created);
      setNewProjectName('');
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to create project');
    }
  };

  const handleGenerateKey = async () => {
    if (!selectedProject) return;
    try {
      const created = await apiFetch<{ plaintextKey: string }>(`/v1/projects/${selectedProject.id}/api-keys`, {
        method: 'POST',
        body: JSON.stringify({ name: `ingest-key-${apiKeys.length + 1}` }),
      });
      setNewKeyPlaintext(created.plaintextKey);
      const updated = await apiFetch<ApiKeySummary[]>(`/v1/projects/${selectedProject.id}/api-keys`);
      setApiKeys(updated);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to generate API key');
    }
  };

  const handleRevokeKey = async (keyId: string) => {
    if (!selectedProject) return;
    await apiFetch<void>(`/v1/projects/${selectedProject.id}/api-keys/${keyId}`, { method: 'DELETE' });
    const updated = await apiFetch<ApiKeySummary[]>(`/v1/projects/${selectedProject.id}/api-keys`);
    setApiKeys(updated);
  };

  if (loading) {
    return <div className="text-sm text-slate-400">Loading projects...</div>;
  }

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-semibold">Projects & API Keys</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Isolate environments and manage ingestion keys per service group.
          </p>
        </div>
        <form onSubmit={handleCreateProject} className="flex gap-2">
          <input
            type="text"
            placeholder="New project name"
            value={newProjectName}
            onChange={(e) => setNewProjectName(e.target.value)}
            className="px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-sm"
          />
          <button
            type="submit"
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-sm font-medium"
          >
            <Plus className="w-4 h-4" /> Create Project
          </button>
        </form>
      </div>

      {error && (
        <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-sm">{error}</div>
      )}

      {projects.length === 0 ? (
        <div className="p-8 rounded-xl border border-dashed border-slate-700 text-center text-sm text-slate-400">
          No projects found. Create your first project above to generate an ingestion API key.
        </div>
      ) : (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
          <div className="space-y-2">
            {projects.map((p) => (
              <button
                key={p.id}
                onClick={() => {
                  setSelectedProject(p);
                  setNewKeyPlaintext(null);
                }}
                className={`w-full text-left p-4 rounded-xl border transition-colors ${
                  selectedProject?.id === p.id
                    ? 'border-brand-500 bg-brand-600/10'
                    : 'border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900'
                }`}
              >
                <div className="font-medium">{p.name}</div>
                <div className="text-xs text-slate-500 mt-1">
                  {p.environment} · {p.retentionDays}d retention
                </div>
              </button>
            ))}
          </div>

          <div className="lg:col-span-2 bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4">
            <div className="flex items-center justify-between">
              <h2 className="font-semibold flex items-center gap-2">
                <Key className="w-4 h-4 text-brand-500" /> API Keys for {selectedProject?.name}
              </h2>
              <button
                onClick={handleGenerateKey}
                className="px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium"
              >
                Generate Key
              </button>
            </div>

            {newKeyPlaintext && (
              <div className="p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 text-xs">
                <div className="font-semibold text-emerald-400 mb-1">
                  Copy your new API key now — it will not be shown again:
                </div>
                <code className="block p-2 rounded bg-slate-950 text-emerald-300 select-all">
                  {newKeyPlaintext}
                </code>
              </div>
            )}

            <div className="divide-y divide-slate-200 dark:divide-slate-800">
              {apiKeys.map((k) => (
                <div key={k.id} className="py-3 flex items-center justify-between text-sm">
                  <div>
                    <div className="font-medium">{k.name}</div>
                    <div className="text-xs text-slate-500 font-mono">{k.keyPrefix}••••••••</div>
                  </div>
                  <div className="flex items-center gap-3">
                    <span
                      className={`px-2 py-0.5 rounded text-xs font-medium ${
                        k.active ? 'bg-emerald-500/10 text-emerald-400' : 'bg-slate-700 text-slate-400'
                      }`}
                    >
                      {k.active ? 'Active' : 'Revoked'}
                    </span>
                    {k.active && (
                      <button
                        onClick={() => handleRevokeKey(k.id)}
                        className="p-1 text-slate-400 hover:text-red-400"
                        title="Revoke key"
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    )}
                  </div>
                </div>
              ))}
              {apiKeys.length === 0 && (
                <div className="py-6 text-center text-xs text-slate-500">No API keys created for this project yet.</div>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
