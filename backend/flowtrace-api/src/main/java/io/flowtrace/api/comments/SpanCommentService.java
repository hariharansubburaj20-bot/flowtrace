package io.flowtrace.api.comments;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.comments.SpanCommentDtos.CreateSpanCommentRequest;
import io.flowtrace.api.comments.SpanCommentDtos.SpanCommentResponse;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class SpanCommentService {

    private final SpanCommentRepository commentRepository;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;

    public SpanCommentService(
            SpanCommentRepository commentRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper) {
        this.commentRepository = commentRepository;
        this.projectRepository = projectRepository;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<SpanCommentResponse> listComments(UUID projectId, String traceId) {
        UUID orgId = requireProjectAccess(projectId);
        return commentRepository
                .findByOrganizationIdAndProjectIdAndTraceIdOrderByCreatedAtAsc(orgId, projectId, traceId)
                .stream()
                .map(SpanCommentResponse::from)
                .toList();
    }

    @Transactional
    public SpanCommentResponse createComment(UUID projectId, String traceId, CreateSpanCommentRequest request) {
        TenantPrincipal principal = requirePrincipal();
        UUID orgId = requireProjectAccess(projectId);

        if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TRACE_ID", "Invalid traceId");
        }

        String normalizedSpanId = (request.spanId() != null && !request.spanId().isBlank())
                ? request.spanId().trim()
                : null;

        SpanComment saved = commentRepository.save(new SpanComment(
                UUID.randomUUID(),
                orgId,
                projectId,
                traceId.trim(),
                normalizedSpanId,
                principal.userId(),
                principal.email(),
                request.body().trim()
        ));

        auditLogService.record(
                orgId,
                principal.userId(),
                "SPAN_COMMENT_CREATED",
                "SPAN_COMMENT",
                saved.getId().toString(),
                toJson(Map.of(
                        "projectId", projectId.toString(),
                        "traceId", saved.getTraceId(),
                        "spanId", normalizedSpanId != null ? normalizedSpanId : ""
                ))
        );

        return SpanCommentResponse.from(saved);
    }

    @Transactional
    public void deleteComment(UUID projectId, String traceId, UUID commentId) {
        TenantPrincipal principal = requirePrincipal();
        UUID orgId = requireProjectAccess(projectId);

        SpanComment comment = commentRepository
                .findByIdAndOrganizationIdAndProjectIdAndTraceId(commentId, orgId, projectId, traceId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "COMMENT_NOT_FOUND", "Comment not found"));

        boolean isAuthor = comment.getAuthorUserId().equals(principal.userId());
        boolean isAdminOrOwner = principal.role().canManageOrganization();
        if (!isAuthor && !isAdminOrOwner) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only comment author or OWNER/ADMIN can delete comments");
        }

        commentRepository.delete(comment);

        auditLogService.record(
                orgId,
                principal.userId(),
                "SPAN_COMMENT_DELETED",
                "SPAN_COMMENT",
                commentId.toString(),
                toJson(Map.of(
                        "projectId", projectId.toString(),
                        "traceId", traceId
                ))
        );
    }

    private TenantPrincipal requirePrincipal() {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || principal.organizationId() == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        return principal;
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return orgId;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }
}
