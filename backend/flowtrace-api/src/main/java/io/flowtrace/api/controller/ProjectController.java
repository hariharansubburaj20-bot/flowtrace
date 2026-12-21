package io.flowtrace.api.controller;

import io.flowtrace.api.domain.ApiKey;
import io.flowtrace.api.domain.Project;
import io.flowtrace.api.service.ProjectService;
import io.flowtrace.api.service.ProjectService.GeneratedApiKey;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects")
public class ProjectController {

    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @GetMapping
    public ResponseEntity<List<Project>> listProjects() {
        return ResponseEntity.ok(projectService.listProjects());
    }

    @PostMapping
    public ResponseEntity<Project> createProject(@Valid @RequestBody CreateProjectRequest request) {
        int retention = request.retentionDays() != null ? request.retentionDays() : 30;
        String env = request.environment() != null ? request.environment() : "PRODUCTION";
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(projectService.createProject(request.name(), env, retention));
    }

    @GetMapping("/{projectId}/api-keys")
    public ResponseEntity<List<ApiKeySummary>> listApiKeys(@PathVariable UUID projectId) {
        List<ApiKeySummary> keys = projectService.listApiKeys(projectId).stream()
                .map(k -> new ApiKeySummary(k.getId(), k.getName(), k.getKeyPrefix(), k.isActive(), k.getCreatedAt().toString()))
                .toList();
        return ResponseEntity.ok(keys);
    }

    @PostMapping("/{projectId}/api-keys")
    public ResponseEntity<GeneratedApiKey> createApiKey(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateApiKeyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(projectService.createApiKey(projectId, request.name()));
    }

    @DeleteMapping("/{projectId}/api-keys/{keyId}")
    public ResponseEntity<Void> revokeApiKey(@PathVariable UUID projectId, @PathVariable UUID keyId) {
        projectService.revokeApiKey(projectId, keyId);
        return ResponseEntity.noContent().build();
    }

    public record CreateProjectRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 32) String environment,
            @Min(1) @Max(365) Integer retentionDays
    ) {
    }

    public record CreateApiKeyRequest(
            @NotBlank @Size(max = 120) String name
    ) {
    }

    public record ApiKeySummary(
            UUID id,
            String name,
            String keyPrefix,
            boolean active,
            String createdAt
    ) {
    }
}
