# AGENTS.md — FlowTrace Repository Guide

Persistent engineering guide and operational map for coding agents and contributors working in `d:\Projects\flowtrace` (`https://github.com/hariharansubburaj20-bot/flowtrace`, current release **`v0.2.0`**).

> **Scope invariant (`R5`):** Payment gateways, billing, and subscription management are **intentionally excluded**. FlowTrace reports tenant event quota utilization only (`/usage`, `GET /v1/enterprise/usage`). Do **not** add billing routes, Stripe/payment SDKs, subscription checkout flows, or `canManageBilling()` permissions. CI enforces this guardrail on every push and PR.

---

## 1. Architecture & Repository Map

FlowTrace separates the **Control Plane** (PostgreSQL 16 + Spring Security JWT/SSO) from the **Data Plane** (Ingestion API → Kafka KRaft → Stream Processor → ClickHouse 24.8), with Redis 7.4 for API key caching, per-project sliding-minute rate limiting, SSO state, and Live Tail pub/sub.

| Path | Role / Runtime | Port (compose) | Notes |
| --- | --- | --- | --- |
| `backend/flowtrace-common` | Shared event DTOs (`FlowTraceEvent`, `IngestedEventEnvelope`, `DlqEnvelope`, `LiveTailEvent`), `Role`, `TenantContext`, `SqlSanitizer` | library | Java 21 |
| `backend/flowtrace-api` | Control Plane, Query API, Auth/JWT, `AuthRateLimitFilter`, OIDC & SAML SSO, RBAC, Baselines, Alerting, `OutboundUrlValidator`, WebSocket/SSE Live Tail, Ticket Export, DLQ Replay, ClickHouse queries | `8080` | Spring Boot `3.5.16`, Flyway `V1`–`V4`, Actuator `health,info,metrics,prometheus` |
| `backend/flowtrace-ingestion` | Async `POST /v1/ingest/events/batch` (`202 Accepted`), native OTLP/HTTP (`POST /v1/otlp/v1/traces`, `POST /v1/traces`), Redis API key cache (`lookup_api_key_by_hash`), fail-closed rate limiter, bounded gzip filter | `8081` | Spring Boot `3.5.16`, `protobuf-java` `3.25.5`, `opentelemetry-proto` `1.3.2-alpha`, Actuator `health,info,metrics,prometheus` |
| `backend/flowtrace-processor` | Kafka batch consumer (`flowtrace-event-processor`, `MANUAL_IMMEDIATE`, concurrency `3`), deterministic SHA-256 exception fingerprinting, ClickHouse `ReplacingMergeTree` writer, `KafkaLagCollectorJob`, `UsageMeteringRollupJob`, `RedisLiveTailPublisher` | `8082` (internal only) | Spring Boot `3.5.16`, Web + Actuator `health,info,metrics,prometheus` (not published externally) |
| `sdk/flowtrace-sdk-core` | Non-blocking bounded-queue SDK, `SensitiveDataMasker`, `SqlParameterMasker`, `TraceContext` (W3C `traceparent` + `transactionId`/`correlationId`) | library | Java 21, `slf4j-api` `2.0.20`, `jackson` `2.18.13` |
| `sdk/flowtrace-sdk-spring-boot-starter` | Auto-config, servlet filter, `RestClient` interceptor, JDBC `DataSource` proxy (`FlowTraceDataSourceBeanPostProcessor`) | library | Spring Boot `3.5.16` |
| `sdk/flowtrace-sdk-kafka` | Producer & consumer record interceptors for Kafka trace/metadata propagation | library | `kafka-clients` `3.8.1`, `spring-kafka` `3.3.16` |
| `frontend/` | React 18, TypeScript, Vite 5, Tailwind CSS 3, `@xyflow/react` v12, `recharts` v2, `react-router-dom` `7.18.8` | `8080` (internal `nginx-unprivileged`) | Served via `infra/nginx/nginx.conf` on port `80` (or `443` with `nginx-tls.conf`) |
| `demo/fintech-sandbox/` | Instrumented FinTech sandbox + `bootstrap/` init job + `stubs/` (local OIDC/SAML/Jira/Linear/GitHub/Webhook mock server) | `8090`, `8095` | Enabled only with `--profile demo`; non-root containers |
| `infra/` | `docker-compose.yml`, `postgres/init.sql`, `clickhouse/init.sql`, `clickhouse/config.d/memory.xml`, `nginx/{nginx.conf,nginx-tls.conf,generate-dev-certs.sh}` | `5432`, `8123`/`9000`, `6379`, `9092`, `80` | `mem_limit` tuned for constrained local host (~3.3 GiB steady-state) |
| `tests/` | `e2e/verify-all.{sh,ps1}`, `load/k6-ingestion-load.js`, `load/k6-otlp-and-query-load.js`, `chaos/chaos-drill.{sh,ps1}` | — | Require running Docker stack |
| `.github/` | `workflows/{ci.yml,release.yml,security.yml}`, `dependabot.yml`, `PULL_REQUEST_TEMPLATE.md` | — | Strict gates enforced on `main` |

### Key Database Artifacts
- **PostgreSQL 16 (Flyway):** `backend/flowtrace-api/src/main/resources/db/migration/`
  - `V1__init_control_plane.sql` — `organizations`, `users`, `organization_members`, `projects`, `api_keys`, `usage_records`, `audit_logs` + RLS on 4 tenant tables.
  - `V2__stage2_stage3_tables.sql` — `golden_baselines`, `release_markers`, `alert_rules`, `alert_deliveries`, `saved_views`, `span_comments`, `issue_tracker_configs`, `exported_tickets`, `sso_configs`, `dlq_replays`, `project_kafka_mappings`.
  - `V3__security_hardening.sql` — immutable `audit_logs` trigger (`trg_prevent_audit_log_mutation` / `prevent_audit_log_mutation()`) + RLS on the 11 Stage 2/3 tenant tables (**15 tenant tables total**).
  - `V4__runtime_rls_hardening.sql` — `FORCE ROW LEVEL SECURITY` + fail-closed `USING`/`WITH CHECK` policies on all 15 tenant tables, least-privilege `flowtrace_app` grants (`audit_logs` `SELECT, INSERT` only, `flyway_schema_history` revoked), and 4 narrow `SECURITY DEFINER` lookup functions (`lookup_api_key_by_hash`, `lookup_enabled_sso_by_domain`, `list_project_kafka_mappings_for_collector`, `list_projects_for_lag_fallback`).
- **ClickHouse 24.8:** `infra/clickhouse/init.sql`
  - `flowtrace.flowtrace_events` (`ReplacingMergeTree(ingested_at)`, 90-day TTL)
  - `flowtrace.flowtrace_kafka_lag_metrics` (`MergeTree()`, 30-day TTL)
  - `flowtrace.mv_service_dependencies_1m` (`AggregatingMergeTree()`)
  - `flowtrace.mv_error_groups` (`AggregatingMergeTree()`)

---

## 2. Exact Build, Test & Run Commands

> Always build/install `sdk/` **before** `demo/fintech-sandbox/`, because the sandbox depends on `io.flowtrace:flowtrace-sdk-*:0.2.0` from `~/.m2`.

### Bash / Linux / macOS
```bash
# 1. SDK (unit tests + install to local Maven repo)
cd sdk && ./mvnw -B clean install

# 2. Backend (unit & MockMvc tests on H2 PostgreSQL mode)
cd ../backend && ./mvnw -B clean verify

# 3. PostgreSQL 16 Testcontainers integration suite (requires Docker)
./mvnw -B -pl flowtrace-api -am verify -Dgroups=integration -Dtest=PostgresSecurityAndMigrationIT -Dsurefire.failIfNoSpecifiedTests=false

# 4. Frontend (install, type-check + Vite build, Vitest unit tests)
cd ../frontend && npm ci && npm run build && npm test

# 5. Demo FinTech sandbox package
cd .. && ./sdk/mvnw -B -f demo/fintech-sandbox/pom.xml clean package -DskipTests

# 6. Full stack + FinTech demo sandbox (one command)
cp .env.example .env
docker compose -f infra/docker-compose.yml --profile demo up -d --build

# 7. Compose validation & shell script syntax checks (mirrors CI)
docker compose -f infra/docker-compose.yml --profile demo config -q
bash -n infra/nginx/generate-dev-certs.sh tests/chaos/chaos-drill.sh tests/e2e/verify-all.sh demo/fintech-sandbox/bootstrap/bootstrap.sh demo/fintech-sandbox/entrypoint.sh

# 8. Runtime verification suites (stack must be running)
./tests/e2e/verify-all.sh
./tests/chaos/chaos-drill.sh
FLOWTRACE_API_KEY=ft_live_your_key k6 run tests/load/k6-ingestion-load.js
FLOWTRACE_API_KEY=ft_live_your_key k6 run tests/load/k6-otlp-and-query-load.js
```

### Windows PowerShell 5.1
Use `;` instead of `&&` and `.\mvnw.cmd` instead of `./mvnw`.

```powershell
# 1. SDK
Push-Location sdk; .\mvnw.cmd -B clean install; Pop-Location

# 2. Backend unit & MockMvc tests
Push-Location backend; .\mvnw.cmd -B clean verify; Pop-Location

# 3. PostgreSQL 16 Testcontainers IT (requires Docker Desktop)
Push-Location backend; .\mvnw.cmd -B -pl flowtrace-api -am verify -Dgroups=integration -Dtest=PostgresSecurityAndMigrationIT -Dsurefire.failIfNoSpecifiedTests=false; Pop-Location

# 4. Frontend
Push-Location frontend; npm ci; if ($LASTEXITCODE -eq 0) { npm run build }; if ($LASTEXITCODE -eq 0) { npm test }; Pop-Location

# 5. Demo FinTech sandbox
.\sdk\mvnw.cmd -B -f demo/fintech-sandbox/pom.xml clean package -DskipTests

# 6. Full stack + demo profile
Copy-Item .env.example .env
docker compose -f infra/docker-compose.yml --profile demo up -d --build

# 7. E2E & chaos verification (stack must be running)
.\tests\e2e\verify-all.ps1
.\tests\chaos\chaos-drill.ps1
```

---

## 3. Coding, Security & Architecture Rules

1. **Tenant isolation is mandatory:** Derive `organizationId` exclusively from verified JWT (`TenantContext`) or Redis/PostgreSQL-verified `X-FlowTrace-Key` (`TenantKeyContext`). Never trust client-supplied `organizationId`. Return `404` on cross-tenant lookups to avoid enumeration. Every ClickHouse query must filter `WHERE organization_id = ? AND project_id = ?` matching the leading sort key.
2. **PostgreSQL RLS & schema rules:** Every new tenant-scoped table MUST have `organization_id UUID NOT NULL REFERENCES organizations(id) ON DELETE CASCADE`, a Flyway migration (`V5__...sql`, never edit `V1`–`V4`), `ALTER TABLE ... ENABLE ROW LEVEL SECURITY` + `FORCE ROW LEVEL SECURITY`, a strict fail-closed `tenant_isolation_<table>` policy (`USING` + `WITH CHECK`), least-privilege `flowtrace_app` grants, and coverage in `PostgresSecurityAndMigrationIT`.
3. **Immutable audit logs:** Record security-relevant actions (registration, key creation/revocation, RBAC changes, DLQ replays, SSO/tracker config changes) via `AuditLogService`. Never add `UPDATE` or `DELETE` paths on `audit_logs`; PostgreSQL enforces `prevent_audit_log_mutation()` and revokes `UPDATE`/`DELETE`/`TRUNCATE` from `flowtrace_app`.
4. **Masking parity & sensitive data:**
   - Keep `sdk/flowtrace-sdk-core/.../SqlParameterMasker.java` and `backend/flowtrace-common/.../SqlSanitizer.java` in **1:1 parity** and test both when modifying SQL sanitization rules.
   - Maintain sensitive-key masking in `SensitiveDataMasker` (SDK), `OtlpTraceMapper` (OTLP ingestion), and `SensitiveAttributeGuard` (Golden Baseline assertions).
   - Never persist plaintext API keys (`ft_live_` + SHA-256 `key_hash` only), passwords (BCrypt cost 12), or integration tokens/secrets (AES-256-GCM `enc:v1:` via `SecretsEncryptionService`).
5. **Ingestion safety:** Keep `GzipRequestDecompressionFilter` bounded (`10 MiB` default), enforce max batch size (`500`), isolate malformed records to `flowtrace.events.dlq`, and avoid synchronous PostgreSQL writes on the ingestion hot path.
6. **Containers & secrets:** All Dockerfiles must run as a **non-root `USER`** (no Trivy `DS-0002` regressions). Never commit `.env`, `.pem`, `.key`, `.crt`, `.p12`, `.jks`, or `.keystore` files (only `.env.example` is permitted).
7. **R5 non-billing exclusion:** Never introduce `BillingPage`, `/v1/billing`, `/billing`, `canManageBilling`, `stripe`, `payment_gateway`, `subscription_plan`, or `billing_period` in `backend/`, `sdk/`, or `frontend/src/`.
8. **Frontend safety:** Keep `IdeDeepLink` URL scheme validation (blocking `javascript:`, `data:`, `vbscript:`) and avoid `dangerouslySetInnerHTML`.
9. **Honesty in status & docs:** Never fabricate test executions, benchmarks, compliance certifications, or production readiness scores. `v0.2.0` resolved the earlier Spring Boot `3.4.x` vs `3.5.16` drift in `README.md`, `docs/ARCHITECTURE.md`, and `docs/DEVELOPMENT_STATUS.md`.

---

## 4. CI, Security & Release Rules

- **Branch workflow:** Open PRs against `main` using `.github/PULL_REQUEST_TEMPLATE.md`. Require all CI and Security checks to pass before merging (note: live remote GitHub branch-protection rules should be verified in repository settings; they cannot be validated solely from local git files).
- **CI (`.github/workflows/ci.yml`):**
  1. `sdk-and-backend`: SDK `clean install`, backend `clean verify`, demo sandbox package.
  2. `postgres-integration`: `PostgresSecurityAndMigrationIT` on real `postgres:16-alpine` Testcontainers.
  3. `frontend`: Node 20 `npm ci && npm run build && npm test`.
  4. `guardrails-and-compose`: R5 grep guardrail, `docker compose --profile demo config -q`, `bash -n` on shell scripts.
- **Security (`.github/workflows/security.yml` — push/PR + Mondays 03:00 UTC):**
  1. Tracked `.env` / private key / certificate rejection.
  2. **Strict Trivy scan:** `aquasecurity/trivy-action@v0.36.0`, scanners `vuln,secret,misconfig`, `severity: HIGH,CRITICAL`, `ignore-unfixed: true`, **`exit-code: '1'`**.
  3. **Strict npm audit:** `npm audit --omit=dev --audit-level=high` (production dependencies only; dev-only alerts tracked in [KNOWN_ISSUES.md](docs/KNOWN_ISSUES.md)).
- **Dependabot (`.github/dependabot.yml`):** Weekly Monday grouped minor/patch PRs across Maven (`backend/`, `sdk/`, `demo/fintech-sandbox/`), npm (`frontend/`), Docker, and GitHub Actions. Major upgrades of Spring Boot, Spring Kafka, Jackson, React, Vite, Tailwind, etc. are intentionally ignored for explicit review.
- **Release (`.github/workflows/release.yml` — tag `v*.*.*`):**
  - Fails fast if tag version differs from `backend/pom.xml`, `sdk/pom.xml`, `demo/fintech-sandbox/pom.xml`, or `frontend/package.json`.
  - Also update hardcoded SDK version snippets in `frontend/src/pages/SdkPage.tsx` and `frontend/src/components/OnboardingWizard.tsx`, plus `CHANGELOG.md`.
  - Publishes 7 JARs + `flowtrace-web-<ver>.tar.gz` + `flowtrace-checksums-sha256.txt` to GitHub Releases and pushes 5 images to `ghcr.io/hariharansubburaj20-bot/<image>:<version>` (plus `<major>.<minor>` and `latest` for non-prereleases).

---

## 5. Documentation Index

### Design & Reference Docs
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — High-level control-plane / data-plane architecture
- [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) — Product vision, MVP modules A–I, exclusions
- [docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md) — REST endpoint specification (core APIs)
- [docs/DATABASE_SCHEMA.md](docs/DATABASE_SCHEMA.md) — PostgreSQL & ClickHouse schema overview
- [docs/EVENT_SCHEMA.md](docs/EVENT_SCHEMA.md) — Event schema `v1.0` payload & compatibility rules
- [docs/DECISIONS.md](docs/DECISIONS.md) — ADRs 001–004
- [docs/SECURITY_AUDIT.md](docs/SECURITY_AUDIT.md) — Concise security checklist
- [docs/DEVELOPMENT_STATUS.md](docs/DEVELOPMENT_STATUS.md) — Stage 1–3 delivery status

### Operational, Security & Readiness Docs
- [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) — Assets, trust boundaries, abuse cases, mapped code controls & residual risks
- [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) — Local, demo, staging/prod checklists, env vars, TLS, GHCR, migrations, rollback & cost estimates
- [docs/RUNBOOK.md](docs/RUNBOOK.md) — Health checks, proposed SLOs, Kafka lag/DLQ replay, ClickHouse tuning, webhooks, secret rotation, backup/recovery
- [docs/TESTING.md](docs/TESTING.md) — Test inventory, exact commands & executed vs unverified verification matrix
- [docs/KNOWN_ISSUES.md](docs/KNOWN_ISSUES.md) — Known code limitations, deferred upgrades, external stubs, local k6 results & missing assurances
- [docs/PRODUCTION_READINESS_GATE.md](docs/PRODUCTION_READINESS_GATE.md) — Section 27 20-point readiness gate (`PASS`/`FAIL`/`UNVERIFIED`/`NOT APPLICABLE`)
