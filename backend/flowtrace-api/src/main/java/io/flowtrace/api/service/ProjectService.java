package io.flowtrace.api.service;

import io.flowtrace.api.domain.ApiKey;
import io.flowtrace.api.domain.Project;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ApiKeyRepository;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ProjectRepository projectRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final AuditLogService auditLogService;

    public ProjectService(
            ProjectRepository projectRepository,
            ApiKeyRepository apiKeyRepository,
            AuditLogService auditLogService) {
        this.projectRepository = projectRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public List<Project> listProjects() {
        UUID orgId = TenantContext.requireOrganizationId();
        return projectRepository.findByOrganizationId(orgId);
    }

    @Transactional
    public Project createProject(String name, String environment, int retentionDays) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canManageOrganization()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER or ADMIN can create projects");
        }
        UUID orgId = principal.organizationId();
        if (projectRepository.existsByOrganizationIdAndName(orgId, name.trim())) {
            throw new ApiException(HttpStatus.CONFLICT, "PROJECT_EXISTS", "A project with this name already exists");
        }
        Project saved = projectRepository.save(new Project(
                UUID.randomUUID(),
                orgId,
                name.trim(),
                environment.trim().toUpperCase(),
                retentionDays
        ));
        auditLogService.record(orgId, principal.userId(), "PROJECT_CREATED", "PROJECT", saved.getId().toString(), null);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<ApiKey> listApiKeys(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return apiKeyRepository.findByOrganizationIdAndProjectId(orgId, projectId);
    }

    @Transactional
    public GeneratedApiKey createApiKey(UUID projectId, String name) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to create API keys");
        }
        UUID orgId = principal.organizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));

        byte[] randomBytes = new byte[24];
        SECURE_RANDOM.nextBytes(randomBytes);
        String plaintext = "ft_live_" + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String prefix = plaintext.substring(0, 14);
        String hash = sha256Hex(plaintext);

        ApiKey saved = apiKeyRepository.save(new ApiKey(
                UUID.randomUUID(),
                orgId,
                projectId,
                name.trim(),
                prefix,
                hash
        ));
        auditLogService.record(orgId, principal.userId(), "API_KEY_CREATED", "API_KEY", saved.getId().toString(), null);
        return new GeneratedApiKey(saved.getId(), saved.getName(), prefix, plaintext, saved.getCreatedAt().toString());
    }

    @Transactional
    public void revokeApiKey(UUID projectId, UUID keyId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canManageOrganization()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER or ADMIN can revoke API keys");
        }
        UUID orgId = principal.organizationId();
        ApiKey key = apiKeyRepository.findByIdAndOrganizationIdAndProjectId(keyId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "API_KEY_NOT_FOUND", "API key not found"));
        key.revoke();
        apiKeyRepository.save(key);
        auditLogService.record(orgId, principal.userId(), "API_KEY_REVOKED", "API_KEY", keyId.toString(), null);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public record GeneratedApiKey(
            UUID id,
            String name,
            String keyPrefix,
            String plaintextKey,
            String createdAt
    ) {
    }
}
