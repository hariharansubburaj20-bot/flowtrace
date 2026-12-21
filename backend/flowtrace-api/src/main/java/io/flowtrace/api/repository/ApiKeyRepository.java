package io.flowtrace.api.repository;

import io.flowtrace.api.domain.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {
    List<ApiKey> findByOrganizationIdAndProjectId(UUID organizationId, UUID projectId);
    Optional<ApiKey> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);
}
