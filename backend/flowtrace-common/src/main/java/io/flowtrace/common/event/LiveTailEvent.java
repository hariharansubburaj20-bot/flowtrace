package io.flowtrace.common.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record LiveTailEvent(
        String eventId,
        String traceId,
        String spanId,
        String parentSpanId,
        String transactionId,
        String correlationId,
        String serviceName,
        String operationName,
        String eventType,
        String status,
        Long startTimeMicros,
        Long durationMicros,
        String errorClass,
        String errorMessage,
        String kafkaTopic
) {
    public static LiveTailEvent from(FlowTraceEvent event) {
        if (event == null) {
            return null;
        }
        return new LiveTailEvent(
                event.eventId(),
                event.traceId(),
                event.spanId(),
                event.parentSpanId(),
                event.transactionId(),
                event.correlationId(),
                event.serviceName(),
                event.operationName(),
                event.eventType(),
                event.status(),
                event.startTimeMicros(),
                event.durationMicros(),
                event.error() != null ? event.error().exceptionClass() : null,
                event.error() != null ? event.error().message() : null,
                event.kafkaMetadata() != null ? event.kafkaMetadata().topic() : null
        );
    }
}
