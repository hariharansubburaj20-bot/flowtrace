package io.flowtrace.api.repository;

import io.flowtrace.api.domain.UsageRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface UsageRecordRepository extends JpaRepository<UsageRecord, UUID> {
    List<UsageRecord> findByOrganizationIdAndPeriodMonth(UUID organizationId, String periodMonth);
}
