# FlowTrace Development Status

## Current Release: `v0.2.0` (Stages 1–3 Complete, Runtime Hardened & Prometheus-Instrumented, No Billing/Payments)

### Completed Milestones
- [x] **Stage 1 — Core Foundation, Operational Workers & Demo Sandbox**:
  - Architecture, schemas, ADRs, and security documentation (`docs/`).
  - Java 21 / Spring Boot 3.5.16 backend (`flowtrace-common`, `flowtrace-api`, `flowtrace-ingestion`, `flowtrace-processor`), Maven Wrapper (`mvnw*`), Flyway `V1`–`V4` migrations with PostgreSQL 16 `FORCE ROW LEVEL SECURITY` across all 15 tenant tables, and immutable `audit_logs` trigger.
  - Java 21 SDK (`flowtrace-sdk-core`, `flowtrace-sdk-spring-boot-starter`, `flowtrace-sdk-kafka`) with W3C `traceparent` + `transactionId`/`correlationId` propagation, default sensitive-data masking, bounded non-blocking export, and parameterized SQL/JDBC span capture.
  - Scheduled `KafkaLagCollectorJob` (`flowtrace_kafka_lag_metrics`), periodic `UsageMeteringRollupJob` (`usage_records`), and `RedisLiveTailPublisher`.
  - One-command Docker Compose stack + FinTech microservices demo sandbox (`infra/docker-compose.yml --profile demo`, `demo/fintech-sandbox/**`).
- [x] **Stage 2 — Developer & QA Capabilities**:
  - Plain-English **Transaction Story**, **Golden Baselines** with masked attribute assertions (`SensitiveAttributeGuard`) & CI/CD regression gate, **WebSocket/SSE Live Tail**, parameterized SQL masking parity (`SqlParameterMasker` ↔ `SqlSanitizer`), **Git release markers & safe IDE deep links**, **smart alerting & HMAC-SHA256 webhooks**, **3-step onboarding wizard**, **Global Command Palette (`Cmd/Ctrl+K`)**, and **saved views & shareable URL deep links**.
- [x] **Stage 3 — Commercial Platform & Security Hardening**:
  - Native **OpenTelemetry (OTLP/HTTP)** ingestion bridge (JSON & Protobuf with SQL/Bearer/stacktrace masking).
  - One-click **Jira / Linear / GitHub** issue export, collaborative **span comments**, tenant-isolated **Kafka DLQ inspection & auditable replay**, and **Enterprise OIDC & SAML 2.0 SSO** (verified with local stubs).
  - AES-256-GCM integration secret encryption, fail-fast `SecurityStartupValidator`, and TLS Nginx config (`infra/nginx/nginx-tls.conf` + `generate-dev-certs.sh`).
- [x] **Scope Exclusion (`R5`)**:
  - Removed payment gateway, billing, and subscription functionality (`BillingPage.tsx`, `/billing`, `Role.canManageBilling()`); replaced with quota-only `UsagePage.tsx` (`/usage`).
- [x] **Release, Hardening & CI/CD Maintenance (`v0.2.0`)**:
  - Runtime non-owner `flowtrace_app` PostgreSQL RLS (`V4__runtime_rls_hardening.sql`, `RlsContextHelper`, `TenantAwareJpaTransactionManager`, 4 `SECURITY DEFINER` lookup functions), `OutboundUrlValidator` SSRF guard, `AuthRateLimitFilter`, fail-closed `RateLimiterService`, post-commit Redis API key cache eviction, `flowtrace-processor` internal `:8082` Actuator + Prometheus across all 3 backend services, Nginx `^~ /actuator` `404` block, and operational/readiness docs (`AGENTS.md`, `THREAT_MODEL.md`, `DEPLOYMENT.md`, `RUNBOOK.md`, `TESTING.md`, `KNOWN_ISSUES.md`, `PRODUCTION_READINESS_GATE.md`).
  - GitHub Actions CI (`ci.yml`), tag-driven Release + GHCR publish (`release.yml`), Security scanning (`security.yml`), Dependabot (`dependabot.yml`), PR template, `CHANGELOG.md`, and MIT `LICENSE`.

### Notes for Live Cloud Deployments
- Supply production CA TLS certificates, external KMS/Vault secret management, and real OIDC/SAML, Jira/Linear/GitHub, and webhook endpoints/credentials in `.env` or secret stores (local stubs are provided for dev/CI).
