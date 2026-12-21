#!/usr/bin/env bash
set -euo pipefail

API_URL="${FLOWTRACE_API_URL:-http://localhost:8080}"
INGEST_URL="${FLOWTRACE_INGEST_URL:-http://localhost:8081}"
DEMO_EMAIL="${FLOWTRACE_DEMO_EMAIL:-demo@fintech-sandbox.local}"
DEMO_PASSWORD="${FLOWTRACE_DEMO_PASSWORD:-DemoPass123!}"
CH_USER="${CLICKHOUSE_USER:-flowtrace}"
CH_PASSWORD="${CLICKHOUSE_PASSWORD:-flowtrace_ch_dev}"

new_uuid_hex() {
  if command -v uuidgen >/dev/null 2>&1; then
    uuidgen | tr -d '-' | tr '[:upper:]' '[:lower:]'
  elif [ -r /proc/sys/kernel/random/uuid ]; then
    tr -d '-' < /proc/sys/kernel/random/uuid
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import uuid; print(uuid.uuid4().hex)'
  else
    printf '%08x%08x%08x%08x\n' "$(( $(date +%s) ))" "$$" "${RANDOM:-12345}" "$(( $(date +%s) ^ $$ ))"
  fi
}

echo "=== FlowTrace Chaos & Retention Drill ==="

AUTH_JSON=$(curl -sf -X POST "${API_URL}/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d "{\"email\":\"${DEMO_EMAIL}\",\"password\":\"${DEMO_PASSWORD}\"}")
TOKEN=$(printf '%s' "$AUTH_JSON" | jq -r '.accessToken')

PROJECTS_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects")
PROJECT_ID=$(printf '%s' "$PROJECTS_JSON" | jq -r '(.[] | select(.name=="FinTech Checkout Platform") | .id) // .[0].id')

API_KEY="${FLOWTRACE_API_KEY:-}"
if [ -z "$API_KEY" ]; then
  API_KEY=$(curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/api-keys" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d '{"name":"chaos-drill-key"}' | jq -r '.plaintextKey')
fi
echo "[0/3] Authenticated project=${PROJECT_ID}"

send_trace() {
  local trace_id="$1"
  local suffix="$2"
  local schema="${3:-1.0}"
  local now_micros=$(( $(date +%s) * 1000000 ))
  local span_id="${trace_id:0:16}"
  local evt_suffix="${trace_id:0:8}-$(date +%s)"
  curl -sf -X POST "${INGEST_URL}/v1/ingest/events/batch" \
    -H "Content-Type: application/json" \
    -H "X-FlowTrace-Key: ${API_KEY}" \
    -d "{
      \"events\": [{
        \"schemaVersion\": \"${schema}\",
        \"eventId\": \"evt-chaos-${suffix}-${evt_suffix}\",
        \"traceId\": \"${trace_id}\",
        \"spanId\": \"${span_id}\",
        \"parentSpanId\": null,
        \"transactionId\": \"TXN-CHAOS-${suffix}\",
        \"correlationId\": \"CORR-CHAOS-${suffix}\",
        \"serviceName\": \"chaos-drill-service\",
        \"operationName\": \"POST /chaos/${suffix}\",
        \"spanKind\": \"SERVER\",
        \"eventType\": \"HTTP\",
        \"status\": \"OK\",
        \"startTimeMicros\": ${now_micros},
        \"endTimeMicros\": $((now_micros + 12000)),
        \"durationMicros\": 12000,
        \"attributes\": {\"chaos.phase\": \"${suffix}\"}
      }]
    }"
}

wait_for_trace() {
  local trace_id="$1"
  for _ in $(seq 1 25); do
    if resp=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/transactions/${trace_id}" 2>/dev/null); then
      if [ "$(printf '%s' "$resp" | jq '.spans | length')" -gt 0 ]; then
        return 0
      fi
    fi
    sleep 2
  done
  echo "ERROR: Timed out waiting for trace ${trace_id} in ClickHouse" >&2
  exit 1
}

# Drill A
echo "[1/3] Drill A: Kafka broker restart recovery..."
PRE_TRACE_ID=$(new_uuid_hex)
send_trace "$PRE_TRACE_ID" "pre-restart" "1.0" >/dev/null
sleep 2
docker restart flowtrace-kafka >/dev/null
for _ in $(seq 1 30); do
  if [ "$(docker inspect -f '{{.State.Health.Status}}' flowtrace-kafka)" = "healthy" ]; then
    break
  fi
  sleep 2
done
POST_TRACE_ID=$(new_uuid_hex)
for _ in $(seq 1 10); do
  if send_trace "$POST_TRACE_ID" "post-restart" "1.0" >/dev/null; then
    break
  fi
  sleep 2
done
wait_for_trace "$PRE_TRACE_ID"
wait_for_trace "$POST_TRACE_ID"
echo "  PASS: Both pre-restart (${PRE_TRACE_ID}) and post-restart (${POST_TRACE_ID}) traces verified."

# Drill B
echo "[2/3] Drill B: DLQ injection + tenant-scoped idempotent replay + audit log..."
DLQ_TRACE_ID=$(new_uuid_hex)
DLQ_RESP=$(send_trace "$DLQ_TRACE_ID" "dlq" "0.9")
[ "$(printf '%s' "$DLQ_RESP" | jq -r '.rejected')" = "1" ]

DLQ_ID=""
for _ in $(seq 1 15); do
  DLQ_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/kafka/dlq" 2>/dev/null || echo "[]")
  DLQ_ID=$(printf '%s' "$DLQ_JSON" | jq -r --arg t "$DLQ_TRACE_ID" '.[] | select(.rawPayload | contains($t)) | .dlqId' | head -n1)
  if [ -n "$DLQ_ID" ]; then
    break
  fi
  sleep 2
done
[ -n "$DLQ_ID" ]

REPLAY1=$(curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/kafka/dlq/replay" \
  -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d "{\"dlqIds\":[\"${DLQ_ID}\"]}")
[ "$(printf '%s' "$REPLAY1" | jq -r '.replayedCount')" = "1" ]

REPLAY2=$(curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/kafka/dlq/replay" \
  -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d "{\"dlqIds\":[\"${DLQ_ID}\"]}")
[ "$(printf '%s' "$REPLAY2" | jq -r '.replayedCount')" = "0" ]
[ "$(printf '%s' "$REPLAY2" | jq -r '.skippedCount')" -ge 1 ]

wait_for_trace "$DLQ_TRACE_ID"
AUDIT_HIT=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/enterprise/audit-logs?size=25" | jq '[.content[] | select(.action=="DLQ_REPLAYED")] | length')
[ "$AUDIT_HIT" -ge 1 ]
echo "  PASS: DLQ replay idempotency, ClickHouse landing, and DLQ_REPLAYED audit log verified."

# Drill C
echo "[3/3] Drill C: ClickHouse TTL retention rule verification..."
DDL_EVENTS=$(docker exec flowtrace-clickhouse clickhouse-client --user "$CH_USER" --password "$CH_PASSWORD" --query "SHOW CREATE TABLE flowtrace.flowtrace_events")
DDL_LAG=$(docker exec flowtrace-clickhouse clickhouse-client --user "$CH_USER" --password "$CH_PASSWORD" --query "SHOW CREATE TABLE flowtrace.flowtrace_kafka_lag_metrics")
printf '%s' "$DDL_EVENTS" | grep -Eq 'TTL toDateTime\(start_time\) \+ (toIntervalDay\(90\)|INTERVAL 90 DAY)'
printf '%s' "$DDL_LAG" | grep -Eq 'TTL toDateTime\(recorded_at\) \+ (toIntervalDay\(30\)|INTERVAL 30 DAY)'
echo "  PASS: ClickHouse TTL rules verified (90d events, 30d lag)."
echo "ALL CHAOS DRILLS PASSED."
