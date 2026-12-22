# FlowTrace Deployment Guide

Version: `v0.2.0` (grounded in `infra/docker-compose.yml`, `.env.example`, `infra/nginx/nginx-tls.conf`, `backend/*/src/main/resources/application.yml`, and `.github/workflows/release.yml`).

> **Scope note (`R5`):** No payment gateway, billing, or subscription services are deployed.

---

## 1. Deployment Topologies

| Topology | Purpose | Entrypoint / Artifacts |
| --- | --- | --- |
| **Local dev (host processes)** | Active code iteration | `sdk/` + `backend/` (`mvnw*`) + `frontend/` (`npm run dev`) + backing containers |
| **Docker Compose (`--profile demo`)** | Full local evaluation, QA, CI/E2E demos | `infra/docker-compose.yml` (12 services defined; **11 steady-state** after `demo-bootstrap` exits) |
| **GHCR container release** | Staging / self-hosted production | `ghcr.io/hariharansubburaj20-bot/flowtrace-*:0.1.1` |
| **JAR + web tarball** | VM / systemd deployments | GitHub Release assets + `flowtrace-checksums-sha256.txt` |

### Published GHCR Images (`v0.2.0`)
From `.github/workflows/release.yml`:
- `ghcr.io/hariharansubburaj20-bot/flowtrace-api:0.2.0`
- `ghcr.io/hariharansubburaj20-bot/flowtrace-ingestion:0.2.0`
- `ghcr.io/hariharansubburaj20-bot/flowtrace-processor:0.2.0`
- `ghcr.io/hariharansubburaj20-bot/flowtrace-web:0.2.0`
- `ghcr.io/hariharansubburaj20-bot/flowtrace-fintech-sandbox:0.2.0` (demo only; do **not** deploy to production)

Non-prerelease tags also publish `<major>.<minor>` (`0.2`) and `latest`. Pin to exact immutable versions or image digests in staging/production.

---

## 2. Local Development (Host Processes)

1. Install prerequisites: **Java 21 (Temurin)**, **Node.js 20/22**, **Docker Desktop** (for backing stores and Testcontainers).
2. Start only the data stores:
   ```bash
   cp .env.example .env
   docker compose -f infra/docker-compose.yml up -d postgres clickhouse redis kafka
   ```
3. Build & install the SDK (`~/.m2`), then run backend services:
   ```bash
   cd sdk && ./mvnw -B clean install
   cd ../backend && ./mvnw -B -pl flowtrace-api spring-boot:run
   # Separate terminals:
   cd backend && ./mvnw -B -pl flowtrace-ingestion spring-boot:run
   cd backend && ./mvnw -B -pl flowtrace-processor spring-boot:run
   ```
4. Run the Vite dev server (proxies or targets API base URL):
   ```bash
   cd frontend && npm ci && npm run dev
   ```
5. Note on local defaults: `flowtrace-api/src/main/resources/application.yml` defaults to `localhost` for PG/Redis/Kafka/CH and allows `http://localhost:5173`. Note that `Kafka` in `docker-compose.yml` advertises `PLAINTEXT://kafka:9092`, so host-side JVM processes connecting to the containerized broker need `kafka` mapped or `KAFKA_ADVERTISED_LISTENERS` adjusted locally.

---

## 3. Docker Compose Full Stack (`--profile demo`)

```bash
cp .env.example .env
# Edit .env with strong local values before starting
docker compose -f infra/docker-compose.yml --profile demo up -d --build
```

*(Without `--profile demo`, only the 9 core FlowTrace containers start.)*

| Service | Image / Build | Exposed Port | `mem_limit` | Heap / Cap | Healthcheck |
| --- | --- | --- | --- | --- | --- |
| `postgres` | `postgres:16-alpine` | `5432` | `256m` | — | `pg_isready` |
| `clickhouse` | `clickhouse/clickhouse-server:24.8-alpine` | `8123`, `9000` | `768m` | `603979776` B (`memory.xml`) | `http://127.0.0.1:8123/ping` |
| `redis` | `redis:7.4-alpine` | `6379` | `128m` | `96mb` `allkeys-lru` + AOF | `redis-cli ping` |
| `kafka` | `apache/kafka:3.8.0` (KRaft, 6 parts) | `9092` | `640m` | `-Xmx384m -Xms256m` | `kafka-topics.sh --list` |
| `flowtrace-api` | `backend/Dockerfile` (`MODULE=flowtrace-api`) | `8080` | `384m` | `-Xmx256m -Xms128m` | `GET /actuator/health` |
| `flowtrace-ingestion` | `backend/Dockerfile` (`MODULE=flowtrace-ingestion`) | `8081` | `320m` | `-Xmx192m -Xms96m` | `GET /actuator/health` |
| `flowtrace-processor` | `backend/Dockerfile` (`MODULE=flowtrace-processor`) | internal `8082` | `320m` | `-Xmx192m -Xms96m` | `GET http://127.0.0.1:8082/actuator/health` |
| `flowtrace-web` | `frontend/Dockerfile` (`nginx-unprivileged:1.27-alpine`) | internal `8080` | `64m` | — | `http://127.0.0.1:8080/` |
| `nginx` | `nginx:1.27-alpine` | `80` | `64m` | — | `http://127.0.0.1:80/` |
| `demo-stubs` *(demo)* | `demo/fintech-sandbox/stubs/Dockerfile` | `8095` | `128m` | — | `http://127.0.0.1:8095/health` |
| `demo-bootstrap` *(demo)* | `demo/fintech-sandbox/bootstrap/Dockerfile` | none | `64m` | one-shot (`restart: "no"`) | exits 0 after seeding |
| `demo-fintech-sandbox` *(demo)* | `demo/fintech-sandbox/Dockerfile` | `8090` | `320m` | `-Xmx224m -Xms96m` | `GET /actuator/health` |

Total steady-state memory limits with `--profile demo`: **3,392 MiB** (11 running containers; +64 MiB transient `demo-bootstrap`).

Stop cleanly (preserving volumes): `docker compose -f infra/docker-compose.yml --profile demo down`.  
Destroy all data volumes (destructive!): append `-v`.

---

## 4. Environment Variables (`.env.example` & Service Config)

Never commit `.env`. Generate secrets with a CSPRNG (e.g., `openssl rand -base64 48` or `[Convert]::ToBase64String((1..48 | ForEach-Object { Get-Random -Maximum 256 }))` — prefer `System.Security.Cryptography.RandomNumberGenerator` in PowerShell).

| Variable | Required in Prod | Default (local/compose) | Used By / Notes |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | **Yes (`prod`)** | unset | **Critical:** `SecurityStartupValidator` only enforces ≥ 32-byte non-default secrets when `prod` profile is active. Not set in default `docker-compose.yml`. |
| `POSTGRES_DB` | Yes | `flowtrace` | PostgreSQL init & JDBC URLs |
| `POSTGRES_USER` | Yes | `flowtrace` | Use separate owner (migrations) and `NOBYPASSRLS` app role in prod |
| `POSTGRES_PASSWORD` | Yes | placeholder in `.env.example` | Strong secret from secret manager |
| `POSTGRES_URL` | Yes | `jdbc:postgresql://postgres:5432/flowtrace` | API, Ingestion, Processor (`FLOWTRACE_POSTGRES_URL` also accepted in processor compose mapping) |
| `CLICKHOUSE_DB` | Yes | `flowtrace` | ClickHouse database name |
| `CLICKHOUSE_USER` | Yes | `flowtrace` | API (`FLOWTRACE_CLICKHOUSE_USERNAME`) & Processor (`CLICKHOUSE_USER`) |
| `CLICKHOUSE_PASSWORD` | Yes | placeholder in `.env.example` | Strong secret; use read-only user for API and write-only for Processor in prod |
| `CLICKHOUSE_URL` / `FLOWTRACE_CLICKHOUSE_URL` | Yes | `jdbc:ch://clickhouse:8123/flowtrace` | Note different env var names between `processor` (`CLICKHOUSE_URL`) and `api` (`FLOWTRACE_CLICKHOUSE_URL`) |
| `FLOWTRACE_JWT_SECRET` | **Yes** (≥ 32 B) | weak dev string | `SecurityStartupValidator` rejects `dev-only`, `change_me`, `change-this`, `changeme`, `flowtrace-local-`, `placeholder`, `example`. `JWT_SECRET` is also set in Compose but `application.yml` reads `FLOWTRACE_JWT_SECRET`. |
| `FLOWTRACE_JWT_EXPIRATION_SECONDS` | Recommended | `86400` (24 h) | Consider shorter TTL (e.g., `3600`–`14400`) in high-sensitivity prod |
| `FLOWTRACE_MASTER_KEY` | **Yes** (≥ 32 B) | weak dev string | AES-256-GCM key derivation seed for `SecretsEncryptionService` (`enc:v1:`) |
| `FLOWTRACE_SECURITY_ALLOWED_ORIGINS` / `FLOWTRACE_ALLOWED_ORIGINS` | Yes | `http://localhost:5173,...` | Exact production web origin(s) only; `application.yml` reads `FLOWTRACE_ALLOWED_ORIGINS` |
| `FLOWTRACE_API_BASE_URL` | Yes | `http://localhost` | OIDC/SAML callback base URL (`https://...`) |
| `FLOWTRACE_FRONTEND_URL` | Yes | `http://localhost` | SSO post-login redirect URL (`https://...`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Yes | `kafka:9092` | Production cluster brokers (enable TLS/SASL) |
| `FLOWTRACE_RAW_TOPIC` / `FLOWTRACE_DLQ_TOPIC` | Optional | `flowtrace.events.raw` / `flowtrace.events.dlq` | Topic overrides |
| `REDIS_HOST` / `REDIS_PORT` | Yes | `redis` / `6379` | Add password/TLS config overrides via Spring env (`SPRING_DATA_REDIS_PASSWORD`, `SPRING_DATA_REDIS_SSL_ENABLED`) in prod |
| `POSTGRES_OWNER_USER` / `POSTGRES_OWNER_PASSWORD` | Yes | `${POSTGRES_USER:flowtrace}` / dev fallback | Flyway migration & `SECURITY DEFINER` owner (`flowtrace-api`). On managed PG, ensure `BYPASSRLS` or policy exemption. |
| `POSTGRES_APP_USER` / `POSTGRES_APP_PASSWORD` | Yes | `flowtrace_app` / dev fallback | Least-privilege `NOBYPASSRLS` runtime role (API, Ingestion, Processor). `infra/postgres/init.sql` creates it on **fresh volumes only**; rotate password and provision manually on existing volumes. |
| `FLOWTRACE_SECURITY_OUTBOUND_ALLOWLIST` | Optional | empty `""` | Comma-separated `host` or `host:port` entries exempt from `OutboundUrlValidator` private-IP blocklist (e.g., `demo-stubs:8095` for demo only). |
| `FLOWTRACE_RATE_LIMIT_FAIL_OPEN` | Optional | `false` | Keep `false` in prod so Redis outages return `503` + `Retry-After: 5` instead of bypassing ingestion limits. |
| `FLOWTRACE_RATE_LIMIT_PER_MIN` | Recommended | `100000` | Per-project sliding-minute event cap |
| `FLOWTRACE_LAG_COLLECTOR_INTERVAL_MS` | Optional | `15000` (compose) / `30000` (app default) | Kafka `AdminClient` lag polling |
| `FLOWTRACE_USAGE_ROLLUP_INTERVAL_MS` | Optional | `15000` (compose) / `60000` (app default) | ClickHouse → PostgreSQL `usage_records` rollup |
| `FLOWTRACE_ALERT_EVAL_MS` | Optional | `20000` (compose) / `60000` (app default) | Alert rule evaluation interval |

*(Also check `FLOWTRACE_PROCESSOR_SCHEDULING_ENABLED`, `FLOWTRACE_LIVETAIL_ENABLED`, `FLOWTRACE_ALERTING_ENABLED`, `FLOWTRACE_PROCESSOR_LIVETAIL_ENABLED`, and `flowtrace.ingestion.max-decompressed-bytes` if tuning.)*

---

## 5. TLS Termination (`infra/nginx/nginx-tls.conf`)

- **Local dev only:** Run `bash infra/nginx/generate-dev-certs.sh` to create self-signed `flowtrace.crt` / `flowtrace.key` (SANs: `localhost`, `flowtrace-nginx`, `127.0.0.1`). **Never use self-signed dev certs in staging or production.**
- **Staging / production:** Provision CA-signed certificates (e.g., Let's Encrypt/ACME, cloud ALB/NLB ACM, or corporate PKI) mounted read-only to `/etc/nginx/certs/flowtrace.crt` and `/etc/nginx/certs/flowtrace.key`, and mount `infra/nginx/nginx-tls.conf` while exposing ports `80` and `443`.
- `nginx-tls.conf` enables:
  - HTTP `80` → HTTPS `301` redirect.
  - TLS `1.2` / `1.3` with AEAD ECDHE-GCM ciphers + HTTP/2.
  - `Strict-Transport-Security`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy`, `Permissions-Policy`.
  - Unbuffered SSE (`/v1/projects/{id}/live-tail/stream`) and WebSocket upgrade (`/ws/`), `3600s` read timeout.
  - `client_max_body_size 10m` matching `GzipRequestDecompressionFilter` (`10 MiB` decompressed cap).
- **Important note:** Set `server_name` in `nginx-tls.conf` to your real domain (replacing `localhost _`), and add IP/rate limiting at the edge (`limit_req_zone`) for `/v1/auth/*` and ingestion endpoints.

---

## 6. Database Migration Strategy

### PostgreSQL (Flyway `V1`–`V4`)
- `flowtrace-api` runs Flyway automatically on startup (`spring.flyway.enabled: true`, `spring.jpa.hibernate.ddl-auto: validate`).
- Existing migrations in `backend/flowtrace-api/src/main/resources/db/migration/`:
  - `V1__init_control_plane.sql`
  - `V2__stage2_stage3_tables.sql`
  - `V3__security_hardening.sql`
  - `V4__runtime_rls_hardening.sql` (`FORCE ROW LEVEL SECURITY`, fail-closed policies, least-privilege `flowtrace_app` grants overriding `ALTER DEFAULT PRIVILEGES` on `audit_logs` & `flyway_schema_history`, and 4 `SECURITY DEFINER` functions)
- **Production best practices:**
  1. Never edit already-applied migrations (`V1`–`V4`); always add `V5__...sql`.
  2. Prefer backward-compatible expand-and-contract migrations (add nullable column → deploy code → backfill → enforce `NOT NULL` in a later release) so image rollbacks stay safe.
  3. Take a verified PostgreSQL backup/snapshot before deploying schema migrations.
  4. When running multiple `flowtrace-api` replicas, run Flyway once via an init job/single replica with `POSTGRES_OWNER_*`, and run app replicas with `POSTGRES_APP_*` (`flowtrace_app`). Note: `infra/postgres/init.sql` only executes on empty data volumes; existing databases must create `flowtrace_app` before applying `V4`.

### ClickHouse (`infra/clickhouse/init.sql`)
- ClickHouse schema is **not** managed by Flyway; `init.sql` runs only when the Docker volume is empty.
- Production schema changes must be applied manually via idempotent `ALTER TABLE` / `CREATE ... IF NOT EXISTS` statements executed through change control before rolling out updated writer/query services.
- Do **not** mount `infra/clickhouse/config.d/memory.xml` (tuned for `603,979,776` B = `576 MiB` / `~604 MB` on a 3.7 GiB dev machine) into production; size `max_server_memory_usage` and caches for your actual RAM.

---

## 7. Staging & Production Deployment Checklists

### Staging Checklist
- [ ] Pin GHCR images to exact tag `0.2.0` (or SHA digest); exclude `demo-*` services.
- [ ] Set `SPRING_PROFILES_ACTIVE=prod` and inject strong ≥ 32-byte `FLOWTRACE_JWT_SECRET` and `FLOWTRACE_MASTER_KEY` from a secret manager (not `.env` on disk if avoidable).
- [ ] Configure real CA TLS cert + `nginx-tls.conf` (or cloud TLS load balancer) and restrict `FLOWTRACE_ALLOWED_ORIGINS` to staging URL.
- [ ] Replace `demo-stubs` with staging OIDC/SAML tenant, Jira/Linear/GitHub sandbox projects, and staging webhook receiver.
- [ ] Run `PostgresSecurityAndMigrationIT` (or equivalent migration smoke test), `./tests/e2e/verify-all.sh` adapted for staging URLs, and load testing against staging-sized resources.
- [ ] Configure automated PostgreSQL and ClickHouse backups and verify at least one restore.

### Production Checklist (Additional GA Requirements)
- [ ] Close the remaining **HIGH** residual risks in [THREAT_MODEL.md](THREAT_MODEL.md) (KMS/Vault secret management & key rotation, WS/SSE token log safety, DNS-rebinding socket pinning / egress proxy, prod `SPRING_PROFILES_ACTIVE=prod`).
- [ ] Use managed/HA PostgreSQL 16 (Multi-AZ + PITR), ClickHouse cluster/replicated storage, Redis with auth/TLS + HA, and multi-broker Kafka (RF=3, min ISR=2, TLS/SASL) — **do not run single-node Compose data stores in production**.
- [ ] Scrape `/actuator/prometheus` internally on `flowtrace-api:8080`, `flowtrace-ingestion:8081`, and `flowtrace-processor:8082` (blocked externally by Nginx `location ^~ /actuator { return 404; }`) and attach dashboards/alerting.
- [ ] Remove host port bindings for `5432`, `8123`, `9000`, `6379`, `9092`, `8080`, `8081` — expose only Nginx/ALB `443` (and `80` redirect).
- [ ] Complete an external penetration test and live DR backup/restore drill (see [PRODUCTION_READINESS_GATE.md](PRODUCTION_READINESS_GATE.md)).

---

## 8. Rollback Procedure

1. **Application rollback (safe when migrations are backward-compatible):**
   - Switch container image tags back to the prior immutable version (e.g., `0.1.0` if reverting from `0.1.1`) or re-deploy the prior verified release JAR/tarball (check `flowtrace-checksums-sha256.txt`).
   - Recreate stateless services in reverse dependency order (`flowtrace-web`, `flowtrace-ingestion`, `flowtrace-processor`, `flowtrace-api`).
   - Verify `/actuator/health` on API/Ingestion, `pgrep`/consumer lag on Processor, and run a synthetic trace smoke check end-to-end.
2. **Database rollback caveat:**
   - Flyway Community Edition (bundled in Spring Boot) does **not** include automated Undo migrations (`flyway undo`).
   - If a migration introduced a breaking schema change, restore PostgreSQL from the pre-deploy snapshot/PITR backup (note data written since snapshot will be lost unless replayed) or apply a forward-fix migration (`V<n+1>__...sql`).
   - For ClickHouse, `ReplacingMergeTree` keeps events ingested; rollback bad writer code and replay valid Kafka offsets or restore snapshot if DDL changed incompatibly.
3. **API / secret rollback:**
   - **Never** roll back `FLOWTRACE_MASTER_KEY` without matching encrypted rows in PostgreSQL, or existing `enc:v1:` secrets will fail to decrypt.

---

## 9. Illustrative Cost-Estimation Assumptions *(ESTIMATES ONLY — NOT VENDOR QUOTES)*

> **Disclaimer:** The figures below are rough, order-of-magnitude infrastructure estimates to support capacity planning discussions. Actual cloud bills vary substantially by region, vendor, reserved discounts, egress, ingestion volume (events/sec), average span size, and retention period (default ClickHouse TTL: 90 days events, 30 days lag).

| Tier | Example Workload Assumption | Indicative Topology (Cloud-Agnostic) | Rough Monthly Estimate (USD, **ESTIMATE**) |
| --- | --- | --- | --- |
| **Local / CI Dev** | 1 developer or demo | Docker Desktop / single laptop (~4+ GiB RAM allocated) | `$0` (existing hardware) |
| **Small Staging** | < 100 events/s, 7–14 d retention | 1–2 small app VMs (2–4 vCPU, 8 GiB) + single-node managed PG/Redis/ClickHouse/Kafka | `~$150 – $450 / mo` |
| **Starter Production (HA baseline)** | ~500–2,000 events/s, 30–90 d retention, Multi-AZ PG | 2× API, 2× Ingestion, 2× Processor, Load Balancer + managed Multi-AZ PG + 3-broker Kafka (MSK/Confluent-class) + Redis HA + ClickHouse (1–2 nodes + NVMe/object storage) + backup storage | `~$1,200 – $3,000 / mo` |
| **Growth Production** | ~5,000–20,000 events/s, 90 d retention | Autoscaled API/Ingestion/Processor + replicated ClickHouse cluster (2+ shards × 2 replicas) + larger Kafka + HA PG/Redis + NAT/egress + observability/log stack | `~$4,000 – $12,000+ / mo` |

Key cost drivers to measure before sizing:
- **ClickHouse storage & compression** (dominant driver at 90-day TTL; highly sensitive to `error_stack_trace` and `attributes` map cardinality).
- **Kafka throughput & retention** (3× replication factor multiplies disk and cross-AZ transfer costs).
- **Cross-AZ & internet egress** (OTLP/SDK ingress + Live Tail streaming).
- **Managed backup storage & PITR window** for PostgreSQL and ClickHouse.
