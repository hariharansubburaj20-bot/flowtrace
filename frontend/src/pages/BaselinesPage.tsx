import React, { useEffect, useState } from 'react';
import { CheckCircle2, Play, Plus, ShieldAlert, ShieldCheck, Trash2, XCircle } from 'lucide-react';
import {
  ApiError,
  flowtraceApi,
  GoldenBaseline,
  QaAssertionRule,
  RegressionGateResult,
} from '../lib/api';
import { useProject } from '../context/ProjectContext';

const ASSERTION_TYPES: QaAssertionRule['type'][] = [
  'SPAN_EXISTS',
  'STATUS_EQUALS',
  'MAX_DURATION_MS',
  'ATTR_EXISTS',
  'ATTR_EQUALS',
  'ATTR_REGEX',
];

export function BaselinesPage() {
  const { activeProjectId } = useProject();
  const [baselines, setBaselines] = useState<GoldenBaseline[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Create form state
  const [name, setName] = useState('');
  const [serviceName, setServiceName] = useState('');
  const [operationName, setOperationName] = useState('');
  const [baselineTraceId, setBaselineTraceId] = useState('');
  const [maxDurationMs, setMaxDurationMs] = useState('');
  const [p95ThresholdMs, setP95ThresholdMs] = useState('');
  const [assertions, setAssertions] = useState<QaAssertionRule[]>([]);

  // Regression gate runner state
  const [selectedBaselineId, setSelectedBaselineId] = useState('');
  const [targetTraceId, setTargetTraceId] = useState('');
  const [failOnRegression, setFailOnRegression] = useState(false);
  const [gateRunning, setGateRunning] = useState(false);
  const [gateResult, setGateResult] = useState<RegressionGateResult | null>(null);
  const [gateError, setGateError] = useState<string | null>(null);

  const loadBaselines = async () => {
    if (!activeProjectId) return;
    setLoading(true);
    setError(null);
    try {
      const list = await flowtraceApi.listBaselines(activeProjectId);
      setBaselines(list);
      if (list.length > 0 && !selectedBaselineId) {
        setSelectedBaselineId(list[0].id);
      }
    } catch (err) {
      setBaselines([]);
      setError(err instanceof ApiError ? err.message : 'Failed to load golden baselines');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    setSelectedBaselineId('');
    setGateResult(null);
    void loadBaselines();
  }, [activeProjectId]);

  const addAssertion = () => {
    setAssertions((prev) => [
      ...prev,
      { type: 'SPAN_EXISTS', serviceName: serviceName || '', operationName: '' },
    ]);
  };

  const updateAssertion = (index: number, patch: Partial<QaAssertionRule>) => {
    setAssertions((prev) => prev.map((a, i) => (i === index ? { ...a, ...patch } : a)));
  };

  const removeAssertion = (index: number) => {
    setAssertions((prev) => prev.filter((_, i) => i !== index));
  };

  const handleCreateBaseline = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !name.trim() || !serviceName.trim() || !operationName.trim() || !baselineTraceId.trim()) {
      return;
    }
    setError(null);
    try {
      const created = await flowtraceApi.createBaseline(activeProjectId, {
        name: name.trim(),
        serviceName: serviceName.trim(),
        operationName: operationName.trim(),
        baselineTraceId: baselineTraceId.trim(),
        maxDurationMicros: maxDurationMs ? Math.round(Number(maxDurationMs) * 1000) : null,
        p95ThresholdMs: p95ThresholdMs ? Number(p95ThresholdMs) : null,
        assertions,
      });
      setBaselines((prev) => [created, ...prev]);
      setSelectedBaselineId(created.id);
      setName('');
      setServiceName('');
      setOperationName('');
      setBaselineTraceId('');
      setMaxDurationMs('');
      setP95ThresholdMs('');
      setAssertions([]);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to create baseline');
    }
  };

  const handleDeleteBaseline = async (baselineId: string) => {
    if (!activeProjectId) return;
    try {
      await flowtraceApi.deleteBaseline(activeProjectId, baselineId);
      setBaselines((prev) => prev.filter((b) => b.id !== baselineId));
      if (selectedBaselineId === baselineId) {
        setSelectedBaselineId('');
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to delete baseline');
    }
  };

  const handleRunGate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !selectedBaselineId) return;
    setGateRunning(true);
    setGateError(null);
    setGateResult(null);
    try {
      const res = await flowtraceApi.runRegressionGate(activeProjectId, {
        baselineId: selectedBaselineId,
        targetTraceId: targetTraceId.trim() || undefined,
        failOnRegression,
      });
      setGateResult(res);
    } catch (err) {
      if (err instanceof ApiError && err.status === 422 && err.data && typeof err.data === 'object') {
        const candidate = err.data as Partial<RegressionGateResult>;
        if (typeof candidate.passed === 'boolean') {
          setGateResult({
            passed: candidate.passed,
            baselineId: candidate.baselineId ?? selectedBaselineId,
            targetTraceId: candidate.targetTraceId ?? (targetTraceId.trim() || 'latest'),
            violations: Array.isArray(candidate.violations) ? candidate.violations : [],
            assertionResults: Array.isArray(candidate.assertionResults) ? candidate.assertionResults : [],
          });
          return;
        }
      }
      setGateError(err instanceof ApiError ? err.message : 'Regression gate execution failed');
    } finally {
      setGateRunning(false);
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">Golden Baselines &amp; CI/CD Regression Gate</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Define verified trace baselines, safe masked-attribute QA assertions, and automated CI/CD regression checks.
        </p>
      </div>

      {error && (
        <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
          {error}
        </div>
      )}

      <div className="grid grid-cols-1 xl:grid-cols-2 gap-6">
        <form
          onSubmit={handleCreateBaseline}
          className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4"
        >
          <div className="flex items-center justify-between">
            <h2 className="font-semibold text-sm flex items-center gap-2">
              <ShieldCheck className="w-4 h-4 text-brand-500" />
              Create Golden Baseline
            </h2>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 text-xs">
            <div>
              <label className="block text-slate-400 mb-1">Baseline Name</label>
              <input
                type="text"
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder="checkout-happy-path"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Baseline Trace ID</label>
              <input
                type="text"
                required
                value={baselineTraceId}
                onChange={(e) => setBaselineTraceId(e.target.value)}
                placeholder="32-char hex traceId"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Service Name</label>
              <input
                type="text"
                required
                value={serviceName}
                onChange={(e) => setServiceName(e.target.value)}
                placeholder="order-service"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Operation Name</label>
              <input
                type="text"
                required
                value={operationName}
                onChange={(e) => setOperationName(e.target.value)}
                placeholder="POST /api/orders"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Max Total Duration (ms)</label>
              <input
                type="number"
                step="0.1"
                value={maxDurationMs}
                onChange={(e) => setMaxDurationMs(e.target.value)}
                placeholder="500"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">P95 Threshold (ms)</label>
              <input
                type="number"
                step="0.1"
                value={p95ThresholdMs}
                onChange={(e) => setP95ThresholdMs(e.target.value)}
                placeholder="250"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              />
            </div>
          </div>

          <div className="space-y-2 pt-2 border-t border-slate-200 dark:border-slate-800">
            <div className="flex items-center justify-between">
              <div>
                <div className="text-xs font-semibold">Safe Masked Attribute &amp; Span Assertions</div>
                <div className="text-[11px] text-slate-400">
                  Evaluates strictly against masked telemetry (sensitive keys remain [MASKED]).
                </div>
              </div>
              <button
                type="button"
                onClick={addAssertion}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg border border-slate-300 dark:border-slate-700 text-xs hover:bg-slate-800"
              >
                <Plus className="w-3.5 h-3.5" /> Add Rule
              </button>
            </div>

            {assertions.map((rule, idx) => (
              <div
                key={idx}
                className="p-3 rounded-lg bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-800 space-y-2 text-xs"
              >
                <div className="flex items-center gap-2">
                  <select
                    value={rule.type}
                    onChange={(e) => updateAssertion(idx, { type: e.target.value as QaAssertionRule['type'] })}
                    className="px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900"
                  >
                    {ASSERTION_TYPES.map((t) => (
                      <option key={t} value={t}>
                        {t}
                      </option>
                    ))}
                  </select>
                  <input
                    type="text"
                    placeholder="serviceName (optional)"
                    value={rule.serviceName ?? ''}
                    onChange={(e) => updateAssertion(idx, { serviceName: e.target.value })}
                    className="flex-1 px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900"
                  />
                  <button
                    type="button"
                    onClick={() => removeAssertion(idx)}
                    className="p-1 text-slate-400 hover:text-red-400"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
                  <input
                    type="text"
                    placeholder="operationName (optional)"
                    value={rule.operationName ?? ''}
                    onChange={(e) => updateAssertion(idx, { operationName: e.target.value })}
                    className="px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900"
                  />
                  {(rule.type === 'ATTR_EXISTS' || rule.type === 'ATTR_EQUALS' || rule.type === 'ATTR_REGEX') && (
                    <input
                      type="text"
                      placeholder="attributeKey (e.g. db.system)"
                      value={rule.attributeKey ?? ''}
                      onChange={(e) => updateAssertion(idx, { attributeKey: e.target.value })}
                      className="px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 font-mono"
                    />
                  )}
                  {rule.type === 'MAX_DURATION_MS' ? (
                    <input
                      type="number"
                      placeholder="maxDurationMs"
                      value={rule.maxDurationMs ?? ''}
                      onChange={(e) => updateAssertion(idx, { maxDurationMs: Number(e.target.value) })}
                      className="px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900"
                    />
                  ) : (
                    rule.type !== 'SPAN_EXISTS' &&
                    rule.type !== 'ATTR_EXISTS' && (
                      <input
                        type="text"
                        placeholder="expected value / regex"
                        value={rule.expected ?? ''}
                        onChange={(e) => updateAssertion(idx, { expected: e.target.value })}
                        className="px-2.5 py-1.5 rounded border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 font-mono"
                      />
                    )
                  )}
                </div>
              </div>
            ))}
          </div>

          <button
            type="submit"
            disabled={!activeProjectId}
            className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium disabled:opacity-50"
          >
            Save Golden Baseline
          </button>
        </form>

        <form
          onSubmit={handleRunGate}
          className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4"
        >
          <h2 className="font-semibold text-sm flex items-center gap-2">
            <Play className="w-4 h-4 text-emerald-400" />
            Interactive CI/CD Regression Gate Runner
          </h2>

          <div className="space-y-3 text-xs">
            <div>
              <label className="block text-slate-400 mb-1">Golden Baseline</label>
              <select
                value={selectedBaselineId}
                onChange={(e) => setSelectedBaselineId(e.target.value)}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950"
              >
                <option value="">-- Select a baseline --</option>
                {baselines.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.name} ({b.serviceName} · {b.operationName})
                  </option>
                ))}
              </select>
            </div>

            <div>
              <label className="block text-slate-400 mb-1">
                Target Trace ID (optional — defaults to latest matching trace)
              </label>
              <input
                type="text"
                value={targetTraceId}
                onChange={(e) => setTargetTraceId(e.target.value)}
                placeholder="Leave empty to evaluate latest trace"
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 font-mono"
              />
            </div>

            <label className="inline-flex items-center gap-2 cursor-pointer">
              <input
                type="checkbox"
                checked={failOnRegression}
                onChange={(e) => setFailOnRegression(e.target.checked)}
              />
              <span>Return HTTP 422 on regression failure (CI fail-fast mode)</span>
            </label>
          </div>

          <button
            type="submit"
            disabled={gateRunning || !selectedBaselineId}
            className="px-4 py-2 rounded-lg bg-emerald-600 hover:bg-emerald-700 text-white text-xs font-medium disabled:opacity-50"
          >
            {gateRunning ? 'Evaluating Regression Gate...' : 'Run Regression Gate'}
          </button>

          {gateError && (
            <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs flex items-start gap-2">
              <ShieldAlert className="w-4 h-4 shrink-0 mt-0.5" />
              <span>{gateError}</span>
            </div>
          )}

          {gateResult && (
            <div
              className={`p-4 rounded-xl border text-xs space-y-3 ${
                gateResult.passed
                  ? 'border-emerald-500/30 bg-emerald-500/10'
                  : 'border-red-500/30 bg-red-500/10'
              }`}
            >
              <div className="flex items-center justify-between">
                <span className="inline-flex items-center gap-1.5 font-semibold text-sm">
                  {gateResult.passed ? (
                    <>
                      <CheckCircle2 className="w-4 h-4 text-emerald-400" />
                      <span className="text-emerald-400">GATE PASSED</span>
                    </>
                  ) : (
                    <>
                      <XCircle className="w-4 h-4 text-red-400" />
                      <span className="text-red-400">REGRESSION DETECTED</span>
                    </>
                  )}
                </span>
                <span className="font-mono text-slate-300">target: {gateResult.targetTraceId}</span>
              </div>

              {gateResult.violations.length > 0 && (
                <ul className="list-disc list-inside space-y-1 text-red-300">
                  {gateResult.violations.map((v, i) => (
                    <li key={i}>{v}</li>
                  ))}
                </ul>
              )}

              {gateResult.assertionResults.length > 0 && (
                <div className="space-y-1 pt-2 border-t border-slate-800">
                  {gateResult.assertionResults.map((ar, idx) => (
                    <div key={idx} className="flex items-center justify-between gap-2">
                      <span className="font-mono">
                        {ar.rule.type} {ar.rule.attributeKey ? `(${ar.rule.attributeKey})` : ''}
                      </span>
                      <span className={ar.passed ? 'text-emerald-400' : 'text-red-400'}>
                        {ar.passed ? 'PASS' : 'FAIL'} — {ar.message}
                      </span>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </form>
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
          Configured Golden Baselines
        </div>
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-3">Name</th>
              <th className="px-4 py-3">Service &amp; Operation</th>
              <th className="px-4 py-3">Baseline Trace</th>
              <th className="px-4 py-3">Thresholds</th>
              <th className="px-4 py-3">Assertions</th>
              <th className="px-4 py-3 text-right">Actions</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
            {loading ? (
              <tr>
                <td colSpan={6} className="px-4 py-6 text-center text-slate-400">
                  Loading baselines...
                </td>
              </tr>
            ) : baselines.length === 0 ? (
              <tr>
                <td colSpan={6} className="px-4 py-6 text-center text-slate-500">
                  No golden baselines configured yet.
                </td>
              </tr>
            ) : (
              baselines.map((b) => (
                <tr key={b.id}>
                  <td className="px-4 py-3 font-semibold">{b.name}</td>
                  <td className="px-4 py-3">
                    <div>{b.serviceName}</div>
                    <div className="text-slate-400 font-mono">{b.operationName}</div>
                  </td>
                  <td className="px-4 py-3 font-mono text-slate-400">{b.baselineTraceId}</td>
                  <td className="px-4 py-3 font-mono">
                    {b.maxDurationMicros != null ? `Max ${(b.maxDurationMicros / 1000).toFixed(0)}ms` : '—'}
                    {b.p95ThresholdMs != null ? ` · P95 ${b.p95ThresholdMs}ms` : ''}
                  </td>
                  <td className="px-4 py-3">{b.assertions?.length ?? 0} rule(s)</td>
                  <td className="px-4 py-3 text-right">
                    <button
                      type="button"
                      onClick={() => handleDeleteBaseline(b.id)}
                      className="p-1 text-slate-400 hover:text-red-400"
                      title="Delete baseline"
                    >
                      <Trash2 className="w-4 h-4" />
                    </button>
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
}
