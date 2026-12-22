import React, { useEffect, useState } from 'react';
import { Check, CheckCircle2, Copy, Key, Rocket, Terminal, X } from 'lucide-react';
import { apiFetch, ApiError } from '../lib/api';

interface ProjectOption {
  id: string;
  name: string;
  environment: string;
}

interface TraceCheckItem {
  traceId: string;
  transactionId: string | null;
  rootService: string;
  rootOperation: string;
  status: string;
}

interface OnboardingWizardProps {
  isOpen: boolean;
  onClose: () => void;
  projects: ProjectOption[];
  activeProjectId: string | null;
  onSelectProject: (projectId: string) => void;
  onRefreshProjects?: () => Promise<void>;
  onNavigateToTrace?: (projectId: string, traceId: string) => void;
}

export function OnboardingWizard({
  isOpen,
  onClose,
  projects,
  activeProjectId,
  onSelectProject,
  onRefreshProjects,
  onNavigateToTrace,
}: OnboardingWizardProps) {
  const [step, setStep] = useState<1 | 2 | 3>(1);
  const [selectedProjectId, setSelectedProjectId] = useState<string>(activeProjectId || '');
  const [projectName, setProjectName] = useState('');
  const [environment, setEnvironment] = useState('PRODUCTION');
  const [apiKeyPlaintext, setApiKeyPlaintext] = useState<string | null>(null);
  const [snippetTab, setSnippetTab] = useState<'java' | 'otlp'>('java');
  const [copied, setCopied] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [verifiedTraces, setVerifiedTraces] = useState<TraceCheckItem[] | null>(null);

  useEffect(() => {
    if (activeProjectId && !selectedProjectId) {
      setSelectedProjectId(activeProjectId);
    } else if (!selectedProjectId && projects.length > 0) {
      setSelectedProjectId(projects[0].id);
    }
  }, [activeProjectId, projects, selectedProjectId]);

  if (!isOpen) return null;

  const effectiveKey = apiKeyPlaintext || 'ft_live_YOUR_API_KEY';

  const javaSnippet = `<!-- pom.xml -->
<dependency>
  <groupId>io.flowtrace</groupId>
  <artifactId>flowtrace-sdk-spring-boot-starter</artifactId>
  <version>0.2.0</version>
</dependency>

# application.yml
flowtrace:
  enabled: true
  ingestion-url: http://localhost:8081/v1/ingest/events/batch
  api-key: ${effectiveKey}
  service-name: orders-service
  jdbc:
    enabled: true
    include-masked-params: false`;

  const otlpSnippet = `# Export OpenTelemetry OTLP/HTTP traces directly to FlowTrace
export OTEL_EXPORTER_OTLP_ENDPOINT="http://localhost:8081/v1/otlp"
export OTEL_EXPORTER_OTLP_HEADERS="X-FlowTrace-Key=${effectiveKey}"
export OTEL_SERVICE_NAME="orders-service"

# Quick test via curl (OTLP/HTTP JSON)
curl -X POST http://localhost:8081/v1/otlp/v1/traces \\
  -H "Content-Type: application/json" \\
  -H "X-FlowTrace-Key: ${effectiveKey}" \\
  -d '{"resourceSpans":[]}'`;

  const handleCopy = (text: string) => {
    if (navigator.clipboard) {
      void navigator.clipboard.writeText(text);
    }
    setCopied(true);
    setTimeout(() => setCopied(false), 1800);
  };

  const handleCreateProject = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!projectName.trim()) return;
    setBusy(true);
    setError(null);
    try {
      const created = await apiFetch<ProjectOption>('/v1/projects', {
        method: 'POST',
        body: JSON.stringify({
          name: projectName.trim(),
          environment,
          retentionDays: 30,
        }),
      });
      setSelectedProjectId(created.id);
      onSelectProject(created.id);
      setProjectName('');
      if (onRefreshProjects) {
        await onRefreshProjects();
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to create project');
    } finally {
      setBusy(false);
    }
  };

  const handleGenerateKey = async () => {
    if (!selectedProjectId) return;
    setBusy(true);
    setError(null);
    try {
      const res = await apiFetch<{ plaintextKey: string }>(`/v1/projects/${selectedProjectId}/api-keys`, {
        method: 'POST',
        body: JSON.stringify({ name: 'quickstart-ingest-key' }),
      });
      setApiKeyPlaintext(res.plaintextKey);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to generate API key');
    } finally {
      setBusy(false);
    }
  };

  const handleVerifyLiveTrace = async () => {
    if (!selectedProjectId) return;
    setBusy(true);
    setError(null);
    try {
      const from = new Date(Date.now() - 24 * 3600_000).toISOString();
      const to = new Date().toISOString();
      const traces = await apiFetch<TraceCheckItem[]>(
        `/v1/projects/${selectedProjectId}/transactions?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
      );
      setVerifiedTraces(traces);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to verify traces');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/65 p-4"
      role="dialog"
      aria-modal="true"
      aria-label="FlowTrace Onboarding Wizard"
    >
      <div className="w-full max-w-2xl rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 shadow-2xl overflow-hidden">
        <div className="px-6 py-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
          <div className="flex items-center gap-2.5">
            <Rocket className="w-5 h-5 text-brand-500" />
            <div>
              <h2 className="font-semibold text-base">Quickstart Onboarding Wizard</h2>
              <p className="text-xs text-slate-400">
                Instrument your first service and verify live distributed traces in 3 steps.
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close onboarding wizard"
            className="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 text-slate-400"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="px-6 py-3 bg-slate-50 dark:bg-slate-950/60 border-b border-slate-200 dark:border-slate-800 grid grid-cols-3 gap-2 text-xs">
          {[
            { num: 1, title: '1. Project & API Key' },
            { num: 2, title: '2. Install SDK / OTLP' },
            { num: 3, title: '3. Verify First Trace' },
          ].map((s) => (
            <button
              key={s.num}
              type="button"
              onClick={() => setStep(s.num as 1 | 2 | 3)}
              className={`px-3 py-2 rounded-lg font-medium text-left transition-colors ${
                step === s.num
                  ? 'bg-brand-600 text-white'
                  : step > s.num
                    ? 'bg-emerald-500/15 text-emerald-400'
                    : 'bg-slate-200/60 dark:bg-slate-800 text-slate-500'
              }`}
            >
              {s.title}
            </button>
          ))}
        </div>

        <div className="p-6 space-y-5">
          {error && (
            <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
              {error}
            </div>
          )}

          {step === 1 && (
            <div className="space-y-4">
              <div>
                <label className="block text-xs font-medium text-slate-400 mb-1">
                  Select Target Project
                </label>
                <select
                  aria-label="Target Project"
                  value={selectedProjectId}
                  onChange={(e) => {
                    setSelectedProjectId(e.target.value);
                    onSelectProject(e.target.value);
                  }}
                  className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-sm"
                >
                  <option value="">-- Select or create a project below --</option>
                  {projects.map((p) => (
                    <option key={p.id} value={p.id}>
                      {p.name} ({p.environment})
                    </option>
                  ))}
                </select>
              </div>

              <form
                onSubmit={handleCreateProject}
                className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950 space-y-3"
              >
                <div className="text-xs font-semibold">Or Create a New Project</div>
                <div className="flex flex-wrap gap-2">
                  <input
                    type="text"
                    placeholder="Project name (e.g., fintech-checkout)"
                    value={projectName}
                    onChange={(e) => setProjectName(e.target.value)}
                    className="flex-1 min-w-[200px] px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
                  />
                  <select
                    value={environment}
                    onChange={(e) => setEnvironment(e.target.value)}
                    className="px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
                  >
                    <option value="PRODUCTION">PRODUCTION</option>
                    <option value="STAGING">STAGING</option>
                    <option value="DEVELOPMENT">DEVELOPMENT</option>
                  </select>
                  <button
                    type="submit"
                    disabled={busy || !projectName.trim()}
                    className="px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium disabled:opacity-50"
                  >
                    Create Project
                  </button>
                </div>
              </form>

              <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 space-y-3">
                <div className="flex items-center justify-between">
                  <div className="flex items-center gap-2 text-xs font-semibold">
                    <Key className="w-4 h-4 text-brand-500" />
                    Ingestion API Key
                  </div>
                  <button
                    type="button"
                    disabled={busy || !selectedProjectId}
                    onClick={handleGenerateKey}
                    className="px-3 py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-white text-xs font-medium disabled:opacity-50"
                  >
                    Generate API Key
                  </button>
                </div>
                {apiKeyPlaintext ? (
                  <div className="p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 flex items-center justify-between gap-2">
                    <code className="text-xs font-mono text-emerald-300 break-all">{apiKeyPlaintext}</code>
                    <button
                      type="button"
                      onClick={() => handleCopy(apiKeyPlaintext)}
                      className="px-2 py-1 rounded bg-slate-900 text-xs text-slate-200 shrink-0 inline-flex items-center gap-1"
                    >
                      {copied ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
                      Copy
                    </button>
                  </div>
                ) : (
                  <p className="text-xs text-slate-400">
                    Generate a fresh <code className="font-mono">ft_live_...</code> key to prefill your SDK &amp; OTLP snippets in Step 2.
                  </p>
                )}
              </div>
            </div>
          )}

          {step === 2 && (
            <div className="space-y-4">
              <div className="flex items-center justify-between">
                <div className="flex gap-2">
                  <button
                    type="button"
                    onClick={() => setSnippetTab('java')}
                    className={`px-3 py-1.5 rounded-lg text-xs font-medium ${
                      snippetTab === 'java'
                        ? 'bg-brand-600 text-white'
                        : 'bg-slate-100 dark:bg-slate-800 text-slate-400'
                    }`}
                  >
                    Java 21 Spring SDK
                  </button>
                  <button
                    type="button"
                    onClick={() => setSnippetTab('otlp')}
                    className={`px-3 py-1.5 rounded-lg text-xs font-medium ${
                      snippetTab === 'otlp'
                        ? 'bg-brand-600 text-white'
                        : 'bg-slate-100 dark:bg-slate-800 text-slate-400'
                    }`}
                  >
                    OpenTelemetry OTLP/HTTP
                  </button>
                </div>
                <button
                  type="button"
                  onClick={() => handleCopy(snippetTab === 'java' ? javaSnippet : otlpSnippet)}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs"
                >
                  {copied ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
                  {copied ? 'Copied!' : 'Copy Snippet'}
                </button>
              </div>

              <pre className="p-4 rounded-xl bg-slate-950 border border-slate-800 text-slate-200 text-xs font-mono overflow-x-auto max-h-64">
                {snippetTab === 'java' ? javaSnippet : otlpSnippet}
              </pre>
            </div>
          )}

          {step === 3 && (
            <div className="space-y-4">
              <div className="p-4 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-slate-950 space-y-3">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-xs font-semibold">
                    <Terminal className="w-4 h-4 text-brand-500" />
                    Live Trace Verification
                  </div>
                  <button
                    type="button"
                    disabled={busy || !selectedProjectId}
                    onClick={handleVerifyLiveTrace}
                    className="px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium disabled:opacity-50"
                  >
                    {busy ? 'Checking...' : 'Check for Live Traces'}
                  </button>
                </div>

                {verifiedTraces === null ? (
                  <p className="text-xs text-slate-400">
                    Start your instrumented service or send a sample OTLP batch, then click{' '}
                    <span className="font-medium text-slate-200">Check for Live Traces</span>.
                  </p>
                ) : verifiedTraces.length === 0 ? (
                  <div className="p-3 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs">
                    No traces received yet for this project in the last 24h. Confirm your API key and ingestion URL (`:8081`) and retry.
                  </div>
                ) : (
                  <div className="p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 space-y-2 text-xs">
                    <div className="flex items-center gap-2 font-semibold text-emerald-400">
                      <CheckCircle2 className="w-4 h-4" />
                      Verified! {verifiedTraces.length} trace(s) ingested.
                    </div>
                    <div className="font-mono text-slate-300">
                      Latest: {verifiedTraces[0].rootService} · {verifiedTraces[0].rootOperation} ({verifiedTraces[0].traceId.slice(0, 16)}…)
                    </div>
                    {onNavigateToTrace && selectedProjectId && (
                      <button
                        type="button"
                        onClick={() => {
                          onNavigateToTrace(selectedProjectId, verifiedTraces[0].traceId);
                          onClose();
                        }}
                        className="px-3 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-700 text-white font-medium"
                      >
                        Inspect Trace in Explorer
                      </button>
                    )}
                  </div>
                )}
              </div>
            </div>
          )}

          <div className="flex items-center justify-between pt-2 border-t border-slate-200 dark:border-slate-800">
            <button
              type="button"
              onClick={onClose}
              className="text-xs text-slate-400 hover:text-slate-200"
            >
              Skip for now
            </button>
            <div className="flex gap-2">
              {step > 1 && (
                <button
                  type="button"
                  onClick={() => setStep((s) => (s - 1) as 1 | 2 | 3)}
                  className="px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium"
                >
                  Back
                </button>
              )}
              {step < 3 ? (
                <button
                  type="button"
                  onClick={() => setStep((s) => (s + 1) as 1 | 2 | 3)}
                  className="px-4 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium"
                >
                  Next Step
                </button>
              ) : (
                <button
                  type="button"
                  onClick={onClose}
                  className="px-4 py-1.5 rounded-lg bg-emerald-600 hover:bg-emerald-700 text-white text-xs font-medium"
                >
                  Finish Setup
                </button>
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
