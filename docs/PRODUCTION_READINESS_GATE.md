# FlowTrace Production Readiness Gate (Section 27 — 20-Point Evaluation)

Release evaluated: **`v0.1.1`** (`main` @ `95639be`)  
Evaluation date: **2026-12-22** (documentation-only audit — no tests/scans were re-executed during this pass).  
Classification rules: **`PASS`** (evidenced in repo/CI), **`FAIL`** (known defect or gap failing production standard), **`UNVERIFIED`** (missing live/external evidence), **`NOT APPLICABLE`** (excluded by design). **No composite score is invented.**

> **Honest Verdict:** **NOT READY for paying-customer General Availability (GA).** FlowTrace `v0.1.1` is a well-engineered, CVE-patched, non-root-hardened SaaS **release candidate / pilot platform**, but multiple security, runtime RLS, DR/backup, live integration, observability, and load-validation blockers remain open (see Section 2).

---

## 1. Canonical 20-Point Evaluation Table (Section 27)

| # | Area | Status | Concrete Repo / CI Evidence & Honest Gap Notes |
| --- | --- | --- | --- |
| 1 | **Functional completeness** | `PASS` | Stages 1–3 core flows implemented across Control Plane, Ingestion + OTLP, Processor, Java 21 SDK, and React UI (see [DEVELOPMENT_STATUS.md](DEVELOPMENT_STATUS.md), [API_SPECIFICATION.md](API_SPECIFICATION.md)). Billing/payments excluded per `R5`. *(Live cloud IdP/tracker testing remains stub-backed; see External Assurances below.)* |
| 2 | **Architecture quality** | `PASS` | Clean control-plane (PostgreSQL) vs data-plane (Ingestion → Kafka → Processor → ClickHouse) separation with Redis cache/rate-limit/pub-sub, documented in [ARCHITECTURE.md](ARCHITECTURE.md), [DECISIONS.md](DECISIONS.md) (ADRs 001–004), and [AGENTS.md](../AGENTS.md). *(Compose is single-node dev/demo topology; HA required for GA.)* |
| 3 | **Code quality** | `PASS` | Java 21 records/DTOs, Spring Boot `3.5.16`, TypeScript `tsc` check, Maven/npm wrappers, PR template. *(Minor caveats: Spring Boot `3.4.x` vs `3.5.16` drift in 3 older docs; Node 20 CI vs Node 22 frontend Dockerfile; `0` tests in `flowtrace-sdk-kafka`.)* |
| 4 | **Authentication** | `FAIL` | BCrypt cost 12, HMAC JWT (`jjwt 0.12.6`), and OIDC/SAML SSO with single-use Redis `SsoStateStore` exist. **Gaps:** No per-IP/account rate limiting or lockout on `/v1/auth/login` or `/v1/auth/register`; `?token=<jwt>` accepted on WS/SSE query strings (log exposure risk); SSO verified only against `demo-stubs`, not live cloud IdPs. |
| 5 | **Authorization** | `PASS` | 4-role RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), `@EnableMethodSecurity`, `canManageOrganization()` / `canConfigureSdk()`, cross-tenant lookups returning `404`, and tenant-checked DLQ replay (`DlqService`). *(Note: `POST /v1/projects/*/releases` and `ci/regression-gate` are `.permitAll()` in `SecurityConfig.java` and rely on handler-level `ApiKeyOrJwtAuthHelper` checks.)* |
| 6 | **Tenant isolation** | `FAIL` | App layer (`TenantContext`, repository scoping, ClickHouse `WHERE organization_id = ? AND project_id = ?`) and structural DB test (`PostgresSecurityAndMigrationIT` across 15 RLS tables) exist; `flowtrace-processor`'s `UsageMeteringRollupJob` calls `set_config('app.current_org_id', ?, true)`. **Gaps:** `flowtrace-api` and `flowtrace-ingestion` do **not** bind `set_config('app.current_org_id', ...)`, policies allow `NULL`/`''`, `FORCE ROW LEVEL SECURITY` is absent, and Compose connects as schema owner `flowtrace`. |
| 7 | **Data integrity** | `PASS` | Flyway `V1`–`V3` (`ddl-auto: validate`), FKs with `ON DELETE CASCADE`, unique constraints (incl. `dlq_replays(project_id, dlq_id)`), immutable `audit_logs` trigger (`trg_prevent_audit_log_mutation`), and ClickHouse `ReplacingMergeTree(ingested_at)`. *(Caveats: ClickHouse DDL in `init.sql` is manual; DB owner retains DDL rights to alter triggers unless separated.)* |
| 8 | **Security vulnerabilities** | `FAIL` | Non-root Dockerfiles (5/5), strict Trivy (`HIGH,CRITICAL`, `exit-code: '1'`), `npm audit --omit=dev --audit-level=high` (0 prod vulns per `CHANGELOG.md`; not re-run in this docs-only pass), and tracked-secret CI check exist. **Gaps:** No outbound SSRF IP/metadata blocklist in `AlertWebhookDispatcher`/`IssueTrackerClient`; no KMS/Vault or multi-key rotation; `SecurityStartupValidator` inactive unless `SPRING_PROFILES_ACTIVE=prod`; 5-min Redis API key revocation window; dev-only npm alerts deferred; default Compose uses HTTP `nginx.conf`; **no external pen-test**. |
| 9 | **Privacy controls** | `PASS` | `SensitiveDataMasker`, `SqlParameterMasker` ↔ `SqlSanitizer` 1:1 parity, `OtlpTraceMapper` masking, `SensitiveAttributeGuard` blocking unmasked baseline assertions, and local-only deterministic error fingerprinting (no external AI sharing). *(Caveats: per-project `retention_days` not wired to ClickHouse TTL; hosted SaaS Privacy Policy/DPA/GDPR deletion workflow not implemented.)* |
| 10 | **Error handling** | `PASS` | `GlobalExceptionHandler`, poison-pill DLQ routing in `EventStreamConsumer` (`MANUAL_IMMEDIATE`), bounded `10 MiB` `GzipRequestDecompressionFilter` (`400`/`413`), `429 Retry-After`, and bounded 3s/5s alert webhook timeouts. *(Caveats: `RateLimiterService` fails open on Redis `null`; failed alert webhooks record `FAILED` with no retry/backoff queue.)* |
| 11 | **Reliability** | `FAIL` | Kafka buffering, `acks: 1`, `retries: 3`, and scripted single-node Kafka restart + DLQ replay drill (`tests/chaos/chaos-drill.{sh,ps1}`) exist. **Gaps:** Default Compose is single-node (PG/CH/Redis/Kafka); no webhook retry queue; `RateLimiterService` fails open; no HA/multi-AZ failover or network-partition chaos test evidence; external integrations unverified live. |
| 12 | **Scalability** | `UNVERIFIED` | Stateless async Ingestion, 6-partition Kafka topic, ClickHouse columnar MVs, and Redis caching support horizontal design, **but** no multi-replica autoscaling test, Kafka rebalance test, or growth-tier capacity benchmark exists in the repo. |
| 13 | **Performance** | `FAIL` | Previously reported local `k6-ingestion-load.js` on a constrained `3.7 GiB` 11-container host measured **`132–185 ms` p95/p99** vs `25/50 ms` script thresholds. No production-sized benchmark or `k6-otlp-and-query-load.js` prod run is recorded. |
| 14 | **Test coverage of critical behavior** | `PASS` | 36 automated test files (`26` backend Java incl. `PostgresSecurityAndMigrationIT` & `Stage2Stage3AcceptanceTest`, `4` SDK Java, `6` frontend Vitest incl. `IdeDeepLink` XSS probe) gated by `ci.yml` + `release.yml`. *(Gaps: `0` tests in `flowtrace-sdk-kafka` and `demo/fintech-sandbox`; no browser Playwright/Cypress E2E.)* |
| 15 | **Accessibility** | `UNVERIFIED` | No automated `axe-core`/Lighthouse accessibility check, keyboard-focus audit, screen-reader check, or WCAG report exists in the repo or CI. |
| 16 | **Observability** | `FAIL` | `flowtrace-api` and `flowtrace-ingestion` expose Actuator `health,info,metrics`. **Gaps:** `flowtrace-processor` has **no HTTP/Actuator endpoint** (Compose uses `pgrep`); no Micrometer Prometheus registry; no dashboards/alerts monitoring FlowTrace itself. |
| 17 | **Deployment reproducibility** | `PASS` | `ci.yml`, `release.yml`, `security.yml`, Maven/npm wrappers, pinned base images, 5 multi-stage non-root Dockerfiles, GHCR `0.1.1` + SHA-256 checksums, and `docker compose --profile demo config -q`. *(Caveats: remote GitHub branch-protection API state not queried offline; prod CA TLS certs not bundled.)* |
| 18 | **Backup and recovery** | `UNVERIFIED` | Manual `pg_dump`/`pg_restore` and ClickHouse backup outlines are in [RUNBOOK.md](RUNBOOK.md), **but** no automated backup cronjobs, WAL/PITR config, off-site encrypted snapshots, or live restore drill evidence exist. |
| 19 | **Rollback capability** | `UNVERIFIED` | Immutable GHCR tags and release JARs allow stateless image rollback (documented in [DEPLOYMENT.md](DEPLOYMENT.md)), **but** Flyway Community Edition lacks automated Undo migrations and no live rollback drill has been executed or recorded. |
| 20 | **Documentation** | `PASS` | `AGENTS.md`, `THREAT_MODEL.md`, `DEPLOYMENT.md`, `RUNBOOK.md`, `TESTING.md`, `KNOWN_ISSUES.md`, `PRODUCTION_READINESS_GATE.md`, 8 existing design docs, and `CHANGELOG.md`. *(Minor drift: Spring Boot `3.4.x` vs `3.5.16` in 3 older docs tracked in [KNOWN_ISSUES.md](KNOWN_ISSUES.md).)* |

### Summary Tally (No Invented Score)
- `PASS`: **10** (`#1, #2, #3, #5, #7, #9, #10, #14, #17, #20`)
- `FAIL`: **6** (`#4, #6, #8, #11, #13, #16`)
- `UNVERIFIED`: **4** (`#12, #15, #18, #19`)
- `NOT APPLICABLE`: **0** *(within canonical 20 areas; see Scope Exclusions below)*
*(Total: 10 + 6 + 4 + 0 = **20**.)*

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
2. **Active runtime PostgreSQL RLS enforcement:** dedicated `NOBYPASSRLS` DB role for app services, transaction-scoped `set_config('app.current_org_id', ...)` across `flowtrace-api` and `flowtrace-ingestion` (matching `UsageMeteringRollupJob`), fail-closed policies (rejecting unset context on tenant queries), and `FORCE ROW LEVEL SECURITY`.
3. **KMS / Vault secret management & rotation:** replace static env-only master/JWT keys with KMS/Vault envelope encryption, implement dual-key rotation (`kid` for JWT, `enc:v2:` for secrets), activate `SPRING_PROFILES_ACTIVE=prod` in prod manifests, and evict Redis API key cache on revocation.
4. **Outbound SSRF, auth rate-limiting & fail-closed defenses:** block private/loopback/metadata egress IPs on webhook & tracker calls, rate-limit `/v1/auth/*`, fail-safe (or bounded degraded mode) in `RateLimiterService`, and replace `?token=<jwt>` on WS/SSE with short-lived tickets.
5. **Automated backups, live DR restore & rollback drills:** configure encrypted PostgreSQL PITR and ClickHouse off-site snapshots, execute timed restore and release rollback drills, and record measured RTO/RPO.
6. **Live cloud integration verification:** validate OIDC/SAML (e.g., Okta, Entra ID), Jira, Linear, GitHub, Slack, and PagerDuty against real non-stub cloud tenants.
7. **Production-grade HA infrastructure & CA TLS:** deploy Multi-AZ PG, replicated ClickHouse, HA Redis with auth/TLS, multi-broker Kafka (RF=3, TLS/SASL), CA-signed TLS certificates, and edge rate limiting.
8. **Platform observability & alerting:** add Actuator/health + metrics endpoint to `flowtrace-processor`, add Micrometer Prometheus registry across backend services, add dead-letter/retry handling for failed alert webhooks, and wire operational dashboards/paging for FlowTrace itself.
9. **Production load, scaling & soak benchmarking:** benchmark `k6-ingestion-load.js` and `k6-otlp-and-query-load.js` on production-sized hardware (not a 3.7 GiB laptop), confirm target p95/p99 latency, horizontal scaling behavior, and zero event loss under sustained peak + burst traffic.
10. **Hosted SaaS legal/privacy, accessibility & governance:** publish ToS, Privacy Policy, DPA/retention/deletion procedures (including per-project ClickHouse TTL wiring), run a WCAG accessibility audit, confirm GitHub branch protection rules on `main`, and fix the minor Spring Boot `3.4.x` vs `3.5.16` doc drift.
