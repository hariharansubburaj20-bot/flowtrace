package io.flowtrace.api.savedview;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class SavedViewDtos {

    private SavedViewDtos() {
    }

    public record CreateSavedViewRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 40) String pageKey,
            @NotBlank String filterStateJson
    ) {
    }

    public record SavedViewResponse(
            UUID id,
            UUID projectId,
            String name,
            String pageKey,
            String filterStateJson,
            Instant createdAt
    ) {
    }
}
