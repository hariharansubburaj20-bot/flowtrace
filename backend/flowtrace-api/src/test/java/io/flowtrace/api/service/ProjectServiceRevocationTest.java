package io.flowtrace.api.service;

import io.flowtrace.api.domain.ApiKey;
import io.flowtrace.api.repository.ApiKeyRepository;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectServiceRevocationTest {

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void evictsApiKeyCacheEntryOnlyAfterTransactionCommit() {
        UUID orgId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID keyId = UUID.randomUUID();
        String keyHash = "a".repeat(64);

        ApiKey apiKey = new ApiKey(keyId, orgId, projectId, "ci-key", "ft_live_abcd", keyHash);
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        ApiKeyRepository apiKeyRepo = mock(ApiKeyRepository.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);

        when(apiKeyRepo.findByIdAndOrganizationIdAndProjectId(keyId, orgId, projectId))
                .thenReturn(Optional.of(apiKey));
        when(apiKeyRepo.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantContext.set(new TenantPrincipal(UUID.randomUUID(), orgId, "admin@acme.io", Role.OWNER));
        ProjectService service = new ProjectService(projectRepo, apiKeyRepo, auditLogService, redis);

        TransactionSynchronizationManager.initSynchronization();
        service.revokeApiKey(projectId, keyId);

        // Must NOT evict before DB commit
        verify(redis, never()).delete(any(String.class));

        // Simulate commit
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }

        verify(redis).delete(ProjectService.API_KEY_REDIS_PREFIX + keyHash);
    }

    @Test
    void ignoresRedisFailureWithoutFailingRevoke() {
        UUID orgId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID keyId = UUID.randomUUID();
        String keyHash = "b".repeat(64);

        ApiKey apiKey = new ApiKey(keyId, orgId, projectId, "ci-key", "ft_live_wxyz", keyHash);
        ProjectRepository projectRepo = mock(ProjectRepository.class);
        ApiKeyRepository apiKeyRepo = mock(ApiKeyRepository.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);

        when(apiKeyRepo.findByIdAndOrganizationIdAndProjectId(keyId, orgId, projectId))
                .thenReturn(Optional.of(apiKey));
        when(apiKeyRepo.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));
        when(redis.delete(ProjectService.API_KEY_REDIS_PREFIX + keyHash))
                .thenThrow(new RuntimeException("Redis unreachable"));

        TenantContext.set(new TenantPrincipal(UUID.randomUUID(), orgId, "admin@acme.io", Role.ADMIN));
        ProjectService service = new ProjectService(projectRepo, apiKeyRepo, auditLogService, redis);

        service.revokeApiKey(projectId, keyId);

        verify(apiKeyRepo).save(apiKey);
        verify(redis).delete(ProjectService.API_KEY_REDIS_PREFIX + keyHash);
    }
}
