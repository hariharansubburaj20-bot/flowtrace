package io.flowtrace.processor.service;

import io.flowtrace.processor.service.KafkaLagCollectorJob.KafkaMapping;
import io.flowtrace.processor.service.KafkaLagCollectorJob.LagMetricRow;
import io.flowtrace.processor.service.KafkaLagCollectorJob.TenantProject;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import java.util.*;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KafkaLagCollectorJobTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldCollectPartitionLagAndAttributeViaMappingsAndFallback() throws Exception {
        UUID orgA = UUID.randomUUID();
        UUID projA = UUID.randomUUID();
        UUID orgDefault = UUID.randomUUID();
        UUID projDefault = UUID.randomUUID();

        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        AdminClient admin = mock(AdminClient.class);

        when(pgJdbc.query(contains("list_project_kafka_mappings_for_collector"), any(RowMapper.class)))
                .thenReturn(List.of(
                        new KafkaMapping(orgA, projA, "payment-*", "payments.*"),
                        new KafkaMapping(orgDefault, projDefault, "*", "*")
                ));

        ListConsumerGroupsResult groupsResult = mock(ListConsumerGroupsResult.class);
        when(admin.listConsumerGroups()).thenReturn(groupsResult);
        when(groupsResult.all()).thenReturn(KafkaFuture.completedFuture(List.of(
                new ConsumerGroupListing("payment-workers", false),
                new ConsumerGroupListing("audit-workers", false)
        )));

        TopicPartition tpPayment0 = new TopicPartition("payments.settled", 0);
        TopicPartition tpAudit0 = new TopicPartition("audit.events", 0);
        TopicPartition tpInternal = new TopicPartition("__consumer_offsets", 0);

        ListConsumerGroupOffsetsResult paymentOffsetsRes = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets("payment-workers")).thenReturn(paymentOffsetsRes);
        when(paymentOffsetsRes.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(Map.of(
                tpPayment0, new OffsetAndMetadata(100L),
                tpInternal, new OffsetAndMetadata(50L)
        )));

        ListConsumerGroupOffsetsResult auditOffsetsRes = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets("audit-workers")).thenReturn(auditOffsetsRes);
        when(auditOffsetsRes.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(Map.of(
                tpAudit0, new OffsetAndMetadata(250L)
        )));

        ListOffsetsResult endOffsetsRes = mock(ListOffsetsResult.class);
        when(admin.listOffsets(anyMap())).thenReturn(endOffsetsRes);
        when(endOffsetsRes.all()).thenReturn(KafkaFuture.completedFuture(Map.of(
                tpPayment0, new ListOffsetsResultInfo(145L, System.currentTimeMillis(), Optional.empty()),
                tpAudit0, new ListOffsetsResultInfo(200L, System.currentTimeMillis(), Optional.empty())
        )));

        KafkaLagCollectorJob job = new KafkaLagCollectorJob(
                chJdbc,
                pgJdbc,
                () -> admin,
                true,
                2000L,
                orgDefault.toString(),
                projDefault.toString(),
                false
        );

        job.collectLag();

        ArgumentCaptor<Collection<LagMetricRow>> rowsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(chJdbc).batchUpdate(
                contains("INSERT INTO flowtrace.flowtrace_kafka_lag_metrics"),
                rowsCaptor.capture(),
                eq(2),
                any(ParameterizedPreparedStatementSetter.class)
        );

        List<LagMetricRow> rows = new ArrayList<>(rowsCaptor.getValue());
        assertThat(rows).hasSize(2);

        LagMetricRow paymentRow = rows.stream()
                .filter(r -> r.consumerGroup().equals("payment-workers"))
                .findFirst()
                .orElseThrow();
        assertThat(paymentRow.organizationId()).isEqualTo(orgA);
        assertThat(paymentRow.projectId()).isEqualTo(projA);
        assertThat(paymentRow.topic()).isEqualTo("payments.settled");
        assertThat(paymentRow.partition()).isEqualTo(0);
        assertThat(paymentRow.currentOffset()).isEqualTo(100L);
        assertThat(paymentRow.endOffset()).isEqualTo(145L);
        assertThat(paymentRow.lag()).isEqualTo(45L);

        LagMetricRow auditRow = rows.stream()
                .filter(r -> r.consumerGroup().equals("audit-workers"))
                .findFirst()
                .orElseThrow();
        assertThat(auditRow.organizationId()).isEqualTo(orgDefault);
        assertThat(auditRow.projectId()).isEqualTo(projDefault);
        assertThat(auditRow.lag()).isEqualTo(0L); // clamped from 200 - 250

        verify(admin).close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseSingleProjectFallbackWhenNoMappingsExist() {
        UUID orgId = UUID.randomUUID();
        UUID projId = UUID.randomUUID();

        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        AdminClient admin = mock(AdminClient.class);

        when(pgJdbc.query(contains("list_project_kafka_mappings_for_collector"), any(RowMapper.class)))
                .thenReturn(List.of());
        when(pgJdbc.query(contains("list_projects_for_lag_fallback"), any(RowMapper.class)))
                .thenReturn(List.of(new TenantProject(orgId, projId)));

        ListConsumerGroupsResult groupsResult = mock(ListConsumerGroupsResult.class);
        when(admin.listConsumerGroups()).thenReturn(groupsResult);
        when(groupsResult.all()).thenReturn(KafkaFuture.completedFuture(List.of(
                new ConsumerGroupListing("demo-group", false)
        )));

        TopicPartition tp = new TopicPartition("demo.orders", 2);
        ListConsumerGroupOffsetsResult offsetsRes = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets("demo-group")).thenReturn(offsetsRes);
        when(offsetsRes.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(Map.of(
                tp, new OffsetAndMetadata(10L)
        )));

        ListOffsetsResult endOffsetsRes = mock(ListOffsetsResult.class);
        when(admin.listOffsets(anyMap())).thenReturn(endOffsetsRes);
        when(endOffsetsRes.all()).thenReturn(KafkaFuture.completedFuture(Map.of(
                tp, new ListOffsetsResultInfo(25L, System.currentTimeMillis(), Optional.empty())
        )));

        KafkaLagCollectorJob job = new KafkaLagCollectorJob(
                chJdbc, pgJdbc, () -> admin, true, 2000L, "", "", true
        );

        job.collectLag();

        ArgumentCaptor<Collection<LagMetricRow>> rowsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(chJdbc).batchUpdate(anyString(), rowsCaptor.capture(), eq(1), any(ParameterizedPreparedStatementSetter.class));
        LagMetricRow row = rowsCaptor.getValue().iterator().next();
        assertThat(row.organizationId()).isEqualTo(orgId);
        assertThat(row.projectId()).isEqualTo(projId);
        assertThat(row.lag()).isEqualTo(15L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleKafkaTimeoutGracefullyWithoutCrashing() {
        JdbcTemplate chJdbc = mock(JdbcTemplate.class);
        JdbcTemplate pgJdbc = mock(JdbcTemplate.class);
        AdminClient admin = mock(AdminClient.class);

        when(pgJdbc.query(contains("list_project_kafka_mappings_for_collector"), any(RowMapper.class)))
                .thenReturn(List.of());
        when(pgJdbc.query(contains("list_projects_for_lag_fallback"), any(RowMapper.class)))
                .thenReturn(List.of());

        ListConsumerGroupsResult groupsResult = mock(ListConsumerGroupsResult.class);
        KafkaFutureImpl<Collection<ConsumerGroupListing>> failedFuture = new KafkaFutureImpl<>();
        failedFuture.completeExceptionally(new TimeoutException("Broker timed out"));
        when(admin.listConsumerGroups()).thenReturn(groupsResult);
        when(groupsResult.all()).thenReturn(failedFuture);

        KafkaLagCollectorJob job = new KafkaLagCollectorJob(
                chJdbc, pgJdbc, () -> admin, true, 500L, "", "", true
        );

        job.collectLag();

        verifyNoInteractions(chJdbc);
        verify(admin).close();
    }
}
