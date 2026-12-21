import React, { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ExternalLink, Pause, Play, Radio, Trash2 } from 'lucide-react';
import { buildLiveTailSseUrl, buildLiveTailWsUrl } from '../lib/api';
import { useProject } from '../context/ProjectContext';

export interface LiveTailEventItem {
  eventId: string;
  traceId: string;
  spanId: string;
  parentSpanId: string | null;
  transactionId: string | null;
  correlationId: string | null;
  serviceName: string;
  operationName: string;
  eventType: string;
  status: string;
  startTimeMicros: number | null;
  durationMicros: number | null;
  errorClass: string | null;
  errorMessage: string | null;
  kafkaTopic: string | null;
}

const MAX_EVENTS = 200;

export function LiveTailPage() {
  const { activeProjectId } = useProject();
  const [serviceFilter, setServiceFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const [transactionFilter, setTransactionFilter] = useState('');
  const [paused, setPaused] = useState(false);
  const [transport, setTransport] = useState<'WS' | 'SSE' | 'CONNECTING' | 'DISCONNECTED'>('DISCONNECTED');
  const [events, setEvents] = useState<LiveTailEventItem[]>([]);
  const pausedRef = useRef(paused);
  pausedRef.current = paused;

  useEffect(() => {
    if (!activeProjectId) {
      setTransport('DISCONNECTED');
      return;
    }

    let disposed = false;
    let sseStarted = false;
    let ws: WebSocket | null = null;
    let es: EventSource | null = null;

    const filters = {
      service: serviceFilter.trim() || undefined,
      status: statusFilter || undefined,
      transactionId: transactionFilter.trim() || undefined,
    };

    const pushEvent = (raw: string) => {
      if (pausedRef.current) return;
      try {
        const parsed = JSON.parse(raw) as LiveTailEventItem;
        if (!parsed || !parsed.traceId) return;
        setEvents((prev) => [parsed, ...prev].slice(0, MAX_EVENTS));
      } catch {
        // ignore heartbeat / non-JSON messages
      }
    };

    const connectSse = () => {
      if (disposed || sseStarted) {
        return;
      }
      if (typeof EventSource === 'undefined') {
        setTransport('DISCONNECTED');
        return;
      }
      sseStarted = true;
      es?.close();
      setTransport('CONNECTING');
      const sseUrl = buildLiveTailSseUrl(activeProjectId, filters);
      es = new EventSource(sseUrl);
      es.onopen = () => {
        if (!disposed) setTransport('SSE');
      };
      es.onmessage = (ev) => pushEvent(ev.data);
      es.addEventListener('span', (ev) => {
        pushEvent((ev as MessageEvent<string>).data);
      });
      es.onerror = () => {
        if (!disposed) {
          setTransport('DISCONNECTED');
        }
      };
    };

    if (typeof WebSocket !== 'undefined') {
      setTransport('CONNECTING');
      let opened = false;
      const wsUrl = buildLiveTailWsUrl(activeProjectId, filters);
      try {
        ws = new WebSocket(wsUrl);
        ws.onopen = () => {
          opened = true;
          if (!disposed) setTransport('WS');
        };
        ws.onmessage = (ev) => {
          if (typeof ev.data === 'string') pushEvent(ev.data);
        };
        ws.onerror = () => {
          if (!disposed && !opened) {
            ws?.close();
            connectSse();
          }
        };
        ws.onclose = () => {
          if (!disposed && !opened) {
            connectSse();
          } else if (!disposed) {
            setTransport('DISCONNECTED');
          }
        };
      } catch {
        connectSse();
      }
    } else {
      connectSse();
    }

    return () => {
      disposed = true;
      ws?.close();
      es?.close();
    };
  }, [activeProjectId, serviceFilter, statusFilter, transactionFilter]);

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Live Tail Stream</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Real-time distributed span stream over WebSocket with automatic SSE fallback.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <span
            className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-xs font-medium ${
              paused
                ? 'bg-amber-500/15 text-amber-400'
                : transport === 'WS' || transport === 'SSE'
                  ? 'bg-emerald-500/15 text-emerald-400'
                  : transport === 'CONNECTING'
                    ? 'bg-sky-500/15 text-sky-400'
                    : 'bg-slate-700 text-slate-400'
            }`}
          >
            <Radio className="w-3.5 h-3.5" />
            {paused ? 'PAUSED' : transport}
          </span>
          <button
            type="button"
            onClick={() => setPaused((p) => !p)}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            {paused ? <Play className="w-3.5 h-3.5" /> : <Pause className="w-3.5 h-3.5" />}
            {paused ? 'Resume' : 'Pause'}
          </button>
          <button
            type="button"
            onClick={() => setEvents([])}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-300 dark:border-slate-700 text-xs font-medium hover:bg-slate-100 dark:hover:bg-slate-800"
          >
            <Trash2 className="w-3.5 h-3.5" />
            Clear
          </button>
        </div>
      </div>

      <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
        <input
          type="text"
          value={serviceFilter}
          onChange={(e) => setServiceFilter(e.target.value)}
          placeholder="Filter by service name..."
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
        />
        <select
          value={statusFilter}
          onChange={(e) => setStatusFilter(e.target.value)}
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
        >
          <option value="">All Statuses</option>
          <option value="OK">OK</option>
          <option value="ERROR">ERROR</option>
        </select>
        <input
          type="text"
          value={transactionFilter}
          onChange={(e) => setTransactionFilter(e.target.value)}
          placeholder="Filter by transactionId..."
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-900 text-xs"
        />
      </div>

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-3">Service &amp; Operation</th>
              <th className="px-4 py-3">Type</th>
              <th className="px-4 py-3">Status</th>
              <th className="px-4 py-3">Duration</th>
              <th className="px-4 py-3">Trace / Transaction</th>
              <th className="px-4 py-3 text-right">Explorer</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800 text-xs">
            {events.length === 0 ? (
              <tr>
                <td colSpan={6} className="px-4 py-10 text-center text-slate-500">
                  {activeProjectId
                    ? 'Listening for incoming spans... Trigger traffic in your service or demo sandbox.'
                    : 'Select a project to stream live events.'}
                </td>
              </tr>
            ) : (
              events.map((ev, idx) => (
                <tr key={`${ev.eventId}-${idx}`} className="hover:bg-slate-50 dark:hover:bg-slate-800/40">
                  <td className="px-4 py-2.5">
                    <div className="font-semibold">{ev.serviceName}</div>
                    <div className="text-slate-400 font-mono">{ev.operationName}</div>
                    {ev.errorMessage && (
                      <div className="text-red-400 mt-0.5 truncate max-w-md">
                        {ev.errorClass}: {ev.errorMessage}
                      </div>
                    )}
                  </td>
                  <td className="px-4 py-2.5">
                    <span className="px-1.5 py-0.5 rounded bg-slate-800 text-slate-300 font-mono text-[10px]">
                      {ev.eventType}
                    </span>
                    {ev.kafkaTopic && (
                      <span className="ml-1.5 px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-400 font-mono text-[10px]">
                        {ev.kafkaTopic}
                      </span>
                    )}
                  </td>
                  <td className="px-4 py-2.5">
                    <span
                      className={`px-2 py-0.5 rounded font-medium ${
                        ev.status === 'ERROR'
                          ? 'bg-red-500/15 text-red-400'
                          : 'bg-emerald-500/15 text-emerald-400'
                      }`}
                    >
                      {ev.status}
                    </span>
                  </td>
                  <td className="px-4 py-2.5 font-mono">
                    {ev.durationMicros != null ? `${(ev.durationMicros / 1000).toFixed(2)} ms` : '—'}
                  </td>
                  <td className="px-4 py-2.5 font-mono">
                    <div>{ev.transactionId || ev.traceId.slice(0, 16)}</div>
                    <div className="text-[11px] text-slate-500">{ev.traceId}</div>
                  </td>
                  <td className="px-4 py-2.5 text-right">
                    <Link
                      to={`/explorer?projectId=${encodeURIComponent(activeProjectId || '')}&traceId=${encodeURIComponent(ev.traceId)}`}
                      className="inline-flex items-center gap-1 text-brand-500 hover:underline font-medium"
                    >
                      Inspect <ExternalLink className="w-3 h-3" />
                    </Link>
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
