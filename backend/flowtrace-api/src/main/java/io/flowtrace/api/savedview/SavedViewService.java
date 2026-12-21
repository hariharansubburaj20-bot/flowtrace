package io.flowtrace.api.savedview;

import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.savedview.SavedViewDtos.CreateSavedViewRequest;
import io.flowtrace.api.savedview.SavedViewDtos.SavedViewResponse;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class SavedViewService {

    private final SavedViewRepository savedViewRepository;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;

    public SavedViewService(
            SavedViewRepository savedViewRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService) {
        this.savedViewRepository = savedViewRepository;
        this.projectRepository = projectRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public List<SavedViewResponse> listSavedViews(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return savedViewRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgId, projectId)
                .stream()
                .map(SavedViewService::toResponse)
                .toList();
    }

    @Transactional
    public SavedViewResponse createSavedView(UUID projectId, CreateSavedViewRequest request) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        UUID orgId = requireProjectAccess(projectId);
        SavedView saved = savedViewRepository.save(new SavedView(
                UUID.randomUUID(),
                orgId,
                projectId,
                request.name().trim(),
                request.pageKey().trim(),
                request.filterStateJson().trim(),
                principal.userId()
        ));
        auditLogService.record(orgId, principal.userId(), "SAVED_VIEW_CREATED", "SAVED_VIEW",
                saved.getId().toString(), null);
        return toResponse(saved);
    }

    @Transactional
    public void deleteSavedView(UUID projectId, UUID viewId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        UUID orgId = requireProjectAccess(projectId);
        SavedView view = savedViewRepository.findByIdAndOrganizationIdAndProjectId(viewId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SAVED_VIEW_NOT_FOUND", "Saved view not found"));
        savedViewRepository.delete(view);
        auditLogService.record(orgId, principal.userId(), "SAVED_VIEW_DELETED", "SAVED_VIEW",
                viewId.toString(), null);
    }

    private static SavedViewResponse toResponse(SavedView entity) {
        return new SavedViewResponse(
                entity.getId(),
                entity.getProjectId(),
                entity.getName(),
                entity.getPageKey(),
                entity.getFilterStateJson(),
                entity.getCreatedAt()
        );
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return orgId;
    }
}
