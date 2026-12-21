package io.flowtrace.api.baseline;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GoldenBaselineRepository extends JpaRepository<GoldenBaseline, UUID> {
    List<GoldenBaseline> findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(UUID organizationId, UUID projectId);

    Optional<GoldenBaseline> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);

    Optional<GoldenBaseline> findFirstByOrganizationIdAndProjectIdAndServiceNameAndOperationNameOrderByCreatedAtDesc(
            UUID organizationId, UUID projectId, String serviceName, String operationName);

    boolean existsByProjectIdAndName(UUID projectId, String name);
}
