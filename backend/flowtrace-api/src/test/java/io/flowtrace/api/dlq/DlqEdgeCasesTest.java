package io.flowtrace.api.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.flowtrace.api.dlq.DlqDtos.DlqRecordDto;
import io.flowtrace.api.dlq.DlqDtos.DlqReplayResponse;
import io.flowtrace.api.domain.Project;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DlqEdgeCasesTest {

    private final UUID orgA = UUID.randomUUID();
    private final UUID orgB = UUID.randomUUID();
    private final UUID projA = UUID.randomUUID();
    private final UUID projAOther = UUID.randomUUID();
    private final UUID projB = UUID.randomUUID();
    private final UUID userA = UUID.randomUUID();

    private ObjectMapper objectMapper;
    private ConsumerFactory<String, String> consumerFactory;
    private KafkaTemplate<String, String> kafkaTemplate;
    private DlqReplayRepository dlqReplayRepository;
    private ProjectRepository projectRepository;
    private AuditLogService auditLogService;
    private DlqService dlqService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        consumerFactory = mock(ConsumerFactory.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        dlqReplayRepository = mock(DlqReplayRepository.class);
        projectRepository = mock(ProjectRepository.class);
        auditLogService = mock(AuditLogService.class);

        dlqService = new DlqService(
                consumerFactory,
                kafkaTemplate,
                dlqReplayRepository,
                projectRepository,
                auditLogService,
                objectMapper,
                FlowTraceConstants.RAW_EVENTS_TOPIC,
                FlowTraceConstants.DLQ_EVENTS_TOPIC
        );

        TenantContext.set(new TenantPrincipal(userA, orgA, "eng@alpha.io", Role.ENGINEER));
        when(projectRepository.findByIdAndOrganizationId(projA, orgA))
                .thenReturn(Optional.of(new Project(projA, orgA, "Alpha", "PROD", 30)));
        when(dlqReplayRepository.findReplayedDlqIds(eq(projA), anyList())).thenReturn(Set.of());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void shouldSkipPoisonNonJsonMissingOrgIdAndCrossTenantEnvelopes() throws Exception {
        FlowTraceEvent validEvent = new FlowTraceEvent(
                "1.0", "evt-a", "trace-a", "span-a", null, null, null,
                "svc", "GET /ok", "SERVER", "HTTP", "OK",
                100L, 200L, 100L, null, null, Map.of()
        );

        String validProjA = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-projA", orgA, projA, "TRANSIENT", Instant.now(), "{}", validEvent));
        String missingOrgId = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-no-org", null, projA, "MISSING_ORG", Instant.now(), "{}", validEvent));
        String missingProjId = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-no-proj", orgA, null, "MISSING_PROJ", Instant.now(), "{}", validEvent));
        String blankDlqId = objectMapper.writeValueAsString(
                new DlqEnvelope("   ", orgA, projA, "BLANK_ID", Instant.now(), "{}", validEvent));
        String sameOrgOtherProj = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-projA2", orgA, projAOther, "OTHER_PROJ", Instant.now(), "{}", validEvent));
        String crossOrg = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-orgB", orgB, projB, "CROSS_TENANT", Instant.now(), "{}", validEvent));

        when(consumerFactory.createConsumer(anyString(), any(), any())).thenAnswer(inv -> {
            MockConsumer<String, String> mc = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
            TopicPartition tp = new TopicPartition(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0);
            mc.updatePartitions(FlowTraceConstants.DLQ_EVENTS_TOPIC,
                    List.of(new PartitionInfo(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, null, null, null)));
            mc.updateBeginningOffsets(Map.of(tp, 0L));
            mc.updateEndOffsets(Map.of(tp, 9L));
            mc.schedulePollTask(() -> {
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 0L, "k", "not-json-garbage-!@#"));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 1L, "k", ""));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 2L, "k", null));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 3L, "k", missingOrgId));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 4L, "k", missingProjId));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 5L, "k", blankDlqId));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 6L, "k", sameOrgOtherProj));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 7L, "k", crossOrg));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 8L, "k", validProjA));
            });
            return mc;
        });

        List<DlqRecordDto> listed = dlqService.listDlqRecords(projA);
        assertThat(listed).hasSize(1);
        assertThat(listed.getFirst().dlqId()).isEqualTo("dlq-projA");

        @SuppressWarnings("unchecked")
        SendResult<String, String> sendResult = mock(SendResult.class);
        when(kafkaTemplate.send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        // Attempt to explicitly replay poison / missing-org / cross-tenant IDs alongside valid one
        DlqReplayResponse resp = dlqService.replayDlqRecords(projA, List.of("dlq-no-org", "dlq-orgB", "dlq-projA2", "dlq-projA"));
        assertThat(resp.replayedCount()).isEqualTo(1);
        assertThat(resp.failedCount()).isEqualTo(3);
        assertThat(resp.errors()).hasSize(3);
        verify(kafkaTemplate).send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), eq(projA + ":trace-a"), anyString());
    }

    @Test
    void shouldNotReplayPoisonOrMissingOrgWhenReplayingAllWithoutIds() throws Exception {
        String missingOrgId = objectMapper.writeValueAsString(
                new DlqEnvelope("dlq-no-org", null, projA, "MISSING_ORG", Instant.now(), "{}",
                        new FlowTraceEvent("1.0", "e1", "t1", "s1", null, null, null,
                                "svc", "op", "SERVER", "HTTP", "OK", 10L, 20L, 10L, null, null, Map.of())));

        when(consumerFactory.createConsumer(anyString(), any(), any())).thenAnswer(inv -> {
            MockConsumer<String, String> mc = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
            TopicPartition tp = new TopicPartition(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0);
            mc.updatePartitions(FlowTraceConstants.DLQ_EVENTS_TOPIC,
                    List.of(new PartitionInfo(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, null, null, null)));
            mc.updateBeginningOffsets(Map.of(tp, 0L));
            mc.updateEndOffsets(Map.of(tp, 2L));
            mc.schedulePollTask(() -> {
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 0L, "k", "{corrupt"));
                mc.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 1L, "k", missingOrgId));
            });
            return mc;
        });

        DlqReplayResponse resp = dlqService.replayDlqRecords(projA, null);
        assertThat(resp.replayedCount()).isZero();
        assertThat(resp.failedCount()).isZero();
        verify(kafkaTemplate, never()).send(anyString(), anyString(), anyString());
    }
}
