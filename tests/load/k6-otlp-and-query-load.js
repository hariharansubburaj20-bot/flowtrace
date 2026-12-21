import http from 'k6/http';
import { check, sleep } from 'k6';

const PEAK_VUS = Number(__ENV.K6_PEAK_VUS || 20);
const HOLD_DURATION = __ENV.K6_HOLD_DURATION || '30s';

export const options = {
  stages: [
    { duration: '10s', target: Math.max(1, Math.floor(PEAK_VUS / 2)) },
    { duration: HOLD_DURATION, target: PEAK_VUS },
    { duration: '10s', target: 0 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<250', 'p(99)<500'],
    http_req_failed: ['rate<0.01'],
  },
};

const OTLP_URL = __ENV.FLOWTRACE_OTLP_URL || 'http://flowtrace-ingestion:8081/v1/otlp/v1/traces';
const API_BASE = __ENV.FLOWTRACE_API_URL || 'http://flowtrace-api:8080';
const API_KEY = __ENV.FLOWTRACE_API_KEY || 'ft_live_replace_me';
const JWT_TOKEN = __ENV.FLOWTRACE_JWT_TOKEN || '';
const PROJECT_ID = __ENV.FLOWTRACE_PROJECT_ID || '';

function randomHex(len) {
  let out = '';
  const chars = '0123456789abcdef';
  for (let i = 0; i < len; i++) out += chars[Math.floor(Math.random() * 16)];
  return out;
}

export default function () {
  const traceId = randomHex(32);
  const spanId = randomHex(16);
  const startNanos = String(Date.now() * 1000000);
  const endNanos = String((Date.now() + 18) * 1000000);

  const otlpPayload = JSON.stringify({
    resourceSpans: [
      {
        resource: {
          attributes: [
            { key: 'service.name', value: { stringValue: 'otlp-load-service' } },
            { key: 'service.version', value: { stringValue: 'v1.0.0' } },
          ],
        },
        scopeSpans: [
          {
            scope: { name: 'k6-otlp-load', version: '1.0.0' },
            spans: [
              {
                traceId,
                spanId,
                name: 'POST /internal/risk/evaluate',
                kind: 2,
                startTimeUnixNano: startNanos,
                endTimeUnixNano: endNanos,
                attributes: [
                  { key: 'http.method', value: { stringValue: 'POST' } },
                  { key: 'flowtrace.transaction_id', value: { stringValue: `TXN-OTLP-${traceId.slice(0, 6)}` } },
                ],
                status: { code: 1 },
              },
            ],
          },
        ],
      },
    ],
  });

  const otlpRes = http.post(OTLP_URL, otlpPayload, {
    headers: {
      'Content-Type': 'application/json',
      'X-FlowTrace-Key': API_KEY,
    },
  });

  check(otlpRes, {
    'otlp accepted (200)': (r) => r.status === 200,
  });

  if (JWT_TOKEN && PROJECT_ID) {
    const queryRes = http.get(`${API_BASE}/v1/projects/${PROJECT_ID}/transactions?size=10`, {
      headers: {
        Authorization: `Bearer ${JWT_TOKEN}`,
      },
    });
    check(queryRes, {
      'transactions query (200)': (r) => r.status === 200,
    });
  }

  sleep(0.2);
}
