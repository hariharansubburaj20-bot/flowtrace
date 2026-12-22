# FlowTrace Operational Runbook

Version: `v0.2.0` (grounded in repo code and `infra/` configuration).  
Notice: All SLOs, alert thresholds, and RTO/RPO targets below are **proposed initial targets** — they have **not** been validated in a live production environment.

---

## 1. Health & Readiness Checks

| Component | Endpoint / Check | Expected Healthy Result | Gaps / Caveats |
| --- | --- | --- | --- |
| `flowtrace-api` | `GET http://<host>:8080/actuator/health` | `200 OK`, `{"status":"UP"}` | Exposes `health,info,metrics,prometheus` internally (blocked externally via Nginx `^~ /actuator -> 404`). |
| `flowtrace-ingestion` | `GET http://<host>:8081/actuator/health` | `200 OK`, `{"status":"UP"}` | Exposes `health,info,metrics,prometheus` internally (blocked externally via Nginx). |
| `flowtrace-processor` | `GET http://127.0.0.1:8082/actuator/health` (internal) | `200 OK`, `{"status":"UP"}` | Exposes `health,info,metrics,prometheus` on internal-only port `8082` (not published externally in Compose). |
| `flowtrace-web` | `GET http://127.0.0.1:8080/` (inside container) | `200 OK` | Static SPA served by `nginx-unprivileged`. |
| `nginx` | `GET http://<host>/` (or `https://` with TLS) | `200 OK` (or `301` on port 80 under TLS) | No dedicated `/healthz` stub configured. |
| `postgres` | `pg_isready -U $POSTGRES_USER -d $POSTGRES_DB` | `accepting connections` | — |
| `clickhouse` | `GET http://<host>:8123/ping` | `200 OK`, `Ok.` | — |
| `redis` | `redis-cli ping` | `PONG` | — |
| `kafka` | `/opt/kafka/bin/kafka-topics.sh --bootstrap-server <broker>:9092 --list` | Lists `flowtrace.events.raw`, `flowtrace.events.dlq` | — |

Quick Docker Compose check:
```bash
docker compose -f infra/docker-compose.yml ps
```

---

## 2. Proposed SLIs & SLOs *(Initial Targets — Not Yet Validated in Prod)*

| Service / Flow | SLI | Proposed SLO Target | Proposed Page Threshold |
| --- | --- | --- | --- |
| **Ingestion API** (`POST /v1/ingest/events/batch`, OTLP) | Availability (non-5xx responses, excluding `400`/`401`/`413`/`429`) | `99.9%` / 30d | 5xx rate `> 1%` for 5m |
| **Ingestion API** latency | Server-side latency (prod-sized stack, excluding client network) | p95 `< 50 ms`, p99 `< 150 ms` *(note: k6 script sets aggressive `25/50 ms` targets; local constrained host saw `132–185 ms`)* | p95 `> 250 ms` for 10m |
| **End-to-end event freshness** | `ingested_at - start_time` (time until searchable in Explorer) | p95 `< 5 s` | p95 `> 30 s` for 10m |
| **Stream Processor Kafka lag** | Consumer group `flowtrace-event-processor` lag on `flowtrace.events.raw` | `< 10,000` messages steady-state | Lag growing monotonically for 10m or `> 100,000` |
| **Query & Control Plane API** | Availability (`2xx`/`4xx` vs `5xx`) & latency | `99.9%`, p95 `< 500 ms` | 5xx `> 1%` for 5m |
| **Alert Webhook Delivery** | Delivery success (`DELIVERED` vs `FAILED` in `alert_deliveries`) | `99.0%` (excluding customer 4xx/timeouts) | Repeated `FAILED` across 3 consecutive cycles |

---

## 3. Kafka Consumer Lag & DLQ Replay Procedures

### 3.1 Diagnosing Consumer Lag (`flowtrace-event-processor`)
1. Check via UI (`/kafka`) or API:
   ```bash
   curl -sf -H "Authorization: Bearer $TOKEN" \
     "https://<host>/v1/projects/$PROJECT_ID/kafka/overview"
   ```
2. Check directly on the broker:
   ```bash
   docker exec flowtrace-kafka /opt/kafka/bin/kafka-consumer-groups.sh \
     --bootstrap-server kafka:9092 \
     --group flowtrace-event-processor --describe
   ```
3. Check `flowtrace-processor` logs for ClickHouse insert errors, OOM kills, or deserialization warnings:
   ```bash
   docker logs --tail 200 flowtrace-processor
   ```
4. Common root causes & mitigations:
   - **Processor down / crash-looping:** Verify ClickHouse reachability (`:8123/ping`) and Kafka connectivity; check container exit code (`137` = OOM).
   - **Slow ClickHouse writes / memory limit hit:** See Section 4 below; temporarily scale `flowtrace-processor` replicas (up to topic partition count — default `6` partitions in Compose, `concurrency: 3` per instance).
   - **Poison-pill records:** `EventStreamConsumer` routes deserialization errors and missing-tenant records to `flowtrace.events.dlq` and continues committing valid batches (`MANUAL_IMMEDIATE`), so malformed JSON should not stall lag.

### 3.2 Inspecting & Replaying DLQ Messages (Tenant-Isolated & Auditable)
1. List recent DLQ records for a project (note: `DlqService` reads the tail window of up to `500` records per partition, returning up to `100` records per project):
   ```bash
   curl -sf -H "Authorization: Bearer $TOKEN" \
     "https://<host>/v1/projects/$PROJECT_ID/kafka/dlq"
   ```
2. Inspect `reason` (`DESERIALIZATION_ERROR`, `MISSING_TENANT_OR_EVENT`, or schema rejection) and `rawPayload`. Fix the upstream SDK/schema bug before replaying schema-invalid events (replaying invalid payloads without a fix will just re-reject them).
3. Replay selected `dlqId`s (idempotent via `dlq_replays` unique constraint `(project_id, dlq_id)` and recorded in immutable `audit_logs` as `DLQ_REPLAYED`):
   ```bash
   curl -sf -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"dlqIds":["<dlq-id-1>"]}' \
     "https://<host>/v1/projects/$PROJECT_ID/kafka/dlq/replay"
   ```
4. Verify `replayedCount`, `skippedCount`, trace arrival in `/v1/projects/$PROJECT_ID/transactions/{traceId}`, and `DLQ_REPLAYED` entry in `GET /v1/enterprise/audit-logs`.
5. **Caveat:** Records older than the 500-message tail window per partition or past Kafka topic retention are not shown by the API and require CLI inspection with `kafka-console-consumer.sh` (ensure strict tenant authorization before manual broker replay).

---

## 4. ClickHouse Retention & Memory Tuning

- **Current TTLs (`infra/clickhouse/init.sql`):**
  - `flowtrace.flowtrace_events`: `TTL toDateTime(start_time) + INTERVAL 90 DAY`
  - `flowtrace.flowtrace_kafka_lag_metrics`: `TTL toDateTime(recorded_at) + INTERVAL 30 DAY`
  - Verify live DDL:
    ```bash
    docker exec flowtrace-clickhouse clickhouse-client --user "$CLICKHOUSE_USER" --password "$CLICKHOUSE_PASSWORD" \
      --query "SHOW CREATE TABLE flowtrace.flowtrace_events"
    ```
- **Local vs Production Memory:**
  - `infra/clickhouse/config.d/memory.xml` caps `max_server_memory_usage` at `603979776` bytes (~576 MiB), `mark_cache_size` / `uncompressed_cache_size` at `64 MiB`, `max_concurrent_queries` at `32`, and per-query `max_memory_usage` at `256 MiB`. This is strictly for constrained ~3.7 GiB dev hosts.
  - On memory-limit errors (`Code: 241. MEMORY_LIMIT_EXCEEDED`), inspect slow queries via `system.query_log`, narrow query time ranges, avoid unindexed scans outside `(organization_id, project_id, start_time)`, and size RAM generously in production (e.g., 16–64 GiB+ with `max_server_memory_usage_to_ram_ratio` ~`0.75`).
- **Disk growth / part count checks:**
  ```sql
  SELECT table, formatReadableSize(sum(bytes_on_disk)) AS disk, count() AS parts
  FROM system.parts
  WHERE active AND database = 'flowtrace'
  GROUP BY table;
  ```
- **Adjusting retention:** Alter TTL cautiously (`ALTER TABLE flowtrace.flowtrace_events MODIFY TTL ...`), as background merges rewrite parts and increase disk I/O temporarily. Also note per-project `retention_days` in PostgreSQL `projects` is not yet wired to per-project ClickHouse TTL deletions — ClickHouse uses a global 90-day table TTL.

---

## 5. Alert Webhook Failures

- **How alerting works:** `AlertEvaluationJob` runs every `FLOWTRACE_ALERT_EVAL_MS` (`20000` ms Compose / `60000` ms default). `AlertWebhookDispatcher` POSTs `GENERIC`, `SLACK`, or `PAGERDUTY` payloads with `X-FlowTrace-Signature-256: sha256=<hmac>` (when `webhook_secret_enc` is configured). Timeouts are bounded: **3s connect / 5s read**.
- **Important limitation:** There is **no automatic exponential-backoff retry queue**; failed deliveries are persisted with `status = 'FAILED'` in `alert_deliveries` and logged as warnings.
- **Triage steps:**
  1. Check recent delivery attempts via the UI Settings/Alerts panel or PostgreSQL (`alert_deliveries` filtered by `project_id` and `status = 'FAILED'`).
  2. Check `http_status` and truncated `error_message`:
     - `401`/`403`: Customer endpoint rotated its HMAC verification secret or auth token.
     - `404`/`410`: Webhook endpoint moved or removed.
     - `429`/`5xx`/timeout: Receiver overloaded or unreachable from `flowtrace-api` egress network.
     - Decryption error (`Failed to decrypt secret`): `FLOWTRACE_MASTER_KEY` mismatch/changed without re-encrypting `webhook_secret_enc`.
  3. Trigger a manual verification POST:
     ```bash
     curl -sf -X POST -H "Authorization: Bearer $TOKEN" \
       "https://<host>/v1/projects/$PROJECT_ID/alerts/$ALERT_ID/test"
     ```
  4. Verify receiver validates `X-FlowTrace-Signature-256` using constant-time HMAC-SHA256 comparison against the raw request body.

---

## 6. Secret Rotation Procedures

> **Gap:** FlowTrace `v0.1.1` has **no KMS/Vault integration** and **no dual-key rotation window** for `FLOWTRACE_JWT_SECRET` or `FLOWTRACE_MASTER_KEY`. Plan brief maintenance or implement multi-key support before zero-downtime rotation is required.

| Secret | Rotation Steps | Downtime / Impact |
| --- | --- | --- |
| **`FLOWTRACE_JWT_SECRET`** | 1. Generate new ≥ 32-byte random secret in secret manager.<br>2. Update env and rolling-restart `flowtrace-api`.<br>3. Users re-authenticate via `/v1/auth/login` or SSO. | **Immediate invalidation** of all active JWTs (including WS/SSE sessions) on restart. |
| **`FLOWTRACE_MASTER_KEY`** | 1. Back up PostgreSQL before touching encrypted columns.<br>2. Run an offline/maintenance script decrypting with old key and re-encrypting with new key across: `sso_configs.client_secret_enc`, `issue_tracker_configs.auth_token_enc`, `alert_rules.webhook_secret_enc`. *(No CLI tool ships in `v0.1.1` yet.)*<br>3. Update `FLOWTRACE_MASTER_KEY` and restart `flowtrace-api`.<br>4. Test SSO discovery, ticket export, and alert webhook test delivery. | **Requires maintenance window** unless dual-key `enc:v2:` support is added; restarting with a new key before re-encrypting breaks decryption. |
| **Project API Keys (`ft_live_*`)** | 1. Create replacement key via `POST /v1/projects/{projectId}/api-keys`.<br>2. Roll out new key to instrumented services & confirm traffic arrives.<br>3. Revoke old key via `DELETE /v1/projects/{projectId}/api-keys/{keyId}` (`ProjectService` evicts `ft:apikey:<sha256>` from Redis `afterCommit`).<br>4. If Redis was unavailable during revoke, evict `ft:apikey:<sha256>` manually (otherwise cached entry expires in up to **5 minutes**). | Zero downtime when overlapped. |
| **DB / ClickHouse / Redis credentials** | Use blue/green or dual-user rotation (`CREATE USER` → grant → roll services → verify → `DROP USER`). Restart API, Ingestion, and Processor in sequence. | Zero downtime with dual-user rotation. |
| **TLS Certificates** | Replace `flowtrace.crt` / `flowtrace.key` and run `docker exec flowtrace-nginx nginx -t && docker exec flowtrace-nginx nginx -s reload`. Automate renewal via ACME/cloud ACM. | Zero downtime. |

---

## 7. Backup & Recovery Procedures *(UNTESTED / NOT AUTOMATED IN REPO)*

> **Honest status:** FlowTrace does **not** ship automated backup cronjobs, S3/GCS uploaders, or tested restore scripts in `v0.1.1`. Configure automated backups externally and execute a full restore drill before GA.

### PostgreSQL 16 (Control Plane — Critical)
- **Backup (logical example):**
  ```bash
  pg_dump -h "$PG_HOST" -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc -f "flowtrace-pg-$(date -u +%Y%m%dT%H%M%SZ).dump"
  ```
  In production, enable managed WAL archiving + Point-in-Time Recovery (PITR) and encrypt backups at rest in a separate account/region.
- **Restore (to clean target DB):**
  ```bash
  pg_restore -h "$RESTORE_HOST" -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists "flowtrace-pg-<timestamp>.dump"
  ```
- **Post-restore checks:** Verify `flyway_schema_history` shows versions `1, 2, 3, 4` (`success = true`), verify `trg_prevent_audit_log_mutation` trigger exists on `audit_logs`, verify `flowtrace_app` role exists with `NOBYPASSRLS` and `EXECUTE` on the 4 `SECURITY DEFINER` functions, verify row counts across `organizations`/`users`/`projects`/`api_keys`, and test decrypting an encrypted integration secret using the matching `FLOWTRACE_MASTER_KEY`.

### ClickHouse 24.8 (Data Plane — High Volume)
- **Backup:** Use ClickHouse native `BACKUP DATABASE flowtrace TO Disk('backups', ...)` / S3 disk or `Altinity/clickhouse-backup` on a scheduled basis, plus underlying storage snapshots.
- **Restore:** Restore `flowtrace_events` and `flowtrace_kafka_lag_metrics` first, verify materialized views (`mv_service_dependencies_1m`, `mv_error_groups`), and replay any unconsumed Kafka window if applicable.
- **Post-restore checks:** Run `SELECT count(), max(start_time) FROM flowtrace.flowtrace_events` and verify Explorer API queries return expected spans.

### Redis & Kafka
- **Redis:** Ephemeral cache/rate-limit/pub-sub + short-lived SSO state (`5m` TTL). Compose enables `--appendonly yes`, but full loss is recoverable (API keys fall back to PostgreSQL on cache miss).
- **Kafka:** Transient durable buffer (if lost before ClickHouse flush, in-flight events since last commit are lost). In production, use RF=3, `min.insync.replicas=2`, and cross-AZ brokers rather than relying solely on backups.

---

## 8. Proposed RTO / RPO Targets *(Unvalidated Targets — No Restore Drill Executed)*

| Data Plane / Tier | Proposed RPO | Proposed RTO | Prerequisite to Achieve |
| --- | --- | --- | --- |
| **PostgreSQL Control Plane** | `≤ 5 min` (with WAL/PITR) | `≤ 30 min` | Managed Multi-AZ PG + automated PITR + tested restore drill |
| **ClickHouse Analytics Store** | `≤ 1 hour` (or Kafka replay window) | `≤ 2 hours` | Scheduled S3 snapshots + replicated ClickHouse + tested restore drill |
| **Stateless Services (API/Ingest/Proc/Web)** | `0` (immutable GHCR images) | `≤ 10 min` | Orchestrator HA + pinned images + secret manager |
| **Redis** | N/A (rebuilt from PG / fresh limits) | `≤ 5 min` | Managed Redis HA or restart |
| **Current `docker-compose.yml` (local single-node)** | **Undefined (manual only)** | **Undefined (manual only)** | Single-node volumes, no automated off-host backups |
