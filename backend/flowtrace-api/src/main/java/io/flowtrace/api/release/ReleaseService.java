package io.flowtrace.api.release;

import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.release.ReleaseDtos.CreateReleaseRequest;
import io.flowtrace.api.release.ReleaseDtos.ReleaseMarkerResponse;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper.AuthScope;
import io.flowtrace.api.security.RlsContextHelper;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class ReleaseService {

    private final ReleaseMarkerRepository releaseRepository;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;
    private final RlsContextHelper rlsContextHelper;

    @Autowired
    public ReleaseService(
            ReleaseMarkerRepository releaseRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService,
            RlsContextHelper rlsContextHelper) {
        this.releaseRepository = releaseRepository;
        this.projectRepository = projectRepository;
        this.auditLogService = auditLogService;
        this.rlsContextHelper = rlsContextHelper;
    }

    public ReleaseService(
            ReleaseMarkerRepository releaseRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService) {
        this(releaseRepository, projectRepository, auditLogService, null);
    }

    @Transactional(readOnly = true)
    public List<ReleaseMarkerResponse> listReleases(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));

        return releaseRepository.findByOrganizationIdAndProjectIdOrderByDeployedAtDesc(orgId, projectId)
                .stream()
                .map(ReleaseService::toResponse)
                .toList();
    }

    @Transactional
    public ReleaseMarkerResponse createRelease(AuthScope scope, CreateReleaseRequest request) {
        if (rlsContextHelper != null) {
            rlsContextHelper.applyOrgContext(scope.organizationId());
        }
        String deployedBy = trimOrNull(request.deployedBy());
        if (deployedBy == null) {
            TenantPrincipal principal = TenantContext.get();
            deployedBy = principal != null ? principal.email() : "ci-api-key";
        }

        String repositoryUrl = validateRepositoryUrl(trimOrNull(request.repositoryUrl()));

        ReleaseMarker saved = releaseRepository.save(new ReleaseMarker(
                UUID.randomUUID(),
                scope.organizationId(),
                scope.projectId(),
                request.serviceName().trim(),
                request.version().trim(),
                trimOrNull(request.commitSha()),
                trimOrNull(request.branch()),
                repositoryUrl,
                trimOrNull(request.sourceRoot()),
                deployedBy,
                request.deployedAt() != null ? request.deployedAt() : Instant.now()
        ));

        auditLogService.record(
                scope.organizationId(),
                scope.userId(),
                "RELEASE_CREATED",
                "RELEASE_MARKER",
                saved.getId().toString(),
                null
        );
        return toResponse(saved);
    }

    @Transactional
    public void deleteRelease(UUID projectId, UUID releaseId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to delete releases");
        }
        UUID orgId = principal.organizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));

        ReleaseMarker marker = releaseRepository.findByIdAndOrganizationIdAndProjectId(releaseId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RELEASE_NOT_FOUND", "Release marker not found"));

        releaseRepository.delete(marker);
        auditLogService.record(orgId, principal.userId(), "RELEASE_DELETED", "RELEASE_MARKER",
                releaseId.toString(), null);
    }

    private static ReleaseMarkerResponse toResponse(ReleaseMarker entity) {
        return new ReleaseMarkerResponse(
                entity.getId(),
                entity.getProjectId(),
                entity.getServiceName(),
                entity.getVersion(),
                entity.getCommitSha(),
                entity.getBranch(),
                entity.getRepositoryUrl(),
                entity.getSourceRoot(),
                entity.getDeployedBy(),
                entity.getDeployedAt()
        );
    }

    private static String validateRepositoryUrl(String repositoryUrl) {
        if (repositoryUrl == null) {
            return null;
        }
        try {
            URI uri = URI.create(repositoryUrl);
            String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
            String host = uri.getHost();
            if ((!"http".equals(scheme) && !"https".equals(scheme)) || host == null || host.isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REPOSITORY_URL",
                        "Repository URL must be a valid http:// or https:// URL with a non-empty host");
            }
            return repositoryUrl;
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REPOSITORY_URL", "Malformed repository URL");
        }
    }

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
