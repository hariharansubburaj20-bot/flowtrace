package io.flowtrace.api.release;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class ReleaseDtos {

    private ReleaseDtos() {
    }

    public record CreateReleaseRequest(
            @NotBlank @Size(max = 120) String serviceName,
            @NotBlank @Size(max = 80) String version,
            @Size(max = 64) String commitSha,
            @Size(max = 120) String branch,
            @Size(max = 512) String repositoryUrl,
            @Size(max = 255) String sourceRoot,
            @Size(max = 150) String deployedBy,
            Instant deployedAt
    ) {
    }

    public record ReleaseMarkerResponse(
            UUID id,
            UUID projectId,
            String serviceName,
            String version,
            String commitSha,
            String branch,
            String repositoryUrl,
            String sourceRoot,
            String deployedBy,
            Instant deployedAt
    ) {
    }
}
