#!/usr/bin/env bash
set -euo pipefail

NGINX_URL="${FLOWTRACE_BASE_URL:-http://localhost}"
SANDBOX_URL="${FLOWTRACE_SANDBOX_URL:-http://localhost:8090}"
STUBS_URL="${FLOWTRACE_STUBS_URL:-http://localhost:8095}"

echo "=== FlowTrace End-to-End Stack Verification ==="

curl -sf "${NGINX_URL}/" >/dev/null
echo "[1/7] Nginx SPA frontend reachable"

TOKEN=$(curl -sf -X POST "${NGINX_URL}/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d '{"email":"demo@fintech-sandbox.local","password":"DemoPass123!"}' | jq -r '.accessToken')
PROJECT_ID=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${NGINX_URL}/v1/projects" | jq -r '.[] | select(.name=="FinTech Checkout Platform") | .id')
echo "[2/7] Demo auth & project verified (${PROJECT_ID})"

CHECKOUT_TRACE=$(curl -sf -X POST "${SANDBOX_URL}/demo/trigger/checkout" | jq -r '.traceId')
curl -sf -X POST "${SANDBOX_URL}/demo/trigger/slow-db" >/dev/null
curl -s -o /dev/null -X POST "${SANDBOX_URL}/demo/trigger/fraud-error" || true
echo "[3/7] FinTech sandbox traces triggered (${CHECKOUT_TRACE})"

for _ in $(seq 1 25); do
  if STORY=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${NGINX_URL}/v1/projects/${PROJECT_ID}/transactions/${CHECKOUT_TRACE}/story" 2>/dev/null); then
    if [ "$(printf '%s' "$STORY" | jq '.steps | length')" -ge 4 ]; then
      break
    fi
  fi
  sleep 2
done
[ "$(printf '%s' "$STORY" | jq '.steps | length')" -ge 4 ]
echo "[4/7] Transaction Story verified"

BASELINE_ID=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${NGINX_URL}/v1/projects/${PROJECT_ID}/baselines" | jq -r '.[0].id')
GATE_PASS=$(curl -sf -X POST "${NGINX_URL}/v1/projects/${PROJECT_ID}/ci/regression-gate" \
  -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d "{\"baselineId\":\"${BASELINE_ID}\",\"targetTraceId\":\"${CHECKOUT_TRACE}\",\"failOnRegression\":false}" | jq -r '.passed')
[ "$GATE_PASS" = "true" ]
echo "[5/7] CI/CD Golden Baseline Regression Gate passed"

curl -sf -X POST "${NGINX_URL}/v1/projects/${PROJECT_ID}/tickets" \
  -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d "{\"provider\":\"GITHUB\",\"traceId\":\"${CHECKOUT_TRACE}\",\"title\":\"E2E Verification Issue\"}" >/dev/null
ALERT_ID=$(curl -sf -H "Authorization: Bearer ${TOKEN}" "${NGINX_URL}/v1/projects/${PROJECT_ID}/alerts" | jq -r '.[0].id')
DELIVERY_STATUS=$(curl -sf -X POST "${NGINX_URL}/v1/projects/${PROJECT_ID}/alerts/${ALERT_ID}/test" \
  -H "Authorization: Bearer ${TOKEN}" | jq -r '.status')
[ "$DELIVERY_STATUS" = "DELIVERED" ]
[ "$(curl -sf "${STUBS_URL}/webhooks/recent" | jq 'length')" -ge 1 ]
echo "[6/7] Ticket export & signed Alert webhook verified"

[ "$(curl -sf "${NGINX_URL}/v1/auth/sso/discover?email=engineer@fintech-sandbox.local" | jq -r '.enabled')" = "true" ]
LAG_COUNT=$(docker exec flowtrace-clickhouse clickhouse-client --user flowtrace --password flowtrace_ch_dev --query "SELECT count() FROM flowtrace.flowtrace_kafka_lag_metrics")
[ "$LAG_COUNT" -ge 1 ]
echo "[7/7] OIDC SSO & Kafka lag metrics (${LAG_COUNT} rows) verified"
echo "E2E VERIFICATION PASSED."
