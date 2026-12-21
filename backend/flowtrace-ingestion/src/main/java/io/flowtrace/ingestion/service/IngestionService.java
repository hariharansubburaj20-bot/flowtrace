package io.flowtrace.ingestion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String rawTopic;
    private final String dlqTopic;

    public IngestionService(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            @Value("${flowtrace.ingestion.raw-topic:" + FlowTraceConstants.RAW_EVENTS_TOPIC + "}") String rawTopic,
            @Value("${flowtrace.ingestion.dlq-topic:" + FlowTraceConstants.DLQ_EVENTS_TOPIC + "}") String dlqTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.rawTopic = rawTopic;
        this.dlqTopic = dlqTopic;
    }

    public IngestionSummary ingestBatch(TenantKeyContext tenant, List<FlowTraceEvent> events) {
        Instant now = Instant.now();
        int accepted = 0;
        int rejected = 0;

        for (FlowTraceEvent event : events) {
            if (!isSchemaValid(event)) {
                rejected++;
                sendToDlq(tenant, event, "SCHEMA_VALIDATION_FAILED");
                continue;
            }

            IngestedEventEnvelope envelope = new IngestedEventEnvelope(
                    tenant.organizationId(),
                    tenant.projectId(),
                    now,
                    event
            );
            String partitionKey = tenant.projectId() + ":" + event.traceId();
            try {
                String payload = objectMapper.writeValueAsString(envelope);
                kafkaTemplate.send(rawTopic, partitionKey, payload);
                accepted++;
            } catch (JsonProcessingException ex) {
                rejected++;
                log.warn("Failed to serialize event {}: {}", event.eventId(), ex.getMessage());
            }
        }
        return new IngestionSummary(accepted, rejected);
    }

    private boolean isSchemaValid(FlowTraceEvent event) {
        if (event == null) return false;
        if (event.schemaVersion() == null || !event.schemaVersion().startsWith("1.")) return false;
        if (isBlank(event.eventId()) || isBlank(event.traceId()) || isBlank(event.spanId())) return false;
        if (isBlank(event.serviceName()) || isBlank(event.operationName())) return false;
        if (event.startTimeMicros() == null || event.endTimeMicros() == null) return false;
        return event.endTimeMicros() >= event.startTimeMicros();
    }

    private void sendToDlq(TenantKeyContext tenant, FlowTraceEvent event, String reason) {
        try {
            String rawPayload = event != null ? objectMapper.writeValueAsString(event) : null;
            DlqEnvelope dlqEnvelope = DlqEnvelope.of(
                    tenant.organizationId(),
                    tenant.projectId(),
                    reason,
                    rawPayload,
                    event
            );
            String payload = objectMapper.writeValueAsString(dlqEnvelope);
            kafkaTemplate.send(dlqTopic, tenant.projectId().toString(), payload);
        } catch (JsonProcessingException ex) {
            log.error("Failed to publish event to DLQ: {}", ex.getMessage());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    public record IngestionSummary(int accepted, int rejected) {
    }
}
