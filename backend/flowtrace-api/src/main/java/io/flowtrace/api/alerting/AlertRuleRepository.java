package io.flowtrace.api.alerting;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AlertRuleRepository extends JpaRepository<AlertRule, UUID> {
    List<AlertRule> findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(UUID organizationId, UUID projectId);

    Optional<AlertRule> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);

    List<AlertRule> findByEnabledTrue();

    List<AlertRule> findByOrganizationIdAndEnabledTrue(UUID organizationId);
}
