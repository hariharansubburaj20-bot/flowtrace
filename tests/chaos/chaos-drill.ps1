#!/usr/bin/env pwsh
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$ApiUrl = if ($env:FLOWTRACE_API_URL) { $env:FLOWTRACE_API_URL } else { "http://localhost:8080" }
$IngestUrl = if ($env:FLOWTRACE_INGEST_URL) { $env:FLOWTRACE_INGEST_URL } else { "http://localhost:8081" }
$DemoEmail = if ($env:FLOWTRACE_DEMO_EMAIL) { $env:FLOWTRACE_DEMO_EMAIL } else { "demo@fintech-sandbox.local" }
$DemoPassword = if ($env:FLOWTRACE_DEMO_PASSWORD) { $env:FLOWTRACE_DEMO_PASSWORD } else { "DemoPass123!" }

Write-Host "=== FlowTrace Chaos & Retention Drill ===" -ForegroundColor Cyan

# 0. Obtain JWT & Demo API Key
$loginBody = @{ email = $DemoEmail; password = $DemoPassword } | ConvertTo-Json
$auth = Invoke-RestMethod -Uri "$ApiUrl/v1/auth/login" -Method Post -ContentType "application/json" -Body $loginBody
$token = $auth.accessToken
$headers = @{ Authorization = "Bearer $token" }

$projects = Invoke-RestMethod -Uri "$ApiUrl/v1/projects" -Headers $headers
$project = $projects | Where-Object { $_.name -eq "FinTech Checkout Platform" } | Select-Object -First 1
if (-not $project) {
    $project = $projects | Select-Object -First 1
}
$projectId = $project.id

$apiKey = $env:FLOWTRACE_API_KEY
if (-not $apiKey) {
    $keyResp = Invoke-RestMethod -Uri "$ApiUrl/v1/projects/$projectId/api-keys" -Method Post -Headers $headers -ContentType "application/json" -Body '{"name":"chaos-drill-key"}'
    $apiKey = $keyResp.plaintextKey
}
Write-Host "[0/3] Authenticated project=$projectId"

function Send-TestTrace([string]$traceId, [string]$suffix) {
    $nowMicros = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() * 1000
    $spanId = $traceId.Substring(0, 16)
    $body = @{
        events = @(
            @{
                schemaVersion = "1.0"
                eventId = "evt-chaos-$suffix-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
                traceId = $traceId
                spanId = $spanId
                parentSpanId = $null
                transactionId = "TXN-CHAOS-$suffix"
                correlationId = "CORR-CHAOS-$suffix"
                serviceName = "chaos-drill-service"
                operationName = "POST /chaos/$suffix"
                spanKind = "SERVER"
                eventType = "HTTP"
                status = "OK"
                startTimeMicros = $nowMicros
                endTimeMicros = ($nowMicros + 12000)
                durationMicros = 12000
                attributes = @{ "chaos.phase" = $suffix }
            }
        )
    } | ConvertTo-Json -Depth 6

    return Invoke-RestMethod -Uri "$IngestUrl/v1/ingest/events/batch" -Method Post -ContentType "application/json" -Headers @{ "X-FlowTrace-Key" = $apiKey } -Body $body
}

function Wait-ForTrace([string]$traceId, [int]$timeoutSeconds = 45) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $detail = Invoke-RestMethod -Uri "$ApiUrl/v1/projects/$projectId/transactions/$traceId" -Headers $headers
            if ($detail -and $detail.spans -and $detail.spans.Count -gt 0) {
                return $detail
            }
        } catch {
            Start-Sleep -Seconds 2
            continue
        }
        Start-Sleep -Seconds 2
    }
    throw "Timed out waiting for trace $traceId in ClickHouse"
}

# --- Drill (a): Kafka Broker Restart Recovery ---
Write-Host "`n[1/3] Drill A: Kafka broker restart recovery without losing acknowledged traces..." -ForegroundColor Yellow
$preTraceId = [Guid]::NewGuid().ToString('N')
$preAck = Send-TestTrace -traceId $preTraceId -suffix "pre-restart"
if ($preAck.accepted -ne 1) { throw "Expected pre-restart accepted=1, got $($preAck | ConvertTo-Json -Compress)" }
Write-Host "  Pre-restart trace acknowledged: $preTraceId"

# Ensure pre-restart trace is consumed or in flight before restarting Kafka
Start-Sleep -Seconds 2
Write-Host "  Restarting container flowtrace-kafka..."
docker restart flowtrace-kafka | Out-Null

$kafkaReady = $false
for ($i = 0; $i -lt 30; $i++) {
    $health = docker inspect -f '{{.State.Health.Status}}' flowtrace-kafka 2>$null
    if ($health -eq 'healthy') {
        $kafkaReady = $true
        break
    }
    Start-Sleep -Seconds 2
}
if (-not $kafkaReady) { throw "flowtrace-kafka failed to become healthy after restart" }
Write-Host "  flowtrace-kafka is healthy again."

# Wait briefly for ingestion/processor producers/consumers to reconnect cleanly, then send post-restart trace
$postTraceId = [Guid]::NewGuid().ToString('N')
$postSent = $false
for ($attempt = 1; $attempt -le 10; $attempt++) {
    try {
        $postAck = Send-TestTrace -traceId $postTraceId -suffix "post-restart"
        if ($postAck.accepted -eq 1) {
            $postSent = $true
            break
        }
    } catch {
        Start-Sleep -Seconds 2
    }
}
if (-not $postSent) { throw "Failed to ingest post-restart trace after Kafka recovery" }
Write-Host "  Post-restart trace acknowledged: $postTraceId"

$preDetail = Wait-ForTrace -traceId $preTraceId -timeoutSeconds 45
$postDetail = Wait-ForTrace -traceId $postTraceId -timeoutSeconds 45
Write-Host "  PASS: Both pre-restart ($($preDetail.spans.Count) spans) and post-restart ($($postDetail.spans.Count) spans) traces recovered in ClickHouse." -ForegroundColor Green

# --- Drill (b): DLQ Injection + Tenant-Scoped Auditable Replay ---
Write-Host "`n[2/3] Drill B: DLQ injection + tenant-scoped idempotent replay + audit log..." -ForegroundColor Yellow
$dlqTraceId = [Guid]::NewGuid().ToString('N')
$dlqSpanId = $dlqTraceId.Substring(0, 16)
$nowMicros = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() * 1000
$dlqPayload = @{
    events = @(
        @{
            schemaVersion = "0.9"
            eventId = "evt-chaos-dlq-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
            traceId = $dlqTraceId
            spanId = $dlqSpanId
            parentSpanId = $null
            transactionId = "TXN-CHAOS-DLQ"
            correlationId = "CORR-CHAOS-DLQ"
            serviceName = "chaos-dlq-service"
            operationName = "POST /chaos/dlq"
            spanKind = "SERVER"
            eventType = "HTTP"
            status = "OK"
            startTimeMicros = $nowMicros
            endTimeMicros = ($nowMicros + 15000)
            durationMicros = 15000
            attributes = @{ "chaos.dlq" = "true" }
        }
    )
} | ConvertTo-Json -Depth 6

$dlqIngest = Invoke-RestMethod -Uri "$IngestUrl/v1/ingest/events/batch" -Method Post -ContentType "application/json" -Headers @{ "X-FlowTrace-Key" = $apiKey } -Body $dlqPayload
if ($dlqIngest.rejected -ne 1) { throw "Expected rejected=1 for DLQ poison payload, got $($dlqIngest | ConvertTo-Json -Compress)" }
Write-Host "  Injected DLQ payload for traceId=$dlqTraceId (rejected=1)."

$dlqItem = $null
for ($i = 0; $i -lt 15; $i++) {
    try {
        $dlqList = Invoke-RestMethod -Uri "$ApiUrl/v1/projects/$projectId/kafka/dlq" -Headers $headers
        $dlqItem = $dlqList | Where-Object { $_.rawPayload -match $dlqTraceId } | Select-Object -First 1
        if ($dlqItem) { break }
    } catch {
        # Transient 503 possible while Kafka DLQ topic metadata warms up right after broker restart
    }
    Start-Sleep -Seconds 2
}
if (-not $dlqItem) { throw "Injected DLQ message did not appear in GET /kafka/dlq" }
Write-Host "  Found DLQ record dlqId=$($dlqItem.dlqId) reason=$($dlqItem.reason)"

$replayBody = @{ dlqIds = @($dlqItem.dlqId) } | ConvertTo-Json
$replay1 = Invoke-RestMethod -Uri "$ApiUrl/v1/projects/$projectId/kafka/dlq/replay" -Method Post -Headers $headers -ContentType "application/json" -Body $replayBody
if ($replay1.replayedCount -ne 1 -or $replay1.failedCount -ne 0) {
    throw "Expected replayedCount=1, failedCount=0; got $($replay1 | ConvertTo-Json -Compress)"
}
Write-Host "  First replay succeeded: $($replay1 | ConvertTo-Json -Compress)"

$replay2 = Invoke-RestMethod -Uri "$ApiUrl/v1/projects/$projectId/kafka/dlq/replay" -Method Post -Headers $headers -ContentType "application/json" -Body $replayBody
if ($replay2.replayedCount -ne 0 -or $replay2.skippedCount -lt 1) {
    throw "Expected idempotent skip on second replay; got $($replay2 | ConvertTo-Json -Compress)"
}
Write-Host "  Second replay idempotent check passed: $($replay2 | ConvertTo-Json -Compress)"

$replayedDetail = Wait-ForTrace -traceId $dlqTraceId -timeoutSeconds 45
$auditPage = Invoke-RestMethod -Uri "$ApiUrl/v1/enterprise/audit-logs?size=25" -Headers $headers
$dlqAudit = $auditPage.content | Where-Object { $_.action -eq "DLQ_REPLAYED" } | Select-Object -First 1
if (-not $dlqAudit) { throw "Missing DLQ_REPLAYED entry in audit_logs" }
Write-Host "  PASS: Replayed trace landed in ClickHouse ($($replayedDetail.spans.Count) spans) & DLQ_REPLAYED audit log recorded ($($dlqAudit.id))." -ForegroundColor Green

# --- Drill (c): ClickHouse TTL Retention Rule Verification ---
Write-Host "`n[3/3] Drill C: Verifying ClickHouse TTL retention rules..." -ForegroundColor Yellow
$ddlEvents = docker exec flowtrace-clickhouse clickhouse-client --user flowtrace --password flowtrace_ch_dev --query "SHOW CREATE TABLE flowtrace.flowtrace_events"
$ddlLag = docker exec flowtrace-clickhouse clickhouse-client --user flowtrace --password flowtrace_ch_dev --query "SHOW CREATE TABLE flowtrace.flowtrace_kafka_lag_metrics"

if ($ddlEvents -notmatch 'TTL\s+toDateTime\(start_time\)\s*\+\s*(toIntervalDay\(90\)|INTERVAL\s+90\s+DAY)') {
    throw "ClickHouse flowtrace_events missing 90-day TTL! DDL: $ddlEvents"
}
if ($ddlLag -notmatch 'TTL\s+toDateTime\(recorded_at\)\s*\+\s*(toIntervalDay\(30\)|INTERVAL\s+30\s+DAY)') {
    throw "ClickHouse flowtrace_kafka_lag_metrics missing 30-day TTL! DDL: $ddlLag"
}
Write-Host "  PASS: ClickHouse TTL rules verified (90d on flowtrace_events, 30d on flowtrace_kafka_lag_metrics)." -ForegroundColor Green
Write-Host "`nALL CHAOS DRILLS PASSED." -ForegroundColor Green
