package io.flowtrace.processor.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
public class UsageMeteringRollupJob {

    private static final Logger log = LoggerFactory.getLogger(UsageMeteringRollupJob.class);

    static final String CLICKHOUSE_USAGE_QUERY = """
            SELECT organization_id, project_id, formatDateTime(start_time, '%Y-%m') AS period_month, count() AS cnt
            FROM flowtrace.flowtrace_events FINAL
            GROUP BY organization_id, project_id, period_month
            """;

    static final String SET_RLS_ORG_SQL = "SELECT set_config('app.current_org_id', ?, true)";

    static final String SELECT_ACTIVE_PROJECTS_SQL = "SELECT id FROM projects WHERE organization_id = ?";

    static final String UPSERT_USAGE_SQL = """
            INSERT INTO usage_records (id, organization_id, project_id, period_month, event_count, updated_at)
            VALUES (?, ?, ?, ?, ?, NOW())
            ON CONFLICT (project_id, period_month)
            DO UPDATE SET event_count = EXCLUDED.event_count, updated_at = NOW()
            """;

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final JdbcTemplate postgresJdbcTemplate;
    private final TransactionTemplate postgresTransactionTemplate;
    private final boolean enabled;

    public UsageMeteringRollupJob(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Qualifier("postgresJdbcTemplate") JdbcTemplate postgresJdbcTemplate,
            @Qualifier("postgresTransactionTemplate") TransactionTemplate postgresTransactionTemplate,
            @Value("${flowtrace.processor.usage-rollup.enabled:true}") boolean enabled) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.postgresJdbcTemplate = postgresJdbcTemplate;
        this.postgresTransactionTemplate = postgresTransactionTemplate;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${flowtrace.processor.usage-rollup.interval-ms:60000}")
    public void rollupUsage() {
        if (!enabled) {
            return;
        }

        List<UsageRollupRow> rows;
        try {
            rows = clickHouseJdbcTemplate.query(CLICKHOUSE_USAGE_QUERY, (rs, rowNum) -> {
                UUID orgId = parseUuid(rs.getObject("organization_id"));
                UUID projectId = parseUuid(rs.getObject("project_id"));
                String periodMonth = rs.getString("period_month");
                long count = Math.max(0L, rs.getLong("cnt"));
                if (orgId == null || projectId == null || periodMonth == null || periodMonth.isBlank()) {
                    return null;
                }
                return new UsageRollupRow(orgId, projectId, periodMonth.trim(), count);
            }).stream().filter(Objects::nonNull).toList();
        } catch (Exception ex) {
            log.warn("Failed to query ClickHouse for usage rollup: {}", ex.getMessage());
            return;
        }

        if (rows.isEmpty()) {
            return;
        }

        Map<UUID, List<UsageRollupRow>> byOrg = new LinkedHashMap<>();
        for (UsageRollupRow row : rows) {
            byOrg.computeIfAbsent(row.organizationId(), k -> new ArrayList<>()).add(row);
        }

        for (Map.Entry<UUID, List<UsageRollupRow>> entry : byOrg.entrySet()) {
            UUID orgId = entry.getKey();
            List<UsageRollupRow> orgRows = entry.getValue();
            try {
                postgresTransactionTemplate.executeWithoutResult(status -> upsertOrgUsage(orgId, orgRows));
            } catch (Exception ex) {
                log.warn("Failed to roll up usage records for organization {}: {}", orgId, ex.getMessage());
            }
        }
    }

    private void upsertOrgUsage(UUID orgId, List<UsageRollupRow> orgRows) {
        postgresJdbcTemplate.queryForObject(SET_RLS_ORG_SQL, String.class, orgId.toString());

        Set<UUID> activeProjectIds = new HashSet<>(postgresJdbcTemplate.query(
                SELECT_ACTIVE_PROJECTS_SQL,
                (rs, rowNum) -> parseUuid(rs.getObject("id")),
                orgId
        ));

        for (UsageRollupRow row : orgRows) {
            if (!activeProjectIds.contains(row.projectId())) {
                continue;
            }
            try {
                postgresJdbcTemplate.update(
                        UPSERT_USAGE_SQL,
                        UUID.randomUUID(),
                        row.organizationId(),
                        row.projectId(),
                        row.periodMonth(),
                        row.eventCount()
                );
            } catch (DataIntegrityViolationException ex) {
                log.debug("Skipping usage record for deleted/missing project {}: {}", row.projectId(), ex.getMessage());
            }
        }
    }

    private static UUID parseUuid(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public record UsageRollupRow(
            UUID organizationId,
            UUID projectId,
            String periodMonth,
            long eventCount
    ) {
    }
}
