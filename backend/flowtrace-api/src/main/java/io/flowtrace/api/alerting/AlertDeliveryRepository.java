package io.flowtrace.api.alerting;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AlertDeliveryRepository extends JpaRepository<AlertDelivery, UUID> {
    List<AlertDelivery> findTop100ByOrganizationIdAndProjectIdOrderByDeliveredAtDesc(UUID organizationId, UUID projectId);
}
