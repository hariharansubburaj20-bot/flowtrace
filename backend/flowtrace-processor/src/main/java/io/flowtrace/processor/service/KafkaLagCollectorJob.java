package io.flowtrace.processor.service;

import io.flowtrace.processor.config.ProcessorSchedulingConfig.KafkaAdminClientFactory;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ConsumerGroupListing;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@Service
public class KafkaLagCollectorJob {

    private static final Logger log = LoggerFactory.getLogger(KafkaLagCollectorJob.class);

    private static final String INSERT_LAG_SQL = """
            INSERT INTO flowtrace.flowtrace_kafka_lag_metrics (
                organization_id, project_id, topic, partition, consumer_group,
                current_offset, end_offset, lag, recorded_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String SELECT_MAPPINGS_SQL = """
            SELECT organization_id, project_id, consumer_group, topic_pattern
            FROM project_kafka_mappings
            """;

    private static final String SELECT_SINGLE_PROJECT_SQL = """
            SELECT organization_id, id
            FROM projects
            ORDER BY created_at ASC
            LIMIT 2
            """;

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final JdbcTemplate postgresJdbcTemplate;
    private final KafkaAdminClientFactory adminClientFactory;
    private final boolean enabled;
    private final long kafkaTimeoutMs;
    private final TenantProject defaultFallback;
    private final boolean fallbackSingleProject;

    public KafkaLagCollectorJob(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Qualifier("postgresJdbcTemplate") JdbcTemplate postgresJdbcTemplate,
            KafkaAdminClientFactory adminClientFactory,
            @Value("${flowtrace.processor.lag-collector.enabled:true}") boolean enabled,
            @Value("${flowtrace.processor.lag-collector.kafka-timeout-ms:5000}") long kafkaTimeoutMs,
            @Value("${flowtrace.processor.lag-collector.default-organization-id:}") String defaultOrgId,
            @Value("${flowtrace.processor.lag-collector.default-project-id:}") String defaultProjectId,
            @Value("${flowtrace.processor.lag-collector.fallback-single-project:true}") boolean fallbackSingleProject) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.postgresJdbcTemplate = postgresJdbcTemplate;
        this.adminClientFactory = adminClientFactory;
        this.enabled = enabled;
        this.kafkaTimeoutMs = Math.max(500L, kafkaTimeoutMs);
        this.defaultFallback = parseFallback(defaultOrgId, defaultProjectId);
        this.fallbackSingleProject = fallbackSingleProject;
    }

    @Scheduled(fixedDelayString = "${flowtrace.processor.lag-collector.interval-ms:30000}")
    public void collectLag() {
        if (!enabled) {
            return;
        }

        List<KafkaMapping> mappings = loadMappingsSafely();
        TenantProject fallback = resolveFallback(mappings);

        List<LagMetricRow> rows;
        try (AdminClient admin = adminClientFactory.create()) {
            rows = fetchPartitionLagRows(admin, mappings, fallback);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Kafka lag collector interrupted while querying Kafka");
            return;
        } catch (TimeoutException | ExecutionException ex) {
            log.warn("Kafka unavailable or timed out during lag collection: {}",
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            return;
        } catch (Exception ex) {
            log.warn("Unexpected error during Kafka lag collection: {}",
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            return;
        }

        if (rows.isEmpty()) {
            return;
        }

        try {
            clickHouseJdbcTemplate.batchUpdate(INSERT_LAG_SQL, rows, rows.size(), (PreparedStatement ps, LagMetricRow r) -> {
                ps.setString(1, r.organizationId().toString());
                ps.setString(2, r.projectId().toString());
                ps.setString(3, r.topic());
                ps.setInt(4, r.partition());
                ps.setString(5, r.consumerGroup());
                ps.setLong(6, r.currentOffset());
                ps.setLong(7, r.endOffset());
                ps.setLong(8, r.lag());
                ps.setTimestamp(9, Timestamp.from(r.recordedAt()));
            });
        } catch (Exception ex) {
            log.warn("Failed to write Kafka lag metrics to ClickHouse: {}", ex.getMessage());
        }
    }

    private List<LagMetricRow> fetchPartitionLagRows(
            AdminClient admin,
            List<KafkaMapping> mappings,
            TenantProject fallback) throws InterruptedException, ExecutionException, TimeoutException {

        Collection<ConsumerGroupListing> groups = admin.listConsumerGroups()
                .all()
                .get(kafkaTimeoutMs, TimeUnit.MILLISECONDS);
        if (groups == null || groups.isEmpty()) {
            return List.of();
        }

        Map<String, Map<TopicPartition, OffsetAndMetadata>> offsetsByGroup = new LinkedHashMap<>();
        Set<TopicPartition> allPartitions = new LinkedHashSet<>();

        for (ConsumerGroupListing group : groups) {
            String groupId = group.groupId();
            if (groupId == null || groupId.isBlank()) {
                continue;
            }
            Map<TopicPartition, OffsetAndMetadata> groupOffsets = admin.listConsumerGroupOffsets(groupId)
                    .partitionsToOffsetAndMetadata()
                    .get(kafkaTimeoutMs, TimeUnit.MILLISECONDS);
            if (groupOffsets == null || groupOffsets.isEmpty()) {
                continue;
            }
            Map<TopicPartition, OffsetAndMetadata> filtered = new LinkedHashMap<>();
            for (Map.Entry<TopicPartition, OffsetAndMetadata> entry : groupOffsets.entrySet()) {
                TopicPartition tp = entry.getKey();
                OffsetAndMetadata meta = entry.getValue();
                if (tp == null || meta == null || meta.offset() < 0) {
                    continue;
                }
                if (tp.topic() == null || tp.topic().startsWith("__")) {
                    continue;
                }
                filtered.put(tp, meta);
                allPartitions.add(tp);
            }
            if (!filtered.isEmpty()) {
                offsetsByGroup.put(groupId, filtered);
            }
        }

        if (allPartitions.isEmpty()) {
            return List.of();
        }

        Map<TopicPartition, OffsetSpec> latestSpecs = new LinkedHashMap<>(allPartitions.size());
        for (TopicPartition tp : allPartitions) {
            latestSpecs.put(tp, OffsetSpec.latest());
        }

        Map<TopicPartition, ListOffsetsResultInfo> endOffsets = admin.listOffsets(latestSpecs)
                .all()
                .get(kafkaTimeoutMs, TimeUnit.MILLISECONDS);
        if (endOffsets == null || endOffsets.isEmpty()) {
            return List.of();
        }

        Instant recordedAt = Instant.now();
        List<LagMetricRow> rows = new ArrayList<>();

        for (Map.Entry<String, Map<TopicPartition, OffsetAndMetadata>> groupEntry : offsetsByGroup.entrySet()) {
            String groupId = groupEntry.getKey();
            for (Map.Entry<TopicPartition, OffsetAndMetadata> tpEntry : groupEntry.getValue().entrySet()) {
                TopicPartition tp = tpEntry.getKey();
                ListOffsetsResultInfo endInfo = endOffsets.get(tp);
                if (endInfo == null || endInfo.offset() < 0) {
                    continue;
                }
                long currentOffset = tpEntry.getValue().offset();
                long endOffset = endInfo.offset();
                long lag = Math.max(0L, endOffset - currentOffset);

                TenantProject owner = attributeTenantProject(groupId, tp.topic(), mappings, fallback);
                if (owner == null) {
                    continue;
                }

                rows.add(new LagMetricRow(
                        owner.organizationId(),
                        owner.projectId(),
                        tp.topic(),
                        tp.partition(),
                        groupId,
                        currentOffset,
                        endOffset,
                        lag,
                        recordedAt
                ));
            }
        }

        return rows;
    }

    private List<KafkaMapping> loadMappingsSafely() {
        try {
            return postgresJdbcTemplate.query(SELECT_MAPPINGS_SQL, (rs, rowNum) -> new KafkaMapping(
                    parseUuid(rs.getObject("organization_id")),
                    parseUuid(rs.getObject("project_id")),
                    rs.getString("consumer_group"),
                    rs.getString("topic_pattern")
            )).stream()
                    .filter(m -> m.organizationId() != null && m.projectId() != null)
                    .toList();
        } catch (Exception ex) {
            log.warn("Unable to load project_kafka_mappings from PostgreSQL: {}", ex.getMessage());
            return List.of();
        }
    }

    private TenantProject resolveFallback(List<KafkaMapping> mappings) {
        if (defaultFallback != null) {
            return defaultFallback;
        }
        if (!fallbackSingleProject) {
            return null;
        }
        try {
            List<TenantProject> projects = postgresJdbcTemplate.query(SELECT_SINGLE_PROJECT_SQL, (rs, rowNum) -> {
                UUID orgId = parseUuid(rs.getObject("organization_id"));
                UUID projId = parseUuid(rs.getObject("id"));
                return (orgId != null && projId != null) ? new TenantProject(orgId, projId) : null;
            }).stream().filter(Objects::nonNull).toList();

            if (projects.size() == 1) {
                return projects.getFirst();
            }
        } catch (Exception ex) {
            log.debug("Single-project lag fallback lookup skipped: {}", ex.getMessage());
        }
        return null;
    }

    static TenantProject attributeTenantProject(
            String consumerGroup,
            String topic,
            List<KafkaMapping> mappings,
            TenantProject fallback) {
        KafkaMapping best = null;
        int bestScore = -1;

        for (KafkaMapping mapping : mappings) {
            int groupScore = matchScore(mapping.consumerGroup(), consumerGroup);
            if (groupScore <= 0) {
                continue;
            }
            int topicScore = matchScore(mapping.topicPattern(), topic);
            if (topicScore <= 0) {
                continue;
            }
            int totalScore = groupScore + topicScore;
            if (totalScore > bestScore) {
                bestScore = totalScore;
                best = mapping;
            }
        }

        if (best != null) {
            return new TenantProject(best.organizationId(), best.projectId());
        }
        return fallback;
    }

    static int matchScore(String pattern, String value) {
        if (pattern == null || value == null) {
            return 0;
        }
        String trimmedPattern = pattern.trim();
        if (trimmedPattern.isEmpty()) {
            return 0;
        }
        if ("*".equals(trimmedPattern)) {
            return 1;
        }
        if (trimmedPattern.equals(value)) {
            return 4;
        }
        if (!trimmedPattern.contains("*") && !trimmedPattern.contains("?")) {
            return 0;
        }
        Pattern regex = compileGlob(trimmedPattern);
        return regex.matcher(value).matches() ? 2 : 0;
    }

    private static Pattern compileGlob(String glob) {
        StringBuilder sb = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> sb.append(".*");
                case '?' -> sb.append('.');
                case '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' ->
                        sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        sb.append('$');
        return Pattern.compile(sb.toString());
    }

    private static TenantProject parseFallback(String orgIdRaw, String projectIdRaw) {
        UUID orgId = parseUuid(orgIdRaw);
        UUID projectId = parseUuid(projectIdRaw);
        if (orgId != null && projectId != null) {
            return new TenantProject(orgId, projectId);
        }
        return null;
    }

    private static UUID parseUuid(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        String str = String.valueOf(raw).trim();
        if (str.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(str);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public record TenantProject(UUID organizationId, UUID projectId) {
    }

    public record KafkaMapping(UUID organizationId, UUID projectId, String consumerGroup, String topicPattern) {
    }

    public record LagMetricRow(
            UUID organizationId,
            UUID projectId,
            String topic,
            int partition,
            String consumerGroup,
            long currentOffset,
            long endOffset,
            long lag,
            Instant recordedAt
    ) {
    }
}
