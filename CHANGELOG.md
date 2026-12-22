# Changelog

All notable changes to FlowTrace are documented in this file.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versioning follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.2.0] - 2026-12-22

Security hardening, runtime PostgreSQL RLS enforcement, observability, and documentation release.

### Security
- **Runtime PostgreSQL Row-Level Security (`V4__runtime_rls_hardening.sql`):** Enabled `FORCE ROW LEVEL SECURITY` with fail-closed `USING`/`WITH CHECK` policies (`NULLIF(current_setting('app.current_org_id', true), '') IS NOT NULL`) across all 15 tenant tables; added least-privilege `flowtrace_app` role (`infra/postgres/init.sql`), `SELECT, INSERT`-only grants on `audit_logs`, and `REVOKE ALL` on `flyway_schema_history`; wired `RlsContextHelper` and `@Primary` `TenantAwareJpaTransactionManager` in `flowtrace-api` plus 4 narrow `SECURITY DEFINER` lookup functions (`lookup_api_key_by_hash`, `lookup_enabled_sso_by_domain`, `list_project_kafka_mappings_for_collector`, `list_projects_for_lag_fallback`) with `SET search_path = pg_catalog, public`.
- **Outbound SSRF protection (`OutboundUrlValidator`):** Enforces `http`/`https`, forbids userinfo, blocks loopback/link-local/IMDS/RFC1918/CGNAT/IPv6 ULA/unspecified/multicast via DNS resolution (fail-closed), disables HTTP redirects, and supports explicit `FLOWTRACE_SECURITY_OUTBOUND_ALLOWLIST` (`host` or `host:port`) across `AlertWebhookDispatcher`, `IssueTrackerClient`, `OidcSsoValidator`, and `SsoService`.
- **Auth endpoint rate limiting (`AuthRateLimitFilter`):** Added per-IP sliding-window protection on `/v1/auth/login`, `/v1/auth/register`, `/v1/auth/sso/**`, and `/v1/sso/**` (atomic Redis Lua script + bounded in-memory fallback, `429` + `Retry-After`, `trust-forwarded-for=false` default).
- **Fail-closed ingestion rate limiting (`RateLimiterService`):** Added `RateLimitDecision` (`ALLOWED`, `RATE_LIMITED`, `UNAVAILABLE`); defaults `flowtrace.ingestion.rate-limit.fail-open=false` (`503` + `Retry-After: 5` on `null`/Redis outage; `429` + `Retry-After: 60` on quota exceeded) on both native and OTLP ingestion endpoints.
- **Immediate API key cache eviction:** `ProjectService.revokeApiKey` evicts `ft:apikey:<keyHash>` from Redis via `afterCommit` transaction synchronization.
- **Blocked external `/actuator` exposure:** Added `location ^~ /actuator { return 404; }` in `infra/nginx/nginx.conf` and `infra/nginx/nginx-tls.conf`.

### Added
- **Prometheus & processor observability:** Added `micrometer-registry-prometheus` across `flowtrace-api`, `flowtrace-ingestion`, and `flowtrace-processor` (exposing `health,info,metrics,prometheus`). Added `spring-boot-starter-web` and `spring-boot-starter-actuator` to `flowtrace-processor` on internal-only port `8082` and switched Compose healthcheck from `pgrep` to `curl -sf http://127.0.0.1:8082/actuator/health`.
- **Operational & readiness documentation:** Added `AGENTS.md`, `docs/THREAT_MODEL.md`, `docs/DEPLOYMENT.md`, `docs/RUNBOOK.md`, `docs/TESTING.md`, `docs/KNOWN_ISSUES.md`, and `docs/PRODUCTION_READINESS_GATE.md` (merged earlier in PR #44) and updated them for `v0.2.0`.
- **Tests:** Added unit/security tests (`OutboundUrlValidatorTest`, `AuthRateLimitFilterTest`, `ProjectServiceRevocationTest`, `RateLimiterServiceTest`, `ApiKeyAuthServiceTest`, `IngestionControllerTest`) and expanded `PostgresSecurityAndMigrationIT` for `V4` `FORCE ROW LEVEL SECURITY` and `SECURITY DEFINER` checks.

### Fixed
- Corrected stale Spring Boot `3.4.2`/`3.4.x` documentation drift to `3.5.16` in `README.md`, `docs/ARCHITECTURE.md`, and `docs/DEVELOPMENT_STATUS.md`.
- Updated `infra/docker-compose.yml` and `.env.example` with `POSTGRES_OWNER_*`, `POSTGRES_APP_*`, `FLOWTRACE_SECURITY_OUTBOUND_ALLOWLIST`, and `FLOWTRACE_RATE_LIMIT_FAIL_OPEN`.

## [0.1.1] - 2026-12-22

Security, container hardening, and CI/CD maintenance release.

### Security
- Upgraded `spring-boot-starter-parent` `3.4.2` → `3.5.16` (`CVE-2026-22731`, `CVE-2026-22733`).
- Upgraded `spring-kafka` `3.3.1/3.3.2` → `3.3.16` (`CVE-2026-41731`).
- Upgraded `org.postgresql:postgresql` `42.7.5` → `42.7.15` (`CVE-2025-49146`, `CVE-2026-42198`, `CVE-2026-54291`).
- Upgraded `jackson-bom` / `jackson-databind` `2.18.2` → `2.18.13` (`CVE-2026-54512`, `CVE-2026-54513`, `CVE-2026-68497`, `CVE-2026-91776`, `CVE-2026-91777`).
- Upgraded `react-router-dom` `6.x` → `7.18.8` (`CVE-2026-139998`; `npm audit --omit=dev` now reports 0 vulnerabilities).
- Hardened `demo/fintech-sandbox/bootstrap/Dockerfile`, `demo/fintech-sandbox/stubs/Dockerfile`, and `frontend/Dockerfile` (`nginxinc/nginx-unprivileged:1.27-alpine` on port `8080`, explicit `USER nginx`) to run non-root (0 Trivy `DS-0002` findings).
- Enabled strict Trivy (`exit-code: 1`) and `npm audit --omit=dev --audit-level=high` CI gates, Dependabot vulnerability alerts, and automated security updates.

### Changed
- Upgraded `org.slf4j:slf4j-api` (`sdk/`) `2.0.16` → `2.0.20`.
- Upgraded GitHub Actions: `aquasecurity/trivy-action@v0.36.0`, `actions/checkout@v7`, `actions/setup-java@v6`, `docker/setup-buildx-action@v4`, `docker/login-action@v4`.
- Updated `.github/dependabot.yml` to group minor/patch updates per ecosystem and keep core runtimes/frameworks on stable LTS tracks.

## [0.1.0] - 2026-12-22

Initial SaaS release covering Stages 1–3 of the FlowTrace roadmap (excluding payment gateway, billing, and subscription functionality).

### Added
- **Control Plane & Query API (`backend/flowtrace-api`)**:
  - Multi-tenant JWT authentication, BCrypt password hashing, RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), and PostgreSQL 16 Flyway migrations (`V1`–`V3`).
  - Row-Level Security (RLS) enforced across all 15 tenant tables and immutable `audit_logs` (`prevent_audit_log_mutation` trigger).
  - Enterprise OIDC and SAML 2.0 SSO with AES-256-GCM integration secret encryption and fail-fast `SecurityStartupValidator`.
  - Transaction Explorer APIs, Service Map, Error Intelligence (`/errors/{fingerprint}`), Performance Analytics, Kafka Monitoring (`/kafka/topics/{topic}/partitions`, `/kafka/mappings`), Plain-English Transaction Story, Golden Baselines & CI/CD regression gate, WebSocket/SSE Live Tail, Git release markers, smart alerting & HMAC-SHA256 webhooks, Jira/Linear/GitHub issue export, collaborative span comments, and tenant-isolated Kafka DLQ inspection & auditable replay.
  - Quota-only usage reporting endpoints (no payment, billing, or subscription logic).
- **Event Ingestion Engine (`backend/flowtrace-ingestion`)**:
  - High-throughput async `POST /v1/ingest/events/batch` (`202 Accepted`) with Redis-cached SHA-256 API key validation, per-project sliding-minute rate limiting (`429 Retry-After`), bounded gzip decompression (`GzipRequestDecompressionFilter`), schema validation, and Kafka raw/DLQ routing.
  - Native OpenTelemetry (OTLP/HTTP) ingestion bridge (JSON & Protobuf) with SQL, Bearer token, and stacktrace masking.
- **Stream Processor (`backend/flowtrace-processor`)**:
  - Spring Kafka batch consumer (`MANUAL_IMMEDIATE`), deterministic SHA-256 exception fingerprinting, ClickHouse `ReplacingMergeTree` writer, and materialized views (`mv_service_dependencies_1m`, `mv_error_groups`).
  - Background workers: scheduled Kafka `AdminClient` consumer-lag collector (`KafkaLagCollectorJob` → `flowtrace_kafka_lag_metrics`), periodic usage-metering rollup (`UsageMeteringRollupJob` → `usage_records`), and `RedisLiveTailPublisher`.
- **Java 21 SDK (`sdk/`)**:
  - `flowtrace-sdk-core`, `flowtrace-sdk-spring-boot-starter`, and `flowtrace-sdk-kafka` with W3C `traceparent` + `transactionId`/`correlationId` propagation, non-blocking bounded queue, default sensitive-data masking, parameterized SQL/JDBC span capture (`SqlParameterMasker` with 1:1 parity against backend `SqlSanitizer`), and head-based sampling (100% error override).
- **Web Application (`frontend/`)**:
  - React 18 / TypeScript / Vite / Tailwind CSS UI with Overview, Projects & API Keys, Transaction Explorer (Waterfall, React Flow Graph, QA Simplified Mode, Transaction Story, Trace Diff, JSON/CSV Export), Golden Baselines, Live Tail, Service Map, Kafka Monitoring, Error Intelligence, Performance Analytics, SDK & Integration, Team Management, Usage (`/usage`), and Settings/Audit Logs.
  - Guided 3-step onboarding wizard, Global Command Palette (`Cmd/Ctrl+K`), saved views & shareable URL deep links, and safe IDE deep links.
- **Infrastructure, Demo Sandbox & Verification**:
  - Multi-stage Dockerfiles, `infra/docker-compose.yml --profile demo`, FinTech microservices sandbox (`demo/fintech-sandbox`), local OIDC/SAML/Jira/Linear/GitHub/Webhook stubs, and TLS Nginx config (`infra/nginx/nginx-tls.conf` + `generate-dev-certs.sh`).
  - Maven Wrapper (`backend/mvnw*`, `sdk/mvnw*`), PostgreSQL 16 Testcontainers IT, frontend Vitest suite, E2E verification scripts (`tests/e2e/`), k6 load tests (`tests/load/`), and chaos drills (`tests/chaos/`).
  - GitHub Actions CI, Release (JAR/web artifacts + SHA-256 checksums + GHCR images), Security scan, and Dependabot workflows.

### Excluded by Design
- No payment gateway, billing, or subscription management functionality (`R5`).
