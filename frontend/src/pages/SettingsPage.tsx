import React, { useEffect, useState } from 'react';
import { Bell, Bug, KeyRound, Radio, Shield, Tag, Trash2 } from 'lucide-react';
import {
  AlertDelivery,
  AlertRule,
  apiFetch,
  ApiError,
  flowtraceApi,
  IssueTrackerConfig,
  ProjectKafkaMapping,
  ReleaseMarker,
  SsoConfig,
} from '../lib/api';
import { useAuth } from '../context/AuthContext';
import { useProject } from '../context/ProjectContext';

interface AuditEntry {
  id: string;
  action: string;
  resourceType: string;
  resourceId: string | null;
  createdAt: string;
}

type SettingsTab = 'audit' | 'kafka' | 'alerts' | 'trackers' | 'sso' | 'releases';

export function SettingsPage() {
  const { user } = useAuth();
  const { activeProjectId } = useProject();
  const [tab, setTab] = useState<SettingsTab>('audit');
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  // Audit logs
  const [logs, setLogs] = useState<AuditEntry[]>([]);

  // Kafka mappings
  const [kafkaMappings, setKafkaMappings] = useState<ProjectKafkaMapping[]>([]);
  const [consumerGroup, setConsumerGroup] = useState('');
  const [topicPattern, setTopicPattern] = useState('');

  // Alert rules & deliveries
  const [alertRules, setAlertRules] = useState<AlertRule[]>([]);
  const [alertDeliveries, setAlertDeliveries] = useState<AlertDelivery[]>([]);
  const [alertName, setAlertName] = useState('');
  const [metricType, setMetricType] = useState<AlertRule['metricType']>('ERROR_RATE_PCT');
  const [thresholdValue, setThresholdValue] = useState('5');
  const [windowMinutes, setWindowMinutes] = useState('5');
  const [webhookUrl, setWebhookUrl] = useState('');
  const [webhookSecret, setWebhookSecret] = useState('');
  const [webhookFormat, setWebhookFormat] = useState<AlertRule['webhookFormat']>('GENERIC');

  // Issue trackers
  const [trackers, setTrackers] = useState<IssueTrackerConfig[]>([]);
  const [trackerProvider, setTrackerProvider] = useState<'JIRA' | 'LINEAR' | 'GITHUB'>('JIRA');
  const [trackerBaseUrl, setTrackerBaseUrl] = useState('');
  const [trackerKey, setTrackerKey] = useState('');
  const [trackerToken, setTrackerToken] = useState('');
  const [trackerUser, setTrackerUser] = useState('');

  // Enterprise SSO
  const [sso, setSso] = useState<SsoConfig>({
    providerType: 'OIDC',
    emailDomain: '',
    issuerUrl: '',
    ssoLoginUrl: '',
    tokenOrAcsUrl: '',
    jwksOrCertPem: '',
    clientId: '',
    clientSecret: '',
    defaultRole: 'ENGINEER',
    enabled: false,
  });

  // Releases & IDE Source Roots
  const [releases, setReleases] = useState<ReleaseMarker[]>([]);
  const [relService, setRelService] = useState('');
  const [relVersion, setRelVersion] = useState('');
  const [relSha, setRelSha] = useState('');
  const [relBranch, setRelBranch] = useState('main');
  const [relRepoUrl, setRelRepoUrl] = useState('');
  const [relSourceRoot, setRelSourceRoot] = useState('');

  const clearBanner = () => {
    setStatusMsg(null);
    setErrorMsg(null);
  };

  useEffect(() => {
    apiFetch<{ content: AuditEntry[] }>('/v1/enterprise/audit-logs?page=0&size=25')
      .then((res) => setLogs(res.content || []))
      .catch(() => setLogs([]));
  }, []);

  useEffect(() => {
    if (!user?.organizationId) return;
    flowtraceApi
      .getSsoConfig(user.organizationId)
      .then((cfg) => {
        if (cfg) setSso((prev) => ({ ...prev, ...cfg, clientSecret: '' }));
      })
      .catch(() => {
        // SSO not yet configured or requires OWNER/ADMIN
      });
  }, [user?.organizationId]);

  useEffect(() => {
    if (!activeProjectId) return;
    flowtraceApi.listKafkaMappings(activeProjectId).then(setKafkaMappings).catch(() => setKafkaMappings([]));
    flowtraceApi.listAlertRules(activeProjectId).then(setAlertRules).catch(() => setAlertRules([]));
    flowtraceApi.listAlertDeliveries(activeProjectId).then(setAlertDeliveries).catch(() => setAlertDeliveries([]));
    flowtraceApi.listIssueTrackers(activeProjectId).then(setTrackers).catch(() => setTrackers([]));
    flowtraceApi.listReleases(activeProjectId).then(setReleases).catch(() => setReleases([]));
  }, [activeProjectId]);

  const handleAddKafkaMapping = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !consumerGroup.trim() || !topicPattern.trim()) return;
    clearBanner();
    try {
      const created = await flowtraceApi.createKafkaMapping(activeProjectId, {
        consumerGroup: consumerGroup.trim(),
        topicPattern: topicPattern.trim(),
      });
      setKafkaMappings((prev) => [...prev, created]);
      setConsumerGroup('');
      setTopicPattern('');
      setStatusMsg('Kafka consumer-group mapping saved.');
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to save Kafka mapping');
    }
  };

  const handleDeleteKafkaMapping = async (id: string) => {
    if (!activeProjectId) return;
    clearBanner();
    try {
      await flowtraceApi.deleteKafkaMapping(activeProjectId, id);
      setKafkaMappings((prev) => prev.filter((m) => m.id !== id));
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to delete mapping');
    }
  };

  const handleCreateAlert = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !alertName.trim() || !webhookUrl.trim()) return;
    clearBanner();
    try {
      const created = await flowtraceApi.createAlertRule(activeProjectId, {
        name: alertName.trim(),
        metricType,
        thresholdValue: Number(thresholdValue),
        windowMinutes: Number(windowMinutes),
        webhookUrl: webhookUrl.trim(),
        webhookSecret: webhookSecret.trim() || undefined,
        webhookFormat,
        enabled: true,
      });
      setAlertRules((prev) => [created, ...prev]);
      setAlertName('');
      setWebhookUrl('');
      setWebhookSecret('');
      setStatusMsg('Alert rule created.');
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to create alert rule');
    }
  };

  const handleToggleAlert = async (rule: AlertRule) => {
    if (!activeProjectId) return;
    clearBanner();
    try {
      const updated = await flowtraceApi.updateAlertRule(activeProjectId, rule.id, {
        enabled: !rule.enabled,
      });
      setAlertRules((prev) => prev.map((r) => (r.id === rule.id ? updated : r)));
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to update alert rule');
    }
  };

  const handleDeleteAlert = async (ruleId: string) => {
    if (!activeProjectId) return;
    clearBanner();
    try {
      await flowtraceApi.deleteAlertRule(activeProjectId, ruleId);
      setAlertRules((prev) => prev.filter((r) => r.id !== ruleId));
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to delete alert rule');
    }
  };

  const handleSaveTracker = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !trackerBaseUrl.trim() || !trackerKey.trim()) return;
    clearBanner();
    try {
      const saved = await flowtraceApi.upsertIssueTracker(activeProjectId, {
        provider: trackerProvider,
        baseUrl: trackerBaseUrl.trim(),
        projectOrRepoKey: trackerKey.trim(),
        authToken: trackerToken.trim() || undefined,
        usernameOrEmail: trackerUser.trim() || undefined,
        enabled: true,
      });
      setTrackers((prev) => {
        const rest = prev.filter((t) => t.provider !== saved.provider);
        return [...rest, saved];
      });
      setTrackerToken('');
      setStatusMsg(`${saved.provider} integration saved (token encrypted at rest).`);
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to save issue tracker');
    }
  };

  const handleDeleteTracker = async (provider: string) => {
    if (!activeProjectId) return;
    clearBanner();
    try {
      await flowtraceApi.deleteIssueTracker(activeProjectId, provider);
      setTrackers((prev) => prev.filter((t) => t.provider !== provider));
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to remove tracker');
    }
  };

  const handleSaveSso = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!user?.organizationId) return;
    clearBanner();
    try {
      const saved = await flowtraceApi.upsertSsoConfig(user.organizationId, sso);
      setSso((prev) => ({ ...prev, ...saved, clientSecret: '' }));
      setStatusMsg('Enterprise SSO configuration updated.');
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to save SSO config');
    }
  };

  const handleCreateRelease = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!activeProjectId || !relService.trim() || !relVersion.trim()) return;
    clearBanner();
    try {
      const created = await flowtraceApi.createRelease(activeProjectId, {
        serviceName: relService.trim(),
        version: relVersion.trim(),
        commitSha: relSha.trim() || null,
        branch: relBranch.trim() || null,
        repositoryUrl: relRepoUrl.trim() || null,
        sourceRoot: relSourceRoot.trim() || null,
      });
      setReleases((prev) => [created, ...prev]);
      setRelService('');
      setRelVersion('');
      setRelSha('');
      setStatusMsg('Release marker & IDE source root saved.');
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to save release marker');
    }
  };

  const handleDeleteRelease = async (id: string) => {
    if (!activeProjectId) return;
    clearBanner();
    try {
      await flowtraceApi.deleteRelease(activeProjectId, id);
      setReleases((prev) => prev.filter((r) => r.id !== id));
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : 'Failed to delete release');
    }
  };

  const tabs: Array<{ id: SettingsTab; label: string; icon: React.ComponentType<{ className?: string }> }> = [
    { id: 'audit', label: 'Audit Logs', icon: Shield },
    { id: 'kafka', label: 'Kafka Mappings', icon: Radio },
    { id: 'alerts', label: 'Alerts & Webhooks', icon: Bell },
    { id: 'trackers', label: 'Issue Trackers', icon: Bug },
    { id: 'sso', label: 'Enterprise SSO', icon: KeyRound },
    { id: 'releases', label: 'Releases & IDE Roots', icon: Tag },
  ];

  return (
    <div className="space-y-6 max-w-5xl">
      <div>
        <h1 className="text-2xl font-semibold">Settings &amp; Enterprise Integrations</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Manage immutable audit logs, Kafka lag attribution, alerting webhooks, issue trackers, OIDC/SAML SSO, and IDE source roots.
        </p>
      </div>

      <div className="flex flex-wrap gap-2 border-b border-slate-200 dark:border-slate-800 pb-3">
        {tabs.map(({ id, label, icon: Icon }) => (
          <button
            key={id}
            type="button"
            onClick={() => {
              clearBanner();
              setTab(id);
            }}
            className={`inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium transition-colors ${
              tab === id
                ? 'bg-brand-600 text-white'
                : 'bg-slate-100 dark:bg-slate-900 text-slate-600 dark:text-slate-300 hover:bg-slate-200 dark:hover:bg-slate-800'
            }`}
          >
            <Icon className="w-3.5 h-3.5" />
            {label}
          </button>
        ))}
      </div>

      {statusMsg && (
        <div className="p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 text-emerald-400 text-xs">
          {statusMsg}
        </div>
      )}
      {errorMsg && (
        <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
          {errorMsg}
        </div>
      )}

      {tab === 'audit' && (
        <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
          <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
            Immutable Security Audit Events
          </div>
          <table className="w-full text-sm text-left">
            <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
              <tr>
                <th className="px-4 py-2.5">Action</th>
                <th className="px-4 py-2.5">Resource</th>
                <th className="px-4 py-2.5">Timestamp</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
              {logs.length ? (
                logs.map((l) => (
                  <tr key={l.id}>
                    <td className="px-4 py-2.5 font-mono text-xs font-medium">{l.action}</td>
                    <td className="px-4 py-2.5 text-xs text-slate-400">
                      {l.resourceType} {l.resourceId ? `(${l.resourceId.slice(0, 8)}…)` : ''}
                    </td>
                    <td className="px-4 py-2.5 text-xs text-slate-400">{new Date(l.createdAt).toLocaleString()}</td>
                  </tr>
                ))
              ) : (
                <tr>
                  <td colSpan={3} className="px-4 py-6 text-center text-slate-500">
                    No audit events available (OWNER/ADMIN required).
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      )}

      {tab === 'kafka' && (
        <div className="space-y-4">
          <form
            onSubmit={handleAddKafkaMapping}
            className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-3 text-xs"
          >
            <div className="font-semibold text-sm">Add Project Kafka Lag Mapping (`project_kafka_mappings`)</div>
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
              <input
                type="text"
                required
                placeholder="Consumer Group (e.g. settlement-cg)"
                value={consumerGroup}
                onChange={(e) => setConsumerGroup(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                required
                placeholder="Topic Pattern (e.g. payment.*)"
                value={topicPattern}
                onChange={(e) => setTopicPattern(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <button
                type="submit"
                disabled={!activeProjectId}
                className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium"
              >
                Add Mapping
              </button>
            </div>
          </form>

          <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2.5">Consumer Group</th>
                  <th className="px-4 py-2.5">Topic Pattern</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
                {kafkaMappings.length === 0 ? (
                  <tr><td colSpan={3} className="px-4 py-6 text-center text-slate-500">No Kafka mappings configured.</td></tr>
                ) : (
                  kafkaMappings.map((m) => (
                    <tr key={m.id}>
                      <td className="px-4 py-2.5 font-mono">{m.consumerGroup}</td>
                      <td className="px-4 py-2.5 font-mono">{m.topicPattern}</td>
                      <td className="px-4 py-2.5 text-right">
                        <button onClick={() => handleDeleteKafkaMapping(m.id)} className="text-slate-400 hover:text-red-400">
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
      )}

      {tab === 'alerts' && (
        <div className="space-y-6">
          <form
            onSubmit={handleCreateAlert}
            className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4 text-xs"
          >
            <div className="font-semibold text-sm">Create Smart Alert Rule &amp; Incident Webhook</div>
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
              <input
                type="text"
                required
                placeholder="Rule Name"
                value={alertName}
                onChange={(e) => setAlertName(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
              <select
                value={metricType}
                onChange={(e) => setMetricType(e.target.value as AlertRule['metricType'])}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-950"
              >
                <option value="ERROR_RATE_PCT">ERROR_RATE_PCT</option>
                <option value="P95_LATENCY_MS">P95_LATENCY_MS</option>
                <option value="KAFKA_LAG">KAFKA_LAG</option>
                <option value="NEW_ERROR_FINGERPRINT">NEW_ERROR_FINGERPRINT</option>
              </select>
              <select
                value={webhookFormat}
                onChange={(e) => setWebhookFormat(e.target.value as AlertRule['webhookFormat'])}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-950"
              >
                <option value="GENERIC">GENERIC (HMAC-SHA256)</option>
                <option value="SLACK">SLACK</option>
                <option value="PAGERDUTY">PAGERDUTY</option>
              </select>
              <input
                type="number"
                step="0.1"
                required
                placeholder="Threshold"
                value={thresholdValue}
                onChange={(e) => setThresholdValue(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
              <input
                type="number"
                required
                placeholder="Window (minutes)"
                value={windowMinutes}
                onChange={(e) => setWindowMinutes(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
              <input
                type="password"
                placeholder="Webhook HMAC Secret (optional)"
                value={webhookSecret}
                onChange={(e) => setWebhookSecret(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
            </div>
            <div className="flex gap-2">
              <input
                type="url"
                required
                placeholder="https://hooks.example.com/webhooks/incident"
                value={webhookUrl}
                onChange={(e) => setWebhookUrl(e.target.value)}
                className="flex-1 px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <button type="submit" className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium">
                Create Rule
              </button>
            </div>
          </form>

          <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
            <div className="px-5 py-3 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
              Alert Rules
            </div>
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2.5">Rule</th>
                  <th className="px-4 py-2.5">Condition</th>
                  <th className="px-4 py-2.5">Webhook</th>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
                {alertRules.length === 0 ? (
                  <tr><td colSpan={5} className="px-4 py-6 text-center text-slate-500">No alert rules configured.</td></tr>
                ) : (
                  alertRules.map((r) => (
                    <tr key={r.id}>
                      <td className="px-4 py-2.5 font-semibold">{r.name}</td>
                      <td className="px-4 py-2.5 font-mono">{r.metricType} &gt; {r.thresholdValue} ({r.windowMinutes}m)</td>
                      <td className="px-4 py-2.5 font-mono truncate max-w-xs">{r.webhookFormat}: {r.webhookUrl}</td>
                      <td className="px-4 py-2.5">
                        <button
                          type="button"
                          onClick={() => handleToggleAlert(r)}
                          className={`px-2 py-0.5 rounded font-medium ${r.enabled ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-700 text-slate-400'}`}
                        >
                          {r.enabled ? 'Enabled' : 'Disabled'}
                        </button>
                      </td>
                      <td className="px-4 py-2.5 text-right">
                        <button onClick={() => handleDeleteAlert(r.id)} className="text-slate-400 hover:text-red-400">
                          <Trash2 className="w-4 h-4" />
                        </button>
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>

          <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
            <div className="px-5 py-3 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
              Webhook Delivery History
            </div>
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5">HTTP</th>
                  <th className="px-4 py-2.5">Details</th>
                  <th className="px-4 py-2.5">Delivered At</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
                {alertDeliveries.length === 0 ? (
                  <tr><td colSpan={4} className="px-4 py-6 text-center text-slate-500">No webhook deliveries yet.</td></tr>
                ) : (
                  alertDeliveries.map((d) => (
                    <tr key={d.id}>
                      <td className={`px-4 py-2.5 font-semibold ${d.status === 'DELIVERED' ? 'text-emerald-400' : 'text-red-400'}`}>
                        {d.status}
                      </td>
                      <td className="px-4 py-2.5 font-mono">{d.httpStatus ?? '—'}</td>
                      <td className="px-4 py-2.5 truncate max-w-md font-mono text-slate-400">{d.errorMessage || d.payloadJson}</td>
                      <td className="px-4 py-2.5 text-slate-400">{new Date(d.deliveredAt).toLocaleString()}</td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {tab === 'trackers' && (
        <div className="space-y-6">
          <form
            onSubmit={handleSaveTracker}
            className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4 text-xs"
          >
            <div className="font-semibold text-sm">Configure Issue Tracker Integration (Jira / Linear / GitHub)</div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <select
                value={trackerProvider}
                onChange={(e) => setTrackerProvider(e.target.value as 'JIRA' | 'LINEAR' | 'GITHUB')}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-950"
              >
                <option value="JIRA">JIRA</option>
                <option value="LINEAR">LINEAR</option>
                <option value="GITHUB">GITHUB</option>
              </select>
              <input
                type="url"
                required
                placeholder="Base URL (e.g. https://your-org.atlassian.net or http://demo-stubs:8095/jira)"
                value={trackerBaseUrl}
                onChange={(e) => setTrackerBaseUrl(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                required
                placeholder="Project / Repo Key (e.g. FLOW or owner/repo)"
                value={trackerKey}
                onChange={(e) => setTrackerKey(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                placeholder="Username / Email (Jira optional)"
                value={trackerUser}
                onChange={(e) => setTrackerUser(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
              <input
                type="password"
                required
                placeholder="API Token / PAT (encrypted with AES-256-GCM)"
                value={trackerToken}
                onChange={(e) => setTrackerToken(e.target.value)}
                className="sm:col-span-2 px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
            </div>
            <button type="submit" className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium">
              Save Issue Tracker
            </button>
          </form>

          <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2.5">Provider</th>
                  <th className="px-4 py-2.5">Base URL</th>
                  <th className="px-4 py-2.5">Project / Repo</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
                {trackers.length === 0 ? (
                  <tr><td colSpan={4} className="px-4 py-6 text-center text-slate-500">No issue trackers configured.</td></tr>
                ) : (
                  trackers.map((t) => (
                    <tr key={t.id}>
                      <td className="px-4 py-2.5 font-semibold">{t.provider}</td>
                      <td className="px-4 py-2.5 font-mono">{t.baseUrl}</td>
                      <td className="px-4 py-2.5 font-mono">{t.projectOrRepoKey}</td>
                      <td className="px-4 py-2.5 text-right">
                        <button onClick={() => handleDeleteTracker(t.provider)} className="text-slate-400 hover:text-red-400">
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
      )}

      {tab === 'sso' && (
        <form
          onSubmit={handleSaveSso}
          className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4 text-xs"
        >
          <div className="flex items-center justify-between">
            <div>
              <div className="font-semibold text-sm">Enterprise OIDC / SAML 2.0 SSO Configuration</div>
              <div className="text-slate-400">Configure organization-wide SSO with domain discovery and JIT provisioning.</div>
            </div>
            <label className="inline-flex items-center gap-2 cursor-pointer font-medium">
              <input
                type="checkbox"
                checked={sso.enabled}
                onChange={(e) => setSso((prev) => ({ ...prev, enabled: e.target.checked }))}
              />
              Enabled
            </label>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <div>
              <label className="block text-slate-400 mb-1">Provider Type</label>
              <select
                value={sso.providerType}
                onChange={(e) => setSso((prev) => ({ ...prev, providerType: e.target.value as 'OIDC' | 'SAML' }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-950"
              >
                <option value="OIDC">OIDC</option>
                <option value="SAML">SAML 2.0</option>
              </select>
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Verified Email Domain</label>
              <input
                type="text"
                required
                placeholder="acme.com"
                value={sso.emailDomain}
                onChange={(e) => setSso((prev) => ({ ...prev, emailDomain: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Issuer URL / Entity ID</label>
              <input
                type="url"
                required
                value={sso.issuerUrl}
                onChange={(e) => setSso((prev) => ({ ...prev, issuerUrl: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">SSO Login / Authorization URL</label>
              <input
                type="url"
                required
                value={sso.ssoLoginUrl}
                onChange={(e) => setSso((prev) => ({ ...prev, ssoLoginUrl: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Token Endpoint / ACS URL</label>
              <input
                type="text"
                value={sso.tokenOrAcsUrl ?? ''}
                onChange={(e) => setSso((prev) => ({ ...prev, tokenOrAcsUrl: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Default JIT Role</label>
              <select
                value={sso.defaultRole}
                onChange={(e) =>
                  setSso((prev) => ({ ...prev, defaultRole: e.target.value as SsoConfig['defaultRole'] }))
                }
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-slate-950"
              >
                <option value="ENGINEER">ENGINEER</option>
                <option value="QA_VIEWER">QA_VIEWER</option>
                <option value="ADMIN">ADMIN</option>
              </select>
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Client ID (OIDC)</label>
              <input
                type="text"
                value={sso.clientId ?? ''}
                onChange={(e) => setSso((prev) => ({ ...prev, clientId: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
            <div>
              <label className="block text-slate-400 mb-1">Client Secret (OIDC)</label>
              <input
                type="password"
                placeholder="Leave unchanged or enter new secret"
                value={sso.clientSecret ?? ''}
                onChange={(e) => setSso((prev) => ({ ...prev, clientSecret: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
            </div>
            <div className="sm:col-span-2">
              <label className="block text-slate-400 mb-1">JWKS URL or SAML IdP X.509 Certificate PEM</label>
              <textarea
                rows={3}
                value={sso.jwksOrCertPem ?? ''}
                onChange={(e) => setSso((prev) => ({ ...prev, jwksOrCertPem: e.target.value }))}
                className="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
          </div>

          <button type="submit" className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium">
            Save SSO Configuration
          </button>
        </form>
      )}

      {tab === 'releases' && (
        <div className="space-y-6">
          <form
            onSubmit={handleCreateRelease}
            className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-5 space-y-4 text-xs"
          >
            <div className="font-semibold text-sm">Record Release Marker &amp; IDE Source Root Mapping</div>
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
              <input
                type="text"
                required
                placeholder="Service Name"
                value={relService}
                onChange={(e) => setRelService(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent"
              />
              <input
                type="text"
                required
                placeholder="Version (e.g. 2.1.0)"
                value={relVersion}
                onChange={(e) => setRelVersion(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                placeholder="Git Commit SHA"
                value={relSha}
                onChange={(e) => setRelSha(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                placeholder="Branch (e.g. main)"
                value={relBranch}
                onChange={(e) => setRelBranch(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="url"
                placeholder="Repository URL (https://github.com/org/repo)"
                value={relRepoUrl}
                onChange={(e) => setRelRepoUrl(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
              <input
                type="text"
                placeholder="Local IDE Source Root (e.g. /Users/dev/orders-service)"
                value={relSourceRoot}
                onChange={(e) => setRelSourceRoot(e.target.value)}
                className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent font-mono"
              />
            </div>
            <button type="submit" className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium">
              Add Release Marker
            </button>
          </form>

          <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
            <table className="w-full text-sm text-left">
              <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
                <tr>
                  <th className="px-4 py-2.5">Service &amp; Version</th>
                  <th className="px-4 py-2.5">Commit / Branch</th>
                  <th className="px-4 py-2.5">IDE Source Root</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
                {releases.length === 0 ? (
                  <tr><td colSpan={4} className="px-4 py-6 text-center text-slate-500">No release markers recorded.</td></tr>
                ) : (
                  releases.map((r) => (
                    <tr key={r.id}>
                      <td className="px-4 py-2.5 font-medium">{r.serviceName} ({r.version})</td>
                      <td className="px-4 py-2.5 font-mono text-slate-400">
                        {r.commitSha ? r.commitSha.slice(0, 7) : '—'} {r.branch ? `(${r.branch})` : ''}
                      </td>
                      <td className="px-4 py-2.5 font-mono text-slate-400">{r.sourceRoot || '—'}</td>
                      <td className="px-4 py-2.5 text-right">
                        <button onClick={() => handleDeleteRelease(r.id)} className="text-slate-400 hover:text-red-400">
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
      )}
    </div>
  );
}
