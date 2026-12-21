# FlowTrace Database Schema

## 1. PostgreSQL (Control Plane & Multi-Tenancy)
Managed via Flyway migrations in `backend/flowtrace-api/src/main/resources/db/migration/`.

- `organizations`: `id (UUID PK)`, `name`, `slug (UNIQUE)`, `plan_tier`, `monthly_event_quota`, `created_at`, `updated_at`
- `users`: `id (UUID PK)`, `email (UNIQUE)`, `password_hash`, `full_name`, `is_active`, `created_at`
- `organization_members`: `id (UUID PK)`, `organization_id (FK)`, `user_id (FK)`, `role`, `created_at` (`UNIQUE(organization_id, user_id)`)
- `projects`: `id (UUID PK)`, `organization_id (FK)`, `name`, `environment`, `retention_days`, `created_at`
- `api_keys`: `id (UUID PK)`, `organization_id (FK)`, `project_id (FK)`, `name`, `key_prefix`, `key_hash (UNIQUE)`, `revoked_at`, `created_at`
- `usage_records`: `id (UUID PK)`, `organization_id (FK)`, `project_id (FK)`, `period_month`, `event_count`, `updated_at`
- `audit_logs`: `id (UUID PK)`, `organization_id (FK)`, `actor_user_id`, `action`, `resource_type`, `resource_id`, `metadata (JSONB)`, `created_at`

Row-Level Security (RLS) is enabled on tenant-scoped tables using `current_setting('app.current_org_id', true)::uuid`.

## 2. ClickHouse (Analytics & Event Store)
Initialized via `infra/clickhouse/init.sql`.

- `flowtrace_events`: `ReplacingMergeTree(ingested_at)`
  - Partition: `PARTITION BY toYYYYMM(start_time)`
  - Order: `ORDER BY (organization_id, project_id, start_time, trace_id, event_id)`
  - Bloom-filter indexes on `transaction_id`, `correlation_id`, `service_name`, `error_fingerprint`
- `mv_service_dependencies_1m`: Materialized view aggregating service-to-service calls, errors, and latency quantiles (`quantilesState(0.50, 0.95, 0.99)`).
- `mv_error_groups`: Materialized view aggregating exception fingerprints, first/last seen, and counts.
- `flowtrace_kafka_lag_metrics`: `MergeTree()` storing periodic Kafka consumer group lag snapshots separate from message-level instrumentation.
