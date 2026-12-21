import React, { useEffect, useState } from 'react';
import { AlertOctagon, RefreshCw, RotateCcw } from 'lucide-react';
import {
  apiFetch,
  ApiError,
  DlqRecord,
  DlqReplayResponse,
  flowtraceApi,
  KafkaTopicPartitionMetric,
} from '../lib/api';
import { useProject } from '../context/ProjectContext';

interface KafkaOverview {
  messageInstrumentation: Array<{
    topic: string;
    producedCount: number;
    consumedCount: number;
    failedCount: number;
    retryCount: number;
    duplicateCount: number;
    avgProcessingMs: number;
  }>;
  brokerConsumerLag: Array<{
    topic: string;
    partition: number;
    consumerGroup: string;
    currentOffset: number;
    endOffset: number;
    lag: number;
  }>;
}

export function KafkaMonitoringPage() {
  const { activeProjectId, rangeHours } = useProject();
  const [data, setData] = useState<KafkaOverview | null>(null);
  const [selectedTopic, setSelectedTopic] = useState<string>('');
  const [partitions, setPartitions] = useState<KafkaTopicPartitionMetric[]>([]);
  const [partitionsLoading, setPartitionsLoading] = useState(false);

  // DLQ Inspector & Replay
  const [dlqRecords, setDlqRecords] = useState<DlqRecord[]>([]);
  const [dlqLoading, setDlqLoading] = useState(false);
  const [dlqError, setDlqError] = useState<string | null>(null);
  const [selectedDlqIds, setSelectedDlqIds] = useState<string[]>([]);
  const [replaying, setReplaying] = useState(false);
  const [replayResult, setReplayResult] = useState<DlqReplayResponse | null>(null);

  const loadPartitions = async (topic: string) => {
    if (!activeProjectId || !topic) return;
    setSelectedTopic(topic);
    setPartitionsLoading(true);
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    try {
      const res = await flowtraceApi.getKafkaTopicPartitions(activeProjectId, topic, from, to);
      setPartitions(res.partitions || []);
    } catch {
      setPartitions([]);
    } finally {
      setPartitionsLoading(false);
    }
  };

  const loadDlq = async () => {
    if (!activeProjectId) return;
    setDlqLoading(true);
    setDlqError(null);
    try {
      const list = await flowtraceApi.listDlqMessages(activeProjectId);
      setDlqRecords(list);
      setSelectedDlqIds([]);
    } catch (err) {
      setDlqRecords([]);
      setDlqError(err instanceof ApiError ? err.message : 'Failed to inspect DLQ');
    } finally {
      setDlqLoading(false);
    }
  };

  useEffect(() => {
    if (!activeProjectId) return;
    const to = new Date().toISOString();
    const from = new Date(Date.now() - rangeHours * 3600_000).toISOString();
    apiFetch<KafkaOverview>(`/v1/projects/${activeProjectId}/kafka/overview?from=${from}&to=${to}`)
      .then((overview) => {
        setData(overview);
        const firstTopic = overview.messageInstrumentation[0]?.topic || overview.brokerConsumerLag[0]?.topic || '';
        if (firstTopic) {
          void loadPartitions(firstTopic);
        } else {
          setSelectedTopic('');
          setPartitions([]);
        }
      })
      .catch(() => setData(null));
    void loadDlq();
  }, [activeProjectId, rangeHours]);

  const toggleSelectDlq = (dlqId: string) => {
    setSelectedDlqIds((prev) =>
      prev.includes(dlqId) ? prev.filter((id) => id !== dlqId) : [...prev, dlqId],
    );
  };

  const toggleSelectAll = () => {
    const replayable = dlqRecords.filter((r) => !r.alreadyReplayed).map((r) => r.dlqId);
    if (selectedDlqIds.length === replayable.length) {
      setSelectedDlqIds([]);
    } else {
      setSelectedDlqIds(replayable);
    }
  };

  const handleReplaySelected = async () => {
    if (!activeProjectId || selectedDlqIds.length === 0) return;
    setReplaying(true);
    setDlqError(null);
    setReplayResult(null);
    try {
      const res = await flowtraceApi.replayDlqMessages(activeProjectId, selectedDlqIds);
      setReplayResult(res);
      await loadDlq();
    } catch (err) {
      setDlqError(err instanceof ApiError ? err.message : 'DLQ replay failed');
    } finally {
      setReplaying(false);
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">Kafka Monitoring &amp; DLQ Replay</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Separates message-level SDK instrumentation, broker partition lag, and auditable Dead-Letter Queue replay.
        </p>
      </div>

      <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
          Message-Level Instrumentation (Click a topic for partition breakdown)
        </div>
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-2.5">Topic</th>
              <th className="px-4 py-2.5">Produced</th>
              <th className="px-4 py-2.5">Consumed</th>
              <th className="px-4 py-2.5">Failures</th>
              <th className="px-4 py-2.5">Retries</th>
              <th className="px-4 py-2.5">Duplicates</th>
              <th className="px-4 py-2.5">Avg Proc (ms)</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {data?.messageInstrumentation.length ? (
              data.messageInstrumentation.map((m) => (
                <tr
                  key={m.topic}
                  onClick={() => void loadPartitions(m.topic)}
                  className={`cursor-pointer hover:bg-slate-50 dark:hover:bg-slate-800/40 ${
                    selectedTopic === m.topic ? 'bg-brand-600/10' : ''
                  }`}
                >
                  <td className="px-4 py-2.5 font-mono text-xs font-medium text-brand-400">{m.topic}</td>
                  <td className="px-4 py-2.5">{m.producedCount}</td>
                  <td className="px-4 py-2.5">{m.consumedCount}</td>
                  <td className="px-4 py-2.5 text-red-400">{m.failedCount}</td>
                  <td className="px-4 py-2.5 text-amber-400">{m.retryCount}</td>
                  <td className="px-4 py-2.5">{m.duplicateCount}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{m.avgProcessingMs.toFixed(2)}</td>
                </tr>
              ))
            ) : (
              <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-500">No instrumented Kafka events recorded yet.</td></tr>
            )}
          </tbody>
        </table>
      </section>

      {selectedTopic && (
        <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
          <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between">
            <span className="font-semibold text-sm">
              Topic Partition Breakdown: <code className="font-mono text-brand-400">{selectedTopic}</code>
            </span>
            {partitionsLoading && <span className="text-xs text-slate-400">Loading partitions...</span>}
          </div>
          <table className="w-full text-sm text-left">
            <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
              <tr>
                <th className="px-4 py-2.5">Partition</th>
                <th className="px-4 py-2.5">Produced</th>
                <th className="px-4 py-2.5">Consumed</th>
                <th className="px-4 py-2.5">Failed / Retry</th>
                <th className="px-4 py-2.5">Consumer Group</th>
                <th className="px-4 py-2.5">Offsets (Cur / End)</th>
                <th className="px-4 py-2.5">Lag</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
              {partitions.length ? (
                partitions.map((p) => (
                  <tr key={`${p.topic}-${p.partition}-${p.consumerGroup || 'none'}`}>
                    <td className="px-4 py-2.5 font-mono font-semibold">{p.partition}</td>
                    <td className="px-4 py-2.5">{p.producedCount}</td>
                    <td className="px-4 py-2.5">{p.consumedCount}</td>
                    <td className="px-4 py-2.5">
                      <span className="text-red-400">{p.failedCount}</span> /{' '}
                      <span className="text-amber-400">{p.retryCount}</span>
                    </td>
                    <td className="px-4 py-2.5 font-mono">{p.consumerGroup ?? '—'}</td>
                    <td className="px-4 py-2.5 font-mono">
                      {p.currentOffset ?? '—'} / {p.endOffset ?? '—'}
                    </td>
                    <td className={`px-4 py-2.5 font-semibold ${(p.lag ?? 0) > 100 ? 'text-red-400' : 'text-emerald-400'}`}>
                      {p.lag ?? '—'}
                    </td>
                  </tr>
                ))
              ) : (
                <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-500">No partition metrics for this topic.</td></tr>
              )}
            </tbody>
          </table>
        </section>
      )}

      <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 font-semibold text-sm">
          Broker-Level Partition Consumer Lag
        </div>
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-2.5">Topic</th>
              <th className="px-4 py-2.5">Partition</th>
              <th className="px-4 py-2.5">Consumer Group</th>
              <th className="px-4 py-2.5">Current Offset</th>
              <th className="px-4 py-2.5">End Offset</th>
              <th className="px-4 py-2.5">Lag</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {data?.brokerConsumerLag.length ? (
              data.brokerConsumerLag.map((l) => (
                <tr
                  key={`${l.topic}-${l.partition}-${l.consumerGroup}`}
                  onClick={() => void loadPartitions(l.topic)}
                  className="cursor-pointer hover:bg-slate-50 dark:hover:bg-slate-800/40"
                >
                  <td className="px-4 py-2.5 font-mono text-xs">{l.topic}</td>
                  <td className="px-4 py-2.5">{l.partition}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{l.consumerGroup}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{l.currentOffset}</td>
                  <td className="px-4 py-2.5 font-mono text-xs">{l.endOffset}</td>
                  <td className={`px-4 py-2.5 font-semibold ${l.lag > 100 ? 'text-red-400' : 'text-emerald-400'}`}>{l.lag}</td>
                </tr>
              ))
            ) : (
              <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-500">No broker lag snapshots recorded yet.</td></tr>
            )}
          </tbody>
        </table>
      </section>

      <section className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <div className="px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <AlertOctagon className="w-4 h-4 text-amber-400" />
            <div>
              <h2 className="font-semibold text-sm">Kafka DLQ Inspector &amp; Auditable Replay</h2>
              <p className="text-[11px] text-slate-400">
                Tenant-isolated inspection of <code className="font-mono">flowtrace.events.dlq</code> with idempotent, audit-logged replay.
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => void loadDlq()}
              disabled={dlqLoading}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
            >
              <RefreshCw className="w-3.5 h-3.5" />
              {dlqLoading ? 'Refreshing...' : 'Refresh DLQ'}
            </button>
            <button
              type="button"
              onClick={handleReplaySelected}
              disabled={replaying || selectedDlqIds.length === 0}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-xs font-medium disabled:opacity-50"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              {replaying ? 'Replaying...' : `Replay Selected (${selectedDlqIds.length})`}
            </button>
          </div>
        </div>

        {dlqError && (
          <div className="m-4 p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-xs">
            {dlqError}
          </div>
        )}

        {replayResult && (
          <div className="m-4 p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 text-xs space-y-1">
            <div className="font-semibold text-emerald-400">
              Replay Complete — Replayed: {replayResult.replayedCount} · Skipped: {replayResult.skippedCount} · Failed: {replayResult.failedCount}
            </div>
            {replayResult.errors.length > 0 && (
              <ul className="list-disc list-inside text-red-300">
                {replayResult.errors.map((e, i) => (
                  <li key={i}>{e}</li>
                ))}
              </ul>
            )}
          </div>
        )}

        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-2.5 w-10">
                <input
                  type="checkbox"
                  aria-label="Select all replayable DLQ records"
                  onChange={toggleSelectAll}
                  checked={
                    dlqRecords.some((r) => !r.alreadyReplayed) &&
                    selectedDlqIds.length === dlqRecords.filter((r) => !r.alreadyReplayed).length
                  }
                />
              </th>
              <th className="px-4 py-2.5">DLQ ID</th>
              <th className="px-4 py-2.5">Failure Reason</th>
              <th className="px-4 py-2.5">Failed At</th>
              <th className="px-4 py-2.5">Status</th>
              <th className="px-4 py-2.5">Raw Payload Preview</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
            {dlqRecords.length === 0 ? (
              <tr>
                <td colSpan={6} className="px-4 py-6 text-center text-slate-500">
                  No tenant DLQ records found.
                </td>
              </tr>
            ) : (
              dlqRecords.map((rec) => (
                <tr key={rec.dlqId}>
                  <td className="px-4 py-2.5">
                    <input
                      type="checkbox"
                      disabled={Boolean(rec.alreadyReplayed)}
                      checked={selectedDlqIds.includes(rec.dlqId)}
                      onChange={() => toggleSelectDlq(rec.dlqId)}
                    />
                  </td>
                  <td className="px-4 py-2.5 font-mono">{rec.dlqId}</td>
                  <td className="px-4 py-2.5 text-red-400">{rec.reason}</td>
                  <td className="px-4 py-2.5 text-slate-400">{new Date(rec.failedAt).toLocaleString()}</td>
                  <td className="px-4 py-2.5">
                    {rec.alreadyReplayed ? (
                      <span className="px-2 py-0.5 rounded bg-slate-700 text-slate-300">Already Replayed</span>
                    ) : (
                      <span className="px-2 py-0.5 rounded bg-amber-500/15 text-amber-400">Pending</span>
                    )}
                  </td>
                  <td className="px-4 py-2.5 font-mono text-slate-400 max-w-xs truncate">
                    {rec.rawPayload ?? '—'}
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </section>
    </div>
  );
}
