# FlowTrace

[![FlowTrace CI](https://github.com/hariharansubburaj20-bot/flowtrace/actions/workflows/ci.yml/badge.svg)](https://github.com/hariharansubburaj20-bot/flowtrace/actions/workflows/ci.yml)
[![Security Scan](https://github.com/hariharansubburaj20-bot/flowtrace/actions/workflows/security.yml/badge.svg)](https://github.com/hariharansubburaj20-bot/flowtrace/actions/workflows/security.yml)
[![Release](https://img.shields.io/github/v/release/hariharansubburaj20-bot/flowtrace)](https://github.com/hariharansubburaj20-bot/flowtrace/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**Understand Every Transaction. Trace Every Event. Find Every Failure.**

FlowTrace is a multi-tenant distributed transaction observability SaaS platform built for engineering and QA teams running **Java 21+, Spring Boot 3.5.16, Apache Kafka 3.8, ClickHouse 24.8, PostgreSQL 16, Redis 7.4**, and React 18 / TypeScript microservices.

> Note: Payment gateways, billing, and subscription management are intentionally excluded (`R5`); FlowTrace reports tenant quota utilization only at `/usage`.

## Architecture
- **Control Plane & Query API (`backend/flowtrace-api`)**: Java 21, Spring Boot 3.5.16, PostgreSQL 16 (Flyway `V1`–`V3` + Row-Level Security across all 15 tenant tables), immutable audit logs, JWT Auth, Enterprise OIDC/SAML SSO, RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), AES-256-GCM integration secret encryption, Transaction Story, Golden Baselines & CI/CD regression gate, WebSocket/SSE Live Tail, Release Markers, Smart Alerting & HMAC webhooks, Jira/Linear/GitHub ticket export, Span Comments, Kafka DLQ inspection & auditable replay, and ClickHouse Query APIs.
- **Event Ingestion (`backend/flowtrace-ingestion`)**: High-throughput async `POST /v1/ingest/events/batch` (`202 Accepted`), Redis-cached SHA-256 API key validation, per-project sliding-minute rate limiting (`429 Retry-After`), bounded gzip decompression, schema validation, Kafka buffering (`flowtrace.events.raw` + `flowtrace.events.dlq`), and native **OTLP/HTTP** (JSON & Protobuf) ingestion bridge.
- **Stream Processor (`backend/flowtrace-processor`)**: Spring Kafka batch consumer (`MANUAL_IMMEDIATE`), deterministic exception fingerprinting, ClickHouse `ReplacingMergeTree` writer, scheduled Kafka `AdminClient` consumer-lag collector, periodic usage-metering rollup job, and Redis Live Tail publisher.
- **Java 21 SDK (`sdk/`)**: `flowtrace-sdk-core`, `flowtrace-sdk-spring-boot-starter`, `flowtrace-sdk-kafka` — non-blocking bounded queue, W3C `traceparent` + `transactionId`/`correlationId` propagation, default sensitive-data masking, parameterized SQL/JDBC span capture, and head-based sampling (100% error override).
- **Web Application (`frontend/`)**: React 18, TypeScript, Vite, Tailwind CSS, React Flow (`@xyflow/react`), and Recharts featuring Transaction Explorer, QA Simplified Mode, Transaction Story, Trace Diff & Export, Golden Baselines, Live Tail, Service Map, Kafka Monitoring, Error Intelligence, Performance Analytics, SDK & Integration, Team Management, Usage (`/usage`), Audit Logs, 3-step Onboarding Wizard, Command Palette (`Cmd/Ctrl+K`), and Saved Views / Deep Links.

## Quick Start

### Option 1: One-Command Full Stack + Interactive FinTech Demo Sandbox
```bash
cp .env.example .env
docker compose -f infra/docker-compose.yml --profile demo up -d --build
```
Starts PostgreSQL, ClickHouse, Redis, Kafka KRaft, FlowTrace API/Ingestion/Processor/Web, Nginx, local OIDC/SAML/Jira/Linear/GitHub/Webhook stubs, and the live FinTech microservices demo app.

### Option 2: Build & Test Locally
```bash
# Java 21 SDK (installs to local ~/.m2 so demo sandbox resolves it)
cd sdk && ./mvnw -B clean install

# Backend services (unit & MockMvc tests)
cd ../backend && ./mvnw -B clean verify

# PostgreSQL 16 Testcontainers integration suite (requires Docker)
./mvnw -B -pl flowtrace-api -am verify -Dgroups=integration -Dtest=PostgresSecurityAndMigrationIT

# Frontend build, type-check & Vitest suite
cd ../frontend && npm ci && npm run build && npm test

# Demo FinTech sandbox packaging
cd .. && ./sdk/mvnw -B -f demo/fintech-sandbox/pom.xml clean package -DskipTests
```
*(On Windows PowerShell, use `.\mvnw.cmd` instead of `./mvnw`.)*

### Verification Suites
```bash
# End-to-end API/stack verification (stack must be running)
./tests/e2e/verify-all.sh         # or tests/e2e/verify-all.ps1

# k6 load & OTLP/query benchmarks
FLOWTRACE_API_KEY=ft_live_your_key k6 run tests/load/k6-ingestion-load.js
FLOWTRACE_API_KEY=ft_live_your_key k6 run tests/load/k6-otlp-and-query-load.js

# Chaos drills (Kafka restart recovery, DLQ replay & audit, ClickHouse TTL)
./tests/chaos/chaos-drill.sh      # or tests/chaos/chaos-drill.ps1
```

## GitHub Actions & Release Workflow
- **CI (`.github/workflows/ci.yml`)**: Runs on pushes and PRs to `main` — SDK install, backend verify, demo sandbox build, PostgreSQL 16 Testcontainers IT, frontend build/test, R5 non-billing guardrail, Docker Compose validation, and shell script syntax checks.
- **Release (`.github/workflows/release.yml`)**: Triggered by pushing a `v*.*.*` tag (or manual `workflow_dispatch`). Verifies tag matches project versions, builds/tests all artifacts, generates SHA-256 checksums, creates a GitHub Release with attached JARs + web bundle, and publishes all 5 container images to `ghcr.io/<owner>/<service>:<version>`.
- **Security (`.github/workflows/security.yml`)**: Runs on pushes/PRs to `main` and weekly on Mondays — Trivy filesystem/config/secret scan, `npm audit`, and committed-secret checks.
- **Dependabot (`.github/dependabot.yml`)**: Weekly dependency update PRs across Maven (`backend/`, `sdk/`, `demo/fintech-sandbox/`), npm (`frontend/`), Docker, and GitHub Actions.

### Cutting a New Release
1. Update versions in `backend/pom.xml` (+ child POMs), `sdk/pom.xml` (+ child POMs), `demo/fintech-sandbox/pom.xml`, `frontend/package.json`, `frontend/src/pages/SdkPage.tsx`, and `frontend/src/components/OnboardingWizard.tsx`.
2. Update `CHANGELOG.md` and commit to `main`.
3. Create and push the annotated tag:
   ```bash
   git tag -a vX.Y.Z -m "Release vX.Y.Z"
   git push origin main --tags
   ```

## Documentation
See `docs/` for `ARCHITECTURE.md`, `REQUIREMENTS.md`, `DATABASE_SCHEMA.md`, `API_SPECIFICATION.md`, `EVENT_SCHEMA.md`, `DECISIONS.md`, `SECURITY_AUDIT.md`, and `DEVELOPMENT_STATUS.md`.

## License
Released under the [MIT License](LICENSE).
