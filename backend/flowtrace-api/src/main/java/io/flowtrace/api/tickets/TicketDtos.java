package io.flowtrace.api.tickets;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class TicketDtos {

    private TicketDtos() {
    }

    public record UpsertIssueTrackerRequest(
            @NotNull IssueTrackerProvider provider,
            @NotBlank @Size(max = 512) String baseUrl,
            @NotBlank @Size(max = 120) String projectOrRepoKey,
            String authToken,
            @Size(max = 255) String usernameOrEmail,
            Boolean enabled
    ) {
    }

    public record IssueTrackerConfigResponse(
            UUID id,
            UUID projectId,
            IssueTrackerProvider provider,
            String baseUrl,
            String projectOrRepoKey,
            String usernameOrEmail,
            boolean enabled,
            Instant createdAt
    ) {
        public static IssueTrackerConfigResponse from(IssueTrackerConfig cfg) {
            return new IssueTrackerConfigResponse(
                    cfg.getId(),
                    cfg.getProjectId(),
                    cfg.getProvider(),
                    cfg.getBaseUrl(),
                    cfg.getProjectOrRepoKey(),
                    cfg.getUsernameOrEmail(),
                    cfg.isEnabled(),
                    cfg.getCreatedAt()
            );
        }
    }

    public record ExportTicketRequest(
            @NotNull IssueTrackerProvider provider,
            @Size(max = 64) String traceId,
            @Size(max = 64) String errorFingerprint,
            @Size(max = 255) String title,
            String description,
            String serviceName,
            String operationName,
            String errorClass,
            String errorMessage
    ) {
    }

    public record ExportedTicketResponse(
            UUID ticketId,
            String externalTicketId,
            String externalUrl,
            IssueTrackerProvider provider
    ) {
        public static ExportedTicketResponse from(ExportedTicket t) {
            return new ExportedTicketResponse(
                    t.getId(),
                    t.getExternalTicketId(),
                    t.getExternalUrl(),
                    t.getProvider()
            );
        }
    }
}
