const TOKEN_STORAGE_KEY = 'flowtrace_token';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly data?: unknown;

  constructor(status: number, code: string, message: string, data?: unknown) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.data = data;
  }
}

export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function setToken(token: string): void {
  try {
    localStorage.setItem(TOKEN_STORAGE_KEY, token);
  } catch {
    // ignore storage errors in restricted contexts
  }
}

export function clearToken(): void {
  try {
    localStorage.removeItem(TOKEN_STORAGE_KEY);
  } catch {
    // ignore storage errors
  }
}

export async function apiFetch<T = void>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  const token = getToken();
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  const response = await fetch(path, {
    ...init,
    headers,
  });

  if (!response.ok) {
    let code = `HTTP_${response.status}`;
    let message = response.statusText || 'Request failed';
    let data: unknown;
    try {
      const contentType = response.headers.get('content-type') || '';
      if (contentType.includes('application/json')) {
        const payload = (await response.json()) as { code?: string; message?: string; error?: string } | null;
        data = payload;
        if (payload && typeof payload === 'object') {
          if (payload.code) code = payload.code;
          if (payload.message) message = payload.message;
          else if (payload.error) message = payload.error;
        }
      } else {
        const text = await response.text();
        if (text) message = text;
      }
    } catch {
      // keep fallback message
    }
    throw new ApiError(response.status, code, message, data);
  }

  if (response.status === 204) {
    return undefined as T;
  }

  const text = await response.text();
  if (!text) {
    return undefined as T;
  }
  return JSON.parse(text) as T;
}

// --- Shared Stage 1-3 Typed Contracts ---

export interface UsageByProjectRecord {
  id: string;
  organizationId: string;
  projectId: string;
  periodMonth: string;
  eventCount: number;
  updatedAt: string;
}

export interface UsageSummary {
  organizationName: string;
  planTier: string;
  periodMonth: string;
  totalEvents: number;
  monthlyEventQuota: number;
  utilizationPercent: number;
  byProject?: UsageByProjectRecord[];
}

export interface KafkaTopicPartitionMetric {
  topic: string;
  partition: number;
  producedCount: number;
  consumedCount: number;
  failedCount: number;
  retryCount: number;
  avgProcessingMs: number;
  consumerGroup: string | null;
  currentOffset: number | null;
  endOffset: number | null;
  lag: number | null;
  lagRecordedAt: string | null;
}

export interface KafkaTopicPartitionsResponse {
  topic: string;
  partitions: KafkaTopicPartitionMetric[];
}

export interface ErrorGroupDetail {
  summary: {
    fingerprint: string;
    serviceName: string;
    exceptionClass: string;
    sampleMessage: string | null;
    occurrenceCount: number;
    firstSeen: string;
    lastSeen: string;
    latestTraceId: string;
  };
  sampleStackTrace: string | null;
  affectedTraceIds: string[];
}

export interface TransactionStoryStep {
  stepNumber: number;
  spanId: string;
  serviceName: string;
  operationName: string;
  eventType: string;
  status: string;
  durationMs: number;
  bottleneck: boolean;
  narrative: string;
  errorHint: string | null;
}

export interface TransactionStoryResponse {
  traceId: string;
  transactionId: string | null;
  status: string;
  totalDurationMs: number;
  summary: string;
  steps: TransactionStoryStep[];
}

export interface QaAssertionRule {
  type: 'SPAN_EXISTS' | 'STATUS_EQUALS' | 'MAX_DURATION_MS' | 'ATTR_EXISTS' | 'ATTR_EQUALS' | 'ATTR_REGEX';
  serviceName?: string;
  operationName?: string;
  expected?: string;
  maxDurationMs?: number;
  attributeKey?: string;
}

export interface GoldenBaseline {
  id: string;
  projectId: string;
  name: string;
  serviceName: string;
  operationName: string;
  baselineTraceId: string;
  maxDurationMicros: number | null;
  p95ThresholdMs: number | null;
  assertions: QaAssertionRule[];
  createdAt: string;
}

export interface RegressionGateResult {
  passed: boolean;
  baselineId: string;
  targetTraceId: string;
  violations: string[];
  assertionResults: Array<{ rule: QaAssertionRule; passed: boolean; message: string }>;
}

export interface ReleaseMarker {
  id: string;
  projectId: string;
  serviceName: string;
  version: string;
  commitSha: string | null;
  branch: string | null;
  repositoryUrl: string | null;
  sourceRoot: string | null;
  deployedBy: string | null;
  deployedAt: string;
}

export interface AlertRule {
  id: string;
  projectId: string;
  name: string;
  metricType: 'ERROR_RATE_PCT' | 'P95_LATENCY_MS' | 'KAFKA_LAG' | 'NEW_ERROR_FINGERPRINT';
  thresholdValue: number;
  windowMinutes: number;
  webhookUrl: string;
  webhookFormat: 'GENERIC' | 'SLACK' | 'PAGERDUTY';
  enabled: boolean;
  lastTriggeredAt: string | null;
  createdAt: string;
}

export interface AlertDelivery {
  id: string;
  ruleId: string;
  status: 'DELIVERED' | 'FAILED';
  httpStatus: number | null;
  payloadJson: string;
  errorMessage: string | null;
  deliveredAt: string;
}

export interface SavedView {
  id: string;
  projectId: string;
  name: string;
  pageKey: string;
  filterStateJson: string;
  createdAt: string;
}

export interface SpanComment {
  id: string;
  projectId: string;
  traceId: string;
  spanId: string | null;
  authorUserId: string;
  authorEmail: string;
  body: string;
  createdAt: string;
  updatedAt: string;
}

export interface IssueTrackerConfig {
  id: string;
  projectId: string;
  provider: 'JIRA' | 'LINEAR' | 'GITHUB';
  baseUrl: string;
  projectOrRepoKey: string;
  usernameOrEmail: string | null;
  enabled: boolean;
  createdAt: string;
}

export interface ExportedTicket {
  ticketId: string;
  externalTicketId: string;
  externalUrl: string;
  provider: 'JIRA' | 'LINEAR' | 'GITHUB';
}

export interface ProjectKafkaMapping {
  id: string;
  projectId: string;
  consumerGroup: string;
  topicPattern: string;
  createdAt: string;
}

export interface DlqRecord {
  dlqId: string;
  organizationId: string;
  projectId: string;
  reason: string;
  failedAt: string;
  rawPayload: string | null;
  alreadyReplayed?: boolean;
}

export interface DlqReplayResponse {
  replayedCount: number;
  skippedCount: number;
  failedCount: number;
  errors: string[];
}

export interface SsoDiscoveryResponse {
  enabled: boolean;
  providerType?: 'OIDC' | 'SAML';
  organizationSlug?: string;
  loginUrl?: string;
}

export interface SsoConfig {
  id?: string;
  organizationId?: string;
  providerType: 'OIDC' | 'SAML';
  emailDomain: string;
  issuerUrl: string;
  ssoLoginUrl: string;
  tokenOrAcsUrl?: string;
  jwksOrCertPem?: string;
  clientId?: string;
  clientSecret?: string;
  defaultRole: 'OWNER' | 'ADMIN' | 'ENGINEER' | 'QA_VIEWER';
  enabled: boolean;
  updatedAt?: string;
}

export const flowtraceApi = {
  getUsage: (month?: string) =>
    apiFetch<UsageSummary>(`/v1/enterprise/usage${month ? `?month=${encodeURIComponent(month)}` : ''}`),

  getKafkaTopicPartitions: (projectId: string, topic: string, from: string, to: string) =>
    apiFetch<KafkaTopicPartitionsResponse>(
      `/v1/projects/${projectId}/kafka/topics/${encodeURIComponent(topic)}/partitions?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
    ),

  getErrorDetail: (projectId: string, fingerprint: string) =>
    apiFetch<ErrorGroupDetail>(`/v1/projects/${projectId}/errors/${encodeURIComponent(fingerprint)}`),

  getTransactionStory: (projectId: string, traceId: string) =>
    apiFetch<TransactionStoryResponse>(`/v1/projects/${projectId}/transactions/${encodeURIComponent(traceId)}/story`),

  listBaselines: (projectId: string) =>
    apiFetch<GoldenBaseline[]>(`/v1/projects/${projectId}/baselines`),

  createBaseline: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<GoldenBaseline>(`/v1/projects/${projectId}/baselines`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  deleteBaseline: (projectId: string, baselineId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/baselines/${baselineId}`, { method: 'DELETE' }),

  runRegressionGate: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<RegressionGateResult>(`/v1/projects/${projectId}/ci/regression-gate`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  listReleases: (projectId: string) =>
    apiFetch<ReleaseMarker[]>(`/v1/projects/${projectId}/releases`),

  createRelease: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<ReleaseMarker>(`/v1/projects/${projectId}/releases`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  deleteRelease: (projectId: string, releaseId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/releases/${releaseId}`, { method: 'DELETE' }),

  listAlertRules: (projectId: string) =>
    apiFetch<AlertRule[]>(`/v1/projects/${projectId}/alerts`),

  createAlertRule: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<AlertRule>(`/v1/projects/${projectId}/alerts`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  updateAlertRule: (projectId: string, ruleId: string, body: Record<string, unknown>) =>
    apiFetch<AlertRule>(`/v1/projects/${projectId}/alerts/${ruleId}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),

  deleteAlertRule: (projectId: string, ruleId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/alerts/${ruleId}`, { method: 'DELETE' }),

  listAlertDeliveries: (projectId: string) =>
    apiFetch<AlertDelivery[]>(`/v1/projects/${projectId}/alerts/deliveries`),

  listSavedViews: (projectId: string) =>
    apiFetch<SavedView[]>(`/v1/projects/${projectId}/saved-views`),

  createSavedView: (projectId: string, body: { name: string; pageKey: string; filterStateJson: string }) =>
    apiFetch<SavedView>(`/v1/projects/${projectId}/saved-views`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  deleteSavedView: (projectId: string, viewId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/saved-views/${viewId}`, { method: 'DELETE' }),

  listSpanComments: (projectId: string, traceId: string) =>
    apiFetch<SpanComment[]>(`/v1/projects/${projectId}/traces/${encodeURIComponent(traceId)}/comments`),

  createSpanComment: (projectId: string, traceId: string, body: { spanId?: string | null; body: string }) =>
    apiFetch<SpanComment>(`/v1/projects/${projectId}/traces/${encodeURIComponent(traceId)}/comments`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  deleteSpanComment: (projectId: string, traceId: string, commentId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/traces/${encodeURIComponent(traceId)}/comments/${commentId}`, {
      method: 'DELETE',
    }),

  listIssueTrackers: (projectId: string) =>
    apiFetch<IssueTrackerConfig[]>(`/v1/projects/${projectId}/integrations/issue-trackers`),

  upsertIssueTracker: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<IssueTrackerConfig>(`/v1/projects/${projectId}/integrations/issue-trackers`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),

  deleteIssueTracker: (projectId: string, provider: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/integrations/issue-trackers/${provider}`, { method: 'DELETE' }),

  exportBugTicket: (projectId: string, body: Record<string, unknown>) =>
    apiFetch<ExportedTicket>(`/v1/projects/${projectId}/tickets`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  listKafkaMappings: (projectId: string) =>
    apiFetch<ProjectKafkaMapping[]>(`/v1/projects/${projectId}/kafka/mappings`),

  createKafkaMapping: (projectId: string, body: { consumerGroup: string; topicPattern: string }) =>
    apiFetch<ProjectKafkaMapping>(`/v1/projects/${projectId}/kafka/mappings`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  deleteKafkaMapping: (projectId: string, mappingId: string) =>
    apiFetch<void>(`/v1/projects/${projectId}/kafka/mappings/${mappingId}`, { method: 'DELETE' }),

  listDlqMessages: (projectId: string) =>
    apiFetch<DlqRecord[]>(`/v1/projects/${projectId}/kafka/dlq`),

  replayDlqMessages: (projectId: string, dlqIds: string[]) =>
    apiFetch<DlqReplayResponse>(`/v1/projects/${projectId}/kafka/dlq/replay`, {
      method: 'POST',
      body: JSON.stringify({ dlqIds }),
    }),

  discoverSso: (email: string) =>
    apiFetch<SsoDiscoveryResponse>(`/v1/auth/sso/discover?email=${encodeURIComponent(email)}`),

  getSsoConfig: (orgId: string) =>
    apiFetch<SsoConfig>(`/v1/orgs/${orgId}/sso`),

  upsertSsoConfig: (orgId: string, body: SsoConfig) =>
    apiFetch<SsoConfig>(`/v1/orgs/${orgId}/sso`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
};

export function buildLiveTailWsUrl(projectId: string, filters?: { service?: string; status?: string; transactionId?: string }): string {
  const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  const params = new URLSearchParams();
  const token = getToken();
  if (token) params.set('token', token);
  if (filters?.service) params.set('service', filters.service);
  if (filters?.status) params.set('status', filters.status);
  if (filters?.transactionId) params.set('transactionId', filters.transactionId);
  return `${proto}//${window.location.host}/ws/projects/${projectId}/live-tail?${params.toString()}`;
}

export function buildLiveTailSseUrl(projectId: string, filters?: { service?: string; status?: string; transactionId?: string }): string {
  const params = new URLSearchParams();
  const token = getToken();
  if (token) params.set('token', token);
  if (filters?.service) params.set('service', filters.service);
  if (filters?.status) params.set('status', filters.status);
  if (filters?.transactionId) params.set('transactionId', filters.transactionId);
  return `/v1/projects/${projectId}/live-tail/stream?${params.toString()}`;
}
