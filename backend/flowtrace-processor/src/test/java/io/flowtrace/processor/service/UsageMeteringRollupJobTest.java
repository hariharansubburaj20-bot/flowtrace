package io.flowtrace.processor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.processor.FlowTraceProcessorApplication;
import io.flowtrace.processor.consumer.EventStreamConsumer;
import io.flowtrace.processor.service.UsageMeteringRollupJob.UsageRollupRow;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UsageMeteringRollupJobTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldRollupUsagePerOrgWithRlsContextAndIdempotentUpsert() {
        UUID orgA = UUID.randomUUID();
        UUID projA1 = UUID.randomUUID();
        UUID projA2Deleted = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID projB1 = UUID.randomUUID();

        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        TransactionTemplate txTemplate = new TransactionTemplate(noOpTxManager());

        when(chJdbc.query(eq(UsageMeteringRollupJob.CLICKHOUSE_USAGE_QUERY), any(RowMapper.class)))
                .thenReturn(List.of(
                        new UsageRollupRow(orgA, projA1, "2026-12", 1250L),
                        new UsageRollupRow(orgA, projA2Deleted, "2026-12", 300L),
                        new UsageRollupRow(orgB, projB1, "2026-12", 999L)
                ));

        when(pgJdbc.queryForObject(eq(UsageMeteringRollupJob.SET_RLS_ORG_SQL), eq(String.class), eq(orgA.toString())))
                .thenReturn(orgA.toString());
        when(pgJdbc.queryForObject(eq(UsageMeteringRollupJob.SET_RLS_ORG_SQL), eq(String.class), eq(orgB.toString())))
                .thenReturn(orgB.toString());

        when(pgJdbc.query(eq(UsageMeteringRollupJob.SELECT_ACTIVE_PROJECTS_SQL), any(RowMapper.class), eq(orgA)))
                .thenReturn(List.of(projA1));
        when(pgJdbc.query(eq(UsageMeteringRollupJob.SELECT_ACTIVE_PROJECTS_SQL), any(RowMapper.class), eq(orgB)))
                .thenReturn(List.of(projB1));

        UsageMeteringRollupJob job = new UsageMeteringRollupJob(chJdbc, pgJdbc, txTemplate, true);
        job.rollupUsage();

        verify(pgJdbc).queryForObject(UsageMeteringRollupJob.SET_RLS_ORG_SQL, String.class, orgA.toString());
        verify(pgJdbc).queryForObject(UsageMeteringRollupJob.SET_RLS_ORG_SQL, String.class, orgB.toString());

        verify(pgJdbc).update(
                eq(UsageMeteringRollupJob.UPSERT_USAGE_SQL),
                any(UUID.class),
                eq(orgA),
                eq(projA1),
                eq("2026-12"),
                eq(1250L)
        );
        verify(pgJdbc, never()).update(
                eq(UsageMeteringRollupJob.UPSERT_USAGE_SQL),
                any(UUID.class),
                eq(orgA),
                eq(projA2Deleted),
                anyString(),
                anyLong()
        );
        verify(pgJdbc).update(
                eq(UsageMeteringRollupJob.UPSERT_USAGE_SQL),
                any(UUID.class),
                eq(orgB),
                eq(projB1),
                eq("2026-12"),
                eq(999L)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleClickHouseQueryFailureWithoutThrowing() {
        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        TransactionTemplate txTemplate = new TransactionTemplate(noOpTxManager());

        when(chJdbc.query(eq(UsageMeteringRollupJob.CLICKHOUSE_USAGE_QUERY), any(RowMapper.class)))
                .thenThrow(new DataAccessResourceFailureException("ClickHouse temporarily unreachable"));

        UsageMeteringRollupJob job = new UsageMeteringRollupJob(chJdbc, pgJdbc, txTemplate, true);
        job.rollupUsage();

        verifyNoInteractions(pgJdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldIsolateFailuresPerOrganization() {
        UUID orgA = UUID.randomUUID();
        UUID projA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID projB = UUID.randomUUID();

        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        TransactionTemplate txTemplate = new TransactionTemplate(noOpTxManager());

        when(chJdbc.query(eq(UsageMeteringRollupJob.CLICKHOUSE_USAGE_QUERY), any(RowMapper.class)))
                .thenReturn(List.of(
                        new UsageRollupRow(orgA, projA, "2026-12", 10L),
                        new UsageRollupRow(orgB, projB, "2026-12", 20L)
                ));

        when(pgJdbc.queryForObject(eq(UsageMeteringRollupJob.SET_RLS_ORG_SQL), eq(String.class), eq(orgA.toString())))
                .thenThrow(new DataAccessResourceFailureException("Transient PG error for org A"));
        when(pgJdbc.queryForObject(eq(UsageMeteringRollupJob.SET_RLS_ORG_SQL), eq(String.class), eq(orgB.toString())))
                .thenReturn(orgB.toString());
        when(pgJdbc.query(eq(UsageMeteringRollupJob.SELECT_ACTIVE_PROJECTS_SQL), any(RowMapper.class), eq(orgB)))
                .thenReturn(List.of(projB));

        UsageMeteringRollupJob job = new UsageMeteringRollupJob(chJdbc, pgJdbc, txTemplate, true);
        job.rollupUsage();

        verify(pgJdbc).update(
                eq(UsageMeteringRollupJob.UPSERT_USAGE_SQL),
                any(UUID.class),
                eq(orgB),
                eq(projB),
                eq("2026-12"),
                eq(20L)
        );
    }

    @Test
    void shouldLoadProcessorApplicationContextWithObjectMapperBeanAndActuatorEndpoints() throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(FlowTraceProcessorApplication.class)
                .run(
                        "--server.port=0",
                        "--spring.kafka.listener.auto-startup=false",
                        "--flowtrace.processor.scheduling.enabled=false",
                        "--management.health.db.enabled=false",
                        "--management.health.redis.enabled=false"
                )) {
            assertThat(ctx.getBean(ObjectMapper.class)).isNotNull();
            assertThat(ctx.getBean(EventStreamConsumer.class)).isNotNull();
            assertThat(ctx.getBean(ClickHouseEventWriter.class)).isNotNull();
            assertThat(ctx.getBean(KafkaLagCollectorJob.class)).isNotNull();
            assertThat(ctx.getBean(UsageMeteringRollupJob.class)).isNotNull();
            assertThat(ctx.getBean(RedisLiveTailPublisher.class)).isNotNull();

            String port = ctx.getEnvironment().getProperty("local.server.port");
            assertThat(port).isNotBlank();
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> healthResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertThat(healthResp.statusCode()).isEqualTo(200);
            assertThat(healthResp.body()).contains("\"status\":\"UP\"");

            HttpResponse<String> promResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/prometheus")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertThat(promResp.statusCode()).isEqualTo(200);
            assertThat(promResp.body()).contains("jvm_");
        }
    }

    private static PlatformTransactionManager noOpTxManager() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
    }
}
