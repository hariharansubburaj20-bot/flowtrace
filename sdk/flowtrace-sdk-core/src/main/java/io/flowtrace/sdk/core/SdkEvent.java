package io.flowtrace.sdk.core;

import java.util.Map;

public record SdkEvent(
        String schemaVersion,
        String eventId,
        String traceId,
        String spanId,
        String parentSpanId,
        String transactionId,
        String correlationId,
        String serviceName,
        String operationName,
        String spanKind,
        String eventType,
        String status,
        long startTimeMicros,
        long endTimeMicros,
        long durationMicros,
        KafkaMetadata kafkaMetadata,
        ErrorDetails error,
        Map<String, String> attributes
) {
    public record KafkaMetadata(
            String topic,
            Integer partition,
            Long offset,
            String consumerGroup,
            Integer retryCount
    ) {
    }

    public record ErrorDetails(
            String exceptionClass,
            String message,
            String stackTrace,
            String fingerprint
    ) {
    }
}
