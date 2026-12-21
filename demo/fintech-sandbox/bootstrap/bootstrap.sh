#!/bin/sh
set -eu

API_URL="${FLOWTRACE_API_URL:-http://flowtrace-api:8080}"
INGEST_URL="${FLOWTRACE_INGEST_URL:-http://flowtrace-ingestion:8081}"
STUBS_URL="${DEMO_STUBS_URL:-http://demo-stubs:8095}"
ENV_FILE="${BOOTSTRAP_ENV_FILE:-/bootstrap/demo.env}"

DEMO_EMAIL="${FLOWTRACE_DEMO_EMAIL:-demo@fintech-sandbox.local}"
DEMO_PASSWORD="${FLOWTRACE_DEMO_PASSWORD:-DemoPass123!}"
DEMO_FULLNAME="${FLOWTRACE_DEMO_FULLNAME:-FinTech Demo Owner}"
DEMO_ORG_NAME="${FLOWTRACE_DEMO_ORG_NAME:-FinTech Demo Corp}"
DEMO_PROJECT_NAME="${FLOWTRACE_DEMO_PROJECT_NAME:-FinTech Checkout Platform}"

echo "[demo-bootstrap] Waiting for FlowTrace API at ${API_URL}/actuator/health..."
until curl -sf "${API_URL}/actuator/health" >/dev/null; do
  sleep 2
done

echo "[demo-bootstrap] Waiting for FlowTrace Ingestion at ${INGEST_URL}/actuator/health..."
until curl -sf "${INGEST_URL}/actuator/health" >/dev/null; do
  sleep 2
done

echo "[demo-bootstrap] Waiting for demo-stubs at ${STUBS_URL}/health..."
until curl -sf "${STUBS_URL}/health" >/dev/null; do
  sleep 2
done

# 1. Register or login demo user
REG_RESP=$(curl -s -w "\n%{http_code}" -X POST "${API_URL}/v1/auth/register" \
  -H "Content-Type: application/json" \
  -d "{\"email\":\"${DEMO_EMAIL}\",\"password\":\"${DEMO_PASSWORD}\",\"fullName\":\"${DEMO_FULLNAME}\",\"organizationName\":\"${DEMO_ORG_NAME}\"}")
REG_CODE=$(printf '%s' "$REG_RESP" | tail -n1)
REG_BODY=$(printf '%s' "$REG_RESP" | sed '$d')

if [ "$REG_CODE" = "201" ] || [ "$REG_CODE" = "200" ]; then
  AUTH_JSON="$REG_BODY"
  echo "[demo-bootstrap] Registered demo user ${DEMO_EMAIL}"
else
  echo "[demo-bootstrap] Register returned ${REG_CODE}; logging in..."
  AUTH_JSON=$(curl -sf -X POST "${API_URL}/v1/auth/login" \
    -H "Content-Type: application/json" \
    -d "{\"email\":\"${DEMO_EMAIL}\",\"password\":\"${DEMO_PASSWORD}\"}")
fi

TOKEN=$(printf '%s' "$AUTH_JSON" | jq -r '.accessToken')
ORG_ID=$(printf '%s' "$AUTH_JSON" | jq -r '.organizationId')

if [ -z "$TOKEN" ] || [ "$TOKEN" = "null" ]; then
  echo "[demo-bootstrap] ERROR: Failed to obtain accessToken: $AUTH_JSON"
  exit 1
fi

# 2. Ensure FinTech Checkout Platform project exists
PROJECTS_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects")
PROJECT_ID=$(printf '%s' "$PROJECTS_JSON" | jq -r --arg name "$DEMO_PROJECT_NAME" '.[] | select(.name==$name) | .id' | head -n1)

if [ -z "$PROJECT_ID" ] || [ "$PROJECT_ID" = "null" ]; then
  PROJ_CREATED=$(curl -sf -X POST "${API_URL}/v1/projects" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d "{\"name\":\"${DEMO_PROJECT_NAME}\",\"environment\":\"PRODUCTION\",\"retentionDays\":30}")
  PROJECT_ID=$(printf '%s' "$PROJ_CREATED" | jq -r '.id')
  echo "[demo-bootstrap] Created project ${DEMO_PROJECT_NAME} (${PROJECT_ID})"
else
  echo "[demo-bootstrap] Reusing existing project ${DEMO_PROJECT_NAME} (${PROJECT_ID})"
fi

# 3. Reuse existing API key in ENV_FILE if still valid, else mint a new one
API_KEY=""
if [ -f "$ENV_FILE" ]; then
  EXISTING_KEY=$(grep '^FLOWTRACE_API_KEY=' "$ENV_FILE" | head -n1 | cut -d'=' -f2- || true)
  if [ -n "$EXISTING_KEY" ]; then
    CHECK_STATUS=$(curl -s -o /dev/null -w "%{http_code}" -X POST "${INGEST_URL}/v1/ingest/events/batch" \
      -H "Content-Type: application/json" \
      -H "X-FlowTrace-Key: ${EXISTING_KEY}" \
      -d '{"events":[]}')
    # Empty events returns 400 (EMPTY_BATCH) only AFTER or BEFORE auth; IngestionController checks empty batch first, so use OTLP empty check or check prefix in api-keys
    KEY_PREFIX=$(printf '%s' "$EXISTING_KEY" | cut -c1-14)
    MATCH_ACTIVE=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/api-keys" | jq -r --arg p "$KEY_PREFIX" '.[] | select(.keyPrefix==$p and .active==true) | .id' | head -n1)
    if [ -n "$MATCH_ACTIVE" ]; then
      API_KEY="$EXISTING_KEY"
      echo "[demo-bootstrap] Reusing active API key (${KEY_PREFIX}...)"
    fi
  fi
fi

if [ -z "$API_KEY" ]; then
  KEY_JSON=$(curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/api-keys" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d '{"name":"fintech-sandbox-key"}')
  API_KEY=$(printf '%s' "$KEY_JSON" | jq -r '.plaintextKey')
  echo "[demo-bootstrap] Generated new API key for FinTech sandbox"
fi

# 4. Seed project_kafka_mappings
curl -s -o /dev/null -X POST "${API_URL}/v1/projects/${PROJECT_ID}/kafka/mappings" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"consumerGroup":"fintech-payment-processor","topicPattern":"fintech.*"}' || true

# 5. Seed Release Marker
RELEASES_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/releases")
if [ "$(printf '%s' "$RELEASES_JSON" | jq 'length')" = "0" ]; then
  curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/releases" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d '{
      "serviceName": "checkout-api",
      "version": "v2.4.0",
      "commitSha": "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
      "branch": "main",
      "repositoryUrl": "https://github.com/fintech-org/checkout-platform",
      "sourceRoot": "demo/fintech-sandbox/src/main/java",
      "deployedBy": "demo-bootstrap"
    }' >/dev/null
  echo "[demo-bootstrap] Seeded release marker v2.4.0"
fi

# 6. Seed Golden Baseline + baseline trace
BASELINES_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/baselines")
if [ "$(printf '%s' "$BASELINES_JSON" | jq 'length')" = "0" ]; then
  NOW_MICROS=$(($(date +%s) * 1000000))
  BASELINE_TRACE_ID="0000000000000000000000000000d330"
  curl -sf -X POST "${INGEST_URL}/v1/ingest/events/batch" \
    -H "Content-Type: application/json" \
    -H "X-FlowTrace-Key: ${API_KEY}" \
    -d "{
      \"events\": [
        {
          \"schemaVersion\": \"1.0\",
          \"eventId\": \"evt-baseline-root-1\",
          \"traceId\": \"${BASELINE_TRACE_ID}\",
          \"spanId\": \"1000000000000001\",
          \"parentSpanId\": null,
          \"transactionId\": \"TXN-BASELINE-001\",
          \"correlationId\": \"CORR-BASELINE-001\",
          \"serviceName\": \"checkout-api\",
          \"operationName\": \"POST /demo/trigger/checkout\",
          \"spanKind\": \"SERVER\",
          \"eventType\": \"HTTP\",
          \"status\": \"OK\",
          \"startTimeMicros\": ${NOW_MICROS},
          \"endTimeMicros\": $((NOW_MICROS + 48000)),
          \"durationMicros\": 48000,
          \"attributes\": {\"http.method\": \"POST\", \"http.status_code\": \"200\", \"service.version\": \"v2.4.0\"}
        },
        {
          \"schemaVersion\": \"1.0\",
          \"eventId\": \"evt-baseline-db-1\",
          \"traceId\": \"${BASELINE_TRACE_ID}\",
          \"spanId\": \"1000000000000002\",
          \"parentSpanId\": \"1000000000000001\",
          \"transactionId\": \"TXN-BASELINE-001\",
          \"correlationId\": \"CORR-BASELINE-001\",
          \"serviceName\": \"checkout-api\",
          \"operationName\": \"SELECT accounts\",
          \"spanKind\": \"CLIENT\",
          \"eventType\": \"DB\",
          \"status\": \"OK\",
          \"startTimeMicros\": $((NOW_MICROS + 5000)),
          \"endTimeMicros\": $((NOW_MICROS + 18000)),
          \"durationMicros\": 13000,
          \"attributes\": {\"db.system\": \"h2\", \"db.statement\": \"SELECT id, balance_cents FROM accounts WHERE account_id = ?\"}
        }
      ]
    }" >/dev/null

  curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/baselines" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d "{
      \"name\": \"checkout-golden\",
      \"serviceName\": \"checkout-api\",
      \"operationName\": \"POST /demo/trigger/checkout\",
      \"baselineTraceId\": \"${BASELINE_TRACE_ID}\",
      \"maxDurationMicros\": 250000,
      \"p95ThresholdMs\": 250.0,
      \"assertions\": [
        {\"type\": \"SPAN_EXISTS\", \"serviceName\": \"checkout-api\", \"operationName\": \"POST /demo/trigger/checkout\"},
        {\"type\": \"STATUS_EQUALS\", \"serviceName\": \"checkout-api\", \"operationName\": \"POST /demo/trigger/checkout\", \"expected\": \"OK\"},
        {\"type\": \"MAX_DURATION_MS\", \"serviceName\": \"checkout-api\", \"operationName\": \"POST /demo/trigger/checkout\", \"maxDurationMs\": 500.0}
      ]
    }" >/dev/null
  echo "[demo-bootstrap] Seeded Golden Baseline checkout-golden"
fi

# 7. Seed Alert Rule pointing to demo-stubs webhook sink
ALERTS_JSON=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${API_URL}/v1/projects/${PROJECT_ID}/alerts")
if [ "$(printf '%s' "$ALERTS_JSON" | jq 'length')" = "0" ]; then
  curl -sf -X POST "${API_URL}/v1/projects/${PROJECT_ID}/alerts" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/json" \
    -d "{
      \"name\": \"Checkout High Error Rate\",
      \"metricType\": \"ERROR_RATE_PCT\",
      \"thresholdValue\": 5.0,
      \"windowMinutes\": 5,
      \"webhookUrl\": \"${STUBS_URL}/webhooks/incident\",
      \"webhookSecret\": \"demo-webhook-secret-2026\",
      \"webhookFormat\": \"GENERIC\",
      \"enabled\": true
    }" >/dev/null
  echo "[demo-bootstrap] Seeded Alert Rule -> ${STUBS_URL}/webhooks/incident"
fi

# 8. Configure GitHub Issue Tracker stub
curl -sf -X PUT "${API_URL}/v1/projects/${PROJECT_ID}/integrations/issue-trackers" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d "{
    \"provider\": \"GITHUB\",
    \"baseUrl\": \"${STUBS_URL}/github\",
    \"projectOrRepoKey\": \"fintech-org/checkout-platform\",
    \"authToken\": \"ghp_demo_stub_token_2026\",
    \"enabled\": true
  }" >/dev/null

# 9. Configure OIDC SSO against demo-stubs
curl -sf -X PUT "${API_URL}/v1/orgs/${ORG_ID}/sso" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d "{
    \"providerType\": \"OIDC\",
    \"emailDomain\": \"fintech-sandbox.local\",
    \"issuerUrl\": \"${STUBS_URL}\",
    \"ssoLoginUrl\": \"http://localhost:8095/oauth/authorize\",
    \"tokenOrAcsUrl\": \"${STUBS_URL}/oauth/token\",
    \"jwksOrCertPem\": \"${STUBS_URL}/.well-known/jwks.json\",
    \"clientId\": \"flowtrace-demo-client\",
    \"clientSecret\": \"flowtrace-demo-secret\",
    \"defaultRole\": \"ENGINEER\",
    \"enabled\": true
  }" >/dev/null

# 10. Write shared /bootstrap/demo.env
mkdir -p "$(dirname "$ENV_FILE")"
cat > "${ENV_FILE}" <<EOF
FLOWTRACE_API_KEY=${API_KEY}
FLOWTRACE_PROJECT_ID=${PROJECT_ID}
FLOWTRACE_ORG_ID=${ORG_ID}
FLOWTRACE_DEMO_EMAIL=${DEMO_EMAIL}
FLOWTRACE_DEMO_PASSWORD=${DEMO_PASSWORD}
EOF

echo "[demo-bootstrap] Bootstrap complete. Wrote ${ENV_FILE} (project=${PROJECT_ID})."
