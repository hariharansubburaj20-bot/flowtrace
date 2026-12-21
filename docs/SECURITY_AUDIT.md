# FlowTrace Security Audit Checklist

## 1. Multi-Tenant Isolation
- **Application Layer**: Every control-plane and observability endpoint derives `organizationId` strictly from the verified JWT (`TenantContext`) or Redis/PostgreSQL-verified `X-FlowTrace-Key` (`TenantKeyContext`). Cross-tenant resource lookups return `404 Not Found` to prevent tenant enumeration.
- **PostgreSQL Layer**: Row-Level Security (RLS) policies are enabled on `projects`, `api_keys`, `usage_records`, and `audit_logs` in `V1__init_control_plane.sql`.
- **ClickHouse Layer**: All queries include mandatory `WHERE organization_id = ? AND project_id = ?` predicates matching the leading primary key prefix `(organization_id, project_id, start_time, trace_id, event_id)`.

## 2. Authentication, Secrets & RBAC
- Passwords hashed with BCrypt strength 12.
- Ingestion API keys generated via `SecureRandom`, prefixed `ft_live_`, stored solely as SHA-256 hashes (`key_hash`), and displayed once at creation.
- RBAC roles (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`) enforced on organization membership, project creation, API key revocation, and audit log viewing.
- Zero hardcoded production credentials; `.env.example` documents required environment variables.

## 3. Data Privacy & Ingestion Resilience
- `SensitiveDataMasker` in `flowtrace-sdk-core` masks passwords, bearer tokens, authorization headers, API keys, CVVs, SSNs, and PANs before serialization.
- Redis per-project rate limiter enforces `429 Too Many Requests` with `Retry-After` to prevent noisy-neighbor ingestion floods.
- Malformed or schema-incompatible payloads are isolated to `flowtrace.events.dlq` without blocking consumer progress.
- Error Intelligence uses deterministic local fingerprinting (`ErrorFingerprintUtil`) with zero external AI data sharing.
