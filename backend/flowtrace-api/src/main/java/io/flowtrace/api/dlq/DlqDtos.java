package io.flowtrace.api.dlq;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class DlqDtos {

    private DlqDtos() {
    }

    public record DlqRecordDto(
            String dlqId,
            UUID organizationId,
            UUID projectId,
            String reason,
            Instant failedAt,
            String rawPayload,
            boolean alreadyReplayed
    ) {
    }

    public record DlqReplayRequest(List<String> dlqIds) {
    }

    public record DlqReplayResponse(
            int replayedCount,
            int skippedCount,
            int failedCount,
            List<String> errors
    ) {
    }
}
