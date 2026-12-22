# FlowTrace Production Readiness Gate (Section 27 — 20-Point Evaluation)

Release evaluated: **`v0.2.0`** (hardening branch `feat/v0.2.0-hardening`).  
Evaluation date: **2026-12-22** (backend `clean verify` executed locally: **97/97 PASS**; `PostgresSecurityAndMigrationIT` pending CI `postgres-integration` because Docker daemon is stopped locally).  
Classification rules: **`PASS`** (evidenced in repo/CI), **`FAIL`** (known defect or gap failing production standard), **`UNVERIFIED`** (missing live/external evidence), **`NOT APPLICABLE`** (excluded by design). **No composite score is invented.**

> **Honest Verdict:** **NOT READY for paying-customer General Availability (GA).** `v0.2.0` closes the runtime PostgreSQL RLS gap (`V4`), SSRF blocklist (minus socket IP pinning), auth rate limiting, fail-closed ingestion rate limiting, post-commit API key eviction, processor Actuator/Prometheus, Nginx `/actuator` blocking, and Spring Boot doc drift — **but** external pen-test, KMS/Vault & key rotation, WS/SSE `?token=`, live backups/DR/rollback drills, live IdP/tracker integrations, HA infra/CA TLS, prod load/scaling benchmarks, a11y audit, and legal/privacy docs remain open.

---

## 1. Canonical 20-Point Evaluation Table (Section 27)

| # | Area | Status | Concrete Repo / CI Evidence & Honest Gap Notes |
| --- | --- | --- | --- |
| 1 | **Functional completeness** | `PASS` | Stages 1–3 core flows implemented across Control Plane, Ingestion + OTLP, Processor, Java 21 SDK, and React UI (see [DEVELOPMENT_STATUS.md](DEVELOPMENT_STATUS.md), [API_SPECIFICATION.md](API_SPECIFICATION.md)). Billing/payments excluded per `R5`. *(Live cloud IdP/tracker testing remains stub-backed; see External Assurances below.)* |
| 2 | **Architecture quality** | `PASS` | Clean control-plane (PostgreSQL) vs data-plane (Ingestion → Kafka → Processor → ClickHouse) separation with Redis cache/rate-limit/pub-sub, documented in [ARCHITECTURE.md](ARCHITECTURE.md), [DECISIONS.md](DECISIONS.md) (ADRs 001–004), and [AGENTS.md](../AGENTS.md). *(Compose is single-node dev/demo topology; HA required for GA.)* |
| 3 | **Code quality** | `PASS` | Java 21 records/DTOs, Spring Boot `3.5.16`, TypeScript `tsc` check, Maven/npm wrappers, PR template. Earlier Spring Boot `3.4.x` vs `3.5.16` doc drift **resolved in `v0.2.0`**. *(Minor caveats: Node 20 CI vs Node 22 frontend Dockerfile; `0` tests in `flowtrace-sdk-kafka`.)* |
| 4 | **Authentication** | `FAIL` | BCrypt cost 12, HMAC JWT (`jjwt 0.12.6`), OIDC/SAML SSO with Redis `SsoStateStore`, and **new `AuthRateLimitFilter`** (per-IP sliding window, `429` + `Retry-After` on `/v1/auth/*` and `/v1/sso/*`). **Remaining gaps:** `?token=<jwt>` accepted on WS/SSE query strings (log exposure risk); SSO verified only against `demo-stubs`, not live cloud IdPs. |
| 5 | **Authorization** | `PASS` | 4-role RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), `@EnableMethodSecurity`, `canManageOrganization()` / `canConfigureSdk()`, cross-tenant lookups returning `404`, and tenant-checked DLQ replay (`DlqService`). *(Note: `POST /v1/projects/*/releases` and `ci/regression-gate` are `.permitAll()` in `SecurityConfig.java` and rely on handler-level `ApiKeyOrJwtAuthHelper` checks.)* |
| 6 | **Tenant isolation** | `PASS` | App layer (`TenantContext`, ClickHouse `WHERE organization_id = ? AND project_id = ?`) **plus** runtime PostgreSQL RLS (`V4__runtime_rls_hardening.sql` `FORCE ROW LEVEL SECURITY` + fail-closed policies on all 15 tenant tables, `flowtrace_app` non-owner role, `RlsContextHelper` + `@Primary` `TenantAwareJpaTransactionManager`, `UsageMeteringRollupJob`, and 4 narrow `SECURITY DEFINER` lookups). **CI gate caveat:** `PostgresSecurityAndMigrationIT` was skipped locally (`DOCKER_UNAVAILABLE`) and must pass in GitHub Actions `postgres-integration`; managed PG owners require `BYPASSRLS` (or exemption) and existing volumes require manual `flowtrace_app` creation. |
| 7 | **Data integrity** | `PASS` | Flyway `V1`–`V4` (`ddl-auto: validate`), FKs with `ON DELETE CASCADE`, unique constraints (incl. `dlq_replays(project_id, dlq_id)`), immutable `audit_logs` trigger + `flowtrace_app` `SELECT, INSERT`-only grants, `flyway_schema_history` revoked, and ClickHouse `ReplacingMergeTree(ingested_at)`. *(Caveat: ClickHouse DDL in `init.sql` is manual.)* |
| 8 | **Security vulnerabilities** | `FAIL` | Non-root Dockerfiles (5/5), strict Trivy (`HIGH,CRITICAL`, `exit-code: '1'`), `npm audit --omit=dev` (0 prod vulns per `CHANGELOG.md`), tracked-secret CI check, **new `OutboundUrlValidator` SSRF blocklist** (no redirects, allowlist), **new post-commit Redis API key eviction**, and **new Nginx `^~ /actuator` `404` block**. **Remaining gaps:** DNS-rebinding TOCTOU caveat in `OutboundUrlValidator` (no socket IP pinning); no KMS/Vault or multi-key rotation; `SecurityStartupValidator` inactive unless `SPRING_PROFILES_ACTIVE=prod`; dev-only npm alerts deferred; default Compose uses HTTP `nginx.conf`; **no external pen-test**. |
| 9 | **Privacy controls** | `PASS` | `SensitiveDataMasker`, `SqlParameterMasker` ↔ `SqlSanitizer` 1:1 parity, `OtlpTraceMapper` masking, `SensitiveAttributeGuard` blocking unmasked baseline assertions, and local-only deterministic error fingerprinting (no external AI sharing). *(Caveats: per-project `retention_days` not wired to ClickHouse TTL; hosted SaaS Privacy Policy/DPA/GDPR deletion workflow not implemented.)* |
| 10 | **Error handling** | `PASS` | `GlobalExceptionHandler`, poison-pill DLQ routing in `EventStreamConsumer` (`MANUAL_IMMEDIATE`), bounded `10 MiB` `GzipRequestDecompressionFilter` (`400`/`413`), **fail-closed `RateLimiterService`** (`429` + `Retry-After: 60` quota / `503` + `Retry-After: 5` Redis outage), and bounded 3s/5s alert webhook timeouts. *(Caveat: failed alert webhooks record `FAILED` with no retry/backoff queue.)* |
| 11 | **Reliability** | `FAIL` | Kafka buffering, `acks: 1`, `retries: 3`, fail-closed rate limiter, and scripted single-node Kafka restart + DLQ replay drill (`tests/chaos/chaos-drill.{sh,ps1}`). **Gaps:** Default Compose is single-node (PG/CH/Redis/Kafka); no webhook retry queue; no HA/multi-AZ failover or network-partition chaos test evidence; external integrations unverified live. |
| 12 | **Scalability** | `UNVERIFIED` | Stateless async Ingestion, 6-partition Kafka topic, ClickHouse columnar MVs, and Redis caching support horizontal design, **but** no multi-replica autoscaling test, Kafka rebalance test, or growth-tier capacity benchmark exists in the repo. |
| 13 | **Performance** | `FAIL` | Previously reported local `k6-ingestion-load.js` on a constrained `3.7 GiB` 11-container host measured **`132–185 ms` p95/p99** vs `25/50 ms` script thresholds. No production-sized benchmark or `k6-otlp-and-query-load.js` prod run is recorded. |
| 14 | **Test coverage of critical behavior** | `PASS` | **42 automated test files** (`32` backend Java — **97/97 PASS locally in `v0.2.0`** — `4` SDK Java, `6` frontend Vitest incl. `IdeDeepLink` XSS probe) gated by `ci.yml` + `release.yml`. *(Gaps: `0` tests in `flowtrace-sdk-kafka` and `demo/fintech-sandbox`; no browser Playwright/Cypress E2E; `PostgresSecurityAndMigrationIT` must pass in CI.)* |
| 15 | **Accessibility** | `UNVERIFIED` | No automated `axe-core`/Lighthouse accessibility check, keyboard-focus audit, screen-reader check, or WCAG report exists in the repo or CI. |
| 16 | **Observability** | `PASS` | All 3 backend services (`flowtrace-api:8080`, `flowtrace-ingestion:8081`, and **`flowtrace-processor:8082`** internal-only) expose Actuator `health,info,metrics,prometheus` via `micrometer-registry-prometheus`; external `/actuator` returns `404` in Nginx. *(Caveat: external Grafana dashboards / Alertmanager paging rules must be wired by the operator.)* |
| 17 | **Deployment reproducibility** | `PASS` | `ci.yml`, `release.yml`, `security.yml`, Maven/npm wrappers, pinned base images, 5 multi-stage non-root Dockerfiles, GHCR `0.2.0` + SHA-256 checksums, and `docker compose --profile demo config -q`. *(Caveats: remote GitHub branch-protection API state not queried offline; prod CA TLS certs not bundled; `init.sql` creates `flowtrace_app` on fresh volumes only.)* |
| 18 | **Backup and recovery** | `UNVERIFIED` | Manual `pg_dump`/`pg_restore` and ClickHouse backup outlines are in [RUNBOOK.md](RUNBOOK.md), **but** no automated backup cronjobs, WAL/PITR config, off-site encrypted snapshots, or live restore drill evidence exist. |
| 19 | **Rollback capability** | `UNVERIFIED` | Immutable GHCR tags and release JARs allow stateless image rollback (documented in [DEPLOYMENT.md](DEPLOYMENT.md)), **but** Flyway Community Edition lacks automated Undo migrations and no live rollback drill has been executed or recorded. |
| 20 | **Documentation** | `PASS` | `AGENTS.md`, `THREAT_MODEL.md`, `DEPLOYMENT.md`, `RUNBOOK.md`, `TESTING.md`, `KNOWN_ISSUES.md`, `PRODUCTION_READINESS_GATE.md`, 8 existing design docs, and `CHANGELOG.md` — all aligned on `v0.2.0` and Spring Boot `3.5.16`. |

### Summary Tally (No Invented Score)
- `PASS`: **12** (`#1, #2, #3, #5, #6, #7, #9, #10, #14, #16, #17, #20`)
- `FAIL`: **4** (`#4, #8, #11, #13`)
- `UNVERIFIED`: **4** (`#12, #15, #18, #19`)
- `NOT APPLICABLE`: **0** *(within canonical 20 areas; see Scope Exclusions below)*
*(Total: 12 + 4 + 4 + 0 = **20**.)*

### Scope Exclusions & External Assurance Notes
| Item | Status | Justification / Note |
| --- | --- | --- |
| **Billing, payments & subscriptions (`R5`)** | `NOT APPLICABLE` | Intentionally excluded by `R5`. CI `guardrails-and-compose` rejects billing/payment/subscription terms in `backend/`, `sdk/`, and `frontend/src/`. Quota-only utilization lives at `/usage`. |
| **External third-party penetration test** | `UNVERIFIED` | Not performed; automated Trivy/`npm audit` scans are insufficient for paying-customer GA. |
| **Production CA TLS certificates** | `UNVERIFIED` | `infra/nginx/nginx-tls.conf` exists; only self-signed dev certs (`generate-dev-certs.sh`) ship in repo. |
| **Live cloud IdP / tracker / webhook integrations** | `UNVERIFIED` | OIDC, SAML 2.0, Jira, Linear, GitHub, and webhooks tested only against local `demo/fintech-sandbox/stubs/server.js`. |
| **Hosted SaaS legal, privacy & compliance (ToS/DPA/SOC 2/ISO)** | `UNVERIFIED` | MIT `LICENSE` covers source only; no hosted-SaaS ToS, Privacy Policy, DPA, GDPR deletion workflow, or compliance attestation exists. |

---

## 2. Explicit Blockers for Paying-Customer GA

Before onboarding paying production customers on a hosted multi-tenant deployment, close **all** of the following:

1. **External third-party penetration test** covering multi-tenant auth, OIDC/SAML, API keys, ingestion/OTLP, DLQ replay, and webhook/tracker integrations — remediate all High/Critical findings.
2. **KMS / Vault secret management & rotation:** replace static env-only master/JWT keys with KMS/Vault envelope encryption, implement dual-key rotation (`kid` for JWT, `enc:v2:` for secrets), and activate `SPRING_PROFILES_ACTIVE=prod` in prod manifests.
3. **Remaining runtime hardening:** add socket IP pinning / egress proxy for `OutboundUrlValidator` (closing DNS-rebinding TOCTOU), replace `?token=<jwt>` on WS/SSE with short-lived tickets, configure managed-PG `BYPASSRLS` owner role & manual `flowtrace_app` provisioning on existing volumes, and configure trusted proxy IPs for `AuthRateLimitFilter`.
4. **Automated backups, live DR restore & rollback drills:** configure encrypted PostgreSQL PITR and ClickHouse off-site snapshots, execute timed restore and release rollback drills, and record measured RTO/RPO.
5. **Live cloud integration verification:** validate OIDC/SAML (e.g., Okta, Entra ID), Jira, Linear, GitHub, Slack, and PagerDuty against real non-stub cloud tenants.
6. **Production-grade HA infrastructure & CA TLS:** deploy Multi-AZ PG, replicated ClickHouse, HA Redis with auth/TLS, multi-broker Kafka (RF=3, TLS/SASL), CA-signed TLS certificates, and edge rate limiting.
7. **Alerting dashboards & webhook retry queue:** attach Prometheus/Grafana dashboards & paging rules to `/actuator/prometheus` (`8080`/`8081`/`8082`) and add retry/backoff handling for failed alert webhooks.
8. **Production load, scaling & soak benchmarking:** benchmark `k6-ingestion-load.js` and `k6-otlp-and-query-load.js` on production-sized hardware (not a 3.7 GiB laptop), confirm target p95/p99 latency, horizontal scaling behavior, and zero event loss under sustained peak + burst traffic.
9. **Hosted SaaS legal/privacy, accessibility & governance:** publish ToS, Privacy Policy, DPA/retention/deletion procedures (including per-project ClickHouse TTL wiring), run a WCAG accessibility audit, and confirm GitHub branch protection rules on `main`.
