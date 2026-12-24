package io.flowtrace.api.dlq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.dlq.DlqDtos.DlqRecordDto;
import io.flowtrace.api.dlq.DlqDtos.DlqReplayResponse;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class DlqService {

    private static final Logger log = LoggerFactory.getLogger(DlqService.class);
    private static final int MAX_RECORDS_PER_PROJECT = 100;
    private static final long TAIL_WINDOW_PER_PARTITION = 500L;
    private static final long MAX_POLL_WINDOW_MS = 2000L;
    private static final long METADATA_TIMEOUT_MS = 3000L;

    private final ConsumerFactory<String, String> consumerFactory;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final DlqReplayRepository dlqReplayRepository;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final String rawTopic;
    private final String dlqTopic;
    private final TransactionTemplate readOnlyTx;
    private final TransactionTemplate writeTx;

    @Autowired
    public DlqService(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            DlqReplayRepository dlqReplayRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            @Value("${flowtrace.kafka.raw-topic:" + FlowTraceConstants.RAW_EVENTS_TOPIC + "}") String rawTopic,
            @Value("${flowtrace.kafka.dlq-topic:" + FlowTraceConstants.DLQ_EVENTS_TOPIC + "}") String dlqTopic,
            PlatformTransactionManager transactionManager) {
        this.consumerFactory = consumerFactory;
        this.kafkaTemplate = kafkaTemplate;
        this.dlqReplayRepository = dlqReplayRepository;
        this.projectRepository = projectRepository;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.rawTopic = rawTopic;
        this.dlqTopic = dlqTopic;
        if (transactionManager != null) {
            TransactionTemplate ro = new TransactionTemplate(transactionManager);
            ro.setReadOnly(true);
            this.readOnlyTx = ro;
            this.writeTx = new TransactionTemplate(transactionManager);
        } else {
            this.readOnlyTx = null;
            this.writeTx = null;
        }
    }

    public DlqService(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            DlqReplayRepository dlqReplayRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            String rawTopic,
            String dlqTopic) {
        this(consumerFactory, kafkaTemplate, dlqReplayRepository, projectRepository,
                auditLogService, objectMapper, rawTopic, dlqTopic, null);
    }

    public List<DlqRecordDto> listDlqRecords(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        List<DlqEnvelope> envelopes = readProjectDlqTail(orgId, projectId);
        if (envelopes.isEmpty()) {
            return List.of();
        }

        List<String> dlqIds = envelopes.stream().map(DlqEnvelope::dlqId).toList();
        Set<String> replayedIds = readOnlyTx != null
                ? readOnlyTx.execute(status -> dlqReplayRepository.findReplayedDlqIds(projectId, dlqIds))
                : dlqReplayRepository.findReplayedDlqIds(projectId, dlqIds);
        Set<String> safeReplayed = replayedIds != null ? replayedIds : Set.of();

        return envelopes.stream()
                .map(env -> new DlqRecordDto(
                        env.dlqId(),
                        env.organizationId(),
                        env.projectId(),
                        env.reason(),
                        env.failedAt(),
                        env.rawPayload(),
                        safeReplayed.contains(env.dlqId())
                ))
                .toList();
    }

    public DlqReplayResponse replayDlqRecords(UUID projectId, List<String> requestedDlqIds) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || principal.organizationId() == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        if (!principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER, ADMIN, or ENGINEER can replay DLQ messages");
        }
        UUID orgId = requireProjectAccess(projectId);

        List<DlqEnvelope> projectEnvelopes = readProjectDlqTail(orgId, projectId);
        Map<String, DlqEnvelope> byId = new LinkedHashMap<>();
        for (DlqEnvelope env : projectEnvelopes) {
            byId.putIfAbsent(env.dlqId(), env);
        }

        int replayedCount = 0;
        int skippedCount = 0;
        int failedCount = 0;
        List<String> errors = new ArrayList<>();
        List<String> replayedIds = new ArrayList<>();

        List<DlqEnvelope> toProcess = new ArrayList<>();
        if (requestedDlqIds != null && !requestedDlqIds.isEmpty()) {
            Set<String> uniqueRequested = new LinkedHashSet<>();
            for (String id : requestedDlqIds) {
                if (id != null && !id.isBlank()) {
                    uniqueRequested.add(id.trim());
                }
            }
            for (String dlqId : uniqueRequested) {
                DlqEnvelope matched = byId.get(dlqId);
                if (matched == null) {
                    if (existsReplayRecord(projectId, dlqId)) {
                        skippedCount++;
                    } else {
                        failedCount++;
                        errors.add("DLQ record not found for project: " + dlqId);
                    }
                } else {
                    toProcess.add(matched);
                }
            }
        } else {
            toProcess.addAll(byId.values());
        }

        for (DlqEnvelope env : toProcess) {
            String dlqId = env.dlqId();
            if (existsReplayRecord(projectId, dlqId)) {
                skippedCount++;
                continue;
            }

            String validationError = validateEvent(env.event());
            if (validationError != null) {
                failedCount++;
                errors.add("Invalid event for dlqId " + dlqId + ": " + validationError);
                continue;
            }

            try {
                IngestedEventEnvelope outEnvelope = new IngestedEventEnvelope(
                        orgId,
                        projectId,
                        Instant.now(),
                        env.event()
                );
                String key = projectId + ":" + env.event().traceId();
                String payload = objectMapper.writeValueAsString(outEnvelope);
                kafkaTemplate.send(rawTopic, key, payload).get(5, TimeUnit.SECONDS);

                try {
                    DlqReplayRecord record = new DlqReplayRecord(
                            UUID.randomUUID(),
                            orgId,
                            projectId,
                            dlqId,
                            principal.userId()
                    );
                    if (writeTx != null) {
                        writeTx.executeWithoutResult(status -> dlqReplayRepository.save(record));
                    } else {
                        dlqReplayRepository.save(record);
                    }
                    replayedCount++;
                    replayedIds.add(dlqId);
                } catch (DataIntegrityViolationException dup) {
                    skippedCount++;
                }
            } catch (Exception ex) {
                failedCount++;
                errors.add("Failed to replay dlqId " + dlqId + ": " + ex.getMessage());
            }
        }

        String auditPayload = toJson(Map.of(
                "projectId", projectId.toString(),
                "replayedCount", replayedCount,
                "skippedCount", skippedCount,
                "failedCount", failedCount,
                "replayedDlqIds", replayedIds
        ));
        if (writeTx != null) {
            writeTx.executeWithoutResult(status -> auditLogService.record(
                    orgId,
                    principal.userId(),
                    "DLQ_REPLAYED",
                    "KAFKA_DLQ",
                    projectId.toString(),
                    auditPayload
            ));
        } else {
            auditLogService.record(
                    orgId,
                    principal.userId(),
                    "DLQ_REPLAYED",
                    "KAFKA_DLQ",
                    projectId.toString(),
                    auditPayload
            );
        }

        return new DlqReplayResponse(replayedCount, skippedCount, failedCount, errors);
    }

    private List<DlqEnvelope> readProjectDlqTail(UUID orgId, UUID projectId) {
        String ephemeralGroup = "flowtrace-dlq-inspector-" + UUID.randomUUID();
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(ephemeralGroup, "dlq-inspector", null)) {
            List<PartitionInfo> partitionInfos = consumer.partitionsFor(dlqTopic, Duration.ofMillis(METADATA_TIMEOUT_MS));
            if (partitionInfos == null || partitionInfos.isEmpty()) {
                return List.of();
            }

            List<TopicPartition> partitions = partitionInfos.stream()
                    .map(pi -> new TopicPartition(pi.topic(), pi.partition()))
                    .toList();
            consumer.assign(partitions);

            Map<TopicPartition, Long> beginningOffsets = consumer.beginningOffsets(partitions, Duration.ofMillis(METADATA_TIMEOUT_MS));
            Map<TopicPartition, Long> endOffsets = consumer.endOffsets(partitions, Duration.ofMillis(METADATA_TIMEOUT_MS));

            Set<TopicPartition> activePartitions = new HashSet<>();
            for (TopicPartition tp : partitions) {
                long begin = beginningOffsets.getOrDefault(tp, 0L);
                long end = endOffsets.getOrDefault(tp, 0L);
                long seekTo = Math.max(begin, end - TAIL_WINDOW_PER_PARTITION);
                consumer.seek(tp, seekTo);
                if (seekTo < end) {
                    activePartitions.add(tp);
                }
            }

            if (activePartitions.isEmpty()) {
                return List.of();
            }

            List<DlqEnvelope> matched = new ArrayList<>();
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_POLL_WINDOW_MS);
            int emptyPolls = 0;

            while (!activePartitions.isEmpty()
                    && matched.size() < MAX_RECORDS_PER_PROJECT
                    && System.nanoTime() < deadlineNanos) {
                long remainingMs = Math.max(10L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(Math.min(250L, remainingMs)));
                if (records.isEmpty()) {
                    emptyPolls++;
                    if (emptyPolls >= 2) {
                        break;
                    }
                    continue;
                }
                emptyPolls = 0;

                for (ConsumerRecord<String, String> rec : records) {
                    DlqEnvelope env = tryParseVerifiedEnvelope(rec.value(), orgId, projectId);
                    if (env != null) {
                        matched.add(env);
                        if (matched.size() >= MAX_RECORDS_PER_PROJECT) {
                            break;
                        }
                    }
                }

                Iterator<TopicPartition> it = activePartitions.iterator();
                while (it.hasNext()) {
                    TopicPartition tp = it.next();
                    long end = endOffsets.getOrDefault(tp, 0L);
                    if (consumer.position(tp) >= end) {
                        it.remove();
                    }
                }
            }

            return matched;
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            if (isMissingTopic(ex)) {
                log.info("Kafka DLQ topic '{}' does not exist yet for project {}; returning empty list", dlqTopic, projectId);
                return List.of();
            }
            log.warn("Unable to inspect Kafka DLQ for project {}: {}", projectId, ex.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DLQ_UNAVAILABLE", "Kafka DLQ is currently unavailable");
        }
    }

    private static boolean isMissingTopic(Throwable ex) {
        Throwable curr = ex;
        int depth = 0;
        while (curr != null && depth < 10) {
            if (curr instanceof UnknownTopicOrPartitionException) {
                return true;
            }
            curr = curr.getCause();
            depth++;
        }
        return false;
    }

    private boolean existsReplayRecord(UUID projectId, String dlqId) {
        return readOnlyTx != null
                ? Boolean.TRUE.equals(readOnlyTx.execute(status -> dlqReplayRepository.existsByProjectIdAndDlqId(projectId, dlqId)))
                : dlqReplayRepository.existsByProjectIdAndDlqId(projectId, dlqId);
    }

    private DlqEnvelope tryParseVerifiedEnvelope(String rawValue, UUID expectedOrgId, UUID expectedProjectId) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        try {
            DlqEnvelope env = objectMapper.readValue(rawValue, DlqEnvelope.class);
            if (env == null
                    || env.dlqId() == null || env.dlqId().isBlank()
                    || env.organizationId() == null || env.projectId() == null) {
                return null;
            }
            if (!expectedOrgId.equals(env.organizationId()) || !expectedProjectId.equals(env.projectId())) {
                return null;
            }
            return env;
        } catch (Exception ex) {
            // Strictly skip corrupted/unparseable DLQ messages
            return null;
        }
    }

    private static String validateEvent(FlowTraceEvent event) {
        if (event == null) {
            return "event payload is null";
        }
        if (isBlank(event.schemaVersion()) || !event.schemaVersion().startsWith("1.")) {
            return "schemaVersion must be 1.x";
        }
        if (isBlank(event.eventId())) return "eventId is blank";
        if (isBlank(event.traceId())) return "traceId is blank";
        if (isBlank(event.spanId())) return "spanId is blank";
        if (isBlank(event.serviceName())) return "serviceName is blank";
        if (isBlank(event.operationName())) return "operationName is blank";
        if (isBlank(event.spanKind())) return "spanKind is blank";
        if (isBlank(event.eventType())) return "eventType is blank";
        if (isBlank(event.status())) return "status is blank";
        if (event.startTimeMicros() == null || event.startTimeMicros() < 0) return "startTimeMicros is invalid";
        if (event.endTimeMicros() == null || event.endTimeMicros() < 0) return "endTimeMicros is invalid";
        if (event.endTimeMicros() < event.startTimeMicros()) return "endTimeMicros must be >= startTimeMicros";
        if (event.durationMicros() == null || event.durationMicros() < 0) return "durationMicros is invalid";
        return null;
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        boolean exists = readOnlyTx != null
                ? Boolean.TRUE.equals(readOnlyTx.execute(status -> projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent()))
                : projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent();
        if (!exists) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found");
        }
        return orgId;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }
}
