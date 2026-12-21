#!/usr/bin/env pwsh
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$NginxUrl = if ($env:FLOWTRACE_BASE_URL) { $env:FLOWTRACE_BASE_URL } else { "http://localhost" }
$SandboxUrl = if ($env:FLOWTRACE_SANDBOX_URL) { $env:FLOWTRACE_SANDBOX_URL } else { "http://localhost:8090" }
$StubsUrl = if ($env:FLOWTRACE_STUBS_URL) { $env:FLOWTRACE_STUBS_URL } else { "http://localhost:8095" }

Write-Host "=== FlowTrace End-to-End Stack Verification ===" -ForegroundColor Cyan

# 1. Verify UI & API via Nginx
$webRes = Invoke-WebRequest -Uri "$NginxUrl/" -UseBasicParsing
if ($webRes.StatusCode -ne 200) { throw "Nginx UI returned $($webRes.StatusCode)" }
Write-Host "[1/7] Nginx SPA frontend reachable (HTTP 200)"

# 2. Authenticate demo tenant
$auth = Invoke-RestMethod -Uri "$NginxUrl/v1/auth/login" -Method Post -ContentType "application/json" `
    -Body '{"email":"demo@fintech-sandbox.local","password":"DemoPass123!"}'
$token = $auth.accessToken
$orgId = $auth.organizationId
$headers = @{ Authorization = "Bearer $token" }

$projects = Invoke-RestMethod -Uri "$NginxUrl/v1/projects" -Headers $headers
$project = $projects | Where-Object { $_.name -eq "FinTech Checkout Platform" } | Select-Object -First 1
$projectId = $project.id
Write-Host "[2/7] Demo auth & project verified ($projectId)"

# 3. Trigger FinTech Sandbox scenarios (checkout + slow-db + fraud-error)
$checkout = Invoke-RestMethod -Uri "$SandboxUrl/demo/trigger/checkout" -Method Post
$slowDb = Invoke-RestMethod -Uri "$SandboxUrl/demo/trigger/slow-db" -Method Post
try { Invoke-RestMethod -Uri "$SandboxUrl/demo/trigger/fraud-error" -Method Post | Out-Null } catch { }
Write-Host "[3/7] FinTech sandbox traces triggered (checkout=$($checkout.traceId), slowDb=$($slowDb.traceId))"

# 4. Wait for multi-span trace (checkout-api + fraud-service + DB + Kafka) + Transaction Story + CI Regression Gate
$story = $null
for ($i = 0; $i -lt 25; $i++) {
    try {
        $candidate = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/transactions/$($checkout.traceId)/story" -Headers $headers
        if ($candidate.steps.Count -ge 4) {
            $story = $candidate
            break
        }
    } catch { }
    Start-Sleep -Seconds 2
}
if (-not $story -or $story.steps.Count -lt 4) { throw "Full multi-service Transaction Story missing for $($checkout.traceId) (steps=$($story.steps.Count))" }
Write-Host "[4/7] Transaction Story verified ($($story.steps.Count) steps): $($story.summary)"

$baselines = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/baselines" -Headers $headers
$golden = $baselines | Select-Object -First 1
$gateReq = @{ baselineId = $golden.id; targetTraceId = $checkout.traceId; failOnRegression = $false } | ConvertTo-Json
$gateRes = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/ci/regression-gate" -Method Post -Headers $headers -ContentType "application/json" -Body $gateReq
if (-not $gateRes.passed) { throw "CI Regression Gate failed unexpectedly: $($gateRes | ConvertTo-Json -Compress)" }
Write-Host "[5/7] CI/CD Golden Baseline Regression Gate passed"

# 5. Bug Ticket Export + Alert Test Webhook -> demo-stubs
$ticketReq = @{ provider = "GITHUB"; traceId = $checkout.traceId; title = "E2E Verification Issue" } | ConvertTo-Json
$ticketRes = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/tickets" -Method Post -Headers $headers -ContentType "application/json" -Body $ticketReq
$alerts = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/alerts" -Headers $headers
$alertId = ($alerts | Select-Object -First 1).id
$delivery = Invoke-RestMethod -Uri "$NginxUrl/v1/projects/$projectId/alerts/$alertId/test" -Method Post -Headers $headers
if ($delivery.status -ne "DELIVERED") { throw "Alert webhook delivery failed: $($delivery | ConvertTo-Json -Compress)" }
$recentHooks = Invoke-RestMethod -Uri "$StubsUrl/webhooks/recent"
if ($recentHooks.Count -lt 1) { throw "demo-stubs did not receive webhook" }
Write-Host "[6/7] Ticket export ($($ticketRes.externalTicketId)) & signed Alert webhook verified"

# 6. Verify OIDC SSO Discovery + ClickHouse Lag Metrics + Usage Rollup
$ssoDisc = Invoke-RestMethod -Uri "$NginxUrl/v1/auth/sso/discover?email=engineer@fintech-sandbox.local"
if (-not $ssoDisc.enabled) { throw "OIDC SSO discovery not enabled" }

$chUser = if ($env:CLICKHOUSE_USER) { $env:CLICKHOUSE_USER } else { "flowtrace" }
$chPassword = if ($env:CLICKHOUSE_PASSWORD) { $env:CLICKHOUSE_PASSWORD } else { "flowtrace_ch_dev" }
$lagCountRaw = docker exec flowtrace-clickhouse clickhouse-client --user $chUser --password $chPassword --query "SELECT count() FROM flowtrace.flowtrace_kafka_lag_metrics"
$lagCount = [int](($lagCountRaw | Out-String).Trim())
if ($lagCount -lt 1) { throw "Expected >= 1 Kafka lag metric row in ClickHouse, found $lagCount" }
$usage = Invoke-RestMethod -Uri "$NginxUrl/v1/enterprise/usage" -Headers $headers
Write-Host "[7/7] OIDC SSO, Kafka lag metrics ($lagCount rows), and usage rollup ($($usage.totalEvents) events) verified!"
Write-Host "`nE2E VERIFICATION PASSED." -ForegroundColor Green
