package io.flowtrace.api.comments;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class SpanCommentDtos {

    private SpanCommentDtos() {
    }

    public record CreateSpanCommentRequest(
            @Size(max = 32) String spanId,
            @NotBlank @Size(max = 8000) String body
    ) {
    }

    public record SpanCommentResponse(
            UUID id,
            UUID projectId,
            String traceId,
            String spanId,
            UUID authorUserId,
            String authorEmail,
            String body,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static SpanCommentResponse from(SpanComment c) {
            return new SpanCommentResponse(
                    c.getId(),
                    c.getProjectId(),
                    c.getTraceId(),
                    c.getSpanId(),
                    c.getAuthorUserId(),
                    c.getAuthorEmail(),
                    c.getBody(),
                    c.getCreatedAt(),
                    c.getUpdatedAt()
            );
        }
    }
}
