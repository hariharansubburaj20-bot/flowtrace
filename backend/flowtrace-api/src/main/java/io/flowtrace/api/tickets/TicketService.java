package io.flowtrace.api.tickets;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.crypto.SecretsEncryptionService;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ObservabilityDtos.ErrorGroupDetail;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.api.tickets.IssueTrackerClient.CreatedExternalIssue;
import io.flowtrace.api.tickets.TicketDtos.ExportTicketRequest;
import io.flowtrace.api.tickets.TicketDtos.ExportedTicketResponse;
import io.flowtrace.api.tickets.TicketDtos.IssueTrackerConfigResponse;
import io.flowtrace.api.tickets.TicketDtos.UpsertIssueTrackerRequest;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class TicketService {

    private final IssueTrackerConfigRepository configRepository;
    private final ExportedTicketRepository ticketRepository;
    private final ProjectRepository projectRepository;
    private final SecretsEncryptionService encryptionService;
    private final IssueTrackerClient issueTrackerClient;
    private final ObservabilityService observabilityService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;

    public TicketService(
            IssueTrackerConfigRepository configRepository,
            ExportedTicketRepository ticketRepository,
            ProjectRepository projectRepository,
            SecretsEncryptionService encryptionService,
            IssueTrackerClient issueTrackerClient,
            ObservabilityService observabilityService,
            AuditLogService auditLogService,
            ObjectMapper objectMapper) {
        this.configRepository = configRepository;
        this.ticketRepository = ticketRepository;
        this.projectRepository = projectRepository;
        this.encryptionService = encryptionService;
        this.issueTrackerClient = issueTrackerClient;
        this.observabilityService = observabilityService;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<IssueTrackerConfigResponse> listIssueTrackers(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return configRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtAsc(orgId, projectId)
                .stream()
                .map(IssueTrackerConfigResponse::from)
                .toList();
    }

    @Transactional
    public IssueTrackerConfigResponse upsertIssueTracker(UUID projectId, UpsertIssueTrackerRequest request) {
        TenantPrincipal principal = requireEngineerOrAbove();
        UUID orgId = requireProjectAccess(projectId);
        validateBaseUrl(request.baseUrl());

        Optional<IssueTrackerConfig> existingOpt = configRepository
                .findByOrganizationIdAndProjectIdAndProvider(orgId, projectId, request.provider());

        boolean enabled = request.enabled() == null || request.enabled();
        String usernameOrEmail = (request.usernameOrEmail() != null && !request.usernameOrEmail().isBlank())
                ? request.usernameOrEmail().trim()
                : null;

        IssueTrackerConfig saved;
        if (existingOpt.isPresent()) {
            IssueTrackerConfig existing = existingOpt.get();
            String encToken = (request.authToken() != null && !request.authToken().isBlank())
                    ? encryptionService.encrypt(request.authToken().trim())
                    : null;
            existing.update(request.baseUrl().trim(), request.projectOrRepoKey().trim(), encToken, usernameOrEmail, enabled);
            saved = configRepository.save(existing);
        } else {
            if (request.authToken() == null || request.authToken().isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "AUTH_TOKEN_REQUIRED", "authToken is required when configuring an issue tracker");
            }
            String encToken = encryptionService.encrypt(request.authToken().trim());
            saved = configRepository.save(new IssueTrackerConfig(
                    UUID.randomUUID(),
                    orgId,
                    projectId,
                    request.provider(),
                    request.baseUrl().trim(),
                    request.projectOrRepoKey().trim(),
                    encToken,
                    usernameOrEmail,
                    enabled
            ));
        }

        auditLogService.record(
                orgId,
                principal.userId(),
                "ISSUE_TRACKER_CONFIGURED",
                "ISSUE_TRACKER",
                saved.getId().toString(),
                toJson(Map.of("projectId", projectId.toString(), "provider", saved.getProvider().name()))
        );

        return IssueTrackerConfigResponse.from(saved);
    }

    @Transactional
    public void deleteIssueTracker(UUID projectId, IssueTrackerProvider provider) {
        TenantPrincipal principal = requireEngineerOrAbove();
        UUID orgId = requireProjectAccess(projectId);

        IssueTrackerConfig existing = configRepository
                .findByOrganizationIdAndProjectIdAndProvider(orgId, projectId, provider)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ISSUE_TRACKER_NOT_FOUND", "Issue tracker configuration not found"));

        configRepository.delete(existing);

        auditLogService.record(
                orgId,
                principal.userId(),
                "ISSUE_TRACKER_DELETED",
                "ISSUE_TRACKER",
                existing.getId().toString(),
                toJson(Map.of("projectId", projectId.toString(), "provider", provider.name()))
        );
    }

    @Transactional
    public ExportedTicketResponse exportTicket(UUID projectId, ExportTicketRequest request) {
        TenantPrincipal principal = requirePrincipal();
        UUID orgId = requireProjectAccess(projectId);

        IssueTrackerConfig config = configRepository
                .findByOrganizationIdAndProjectIdAndProvider(orgId, projectId, request.provider())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "ISSUE_TRACKER_NOT_CONFIGURED",
                        "No issue tracker configured for provider " + request.provider()));

        if (!config.isEnabled()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ISSUE_TRACKER_DISABLED", "Issue tracker integration is disabled");
        }

        TicketContent content = buildTicketContent(projectId, request);
        String decryptedToken = encryptionService.decrypt(config.getAuthTokenEnc());
        CreatedExternalIssue created = issueTrackerClient.createIssue(config, decryptedToken, content.title(), content.description());

        ExportedTicket saved = ticketRepository.save(new ExportedTicket(
                UUID.randomUUID(),
                orgId,
                projectId,
                request.provider(),
                created.externalTicketId(),
                created.externalUrl(),
                blankToNull(request.traceId()),
                blankToNull(request.errorFingerprint()),
                content.title(),
                principal.userId()
        ));

        auditLogService.record(
                orgId,
                principal.userId(),
                "BUG_TICKET_EXPORTED",
                "EXPORTED_TICKET",
                saved.getId().toString(),
                toJson(Map.of(
                        "projectId", projectId.toString(),
                        "provider", saved.getProvider().name(),
                        "externalTicketId", saved.getExternalTicketId(),
                        "traceId", saved.getTraceId() != null ? saved.getTraceId() : "",
                        "errorFingerprint", saved.getErrorFingerprint() != null ? saved.getErrorFingerprint() : ""
                ))
        );

        return ExportedTicketResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<ExportedTicketResponse> listExportedTickets(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return ticketRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgId, projectId)
                .stream()
                .map(ExportedTicketResponse::from)
                .toList();
    }

    private TicketContent buildTicketContent(UUID projectId, ExportTicketRequest request) {
        String serviceName = blankToNull(request.serviceName());
        String operationName = blankToNull(request.operationName());
        String errorClass = blankToNull(request.errorClass());
        String errorMessage = blankToNull(request.errorMessage());
        String stackTrace = null;
        String traceStatus = null;
        Long durationMicros = null;

        // Best-effort ClickHouse enrichment; never fails if ClickHouse is offline (e.g. unit/H2 tests)
        if (request.traceId() != null && !request.traceId().isBlank()) {
            try {
                TransactionTraceDetail trace = observabilityService.getTransactionTrace(projectId, request.traceId().trim());
                traceStatus = trace.status();
                durationMicros = trace.totalDurationMicros();
                SpanDetail failingSpan = trace.spans().stream()
                        .filter(s -> "ERROR".equalsIgnoreCase(s.status()))
                        .findFirst()
                        .orElse(trace.spans().isEmpty() ? null : trace.spans().getFirst());
                if (failingSpan != null) {
                    if (serviceName == null) serviceName = failingSpan.serviceName();
                    if (operationName == null) operationName = failingSpan.operationName();
                    if (errorClass == null) errorClass = failingSpan.errorClass();
                    if (errorMessage == null) errorMessage = failingSpan.errorMessage();
                    stackTrace = failingSpan.errorStackTrace();
                }
            } catch (Exception ignored) {
                // ClickHouse optional in test or when trace aged out
            }
        } else if (request.errorFingerprint() != null && !request.errorFingerprint().isBlank()) {
            try {
                Instant now = Instant.now();
                ErrorGroupDetail detail = observabilityService.getErrorGroupDetail(
                        projectId, request.errorFingerprint().trim(), now.minus(30, ChronoUnit.DAYS), now);
                if (serviceName == null) serviceName = detail.summary().serviceName();
                if (errorClass == null) errorClass = detail.summary().exceptionClass();
                if (errorMessage == null) errorMessage = detail.summary().sampleMessage();
                stackTrace = detail.sampleStackTrace();
            } catch (Exception ignored) {
            }
        }

        String title;
        if (request.title() != null && !request.title().isBlank()) {
            title = request.title().trim();
        } else if (errorClass != null || serviceName != null) {
            String svc = serviceName != null ? serviceName : "service";
            String err = errorClass != null ? errorClass : (errorMessage != null ? errorMessage : "Trace Issue");
            title = "[FlowTrace] " + svc + ": " + err;
        } else if (request.traceId() != null && !request.traceId().isBlank()) {
            title = "[FlowTrace] Incident in trace " + request.traceId().trim();
        } else if (request.errorFingerprint() != null && !request.errorFingerprint().isBlank()) {
            title = "[FlowTrace] Error group " + request.errorFingerprint().trim();
        } else {
            title = "[FlowTrace] Production Issue";
        }
        if (title.length() > 255) {
            title = title.substring(0, 252) + "...";
        }

        StringBuilder desc = new StringBuilder();
        desc.append("Exported from FlowTrace Observability\n\n");
        if (request.traceId() != null && !request.traceId().isBlank()) {
            desc.append("- **Trace ID**: `").append(request.traceId().trim()).append("`\n");
        }
        if (request.errorFingerprint() != null && !request.errorFingerprint().isBlank()) {
            desc.append("- **Error Fingerprint**: `").append(request.errorFingerprint().trim()).append("`\n");
        }
        if (serviceName != null) {
            desc.append("- **Service**: `").append(serviceName).append("`\n");
        }
        if (operationName != null) {
            desc.append("- **Operation**: `").append(operationName).append("`\n");
        }
        if (traceStatus != null) {
            desc.append("- **Trace Status**: `").append(traceStatus).append("`\n");
        }
        if (durationMicros != null) {
            desc.append("- **Duration**: ").append(String.format("%.2f ms", durationMicros / 1000.0)).append("\n");
        }
        if (errorClass != null) {
            desc.append("- **Exception**: `").append(errorClass).append("`\n");
        }
        if (errorMessage != null) {
            desc.append("- **Error Message**: ").append(errorMessage).append("\n");
        }
        if (request.description() != null && !request.description().isBlank()) {
            desc.append("\n### Notes\n").append(request.description().trim()).append("\n");
        }
        if (stackTrace != null && !stackTrace.isBlank()) {
            String trimmedStack = stackTrace.length() > 2000 ? stackTrace.substring(0, 2000) + "\n..." : stackTrace;
            desc.append("\n### Stack Trace\n```\n").append(trimmedStack).append("\n```\n");
        }

        return new TicketContent(title, desc.toString());
    }

    private TenantPrincipal requirePrincipal() {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || principal.organizationId() == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        return principal;
    }

    private TenantPrincipal requireEngineerOrAbove() {
        TenantPrincipal principal = requirePrincipal();
        if (!principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER, ADMIN, or ENGINEER can configure issue trackers");
        }
        return principal;
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return orgId;
    }

    private static void validateBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BASE_URL", "Issue tracker baseUrl is required");
        }
        URI parsed;
        try {
            parsed = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BASE_URL", "Invalid issue tracker baseUrl");
        }
        String scheme = parsed.getScheme();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BASE_URL", "Issue tracker baseUrl must use http:// or https:// with a valid host");
        }
    }

    private static String blankToNull(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private record TicketContent(String title, String description) {
    }
}
