# FlowTrace API Specification

Base URL: `/v1`
Authentication:
- Control Plane & Query APIs: `Authorization: Bearer <JWT>`
- Ingestion API: `X-FlowTrace-Key: <API_KEY>`

## Auth & Organizations
- `POST /v1/auth/register` — Register user and initial organization (`201 Created`)
- `POST /v1/auth/login` — Authenticate and receive JWT access token (`200 OK`)
- `GET /v1/auth/me` — Get current user profile and organization memberships
- `POST /v1/orgs` — Create organization
- `GET /v1/orgs/{orgId}/members` — List members
- `POST /v1/orgs/{orgId}/members` — Add/invite member with RBAC role (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`)

## Projects & API Keys
- `GET /v1/orgs/{orgId}/projects` — List projects
- `POST /v1/orgs/{orgId}/projects` — Create project
- `GET /v1/projects/{projectId}/api-keys` — List active/revoked API keys (prefix only)
- `POST /v1/projects/{projectId}/api-keys` — Generate new API key (plaintext returned once)
- `DELETE /v1/projects/{projectId}/api-keys/{keyId}` — Revoke API key

## Ingestion
- `POST /v1/ingest/events/batch` — Ingest up to 500 events per batch (`202 Accepted`, `429 Too Many Requests` on quota/rate limit)

## Observability & QA (Phase 4)
- `GET /v1/projects/{projectId}/transactions` — Search transactions (`transactionId`, `traceId`, `correlationId`, `service`, `status`, `from`, `to`, `page`, `size`)
- `GET /v1/projects/{projectId}/transactions/{traceId}` — Full trace spans, waterfall, and graph edges
- `GET /v1/projects/{projectId}/service-map` — Service dependency graph metrics
- `GET /v1/projects/{projectId}/kafka/overview` — Kafka message stats & consumer lag
- `GET /v1/projects/{projectId}/kafka/topics/{topic}/partitions` — Partition-level analysis
- `GET /v1/projects/{projectId}/errors` — Grouped exceptions
- `GET /v1/projects/{projectId}/performance/summary` — Throughput & P50/P95/P99 latency
- `GET /v1/projects/{projectId}/qa/compare` — Compare failed vs. successful transaction
- `GET /v1/projects/{projectId}/qa/export` — Export transaction trace (JSON/CSV)
