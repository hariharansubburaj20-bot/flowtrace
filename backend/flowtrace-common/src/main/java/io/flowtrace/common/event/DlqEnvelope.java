package io.flowtrace.common.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DlqEnvelope(
        String dlqId,
        UUID organizationId,
        UUID projectId,
        String reason,
        Instant failedAt,
        String rawPayload,
        FlowTraceEvent event
) {
    public static DlqEnvelope of(
            UUID organizationId,
            UUID projectId,
            String reason,
            String rawPayload,
            FlowTraceEvent event) {
        return new DlqEnvelope(
                UUID.randomUUID().toString(),
                organizationId,
                projectId,
                reason,
                Instant.now(),
                rawPayload,
                event
        );
    }
}
