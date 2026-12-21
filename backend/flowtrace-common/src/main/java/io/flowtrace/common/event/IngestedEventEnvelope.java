package io.flowtrace.common.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record IngestedEventEnvelope(
        UUID organizationId,
        UUID projectId,
        Instant ingestedAt,
        FlowTraceEvent event
) {
}
