package io.flowtrace.api.tickets;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IssueTrackerConfigRepository extends JpaRepository<IssueTrackerConfig, UUID> {

    List<IssueTrackerConfig> findByOrganizationIdAndProjectIdOrderByCreatedAtAsc(UUID organizationId, UUID projectId);

    Optional<IssueTrackerConfig> findByOrganizationIdAndProjectIdAndProvider(
            UUID organizationId,
            UUID projectId,
            IssueTrackerProvider provider);
}
