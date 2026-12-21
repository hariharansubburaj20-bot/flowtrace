package io.flowtrace.common.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record FlowTraceEvent(
        @NotBlank String schemaVersion,
        @NotBlank String eventId,
        @NotBlank String traceId,
        @NotBlank String spanId,
        String parentSpanId,
        String transactionId,
        String correlationId,
        @NotBlank String serviceName,
        @NotBlank String operationName,
        @NotBlank String spanKind,
        @NotBlank String eventType,
        @NotBlank String status,
        @NotNull @PositiveOrZero Long startTimeMicros,
        @NotNull @PositiveOrZero Long endTimeMicros,
        @NotNull @PositiveOrZero Long durationMicros,
        @Valid KafkaMetadata kafkaMetadata,
        @Valid ErrorDetails error,
        Map<String, String> attributes
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KafkaMetadata(
            String topic,
            Integer partition,
            Long offset,
            String consumerGroup,
            Integer retryCount
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ErrorDetails(
            String exceptionClass,
            String message,
            String stackTrace,
            String fingerprint
    ) {
    }
}
