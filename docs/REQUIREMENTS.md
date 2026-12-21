# FlowTrace Requirements

## 1. Product Vision
**Tagline:** Understand Every Transaction. Trace Every Event. Find Every Failure.

FlowTrace answers:
- Where did a transaction go?
- Which services processed it?
- Where did it fail?
- How long did each operation take?
- Was a message lost, duplicated, or retried?
- Which component caused the bottleneck?

## 2. MVP Functional Requirements
- **Module A (Multi-Tenancy & Auth)**: Registration, JWT login, organization creation, RBAC (`OWNER`, `ADMIN`, `ENGINEER`, `QA_VIEWER`), multiple projects per org, project-scoped API keys, usage tracking.
- **Module B (Java SDK)**: HTTP & Kafka instrumentation, W3C `traceparent` + `transactionId`/`correlationId` propagation, async batch export, sensitive-field masking, configurable sampling.
- **Module C (Ingestion Engine)**: Async batch HTTP ingestion, schema validation, Redis rate limiting (`429 Retry-After`), Kafka buffering, DLQ routing, idempotent ClickHouse writes.
- **Module D (Transaction Explorer)**: Search by `transactionId`, `traceId`, `correlationId`, service, time range, status; waterfall timeline + interactive React Flow graph.
- **Module E (Kafka Observability)**: Separate broker/consumer-group lag polling from message-level instrumentation (retries, duplicates, DLQs, partition breakdown).
- **Module F (Service Map)**: Dynamic dependency graph with volume, error %, avg/P95/P99 latency filtered by project and time range.
- **Module G (Error Intelligence)**: Exception grouping by fingerprint, first/last seen, frequency, stack traces, affected traces.
- **Module H (Performance Analytics)**: Throughput, P50/P95/P99 latency, slowest transactions/services, Kafka processing duration.
- **Module I (QA Dashboard)**: Simplified transaction search, failed vs. successful comparison, JSON/CSV export.

## 3. Non-MVP Exclusions
- Kubernetes Operators / Helm charts (Docker Compose + Nginx for MVP).
- External AI root-cause analysis (protects customer code/PII).
- PagerDuty/Slack alerting & automated Stripe billing checkout (usage metering is included; checkout deferred to Phase 5).
- eBPF profiling & non-Java SDKs.
