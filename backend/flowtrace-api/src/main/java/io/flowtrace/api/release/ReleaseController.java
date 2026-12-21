package io.flowtrace.api.release;

import io.flowtrace.api.release.ReleaseDtos.CreateReleaseRequest;
import io.flowtrace.api.release.ReleaseDtos.ReleaseMarkerResponse;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper.AuthScope;
import io.flowtrace.common.security.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/releases")
public class ReleaseController {

    private final ReleaseService releaseService;
    private final ApiKeyOrJwtAuthHelper authHelper;

    public ReleaseController(ReleaseService releaseService, ApiKeyOrJwtAuthHelper authHelper) {
        this.releaseService = releaseService;
        this.authHelper = authHelper;
    }

    @GetMapping
    public ResponseEntity<List<ReleaseMarkerResponse>> listReleases(@PathVariable UUID projectId) {
        return ResponseEntity.ok(releaseService.listReleases(projectId));
    }

    @PostMapping
    public ResponseEntity<ReleaseMarkerResponse> createRelease(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateReleaseRequest request,
            HttpServletRequest httpRequest) {
        AuthScope scope = authHelper.requireProjectAccess(
                httpRequest, projectId, Role.OWNER, Role.ADMIN, Role.ENGINEER);
        return ResponseEntity.status(HttpStatus.CREATED).body(releaseService.createRelease(scope, request));
    }

    @DeleteMapping("/{releaseId}")
    public ResponseEntity<Void> deleteRelease(
            @PathVariable UUID projectId,
            @PathVariable UUID releaseId) {
        releaseService.deleteRelease(projectId, releaseId);
        return ResponseEntity.noContent().build();
    }
}
