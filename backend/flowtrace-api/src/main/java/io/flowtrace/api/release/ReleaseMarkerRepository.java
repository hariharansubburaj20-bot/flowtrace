package io.flowtrace.api.release;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReleaseMarkerRepository extends JpaRepository<ReleaseMarker, UUID> {
    List<ReleaseMarker> findByOrganizationIdAndProjectIdOrderByDeployedAtDesc(UUID organizationId, UUID projectId);

    Optional<ReleaseMarker> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);
}
