CREATE DATABASE IF NOT EXISTS flowtrace;

CREATE TABLE IF NOT EXISTS flowtrace.flowtrace_events
(
    organization_id UUID,
    project_id UUID,
    event_id String,
    trace_id String,
    span_id String,
    parent_span_id Nullable(String),
    transaction_id Nullable(String),
    correlation_id Nullable(String),
    service_name LowCardinality(String),
    operation_name String,
    span_kind LowCardinality(String),
    event_type LowCardinality(String),
    status LowCardinality(String),
    start_time DateTime64(6, 'UTC'),
    end_time DateTime64(6, 'UTC'),
    duration_micros UInt64,
    kafka_topic Nullable(String),
    kafka_partition Nullable(Int32),
    kafka_offset Nullable(Int64),
    kafka_consumer_group Nullable(String),
    kafka_retry_count UInt16 DEFAULT 0,
    error_class Nullable(String),
    error_message Nullable(String),
    error_stack_trace Nullable(String),
    error_fingerprint Nullable(String),
    attributes Map(String, String),
    ingested_at DateTime64(3, 'UTC') DEFAULT now64(3),

    INDEX idx_trace_id trace_id TYPE bloom_filter(0.01) GRANULARITY 1,
    INDEX idx_txn_id transaction_id TYPE bloom_filter(0.01) GRANULARITY 1,
    INDEX idx_corr_id correlation_id TYPE bloom_filter(0.01) GRANULARITY 1,
    INDEX idx_err_fp error_fingerprint TYPE bloom_filter(0.01) GRANULARITY 1
)
ENGINE = ReplacingMergeTree(ingested_at)
PARTITION BY toYYYYMM(start_time)
ORDER BY (organization_id, project_id, start_time, trace_id, event_id)
TTL toDateTime(start_time) + INTERVAL 90 DAY
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS flowtrace.flowtrace_kafka_lag_metrics
(
    organization_id UUID,
    project_id UUID,
    topic LowCardinality(String),
    partition Int32,
    consumer_group LowCardinality(String),
    current_offset Int64,
    end_offset Int64,
    lag Int64,
    recorded_at DateTime64(3, 'UTC') DEFAULT now64(3)
)
ENGINE = MergeTree()
PARTITION BY toYYYYMM(recorded_at)
ORDER BY (organization_id, project_id, topic, consumer_group, partition, recorded_at)
TTL toDateTime(recorded_at) + INTERVAL 30 DAY;

-- Per-service 1-minute rollup materialized view (no cross-batch self-join)
CREATE MATERIALIZED VIEW IF NOT EXISTS flowtrace.mv_service_dependencies_1m
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMM(minute_bucket)
ORDER BY (organization_id, project_id, minute_bucket, service_name, operation_name, status)
AS
SELECT
    organization_id,
    project_id,
    toStartOfMinute(start_time) AS minute_bucket,
    service_name,
    operation_name,
    status,
    countState() AS call_count_state,
    quantilesState(0.50, 0.95, 0.99)(duration_micros) AS duration_quantiles_state
FROM flowtrace.flowtrace_events
GROUP BY organization_id, project_id, minute_bucket, service_name, operation_name, status;

-- Error group rollup materialized view
CREATE MATERIALIZED VIEW IF NOT EXISTS flowtrace.mv_error_groups
ENGINE = AggregatingMergeTree()
ORDER BY (organization_id, project_id, error_fingerprint)
AS
SELECT
    organization_id,
    project_id,
    assumeNotNull(error_fingerprint) AS error_fingerprint,
    anyState(service_name) AS service_name_state,
    anyState(error_class) AS error_class_state,
    anyState(error_message) AS error_message_state,
    countState() AS occurrence_count_state,
    minState(start_time) AS first_seen_state,
    maxState(start_time) AS last_seen_state,
    argMaxState(trace_id, start_time) AS latest_trace_id_state
FROM flowtrace.flowtrace_events
WHERE status = 'ERROR' AND error_fingerprint IS NOT NULL
GROUP BY organization_id, project_id, error_fingerprint;
