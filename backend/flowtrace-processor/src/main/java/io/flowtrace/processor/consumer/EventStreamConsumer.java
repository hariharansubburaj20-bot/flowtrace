package io.flowtrace.processor.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.processor.service.ClickHouseEventWriter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
public class EventStreamConsumer {

    private static final Logger log = LoggerFactory.getLogger(EventStreamConsumer.class);

    private final ObjectMapper objectMapper;
    private final ClickHouseEventWriter writer;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final String dlqTopic;
    private final ApplicationEventPublisher eventPublisher;

    public EventStreamConsumer(
            ObjectMapper objectMapper,
            ClickHouseEventWriter writer,
            KafkaTemplate<String, String> kafkaTemplate,
            String dlqTopic) {
        this(objectMapper, writer, kafkaTemplate, dlqTopic, (ApplicationEventPublisher) null);
    }

    @Autowired
    public EventStreamConsumer(
            ObjectMapper objectMapper,
            ClickHouseEventWriter writer,
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${flowtrace.processor.dlq-topic:" + FlowTraceConstants.DLQ_EVENTS_TOPIC + "}") String dlqTopic,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        this(objectMapper, writer, kafkaTemplate, dlqTopic,
                eventPublisherProvider != null ? eventPublisherProvider.getIfAvailable() : null);
    }

    private EventStreamConsumer(
            ObjectMapper objectMapper,
            ClickHouseEventWriter writer,
            KafkaTemplate<String, String> kafkaTemplate,
            String dlqTopic,
            ApplicationEventPublisher eventPublisher) {
        this.objectMapper = objectMapper;
        this.writer = writer;
        this.kafkaTemplate = kafkaTemplate;
        this.dlqTopic = dlqTopic;
        this.eventPublisher = eventPublisher;
    }

    @KafkaListener(topics = "${flowtrace.processor.raw-topic:" + FlowTraceConstants.RAW_EVENTS_TOPIC + "}")
    public void consumeBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) {
        List<IngestedEventEnvelope> validBatch = new ArrayList<>(records.size());

        for (ConsumerRecord<String, String> record : records) {
            try {
                IngestedEventEnvelope envelope = objectMapper.readValue(record.value(), IngestedEventEnvelope.class);
                if (envelope.organizationId() == null || envelope.projectId() == null || envelope.event() == null) {
                    routeToDlq(
                            record.key(),
                            record.value(),
                            "MISSING_TENANT_OR_EVENT",
                            envelope.organizationId(),
                            envelope.projectId(),
                            envelope.event()
                    );
                    continue;
                }
                validBatch.add(envelope);
            } catch (Exception ex) {
                log.warn("Malformed event at offset {}: {}", record.offset(), ex.getMessage());
                routeToDlq(record.key(), record.value(), "DESERIALIZATION_ERROR", null, null, null);
            }
        }

        if (!validBatch.isEmpty()) {
            writer.insertBatch(validBatch);
            if (eventPublisher != null) {
                try {
                    eventPublisher.publishEvent(new ProcessedBatchEvent(List.copyOf(validBatch)));
                } catch (Exception ex) {
                    log.warn("Best-effort live tail hook failed: {}", ex.getMessage());
                }
            }
        }
        ack.acknowledge();
    }

    private void routeToDlq(
            String key,
            String rawPayload,
            String reason,
            UUID organizationId,
            UUID projectId,
            FlowTraceEvent event) {
        try {
            DlqEnvelope dlq = DlqEnvelope.of(organizationId, projectId, reason, rawPayload, event);
            String json = objectMapper.writeValueAsString(dlq);
            String partitionKey = projectId != null ? projectId.toString() : (key != null ? key : "unknown");
            kafkaTemplate.send(dlqTopic, partitionKey, json);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize DLQ envelope for reason {}: {}", reason, ex.getMessage());
        }
    }

    public record ProcessedBatchEvent(List<IngestedEventEnvelope> envelopes) {
    }
}
