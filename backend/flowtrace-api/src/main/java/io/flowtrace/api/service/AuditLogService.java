package io.flowtrace.api.service;

import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;

    public AuditLogService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional
    public void record(UUID organizationId, UUID actorUserId, String action, String resourceType, String resourceId, String metadataJson) {
        AuditLog entry = new AuditLog(
                UUID.randomUUID(),
                organizationId,
                actorUserId,
                action,
                resourceType,
                resourceId,
                metadataJson
        );
        auditLogRepository.save(entry);
    }
}
