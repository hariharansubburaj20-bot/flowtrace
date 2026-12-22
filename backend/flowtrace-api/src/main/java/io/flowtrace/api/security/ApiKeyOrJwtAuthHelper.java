package io.flowtrace.api.security;

import io.flowtrace.api.domain.ApiKey;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Component
public class ApiKeyOrJwtAuthHelper {

    public static final String API_KEY_HEADER = "X-FlowTrace-Key";

    private final ProjectRepository projectRepository;
    private final EntityManager entityManager;
    private final RlsContextHelper rlsContextHelper;

    @Autowired
    public ApiKeyOrJwtAuthHelper(
            ProjectRepository projectRepository,
            EntityManager entityManager,
            RlsContextHelper rlsContextHelper) {
        this.projectRepository = projectRepository;
        this.entityManager = entityManager;
        this.rlsContextHelper = rlsContextHelper;
    }

    public ApiKeyOrJwtAuthHelper(ProjectRepository projectRepository, EntityManager entityManager) {
        this(projectRepository, entityManager, null);
    }

    @Transactional(readOnly = true)
    public AuthScope requireProjectAccess(HttpServletRequest request, UUID projectId, Role... allowedJwtRoles) {
        TenantPrincipal principal = TenantContext.get();
        if (principal != null) {
            projectRepository.findByIdAndOrganizationId(projectId, principal.organizationId())
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
            if (allowedJwtRoles != null && allowedJwtRoles.length > 0) {
                boolean allowed = Arrays.stream(allowedJwtRoles).anyMatch(r -> r == principal.role());
                if (!allowed) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions");
                }
            }
            return new AuthScope(principal.organizationId(), projectId, principal.userId(), principal.role(), false);
        }

        String rawKey = extractApiKey(request);
        if (rawKey == null || rawKey.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required (JWT or X-FlowTrace-Key)");
        }

        String hash = sha256Hex(rawKey.trim());
        UUID keyOrgId;
        UUID keyProjectId;

        if (rlsContextHelper != null && rlsContextHelper.isPostgres()) {
            @SuppressWarnings("unchecked")
            List<Object[]> rows = entityManager.createNativeQuery(
                            "SELECT organization_id, project_id FROM public.lookup_api_key_by_hash(:hash)")
                    .setParameter("hash", hash)
                    .getResultList();
            if (rows.isEmpty()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "Invalid or revoked API key");
            }
            Object[] row = rows.getFirst();
            keyOrgId = toUuid(row[0]);
            keyProjectId = toUuid(row[1]);
        } else {
            List<ApiKey> matches = entityManager.createQuery(
                            "SELECT k FROM ApiKey k WHERE k.keyHash = :hash AND k.revokedAt IS NULL", ApiKey.class)
                    .setParameter("hash", hash)
                    .setMaxResults(1)
                    .getResultList();
            if (matches.isEmpty()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_API_KEY", "Invalid or revoked API key");
            }
            ApiKey apiKey = matches.getFirst();
            keyOrgId = apiKey.getOrganizationId();
            keyProjectId = apiKey.getProjectId();
        }

        if (!keyProjectId.equals(projectId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found");
        }

        return new AuthScope(keyOrgId, projectId, null, Role.ENGINEER, true);
    }

    private static UUID toUuid(Object value) {
        return value instanceof UUID uuid ? uuid : UUID.fromString(String.valueOf(value));
    }

    private static String extractApiKey(HttpServletRequest request) {
        String headerKey = request.getHeader(API_KEY_HEADER);
        if (headerKey != null && !headerKey.isBlank()) {
            return headerKey;
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith("Bearer ft_")) {
            return authHeader.substring(7).trim();
        }
        return null;
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record AuthScope(
            UUID organizationId,
            UUID projectId,
            UUID userId,
            Role role,
            boolean apiKeyAuth
    ) {
    }
}
