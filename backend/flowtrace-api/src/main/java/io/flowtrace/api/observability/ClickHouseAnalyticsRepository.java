package io.flowtrace.api.observability;

import io.flowtrace.api.observability.ObservabilityDtos.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

@Repository
public class ClickHouseAnalyticsRepository {

    private static final DateTimeFormatter CH_TS_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS").withZone(ZoneOffset.UTC);

    private final JdbcTemplate ch;

    public ClickHouseAnalyticsRepository(
            @Qualifier("clickHouseJdbcTemplate") ObjectProvider<JdbcTemplate> clickHouseProvider) {
        this.ch = clickHouseProvider.getIfAvailable();
    }

    public boolean isAvailable() {
        return ch != null;
    }

    public List<TransactionSummary> searchTransactions(
            UUID orgId, UUID projectId, String transactionId, String traceId, String correlationId,
            String serviceName, String status, Instant from, Instant to, int limit, int offset) {
        if (ch == null) return List.of();

        StringBuilder sql = new StringBuilder("""
                SELECT
                    trace_id,
                    anyIf(transaction_id, transaction_id IS NOT NULL) AS txn_id,
                    anyIf(correlation_id, correlation_id IS NOT NULL) AS corr_id,
                    argMin(service_name, start_time) AS root_service,
                    argMin(operation_name, start_time) AS root_op,
                    if(countIf(status = 'ERROR') > 0, 'ERROR', 'OK') AS overall_status,
                    min(start_time) AS trace_start,
                    dateDiff('microsecond', min(start_time), max(end_time)) AS total_duration,
                    count() AS span_count,
                    countIf(status = 'ERROR') AS error_count
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                """);

        List<Object> params = new ArrayList<>();
        params.add(orgId.toString());
        params.add(projectId.toString());
        params.add(formatChTimestamp(from));
        params.add(formatChTimestamp(to));

        if (transactionId != null && !transactionId.isBlank()) {
            sql.append(" AND transaction_id = ?");
            params.add(transactionId.trim());
        }
        if (traceId != null && !traceId.isBlank()) {
            sql.append(" AND trace_id = ?");
            params.add(traceId.trim());
        }
        if (correlationId != null && !correlationId.isBlank()) {
            sql.append(" AND correlation_id = ?");
            params.add(correlationId.trim());
        }
        if (serviceName != null && !serviceName.isBlank()) {
            sql.append(" AND service_name = ?");
            params.add(serviceName.trim());
        }

        sql.append(" GROUP BY trace_id");
        if (status != null && !status.isBlank()) {
            sql.append(" HAVING overall_status = ?");
            params.add(status.trim().toUpperCase());
        }
        sql.append(" ORDER BY trace_start DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);

        return ch.query(sql.toString(), (rs, rowNum) -> new TransactionSummary(
                rs.getString("trace_id"),
                rs.getString("txn_id"),
                rs.getString("corr_id"),
                rs.getString("root_service"),
                rs.getString("root_op"),
                rs.getString("overall_status"),
                rs.getTimestamp("trace_start").toInstant(),
                Math.max(0L, rs.getLong("total_duration")),
                rs.getInt("span_count"),
                rs.getInt("error_count")
        ), params.toArray());
    }

    public List<SpanDetail> findSpansByTraceId(UUID orgId, UUID projectId, String traceId) {
        if (ch == null) return List.of();

        String sql = """
                SELECT
                    event_id, trace_id, span_id, parent_span_id, transaction_id, correlation_id,
                    service_name, operation_name, span_kind, event_type, status,
                    start_time, end_time, duration_micros,
                    kafka_topic, kafka_partition, kafka_offset, kafka_consumer_group, kafka_retry_count,
                    error_class, error_message, error_stack_trace, error_fingerprint,
                    attributes
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ? AND trace_id = ?
                ORDER BY start_time ASC
                """;

        return ch.query(sql, (rs, rowNum) -> new SpanDetail(
                rs.getString("event_id"),
                rs.getString("trace_id"),
                rs.getString("span_id"),
                rs.getString("parent_span_id"),
                rs.getString("transaction_id"),
                rs.getString("correlation_id"),
                rs.getString("service_name"),
                rs.getString("operation_name"),
                rs.getString("span_kind"),
                rs.getString("event_type"),
                rs.getString("status"),
                rs.getTimestamp("start_time").toInstant(),
                rs.getTimestamp("end_time").toInstant(),
                rs.getLong("duration_micros"),
                0L,
                0,
                rs.getString("kafka_topic"),
                (Integer) rs.getObject("kafka_partition"),
                (Long) rs.getObject("kafka_offset"),
                rs.getString("kafka_consumer_group"),
                rs.getInt("kafka_retry_count"),
                rs.getString("error_class"),
                rs.getString("error_message"),
                rs.getString("error_stack_trace"),
                rs.getString("error_fingerprint"),
                parseAttributes(rs.getObject("attributes"))
        ), orgId.toString(), projectId.toString(), traceId);
    }

    public List<ServiceNodeMetric> getServiceMetrics(UUID orgId, UUID projectId, Instant from, Instant to) {
        if (ch == null) return List.of();
        String sql = """
                SELECT
                    service_name,
                    count() AS req_count,
                    countIf(status = 'ERROR') AS err_count,
                    avg(duration_micros) / 1000.0 AS avg_ms,
                    quantile(0.95)(duration_micros) / 1000.0 AS p95_ms,
                    quantile(0.99)(duration_micros) / 1000.0 AS p99_ms
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY service_name
                ORDER BY p95_ms DESC
                """;
        return ch.query(sql, (rs, rowNum) -> {
            long req = rs.getLong("req_count");
            long err = rs.getLong("err_count");
            double errPct = req > 0 ? (err * 100.0) / req : 0.0;
            return new ServiceNodeMetric(
                    rs.getString("service_name"), req, err, errPct,
                    rs.getDouble("avg_ms"), rs.getDouble("p95_ms"), rs.getDouble("p99_ms")
            );
        }, orgId.toString(), projectId.toString(), formatChTimestamp(from), formatChTimestamp(to));
    }

    public List<ServiceEdgeMetric> getServiceEdges(UUID orgId, UUID projectId, Instant from, Instant to) {
        if (ch == null) return List.of();
        String sql = """
                SELECT
                    p.service_name AS source_service,
                    c.service_name AS target_service,
                    count() AS call_count,
                    countIf(c.status = 'ERROR') AS err_count,
                    avg(c.duration_micros) / 1000.0 AS avg_ms,
                    quantile(0.95)(c.duration_micros) / 1000.0 AS p95_ms
                FROM flowtrace.flowtrace_events c
                INNER JOIN flowtrace.flowtrace_events p
                    ON c.organization_id = p.organization_id
                    AND c.project_id = p.project_id
                    AND c.trace_id = p.trace_id
                    AND c.parent_span_id = p.span_id
                WHERE c.organization_id = ? AND c.project_id = ?
                  AND c.start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND c.start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND p.service_name != c.service_name
                GROUP BY source_service, target_service
                """;
        return ch.query(sql, (rs, rowNum) -> {
            long calls = rs.getLong("call_count");
            long errs = rs.getLong("err_count");
            return new ServiceEdgeMetric(
                    rs.getString("source_service"),
                    rs.getString("target_service"),
                    calls, errs, calls > 0 ? (errs * 100.0) / calls : 0.0,
                    rs.getDouble("avg_ms"), rs.getDouble("p95_ms")
            );
        }, orgId.toString(), projectId.toString(), formatChTimestamp(from), formatChTimestamp(to));
    }

    public List<KafkaTopicMessageMetric> getKafkaMessageMetrics(UUID orgId, UUID projectId, Instant from, Instant to) {
        if (ch == null) return List.of();
        String sql = """
                SELECT
                    kafka_topic,
                    countIf(span_kind = 'PRODUCER') AS produced_cnt,
                    countIf(span_kind = 'CONSUMER') AS consumed_cnt,
                    countIf(status = 'ERROR') AS failed_cnt,
                    sum(kafka_retry_count) AS retry_cnt,
                    countIf(span_kind = 'CONSUMER') - uniqExactIf((kafka_partition, kafka_offset), span_kind = 'CONSUMER' AND kafka_offset IS NOT NULL) AS dup_cnt,
                    avgIf(duration_micros, span_kind = 'CONSUMER') / 1000.0 AS avg_proc_ms
                FROM flowtrace.flowtrace_events
                WHERE organization_id = ? AND project_id = ?
                  AND event_type = 'KAFKA' AND kafka_topic IS NOT NULL
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY kafka_topic
                ORDER BY consumed_cnt DESC
                """;
        return ch.query(sql, (rs, rowNum) -> new KafkaTopicMessageMetric(
                rs.getString("kafka_topic"),
                rs.getLong("produced_cnt"),
                rs.getLong("consumed_cnt"),
                rs.getLong("failed_cnt"),
                rs.getLong("retry_cnt"),
                Math.max(0L, rs.getLong("dup_cnt")),
                rs.getDouble("avg_proc_ms")
        ), orgId.toString(), projectId.toString(), formatChTimestamp(from), formatChTimestamp(to));
    }

    public List<KafkaPartitionLag> getKafkaBrokerLag(UUID orgId, UUID projectId, String topic) {
        if (ch == null) return List.of();
        StringBuilder sql = new StringBuilder("""
                SELECT
                    topic, partition, consumer_group,
                    argMax(current_offset, recorded_at) AS latest_current_offset,
                    argMax(end_offset, recorded_at) AS latest_end_offset,
                    argMax(lag, recorded_at) AS latest_lag,
                    max(recorded_at) AS latest_recorded_at
                FROM flowtrace.flowtrace_kafka_lag_metrics
                WHERE organization_id = ? AND project_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(orgId.toString());
        params.add(projectId.toString());
        if (topic != null && !topic.isBlank()) {
            sql.append(" AND topic = ?");
            params.add(topic);
        }
        sql.append(" GROUP BY topic, partition, consumer_group ORDER BY latest_lag DESC");

        return ch.query(sql.toString(), (rs, rowNum) -> new KafkaPartitionLag(
                rs.getString("topic"),
                rs.getInt("partition"),
                rs.getString("consumer_group"),
                rs.getLong("latest_current_offset"),
                rs.getLong("latest_end_offset"),
                rs.getLong("latest_lag"),
                rs.getTimestamp("latest_recorded_at").toInstant()
        ), params.toArray());
    }

    public List<ErrorGroupSummary> getErrorGroups(UUID orgId, UUID projectId, Instant from, Instant to) {
        if (ch == null) return List.of();
        String sql = """
                SELECT
                    error_fingerprint,
                    any(service_name) AS svc,
                    any(error_class) AS err_cls,
                    any(error_message) AS err_msg,
                    count() AS cnt,
                    min(start_time) AS first_seen,
                    max(start_time) AS last_seen,
                    argMax(trace_id, start_time) AS latest_trace
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND status = 'ERROR' AND error_fingerprint IS NOT NULL
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY error_fingerprint
                ORDER BY cnt DESC
                LIMIT 100
                """;
        return ch.query(sql, (rs, rowNum) -> new ErrorGroupSummary(
                rs.getString("error_fingerprint"),
                rs.getString("svc"),
                rs.getString("err_cls"),
                rs.getString("err_msg"),
                rs.getLong("cnt"),
                rs.getTimestamp("first_seen").toInstant(),
                rs.getTimestamp("last_seen").toInstant(),
                rs.getString("latest_trace")
        ), orgId.toString(), projectId.toString(), formatChTimestamp(from), formatChTimestamp(to));
    }

    public List<TimeSeriesPoint> getPerformanceTimeSeries(UUID orgId, UUID projectId, Instant from, Instant to) {
        if (ch == null) return List.of();
        String sql = """
                SELECT
                    toStartOfFiveMinutes(start_time) AS bucket,
                    count() AS req_count,
                    countIf(status = 'ERROR') AS err_count,
                    avg(duration_micros) / 1000.0 AS avg_ms,
                    quantile(0.95)(duration_micros) / 1000.0 AS p95_ms,
                    quantile(0.99)(duration_micros) / 1000.0 AS p99_ms
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY bucket
                ORDER BY bucket ASC
                """;
        return ch.query(sql.toString(), (rs, rowNum) -> new TimeSeriesPoint(
                rs.getTimestamp("bucket").toInstant().toString(),
                rs.getLong("req_count"),
                rs.getLong("err_count"),
                rs.getDouble("avg_ms"),
                rs.getDouble("p95_ms"),
                rs.getDouble("p99_ms")
        ), orgId.toString(), projectId.toString(), formatChTimestamp(from), formatChTimestamp(to));
    }

    public List<KafkaTopicPartitionMetric> getKafkaTopicPartitions(
            UUID orgId, UUID projectId, String topic, Instant from, Instant to) {
        if (ch == null || topic == null || topic.isBlank()) return List.of();

        String sql = """
                SELECT
                    kafka_partition AS partition,
                    countIf(span_kind = 'PRODUCER') AS produced_cnt,
                    countIf(span_kind = 'CONSUMER') AS consumed_cnt,
                    countIf(status = 'ERROR') AS failed_cnt,
                    sum(kafka_retry_count) AS retry_cnt,
                    avgIf(duration_micros, span_kind = 'CONSUMER') / 1000.0 AS avg_proc_ms
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND event_type = 'KAFKA' AND kafka_topic = ?
                  AND kafka_partition IS NOT NULL
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY kafka_partition
                ORDER BY kafka_partition ASC
                """;

        Map<Integer, long[]> countsByPartition = new TreeMap<>();
        Map<Integer, Double> avgByPartition = new TreeMap<>();
        ch.query(sql, rs -> {
            int p = rs.getInt("partition");
            countsByPartition.put(p, new long[]{
                    rs.getLong("produced_cnt"),
                    rs.getLong("consumed_cnt"),
                    rs.getLong("failed_cnt"),
                    rs.getLong("retry_cnt")
            });
            avgByPartition.put(p, rs.getDouble("avg_proc_ms"));
        }, orgId.toString(), projectId.toString(), topic, formatChTimestamp(from), formatChTimestamp(to));

        List<KafkaPartitionLag> lags = getKafkaBrokerLag(orgId, projectId, topic);
        Map<Integer, List<KafkaPartitionLag>> lagsByPartition = new TreeMap<>();
        for (KafkaPartitionLag lag : lags) {
            lagsByPartition.computeIfAbsent(lag.partition(), k -> new ArrayList<>()).add(lag);
        }

        TreeMap<Integer, Boolean> allPartitions = new TreeMap<>();
        countsByPartition.keySet().forEach(p -> allPartitions.put(p, Boolean.TRUE));
        lagsByPartition.keySet().forEach(p -> allPartitions.put(p, Boolean.TRUE));

        List<KafkaTopicPartitionMetric> result = new ArrayList<>();
        for (Integer partition : allPartitions.keySet()) {
            long[] counts = countsByPartition.getOrDefault(partition, new long[4]);
            double avgMs = avgByPartition.getOrDefault(partition, 0.0);
            List<KafkaPartitionLag> partitionLags = lagsByPartition.get(partition);
            if (partitionLags == null || partitionLags.isEmpty()) {
                result.add(new KafkaTopicPartitionMetric(
                        topic, partition, counts[0], counts[1], counts[2], counts[3], avgMs,
                        null, null, null, null, null
                ));
            } else {
                for (KafkaPartitionLag lag : partitionLags) {
                    result.add(new KafkaTopicPartitionMetric(
                            topic, partition, counts[0], counts[1], counts[2], counts[3], avgMs,
                            lag.consumerGroup(), lag.currentOffset(), lag.endOffset(), lag.lag(), lag.recordedAt()
                    ));
                }
            }
        }
        return result;
    }

    public Optional<ErrorGroupDetail> getErrorGroupDetail(
            UUID orgId, UUID projectId, String fingerprint, Instant from, Instant to) {
        if (ch == null || fingerprint == null || fingerprint.isBlank()) return Optional.empty();

        String summarySql = """
                SELECT
                    error_fingerprint,
                    any(service_name) AS svc,
                    any(error_class) AS err_cls,
                    any(error_message) AS err_msg,
                    anyIf(error_stack_trace, error_stack_trace IS NOT NULL AND error_stack_trace != '') AS sample_stack,
                    count() AS cnt,
                    min(start_time) AS first_seen,
                    max(start_time) AS last_seen,
                    argMax(trace_id, start_time) AS latest_trace
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND status = 'ERROR' AND error_fingerprint = ?
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY error_fingerprint
                """;

        List<Object[]> summaryRows = ch.query(summarySql, (rs, rowNum) -> new Object[]{
                new ErrorGroupSummary(
                        rs.getString("error_fingerprint"),
                        rs.getString("svc"),
                        rs.getString("err_cls"),
                        rs.getString("err_msg"),
                        rs.getLong("cnt"),
                        rs.getTimestamp("first_seen").toInstant(),
                        rs.getTimestamp("last_seen").toInstant(),
                        rs.getString("latest_trace")
                ),
                rs.getString("sample_stack")
        }, orgId.toString(), projectId.toString(), fingerprint, formatChTimestamp(from), formatChTimestamp(to));

        if (summaryRows.isEmpty()) {
            return Optional.empty();
        }

        ErrorGroupSummary summary = (ErrorGroupSummary) summaryRows.getFirst()[0];
        String sampleStack = (String) summaryRows.getFirst()[1];

        String tracesSql = """
                SELECT trace_id
                FROM flowtrace.flowtrace_events FINAL
                WHERE organization_id = ? AND project_id = ?
                  AND status = 'ERROR' AND error_fingerprint = ?
                  AND start_time >= parseDateTime64BestEffort(?, 6, 'UTC')
                  AND start_time <= parseDateTime64BestEffort(?, 6, 'UTC')
                GROUP BY trace_id
                ORDER BY max(start_time) DESC
                LIMIT 50
                """;

        List<String> affectedTraceIds = ch.queryForList(
                tracesSql,
                String.class,
                orgId.toString(), projectId.toString(), fingerprint, formatChTimestamp(from), formatChTimestamp(to)
        );

        return Optional.of(new ErrorGroupDetail(summary, sampleStack, affectedTraceIds));
    }

    private static String formatChTimestamp(Instant instant) {
        return CH_TS_FORMATTER.format(instant);
    }

    static Map<String, String> parseAttributes(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                return Map.of();
            }
            Map<String, String> result = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue() != null ? String.valueOf(entry.getValue()) : "");
                }
            }
            return Collections.unmodifiableMap(result);
        }
        if (raw instanceof String str) {
            return parseStringifiedMap(str);
        }
        return parseStringifiedMap(String.valueOf(raw));
    }

    private static Map<String, String> parseStringifiedMap(String raw) {
        if (raw == null) {
            return Map.of();
        }
        String s = raw.trim();
        if (s.length() < 2 || !s.startsWith("{") || !s.endsWith("}")) {
            return Map.of();
        }
        String inner = s.substring(1, s.length() - 1).trim();
        if (inner.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        int i = 0;
        int len = inner.length();
        while (i < len) {
            while (i < len && (Character.isWhitespace(inner.charAt(i)) || inner.charAt(i) == ',')) {
                i++;
            }
            if (i >= len) break;
            String key = readMapToken(inner, i);
            int keyEnd = advanceTokenEnd(inner, i);
            i = keyEnd;
            while (i < len && Character.isWhitespace(inner.charAt(i))) i++;
            if (i >= len || (inner.charAt(i) != ':' && inner.charAt(i) != '=')) {
                break;
            }
            i++; // skip ':' or '='
            while (i < len && Character.isWhitespace(inner.charAt(i))) i++;
            String value = readMapToken(inner, i);
            i = advanceTokenEnd(inner, i);
            if (key != null && !key.isEmpty()) {
                result.put(key, value != null ? value : "");
            }
        }
        return result.isEmpty() ? Map.of() : Collections.unmodifiableMap(result);
    }

    private static String readMapToken(String s, int start) {
        if (start >= s.length()) return "";
        char first = s.charAt(start);
        if (first == '\'' || first == '"') {
            StringBuilder sb = new StringBuilder();
            int i = start + 1;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    sb.append(s.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == first) {
                    break;
                }
                sb.append(c);
                i++;
            }
            return sb.toString();
        }
        int end = start;
        while (end < s.length() && s.charAt(end) != ',' && s.charAt(end) != ':' && s.charAt(end) != '=') {
            end++;
        }
        return s.substring(start, end).trim();
    }

    private static int advanceTokenEnd(String s, int start) {
        if (start >= s.length()) return start;
        char first = s.charAt(start);
        if (first == '\'' || first == '"') {
            int i = start + 1;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    i += 2;
                    continue;
                }
                if (c == first) {
                    return i + 1;
                }
                i++;
            }
            return s.length();
        }
        int end = start;
        while (end < s.length() && s.charAt(end) != ',' && s.charAt(end) != ':' && s.charAt(end) != '=') {
            end++;
        }
        return end;
    }
}
