# FlowTrace Testing Strategy & Verification Matrix

Version: `v0.2.0` (grounded in repository files).

> **Verification note:** In the `v0.2.0` hardening verification pass (`#25`), `backend/` `.mvnw.cmd -B clean verify` ran and passed **97/97 tests** (`flowtrace-common`: 21, `flowtrace-api`: 38, `flowtrace-ingestion`: 30, `flowtrace-processor`: 8) and `docker compose -f infra/docker-compose.yml --profile demo config -q` exited `0`. `PostgresSecurityAndMigrationIT` was **not** run locally (`DOCKER_UNAVAILABLE=true`) and is gated by CI `postgres-integration`. Frontend Vitest, E2E, k6, and chaos suites were not re-run locally in this pass.

---

## 1. Automated Test Inventory (42 Test Files)

| Layer / Module | Test Files | Primary Runner / Harness | Scope |
| --- | --- | --- | --- |
| `backend/flowtrace-common` | `2` | JUnit 5 (`mvnw verify`) | `SqlSanitizer` unit & edge-case tests |
| `backend/flowtrace-api` | `20` | JUnit 5, Spring Boot Test, MockMvc (H2 PostgreSQL mode, `flyway.enabled=false`) + Testcontainers (`postgres:16-alpine`) | Auth/JWT, `AuthRateLimitFilterTest`, `OutboundUrlValidatorTest`, `ProjectServiceRevocationTest`, Tenant Isolation, Alerting/HMAC, Golden Baselines & `SensitiveAttributeGuard`, Span Comments, Crypto & `SecurityStartupValidator`, DLQ isolation/replay/audit, Live Tail, Trace Assembly & QA Diff, OIDC/SAML SSO & edge cases, Transaction Story, Ticket Export stubs, `Stage2Stage3AcceptanceTest`, `PostgresSecurityAndMigrationIT` (`V1`–`V4` + `FORCE RLS` + 4 `SECURITY DEFINER` fns) |
| `backend/flowtrace-ingestion` | `7` | JUnit 5 / MockMvc | `IngestionServiceTest`, `IngestionControllerTest`, `OtlpIngestionControllerTest`, `GzipRequestDecompressionFilterTest`, `OtlpAndGzipBoundaryProbeTest`, `RateLimiterServiceTest` (fail-closed `503`/`429`), `ApiKeyAuthServiceTest` |
| `backend/flowtrace-processor` | `3` | JUnit 5 | `ErrorFingerprintUtilTest`, `KafkaLagCollectorJobTest`, `UsageMeteringRollupJobTest` (incl. `/actuator/health` & `/actuator/prometheus`) |
| `sdk/flowtrace-sdk-core` | `3` | JUnit 5 | `SensitiveDataMaskerTest`, `SqlParameterMaskerTest`, `TraceContextTest` |
| `sdk/flowtrace-sdk-spring-boot-starter` | `1` | JUnit 5 | `FlowTraceDataSourceProxyTest` |
| `sdk/flowtrace-sdk-kafka` | **`0`** | — | **Gap:** No automated unit/integration test files yet |
| `demo/fintech-sandbox` | **`0`** | Packaged with `-DskipTests` | Exercised only indirectly via `tests/e2e/verify-all.{sh,ps1}` |
| `frontend/src/__tests__` | `6` | Vitest `2.1.8` (`jsdom`) + Testing Library | `CommandPalette`, `DeepLinkAndProjectContext`, `Gate2EdgeCaseProbes` (incl. `IdeDeepLink` XSS scheme block), `OnboardingWizard`, `TransactionStoryPanel`, `UsagePage` |

---

## 2. Verification Suites & Exact Commands

### 2.1 Unit, MockMvc & Frontend Tests
```bash
# Java 21 SDK (installs to ~/.m2 for demo sandbox)
cd sdk && ./mvnw -B clean install

# Backend services (unit + MockMvc on H2 PostgreSQL mode)
cd ../backend && ./mvnw -B clean verify

# Frontend type-check, Vite production build & Vitest
cd ../frontend && npm ci && npm run build && npm test

# Demo sandbox packaging (no tests)
cd .. && ./sdk/mvnw -B -f demo/fintech-sandbox/pom.xml clean package -DskipTests
```
*(Windows PowerShell 5.1: replace `./mvnw` with `.\mvnw.cmd` and chain commands with `;`.)*

### 2.2 PostgreSQL 16 Testcontainers Integration Suite
Runs real Flyway `V1`–`V4` migrations on `postgres:16-alpine`, provisions non-superuser `NOBYPASSRLS` role `flowtrace_app`, asserts `relforcerowsecurity=true` and fail-closed `NULL`/`''`/malformed UUID isolation across **all 15 tenant tables**, verifies tx-local reset, checks `audit_logs` & `flyway_schema_history` least-privilege `42501`, tests all 4 `SECURITY DEFINER` lookup functions, and verifies `audit_logs` rejects `UPDATE`/`DELETE` via trigger. Note: uses `@Testcontainers(disabledWithoutDocker = true)` — if Docker is unavailable locally, the test skips cleanly rather than failing!

```bash
cd backend && ./mvnw -B -pl flowtrace-api -am verify \
  -Dgroups=integration \
  -Dtest=PostgresSecurityAndMigrationIT \
  -Dsurefire.failIfNoSpecifiedTests=false
```

### 2.3 End-to-End Stack Verification (`tests/e2e/verify-all.{sh,ps1}`)
Requires running `docker compose -f infra/docker-compose.yml --profile demo up -d --build`. Covers 7 checks:
1. Nginx SPA frontend reachable (`/`).
2. Demo login & `FinTech Checkout Platform` project lookup.
3. FinTech sandbox triggers (`/demo/trigger/checkout`, `slow-db`, `fraud-error`).
4. Transaction Story step assembly (`>= 4` steps).
5. CI/CD Golden Baseline regression gate (`passed == true`).
6. Ticket export (`GITHUB` stub) & HMAC-signed alert webhook delivery (`DELIVERED`).
7. OIDC SSO discovery (`demo-stubs`) & ClickHouse Kafka lag metrics (`>= 1` row).

```bash
./tests/e2e/verify-all.sh          # bash
.\tests\e2e\verify-all.ps1         # PowerShell
```

### 2.4 Load & Performance Benchmarks (`tests/load/`)
Requires running stack + valid `ft_live_*` API key (`FLOWTRACE_API_KEY`).

| Script | Default Profile | Script Thresholds |
| --- | --- | --- |
| `tests/load/k6-ingestion-load.js` | `30s` ramp → `1m` @ `100` VUs → `30s` ramp-down (2 events/req, out-of-order spans + 5% duplicate `eventId`) | `http_req_duration`: `p(95)<25`, `p(99)<50` ms; `http_req_failed`: `rate<0.01` |
| `tests/load/k6-otlp-and-query-load.js` | `10s` ramp → `30s` @ `20` VUs → `10s` ramp-down (OTLP JSON + optional `/transactions?size=10` query if `FLOWTRACE_JWT_TOKEN` & `FLOWTRACE_PROJECT_ID` set) | `http_req_duration`: `p(95)<250`, `p(99)<500` ms; `http_req_failed`: `rate<0.01` |

```bash
FLOWTRACE_API_KEY=ft_live_your_key k6 run tests/load/k6-ingestion-load.js
FLOWTRACE_API_KEY=ft_live_your_key FLOWTRACE_JWT_TOKEN=<jwt> FLOWTRACE_PROJECT_ID=<id> \
  k6 run tests/load/k6-otlp-and-query-load.js
```

### 2.5 Chaos & Retention Drills (`tests/chaos/chaos-drill.{sh,ps1}`)
Requires running Compose demo stack. Exercises:
- **Drill A:** Kafka broker container restart (`docker restart flowtrace-kafka`) — verifies pre-restart and post-restart traces both land in ClickHouse.
- **Drill B:** Invalid `schemaVersion: "0.9"` DLQ injection → tenant-scoped idempotent replay (`replayedCount=1`, repeat `replayedCount=0`, `skippedCount>=1`) → trace landing → `DLQ_REPLAYED` audit log.
- **Drill C:** ClickHouse DDL TTL verification (`90 DAY` on `flowtrace_events`, `30 DAY` on `flowtrace_kafka_lag_metrics`).

```bash
./tests/chaos/chaos-drill.sh       # bash
.\tests\chaos\chaos-drill.ps1      # PowerShell
```

### 2.6 CI Security & Guardrail Checks (`.github/workflows/security.yml` & `ci.yml`)
```bash
# R5 non-billing guardrail (mirrors ci.yml)
# Trivy scan: scanners=vuln,secret,misconfig, severity=HIGH,CRITICAL, exit-code=1, ignore-unfixed=true
# Production npm audit:
cd frontend && npm audit --omit=dev --audit-level=high
```

---

## 3. Honest Execution & Verification Matrix

| Check | Automated in CI? | Current Status & Evidence | Caveats |
| --- | --- | --- | --- |
| SDK unit tests (`flowtrace-sdk-core`, starter) | Yes (`ci.yml`, `release.yml`) | **CI-gated** (`v0.1.1` released) | `flowtrace-sdk-kafka` has 0 tests |
| Backend unit & MockMvc tests (`32` files) | Yes (`ci.yml`, `release.yml`) | **PASS locally (`97/97` tests) & CI-gated** | Uses H2 PostgreSQL mode (`flyway.enabled=false`); does not execute real PostgreSQL/ClickHouse/Kafka/Redis |
| PostgreSQL 16 Testcontainers IT (`PostgresSecurityAndMigrationIT`) | Yes (`ci.yml`) | **CI-gated** (`DOCKER_UNAVAILABLE=true` locally) | Tests `V1`–`V4` `FORCE ROW LEVEL SECURITY`, fail-closed policies, least-privilege grants, and all 4 `SECURITY DEFINER` functions on real `postgres:16-alpine` |
| Frontend build + Vitest (`6` files) | Yes (`ci.yml`, `release.yml`) | **CI-gated** (`v0.1.1` released) | No browser E2E (Playwright/Cypress) suite in repo |
| R5 non-billing guardrail + Compose validation + `bash -n` | Yes (`ci.yml`) | **CI-gated** | Checks `backend/ sdk/ frontend/src/` only |
| Trivy `HIGH`/`CRITICAL` + `npm audit --omit=dev` | Yes (`security.yml`) | **CI-gated** (`exit-code: '1'`; 0 prod npm vulns per `CHANGELOG.md`) | Dev-only npm transitive alerts deferred (see [KNOWN_ISSUES.md](KNOWN_ISSUES.md)) |
| E2E stack script (`tests/e2e/verify-all.{sh,ps1}`) | **No** (manual/local) | **Environment-constrained / stub-backed** | Runs against local `demo-stubs` rather than live cloud IdPs/trackers; not executed in CI |
| Chaos drill (`tests/chaos/chaos-drill.{sh,ps1}`) | **No** (manual/local) | **Partial / single-node only** | Tests single-node Kafka restart + DLQ replay + DDL TTL; does **not** test PG/CH/Redis failover, network partitions, or multi-AZ loss |
| k6 ingestion benchmark (`k6-ingestion-load.js`) | **No** (manual/local) | **Target NOT met on constrained dev host** | Previously reported local run on a constrained `3.7 GiB` 11-container Docker Desktop host measured **`132–185 ms` p95/p99** vs `25/50 ms` script thresholds. **Production-scale benchmark: UNVERIFIED.** |
| k6 OTLP & query benchmark (`k6-otlp-and-query-load.js`) | **No** (manual/local) | **UNVERIFIED at prod scale** | No production-sized dataset or multi-replica benchmark recorded in repo |
| Live cloud OIDC/SAML, Jira, Linear, GitHub, Slack/PagerDuty | **No** | **UNVERIFIED** | Verified only against local `demo/fintech-sandbox/stubs/server.js` |
| Backup & restore drill (PostgreSQL / ClickHouse) | **No** | **UNVERIFIED** | No automated backup/restore scripts or drill evidence in repo |
| External third-party penetration test | **No** | **UNVERIFIED / Not performed** | Required before paying-customer GA |
| Playwright/Cypress browser E2E + accessibility/responsive audit | **No** | **UNVERIFIED** | Only jsdom Vitest component tests exist |
