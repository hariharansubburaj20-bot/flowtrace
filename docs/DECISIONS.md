# FlowTrace Architecture Decision Records (ADRs)

## ADR-001: Spring Security JWT Auth vs. Keycloak for MVP
- **Status**: Accepted
- **Context**: FlowTrace requires multi-tenant authentication and RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`).
- **Decision**: Implement a self-contained Spring Security 6 + JWT (HMAC/RSA) + BCrypt auth module backed by PostgreSQL, with OIDC-ready interfaces.
- **Consequences**: Eliminates ~1.5 GB RAM overhead and realm-sync complexity in MVP; enterprise OIDC/SAML can be added in Phase 5 without schema redesign.

## ADR-002: PostgreSQL (Control Plane) + ClickHouse (Data Plane)
- **Status**: Accepted
- **Decision**: Use PostgreSQL 16 for transactional tenant/RBAC/API-key metadata and ClickHouse 24 (`ReplacingMergeTree`) for high-volume event spans and aggregations.
- **Consequences**: Columnar compression and materialized views enable sub-second analytics on millions of spans while keeping relational integrity in PostgreSQL.

## ADR-003: Kafka Buffering in Ingestion Path
- **Status**: Accepted
- **Decision**: Ingestion service publishes validated event batches to Kafka (`flowtrace.events.raw`) rather than writing directly to ClickHouse.
- **Consequences**: Protects ClickHouse from small-part explosion, absorbs traffic spikes, and provides DLQ isolation (`flowtrace.events.dlq`) at the cost of ~500 ms–1 s eventual consistency.

## ADR-004: Lightweight Custom Java SDK with W3C Trace Context Compatibility
- **Status**: Accepted
- **Decision**: Build a lightweight Java SDK honoring W3C `traceparent` while natively capturing business `transactionId`, `correlationId`, Kafka partition/offset/retry metadata, and masking sensitive fields before serialization.
- **Consequences**: Minimal overhead (`< 1 ms` p99 on app threads) and direct alignment with FinTech/QA workflows.
