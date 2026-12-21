import http from 'k6/http';
import { check, sleep } from 'k6';

const STAGE1_DURATION = __ENV.K6_STAGE1_DURATION || '30s';
const STAGE2_DURATION = __ENV.K6_STAGE2_DURATION || '1m';
const STAGE3_DURATION = __ENV.K6_STAGE3_DURATION || '30s';
const PEAK_VUS = Number(__ENV.K6_PEAK_VUS || 100);
const RAMP_VUS = Math.max(1, Math.floor(PEAK_VUS / 4));

export const options = {
  stages: [
    { duration: STAGE1_DURATION, target: RAMP_VUS },
    { duration: STAGE2_DURATION, target: PEAK_VUS },
    { duration: STAGE3_DURATION, target: 0 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<25', 'p(99)<50'],
    http_req_failed: ['rate<0.01'],
  },
};

const INGEST_URL = __ENV.FLOWTRACE_INGEST_URL || 'http://localhost:8081/v1/ingest/events/batch';
const API_KEY = __ENV.FLOWTRACE_API_KEY || 'ft_live_replace_me';

function randomHex(len) {
  let out = '';
  const chars = '0123456789abcdef';
  for (let i = 0; i < len; i++) out += chars[Math.floor(Math.random() * 16)];
  return out;
}

export default function () {
  const traceId = randomHex(32);
  const rootSpanId = randomHex(16);
  const childSpanId = randomHex(16);
  const nowMicros = Date.now() * 1000;

  // Intentionally send child before root (out-of-order) and include a duplicate eventId on 5% of iterations
  const dupEventId = Math.random() < 0.05 ? `dup-${traceId}` : `evt-${randomHex(12)}`;

  const payload = JSON.stringify({
    events: [
      {
        schemaVersion: '1.0',
        eventId: `evt-${randomHex(12)}`,
        traceId,
        spanId: childSpanId,
        parentSpanId: rootSpanId,
        transactionId: `TXN-${traceId.slice(0, 8)}`,
        correlationId: `CORR-${traceId.slice(0, 6)}`,
        serviceName: 'trade-service',
        operationName: 'KAFKA_PRODUCE trades.executed',
        spanKind: 'PRODUCER',
        eventType: 'KAFKA',
        status: 'OK',
        startTimeMicros: nowMicros + 15000,
        endTimeMicros: nowMicros + 32000,
        durationMicros: 17000,
        kafkaMetadata: { topic: 'trades.executed', partition: 2, offset: null, consumerGroup: null, retryCount: 0 },
        attributes: { 'messaging.system': 'kafka' },
      },
      {
        schemaVersion: '1.0',
        eventId: dupEventId,
        traceId,
        spanId: rootSpanId,
        parentSpanId: null,
        transactionId: `TXN-${traceId.slice(0, 8)}`,
        correlationId: `CORR-${traceId.slice(0, 6)}`,
        serviceName: 'api-gateway',
        operationName: 'POST /api/v1/trades',
        spanKind: 'SERVER',
        eventType: 'HTTP',
        status: 'OK',
        startTimeMicros: nowMicros,
        endTimeMicros: nowMicros + 45000,
        durationMicros: 45000,
        attributes: { 'http.method': 'POST', 'http.status_code': '200' },
      },
    ],
  });

  const res = http.post(INGEST_URL, payload, {
    headers: {
      'Content-Type': 'application/json',
      'X-FlowTrace-Key': API_KEY,
    },
  });

  check(res, {
    'accepted (202)': (r) => r.status === 202,
  });
  sleep(0.1);
}
