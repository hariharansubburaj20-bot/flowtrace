# FlowTrace Known Issues & Limitations

Version: `v0.1.1` (grounded in repository inspection at commit `95639be`).

---

## 1. Security & Production-Hardening Limitations

1. **PostgreSQL RLS not enforced on live control-plane connections (HIGH):** `V1` and `V3` enable RLS on 15 tenant tables and `PostgresSecurityAndMigrationIT` verifies enforcement with a non-superuser role (`flowtrace_app`); `flowtrace-processor`'s `UsageMeteringRollupJob` calls `set_config('app.current_org_id', ?, true)`. **However,** `flowtrace-api` and `flowtrace-ingestion` do not yet execute `set_config('app.current_org_id', ...)` per request/transaction, policies allow `NULL`/`''` values, `FORCE ROW LEVEL SECURITY` is omitted, and `infra/docker-compose.yml` connects as schema owner `flowtrace`. Tenant isolation on control-plane paths today is enforced at the application layer only.
2. **No outbound SSRF blocklist (HIGH):** `AlertWebhookDispatcher` and `IssueTrackerClient` POST to admin-configured URLs without blocking loopback, private RFC 1918, or cloud metadata (`169.254.169.254`) addresses.
3. **No KMS/Vault or multi-key rotation (HIGH):** `JwtService` uses a single static symmetric secret (no `kid` header). `SecretsEncryptionService` derives a single AES-256-GCM key via SHA-256 (`enc:v1:`). Rotating `FLOWTRACE_MASTER_KEY` requires a maintenance window and custom re-encryption script (not yet shipped).
4. **`SecurityStartupValidator` gated on `prod` profile:** Default `infra/docker-compose.yml` does not set `SPRING_PROFILES_ACTIVE=prod`, so weak placeholder secrets are accepted unless operators explicitly activate `prod`.
5. **JWT passed in query string for Live Tail WS/SSE (MEDIUM):** `JwtAuthenticationFilter` accepts `?token=<jwt>` on `/ws/projects/` and `/live-tail`, risking token exposure in access logs/referer headers.
6. **No HTTP brute-force rate limiting on auth endpoints (MEDIUM):** `/v1/auth/login` and `/v1/auth/register` lack per-IP/per-account rate limiting or account lockout.
7. **Ingestion rate limiter fails open (MEDIUM):** `RateLimiterService.allow()` returns `true` when Redis returns `null`.
8. **API key revocation cache window (LOW–MEDIUM):** `ApiKeyAuthService` caches valid keys in Redis for 5 minutes without explicit eviction upon `DELETE /v1/projects/{projectId}/api-keys/{keyId}`.
9. **Plaintext internal links & shared DB creds in default Compose (MEDIUM for prod):** `infra/docker-compose.yml` mounts HTTP `nginx.conf` (not `nginx-tls.conf`), runs Kafka `PLAINTEXT`, Redis without password/TLS, and shares DB/ClickHouse credentials across services.
10. **No per-tenant ClickHouse row policies:** ClickHouse isolation relies on mandatory `WHERE organization_id = ? AND project_id = ?` clauses in `ClickHouseAnalyticsRepository`.

---

## 2. Operational, Observability & Feature Limitations

1. **`flowtrace-processor` has no HTTP/Actuator endpoint:** `backend/flowtrace-processor/pom.xml` omits `spring-boot-starter-web` and `spring-boot-starter-actuator`; Compose checks liveness via `pgrep -f '/app/app.jar'`.
2. **No Micrometer Prometheus registry:** `flowtrace-api` and `flowtrace-ingestion` expose `health,info,metrics` only (no `/actuator/prometheus`).
3. **No automated retry/backoff queue for failed alert webhooks:** `AlertWebhookDispatcher` records `FAILED` in `alert_deliveries` after a single attempt (3s connect / 5s read timeout).
4. **DLQ API tail window:** `DlqService` scans up to `500` tail records per partition and returns up to `100` records per project; older records require CLI broker inspection.
5. **Per-project `retention_days` not wired to ClickHouse TTL:** PostgreSQL `projects.retention_days` is stored per project, while ClickHouse enforces a global `90 DAY` TTL on `flowtrace_events` (`30 DAY` on `flowtrace_kafka_lag_metrics`).
6. **Single-node backing stores in Compose:** PostgreSQL, ClickHouse, Redis, and Kafka KRaft run single-node in `infra/docker-compose.yml` (no HA/replication).
7. **No automated backup/restore scripts:** Backup cronjobs, WAL archiving, and S3 uploaders are not bundled in the repository.
8. **Test coverage gaps:**
   - `sdk/flowtrace-sdk-kafka` has **0** automated test files.
   - `demo/fintech-sandbox` has **0** automated test files (built with `-DskipTests`).
   - No Playwright/Cypress browser E2E tests exist in `frontend/`.
9. **Local k6 ingestion latency vs script target:** Previously reported local benchmarks on a constrained `3.7 GiB` 11-container Docker Desktop host recorded **`132–185 ms` p95/p99** against the aggressive `p(95)<25` / `p(99)<50` ms thresholds in `tests/load/k6-ingestion-load.js`. Production-sized load benchmarks have not yet been executed.
10. **Documentation & toolchain version drift:**
    - `README.md`, `docs/ARCHITECTURE.md`, and `docs/DEVELOPMENT_STATUS.md` still mention Spring Boot `3.4.2`/`3.4.x` in a few lines, whereas `v0.1.1` POMs and `CHANGELOG.md` use Spring Boot **`3.5.16`**.
    - `.github/workflows/ci.yml`, `release.yml`, and `security.yml` run `node-version: '20'`, and `demo/fintech-sandbox/stubs/Dockerfile` uses `node:20-alpine`, whereas `frontend/Dockerfile` uses `node:22-alpine`.
    - `backend/flowtrace-ingestion/pom.xml` pins `io.opentelemetry.proto:opentelemetry-proto:1.3.2-alpha` and `protobuf-java` `3.25.5`.

---

## 3. Deferred Major Upgrades (Held by `.github/dependabot.yml` / Deliberate Deferral)

- **Java 21 LTS track held:** Docker `eclipse-temurin` ignores `>= 22` until next LTS migration is planned.
- **Spring Boot `3.5.x` held:** Major upgrades (`org.springframework.boot:*`, `org.springframework.kafka:*`) ignored pending coordinated upgrade/testing.
- **Jackson `2.18.x` held:** Minor/major ignored to prevent accidental breaking changes across API/SDK/sandbox.
- **Frontend build/test stack:**
  - **Vite `5.4.11` & Vitest `2.1.8` held:** `npm audit --omit=dev --audit-level=high` passes with **0 production vulnerabilities** (per `CHANGELOG.md`; not re-run in this docs-only pass) after the `react-router-dom` `7.18.8` upgrade in `v0.1.1`, while **dev-only transitive alerts** tied to Vitest/esbuild/tinypool remain deferred until a planned Vite/Vitest major upgrade.
  - **`@xyflow/react` `^12.3.5` (v12)** held vs v13 major.
  - **`recharts` `^2.14.1` (v2)** held vs v3 major.
  - **React `^18.3.1`**, **Tailwind CSS `^3.4.15`**, and **Node `22-alpine`** (ignoring `>= 23`) held on current major tracks.

---

## 4. External Cloud Stubs (Dev/Demo/CI Only)

`demo/fintech-sandbox/stubs/server.js` provides local in-memory stand-ins on port `8095` for:
- **OIDC IdP** (ephemeral RSA-2048 JWKS generated at startup)
- **SAML 2.0 IdP** (ephemeral self-signed X.509 certificate generated at startup)
- **Jira / Linear / GitHub** issue tracker APIs
- **Webhook receiver** (`/webhooks/recent`)

None of these have been verified against live production tenants (Okta, Entra ID, Atlassian Cloud, Linear, GitHub Cloud, Slack, or PagerDuty).

---

## 5. Missing External Assurances

- No independent third-party penetration test / DAST report.
- No managed KMS / HashiCorp Vault / HSM secret storage integration.
- No production CA-signed TLS certificates (repo includes self-signed `generate-dev-certs.sh` for dev only).
- No live backup & PITR restore drill report.
- No formal compliance attestation (SOC 2 Type II, ISO 27001, GDPR DPA/processing docs, Terms of Service, Privacy Policy).
- Payment gateways, billing, and subscriptions are **not** issues — they are intentionally excluded by `R5`.
