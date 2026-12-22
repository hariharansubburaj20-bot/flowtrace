# FlowTrace Architecture

## 1. System Overview
FlowTrace is a multi-tenant distributed transaction observability platform designed for microservices, Java/Spring Boot applications, and Apache Kafka pipelines.

It separates the **Control Plane** (PostgreSQL: tenants, users, projects, API keys, RBAC, audit logs) from the **Data Plane** (Ingestion API -> Kafka -> Stream Processor -> ClickHouse), using Redis for low-latency API key caching and token-bucket rate limiting.

## 2. Core Components
- **FlowTrace Java SDK (`sdk/`)**: Lightweight, non-blocking instrumentation for HTTP (Servlet/Spring Web) and Kafka (Producer/Consumer). Uses a bounded in-memory queue (`ArrayBlockingQueue`) with background batch flushing, default sensitive-data masking, and head-based sampling.
- **Ingestion Gateway (`backend/flowtrace-ingestion`)**: Stateless Spring Boot service accepting `POST /v1/ingest/events/batch`. Validates API keys via Redis, enforces per-project rate limits, validates event schemas, and publishes asynchronously to Kafka (`flowtrace.events.raw` / `flowtrace.events.dlq`). Zero synchronous database writes in the ingestion path.
- **Stream Processor (`backend/flowtrace-processor`)**: Spring Kafka batch consumer that enriches events (e.g. deterministic `errorFingerprint`), deduplicates via ClickHouse `ReplacingMergeTree`, and performs bulk inserts into ClickHouse.
- **Core Query & Control Plane API (`backend/flowtrace-api`)**: Spring Boot 3.5.16 + Spring Security (JWT + Tenant Context). Serves Organization/Project management, Transaction Explorer, Service Map, Kafka Observability (combining ClickHouse message events with Kafka `AdminClient` lag metrics), Error Intelligence, Performance Analytics, and QA Dashboard endpoints.
- **Frontend (`frontend/`)**: React 18, TypeScript, Vite, Tailwind CSS, React Flow, and Recharts.

## 3. Multi-Tenancy & Isolation
- Every tenant-owned PostgreSQL table includes `organization_id` and Row-Level Security (RLS) policies.
- Every ClickHouse table is partitioned by month and sorted with `(organization_id, project_id, ...)` as the leading key prefix.
- All API queries enforce `TenantContext` derived strictly from the authenticated JWT or API key—never trusting client-supplied tenant IDs without membership verification.
