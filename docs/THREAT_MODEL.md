# FlowTrace Threat Model

Version: `v0.1.1` (grounded in repository inspection at commit `95639be`).  
Purpose: Identify assets, trust boundaries, attack surfaces, actors, abuse cases, code-verified controls, and **honest residual risks**. This document is **not** a substitute for an independent third-party penetration test.

---

## 1. Assets

| Asset | Location | Confidentiality | Integrity | Availability |
| --- | --- | --- | --- | --- |
| User credentials (`password_hash`) | PostgreSQL `users` | Critical | Critical | High |
| JWT signing secret (`FLOWTRACE_JWT_SECRET`) | Runtime env / secret store | Critical | Critical | High |
| Master encryption key (`FLOWTRACE_MASTER_KEY`) | Runtime env / secret store | Critical | Critical | High |
| Encrypted integration secrets (OIDC/SAML client secrets, Jira/Linear/GitHub tokens, alert webhook HMAC secrets) | PostgreSQL `sso_configs`, `issue_tracker_configs`, `alert_rules` (`enc:v1:`) | Critical | High | Medium |
| Ingestion API keys (`ft_live_*`) | Plaintext shown once; SHA-256 `key_hash` in PostgreSQL `api_keys`; cached 5 min in Redis | High | Critical | High |
| Immutable security audit logs | PostgreSQL `audit_logs` | High | Critical | High |
| Customer telemetry & trace spans (may carry residual PII if unmasked) | Kafka `flowtrace.events.raw` / `dlq`, ClickHouse `flowtrace_events`, Redis Live Tail pub/sub | High | High | High |
| Golden baselines & regression assertions | PostgreSQL `golden_baselines` | Medium | High | Medium |
| Release artifacts & container images | GitHub Releases, `ghcr.io/hariharansubburaj20-bot/flowtrace-*` | Low | Critical | High |

---

## 2. Trust Boundaries & Architecture

```mermaid
flowchart LR
    subgraph External["Untrusted External Zone"]
        Browser["Browser SPA Users"]
        SDK["Customer Services (SDK / OTLP)"]
        CI["CI/CD Regression Gate"]
        IdP["External OIDC/SAML IdP"]
        Tracker["Jira / Linear / GitHub / Webhooks"]
    end

    subgraph Edge["DMZ / Edge Proxy"]
        Nginx["Nginx Reverse Proxy (80/443 TLS)"]
    end

    subgraph App["Internal App Network (Docker / Private VPC)"]
        Web["flowtrace-web (non-root nginx:8080)"]
        Api["flowtrace-api (8080, non-root)"]
        Ingest["flowtrace-ingestion (8081, non-root)"]
        Proc["flowtrace-processor (non-root worker)"]
    end

    subgraph Data["Internal Data Stores"]
        PG["PostgreSQL 16 (5432)"]
        CH["ClickHouse 24.8 (8123/9000)"]
        Redis["Redis 7.4 (6379)"]
        Kafka["Apache Kafka KRaft (9092)"]
    end

    Browser -->|"HTTPS (TLS 1.2/1.3 in nginx-tls.conf)"| Nginx
    SDK -->|"X-FlowTrace-Key + JSON/Proto/Gzip"| Nginx
    CI -->|"Bearer JWT or X-FlowTrace-Key"| Nginx
    Nginx --> Web
    Nginx -->|"/v1/ and /ws/"| Api
    Nginx -->|"/v1/ingest/, /v1/otlp/, /v1/traces"| Ingest
    Api -->|"OIDC/SAML Auth Flows"| IdP
    Api -->|"Outbound REST / HMAC POST"| Tracker
    Api --> PG
    Api --> CH
    Api --> Redis
    Api --> Kafka
    Ingest -->|"Cache-miss SELECT"| PG
    Ingest --> Redis
    Ingest --> Kafka
    Kafka --> Proc
    Proc --> CH
    Proc --> PG
    Proc --> Redis
```

Key trust boundaries:
1. **Internet → Nginx Edge**: Unauthenticated/spoofed headers, oversized payloads, gzip bombs, CSRF/XSS, credential stuffing.
2. **Nginx → `flowtrace-api` / `flowtrace-ingestion`**: JWT validation (`Bearer` or WS/SSE `?token=`), API key resolution (`X-FlowTrace-Key`), CORS origin allowlist, `X-Forwarded-Proto`.
3. **Tenant A ↔ Tenant B (shared multi-tenant compute & stores)**: Cross-org/cross-project read/write/DLQ replay/Live Tail leakage.
4. **`flowtrace-api` → External Integrations**: OIDC/SAML assertions, outbound Jira/Linear/GitHub/webhook URLs (SSRF surface).
5. **Runtime App → Internal Data Stores**: PostgreSQL owner vs non-owner role, unauthenticated Redis/Kafka plaintext inside Docker network, ClickHouse shared credentials.
6. **Build/Supply Chain → GHCR/Releases**: Compromised Maven/npm/Docker/GitHub Action dependencies or leaked secrets in Git.

---

## 3. Threat Actors & Attack Surfaces

- **Malicious authenticated tenant (insider/peer customer):** Attempts IDOR/BOLA to read another org's traces, baselines, comments, audit logs, or DLQ entries; tries to exfiltrate masked credentials via Golden Baseline regex/equality assertions; tries privilege escalation (`QA_VIEWER` → `OWNER`/`ADMIN`).
- **Unauthenticated external attacker:** Credential stuffing on `/v1/auth/login`, account spam on `/v1/auth/register`, forged/expired JWTs, OIDC/SAML state/replay attacks, gzip bomb DoS against `flowtrace-ingestion`, brute-forcing API keys, exploiting XSS in trace attributes or `repositoryUrl` deep links.
- **Compromised instrumented microservice (noisy neighbor / hostile telemetry):** Sends malformed JSON/Protobuf payloads, 100 MB gzip-compressed bodies, SQL literals/Bearer tokens/PANs in spans, or floods ingestion to starve Kafka/ClickHouse.
- **Compromised outbound webhook/tracker target or malicious URL:** Admin configures internal metadata (`169.254.169.254`) or loopback/private network URL as webhook or issue tracker `baseUrl` (SSRF).
- **Supply-chain / repository attacker:** Introduces vulnerable transitive dependencies, runs containers as root, or commits `.env` / private keys.

---

## 4. Abuse Cases & Mapped Controls in Codebase

| Threat / Abuse Case | Control Implemented in Code | Evidence Path | Status |
| --- | --- | --- | --- |
| Weak password storage / credential leak | BCrypt hashing with cost factor `12` | `backend/flowtrace-api/.../security/SecurityConfig.java` (`BCryptPasswordEncoder(12)`) | Mitigated |
| Forged/tampered session tokens | HMAC-SHA signed JWT (`jjwt 0.12.6`) with `orgId`, `role`, `exp`; stateless session policy | `backend/flowtrace-api/.../security/JwtService.java`, `JwtAuthenticationFilter.java` | Mitigated (rotation gap below) |
| Default dev secrets deployed to production | Fail-fast `SecurityStartupValidator` checks ≥ 32 bytes & rejects weak substrings (`dev-only`, `change_me`, `flowtrace-local-`, etc.) | `backend/flowtrace-api/.../crypto/SecurityStartupValidator.java` | Partial (fires only under `prod` profile) |
| Privilege escalation across org roles | 4-role RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), `canManageOrganization()`, `canConfigureSdk()`, method security enabled | `backend/flowtrace-common/.../security/Role.java`, `EnterpriseController.java` | Mitigated |
| Cross-tenant control-plane access (app layer) | `TenantContext` derived from JWT; repository queries scoped by `organizationId`/`projectId`; cross-tenant lookups return `404` | `JwtAuthenticationFilter.java`, controllers/services, `TenantIsolationIntegrationTest.java` | Mitigated |
| Cross-tenant DB access (defense-in-depth) | PostgreSQL RLS enabled across **15 tenant tables** (`V1` + `V3`) verified with non-superuser `NOBYPASSRLS` role `flowtrace_app` | `V1__init_control_plane.sql`, `V3__security_hardening.sql`, `PostgresSecurityAndMigrationIT.java` | **Partial** (see Residual Risk #1) |
| Tampering with security audit logs | PostgreSQL `BEFORE UPDATE OR DELETE` trigger raises exception | `V3__security_hardening.sql` (`trg_prevent_audit_log_mutation`), `PostgresSecurityAndMigrationIT.java` | Mitigated (DB owner could still drop trigger) |
| Plaintext storage of integration secrets | AES-256-GCM (`AES/GCM/NoPadding`, random 12-byte IV, 128-bit tag, `enc:v1:` prefix) derived via SHA-256 from `FLOWTRACE_MASTER_KEY` | `backend/flowtrace-api/.../crypto/SecretsEncryptionService.java` | Mitigated (KMS/rotation gap below) |
| Plaintext API key theft from DB dump | `ft_live_` + `SecureRandom`; stored only as SHA-256 `key_hash`; displayed once; Redis cache holds `orgId:projectId` only | `ProjectService.java`, `ApiKeyAuthService.java` | Mitigated |
| PII / credentials leaking in SDK or SQL spans | `SensitiveDataMasker` (keys + `Bearer` regex), `SqlParameterMasker` ↔ `SqlSanitizer` 1:1 parity (quotes, dollar-quotes, numbers, `IN (...)`, comments) | `sdk/flowtrace-sdk-core/.../{SensitiveDataMasker,SqlParameterMasker}.java`, `backend/flowtrace-common/.../SqlSanitizer.java` | Mitigated |
| PII leaking via OTLP/HTTP ingestion | `OtlpTraceMapper` masks sensitive attribute keys, Bearer tokens, SQL statements, and stacktraces | `backend/flowtrace-ingestion/.../service/OtlpTraceMapper.java` | Mitigated |
| Exfiltrating masked attributes via Golden Baselines | `SensitiveAttributeGuard` blocks `ATTR_EQUALS` / `ATTR_REGEX` assertions on sensitive keys unless explicitly matching `[MASKED]` | `backend/flowtrace-api/.../baseline/SensitiveAttributeGuard.java` | Mitigated |
| Gzip decompression bomb DoS | `GzipRequestDecompressionFilter` (`@Order(HIGHEST_PRECEDENCE)`) caps decompressed stream at `10 MiB` (`413 PAYLOAD_TOO_LARGE`); Nginx `client_max_body_size 10m` | `backend/flowtrace-ingestion/.../config/GzipRequestDecompressionFilter.java`, `infra/nginx/nginx*.conf` | Mitigated |
| Noisy-neighbor ingestion flood | Redis sliding-minute per-project counter returning `429 Retry-After` (`100000` events/min default); batch size capped at `500` | `backend/flowtrace-ingestion/.../service/RateLimiterService.java`, `application.yml` | Partial (fails open if Redis returns `null`) |
| Poison-pill event stalling processor | Malformed/missing-tenant records isolated to `flowtrace.events.dlq`; batch consumer commits `MANUAL_IMMEDIATE` | `backend/flowtrace-processor/.../consumer/EventStreamConsumer.java` | Mitigated |
| Cross-tenant DLQ replay / tampering | `DlqService` verifies project membership, filters envelopes by `(orgId, projectId)`, deduplicates via `dlq_replays` unique constraint, logs `DLQ_REPLAYED` | `backend/flowtrace-api/.../dlq/DlqService.java`, `DlqReplayAuditAndIsolationTest.java` | Mitigated |
| Forged/spoofed alert webhooks | Outbound webhook payloads signed with HMAC-SHA256 in `X-FlowTrace-Signature-256: sha256=<hex>` when secret configured; bounded 3s connect / 5s read timeouts | `backend/flowtrace-api/.../alerting/AlertWebhookDispatcher.java` | Mitigated |
| OIDC/SAML CSRF or replay attack | Cryptographic single-use `state` & `nonce` (5-min TTL) in Redis (`flowtrace:sso:state:`) with bounded local cache fallback (`MAX_LOCAL_STATES = 5000`) | `backend/flowtrace-api/.../sso/SsoStateStore.java`, `SsoSecurityEdgeCasesTest.java` | Mitigated |
| XSS via unsafe `repositoryUrl` IDE deep links | Blocks `javascript:`, `data:`, `vbscript:` schemes; tested in Vitest regression suite | `frontend/src/components/IdeDeepLink.tsx`, `frontend/src/__tests__/Gate2EdgeCaseProbes.test.tsx` | Mitigated |
| Missing transport / browser security headers | `nginx-tls.conf` redirects HTTP→HTTPS, TLS 1.2/1.3, HSTS, `nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy`, `Permissions-Policy`; Spring Security headers enabled | `infra/nginx/nginx-tls.conf`, `SecurityConfig.java` | Partial (default `docker-compose.yml` mounts HTTP `nginx.conf`) |
| Container root escape (`DS-0002`) | All 5 Dockerfiles define and switch to non-root users (`flowtrace`, `nginx`, `sandbox`, `bootstrap`, `stubs`) | `backend/Dockerfile`, `frontend/Dockerfile`, `demo/fintech-sandbox/**/Dockerfile` | Mitigated |
| Known HIGH/CRITICAL CVEs & tracked secrets | CI strict Trivy (`exit-code: '1'`, `HIGH,CRITICAL`, `vuln,secret,misconfig`), `npm audit --omit=dev --audit-level=high`, `.env`/key file check, Dependabot | `.github/workflows/security.yml`, `.github/dependabot.yml` | Mitigated (dev-only npm alerts tracked separately) |

---

## 5. Honest Residual Risks & Gaps

These gaps were verified directly in the `v0.1.1` repository and **must be addressed or explicitly accepted before paying-customer GA**:

1. **PostgreSQL RLS is not actively bound on the control plane at runtime yet (HIGH):** `V1` and `V3` enable RLS without `FORCE ROW LEVEL SECURITY` and permit rows when `current_setting('app.current_org_id', true)` is `NULL` or `''`. Only `flowtrace-processor`'s `UsageMeteringRollupJob` (`UsageMeteringRollupJob.java:26`) calls `SELECT set_config('app.current_org_id', ?, true)` inside a transaction (and `PostgresSecurityAndMigrationIT.java:297` does in tests); `flowtrace-api` and `flowtrace-ingestion` do **not** bind `set_config('app.current_org_id', ...)`, and `infra/docker-compose.yml` connects as schema owner `flowtrace`. Tenant isolation on control-plane and query paths today relies solely on application-layer filtering until a dedicated `NOBYPASSRLS` runtime role, transaction-scoped `set_config`, and fail-closed policies are wired.
2. **No outbound SSRF blocklist (HIGH):** `AlertWebhookDispatcher` and `IssueTrackerClient` perform HTTP POSTs to admin-configured `webhookUrl` / `baseUrl` values without rejecting loopback, RFC 1918 private networks, or cloud metadata IPs (`169.254.169.254`). Add DNS resolution + IP egress blocklisting (or an isolated egress proxy) in production.
3. **JWT in query string for Live Tail WS/SSE (MEDIUM):** `JwtAuthenticationFilter` accepts `?token=<jwt>` for `/ws/projects/` and `/live-tail`, which can leak bearer tokens into Nginx/load-balancer access logs and browser history. Prefer short-lived single-use stream tickets or subprotocol/cookie auth.
4. **No HTTP brute-force rate limiting on auth endpoints (MEDIUM):** `/v1/auth/login` and `/v1/auth/register` have no per-IP/per-account rate limiter or lockout in `flowtrace-api` or Nginx (`nginx-tls.conf`).
5. **Ingestion rate limiter fails open (MEDIUM):** `RateLimiterService.allow()` returns `true` when Redis returns `null` (and does not wrap Redis outage fallback safely).
6. **Single-key secret management & no KMS/Vault (HIGH):** `JwtService` signs with one static symmetric secret (no `kid` or dual-key verification window). `SecretsEncryptionService` derives one AES-256-GCM key via SHA-256 (no HKDF/KMS envelope encryption, no multi-key rotation without downtime re-encryption). `SecurityStartupValidator` only runs when `SPRING_PROFILES_ACTIVE=prod` (not set in default Compose).
7. **API key revocation delay (LOW–MEDIUM):** `ApiKeyAuthService` caches valid API keys in Redis for 5 minutes; revoking a key in PostgreSQL does not explicitly evict `ft:apikey:<sha256>` from Redis.
8. **Unauthenticated / plaintext internal data-plane links in Compose (MEDIUM for prod):** Default `infra/docker-compose.yml` runs Kafka `PLAINTEXT`, Redis with no `requirepass` / TLS, PostgreSQL/ClickHouse without TLS, and shares the same DB/CH credentials across API, Ingestion, and Processor.
9. **Local TLS & IdP/tracker stubs only (HIGH for GA):** `nginx-tls.conf` requires customer-supplied CA certificates (`generate-dev-certs.sh` is self-signed dev only). OIDC/SAML and Jira/Linear/GitHub have only been verified against `demo/fintech-sandbox/stubs/server.js`.
10. **No ClickHouse row-level policy enforcement (LOW–MEDIUM):** ClickHouse tenant isolation relies strictly on mandatory `WHERE organization_id = ? AND project_id = ?` query clauses in `ClickHouseAnalyticsRepository`.
11. **Permitted endpoints note:** `POST /v1/projects/*/releases` and `/v1/projects/*/ci/regression-gate` are `.permitAll()` in `SecurityConfig.java` so CI callers can authenticate via `ApiKeyOrJwtAuthHelper` (`X-FlowTrace-Key` or `Bearer JWT`). Any new change to those controllers must preserve strict auth checks inside the handler.
12. **No external penetration test or SOC 2/ISO audit:** Automated scanning (Trivy + `npm audit`) is not equivalent to manual adversary testing.
