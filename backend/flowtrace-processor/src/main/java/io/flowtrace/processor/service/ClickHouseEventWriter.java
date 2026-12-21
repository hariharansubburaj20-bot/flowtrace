package io.flowtrace.processor.service;

import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Repository
public class ClickHouseEventWriter {

    private static final String INSERT_SQL = """
            INSERT INTO flowtrace.flowtrace_events (
                organization_id, project_id, event_id, trace_id, span_id, parent_span_id,
                transaction_id, correlation_id, service_name, operation_name, span_kind,
                event_type, status, start_time, end_time, duration_micros,
                kafka_topic, kafka_partition, kafka_offset, kafka_consumer_group, kafka_retry_count,
                error_class, error_message, error_stack_trace, error_fingerprint,
                attributes, ingested_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;

    public ClickHouseEventWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertBatch(List<IngestedEventEnvelope> envelopes) {
        if (envelopes == null || envelopes.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(INSERT_SQL, envelopes, envelopes.size(), (PreparedStatement ps, IngestedEventEnvelope env) -> {
            FlowTraceEvent e = env.event();
            FlowTraceEvent.KafkaMetadata km = e.kafkaMetadata();
            FlowTraceEvent.ErrorDetails err = e.error();

            String fingerprint = null;
            if (err != null) {
                fingerprint = (err.fingerprint() != null && !err.fingerprint().isBlank())
                        ? err.fingerprint()
                        : ErrorFingerprintUtil.compute(e.serviceName(), err.exceptionClass(), err.stackTrace());
            }

            ps.setString(1, env.organizationId().toString());
            ps.setString(2, env.projectId().toString());
            ps.setString(3, e.eventId());
            ps.setString(4, e.traceId());
            ps.setString(5, e.spanId());
            setNullableString(ps, 6, e.parentSpanId());
            setNullableString(ps, 7, e.transactionId());
            setNullableString(ps, 8, e.correlationId());
            ps.setString(9, e.serviceName());
            ps.setString(10, e.operationName());
            ps.setString(11, e.spanKind());
            ps.setString(12, e.eventType());
            ps.setString(13, e.status());
            ps.setTimestamp(14, microsToTimestamp(e.startTimeMicros()));
            ps.setTimestamp(15, microsToTimestamp(e.endTimeMicros()));
            ps.setLong(16, e.durationMicros());

            setNullableString(ps, 17, km != null ? km.topic() : null);
            setNullableInt(ps, 18, km != null ? km.partition() : null);
            setNullableLong(ps, 19, km != null ? km.offset() : null);
            setNullableString(ps, 20, km != null ? km.consumerGroup() : null);
            ps.setInt(21, km != null && km.retryCount() != null ? km.retryCount() : 0);

            setNullableString(ps, 22, err != null ? err.exceptionClass() : null);
            setNullableString(ps, 23, err != null ? err.message() : null);
            setNullableString(ps, 24, err != null ? err.stackTrace() : null);
            setNullableString(ps, 25, fingerprint);

            ps.setObject(26, e.attributes() != null ? e.attributes() : Map.of());
            ps.setTimestamp(27, Timestamp.from(env.ingestedAt() != null ? env.ingestedAt() : Instant.now()));
        });
    }

    private static Timestamp microsToTimestamp(long micros) {
        long seconds = micros / 1_000_000L;
        int nanos = (int) ((micros % 1_000_000L) * 1_000L);
        return Timestamp.from(Instant.ofEpochSecond(seconds, nanos));
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws java.sql.SQLException {
        if (value == null) ps.setNull(index, Types.VARCHAR);
        else ps.setString(index, value);
    }

    private static void setNullableInt(PreparedStatement ps, int index, Integer value) throws java.sql.SQLException {
        if (value == null) ps.setNull(index, Types.INTEGER);
        else ps.setInt(index, value);
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws java.sql.SQLException {
        if (value == null) ps.setNull(index, Types.BIGINT);
        else ps.setLong(index, value);
    }
}
