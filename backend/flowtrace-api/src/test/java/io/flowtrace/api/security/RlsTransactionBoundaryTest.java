package io.flowtrace.api.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.controller.EnterpriseController;
import io.flowtrace.api.dlq.DlqReplayRepository;
import io.flowtrace.api.dlq.DlqService;
import io.flowtrace.api.domain.Project;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.livetail.LiveTailSseController;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.api.story.TransactionStoryService;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RlsTransactionBoundaryTest {

    private static final UUID ORG_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID USER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID PROJECT_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    @Test
    void observabilityServiceWrapsProjectCheckInReadOnlyTxAndReleasesBeforeClickHouse() {
        TenantContext.set(new TenantPrincipal(USER_ID, ORG_ID, "a@test.io", Role.OWNER));
        TrackingTxManager txManager = new TrackingTxManager();
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        ClickHouseAnalyticsRepository chRepo = mock(ClickHouseAnalyticsRepository.class);

        when(projectRepo.findByIdAndOrganizationId(PROJECT_ID, ORG_ID)).thenAnswer(inv -> {
            assertThat(txManager.inTx.get()).as("RLS check must run inside transaction").isTrue();
            return Optional.of(mock(Project.class));
        });
        when(chRepo.searchTransactions(eq(ORG_ID), eq(PROJECT_ID), any(), any(), any(), any(), any(), any(), any(), eq(20), eq(0)))
                .thenAnswer(inv -> {
                    assertThat(txManager.inTx.get()).as("DB transaction must close before ClickHouse query").isFalse();
                    return List.of();
                });

        ObservabilityService service = new ObservabilityService(projectRepo, chRepo, txManager);
        assertThat(service.searchTransactions(PROJECT_ID, null, null, null, null, null, Instant.EPOCH, Instant.now(), 0, 20))
                .isEmpty();
        assertThat(txManager.begins.get()).isEqualTo(1);
        assertThat(txManager.lastReadOnly).isTrue();
    }

    @Test
    void transactionStoryServiceWrapsProjectCheckInReadOnlyTxAndReleasesBeforeClickHouse() {
        TenantContext.set(new TenantPrincipal(USER_ID, ORG_ID, "a@test.io", Role.OWNER));
        TrackingTxManager txManager = new TrackingTxManager();
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        ClickHouseAnalyticsRepository chRepo = mock(ClickHouseAnalyticsRepository.class);
        ObservabilityService obsService = mock(ObservabilityService.class);

        when(projectRepo.findByIdAndOrganizationId(PROJECT_ID, ORG_ID)).thenAnswer(inv -> {
            assertThat(txManager.inTx.get()).isTrue();
            return Optional.of(mock(Project.class));
        });
        when(chRepo.findSpansByTraceId(ORG_ID, PROJECT_ID, "t1")).thenAnswer(inv -> {
            assertThat(txManager.inTx.get()).isFalse();
            return List.of();
        });

        TransactionStoryService service = new TransactionStoryService(projectRepo, chRepo, obsService, txManager);
        assertThatThrownBy(() -> service.getTransactionStory(PROJECT_ID, "t1"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Trace not found");
        assertThat(txManager.begins.get()).isEqualTo(1);
        assertThat(txManager.lastReadOnly).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void dlqServiceReleasesTxBeforeKafkaHandlesMissingTopicAndFailsOnTimeout() {
        TenantContext.set(new TenantPrincipal(USER_ID, ORG_ID, "a@test.io", Role.OWNER));
        TrackingTxManager txManager = new TrackingTxManager();
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        ConsumerFactory<String, String> consumerFactory = mock(ConsumerFactory.class);
        Consumer<String, String> consumer = mock(Consumer.class);

        when(projectRepo.findByIdAndOrganizationId(PROJECT_ID, ORG_ID)).thenAnswer(inv -> {
            assertThat(txManager.inTx.get()).isTrue();
            return Optional.of(mock(Project.class));
        });
        when(consumerFactory.createConsumer(any(), eq("dlq-inspector"), any())).thenAnswer(inv -> {
            assertThat(txManager.inTx.get()).as("DB transaction must close before Kafka inspection").isFalse();
            return consumer;
        });
        when(consumer.partitionsFor(eq("flowtrace.events.dlq"), any(Duration.class)))
                .thenThrow(new UnknownTopicOrPartitionException("missing"))
                .thenThrow(new TimeoutException("broker unreachable"));

        DlqService service = new DlqService(
                consumerFactory,
                mock(KafkaTemplate.class),
                mock(DlqReplayRepository.class),
                projectRepo,
                mock(AuditLogService.class),
                new ObjectMapper(),
                "flowtrace.events.raw",
                "flowtrace.events.dlq",
                txManager
        );

        assertThat(service.listDlqRecords(PROJECT_ID)).isEmpty();
        assertThatThrownBy(() -> service.listDlqRecords(PROJECT_ID))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("unavailable");
        assertThat(txManager.begins.get()).isEqualTo(2);
    }

    @Test
    void pureDbControllersDeclareReadOnlyTransactions() {
        Transactional entTx = EnterpriseController.class.getAnnotation(Transactional.class);
        assertThat(entTx).isNotNull();
        assertThat(entTx.readOnly()).isTrue();

        Transactional sseTx = LiveTailSseController.class.getAnnotation(Transactional.class);
        assertThat(sseTx).isNotNull();
        assertThat(sseTx.readOnly()).isTrue();
    }

    private static final class TrackingTxManager implements PlatformTransactionManager {
        final AtomicBoolean inTx = new AtomicBoolean(false);
        final AtomicInteger begins = new AtomicInteger(0);
        volatile boolean lastReadOnly = false;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            begins.incrementAndGet();
            lastReadOnly = definition != null && definition.isReadOnly();
            inTx.set(true);
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            inTx.set(false);
        }

        @Override
        public void rollback(TransactionStatus status) {
            inTx.set(false);
        }
    }
}
