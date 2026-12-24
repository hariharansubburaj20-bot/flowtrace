package io.flowtrace.api.controller;

import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.domain.UsageRecord;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.AuditLogRepository;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.UsageRecordRepository;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/enterprise")
@Transactional(readOnly = true)
public class EnterpriseController {

    private final AuditLogRepository auditLogRepository;
    private final UsageRecordRepository usageRecordRepository;
    private final OrganizationRepository organizationRepository;

    public EnterpriseController(
            AuditLogRepository auditLogRepository,
            UsageRecordRepository usageRecordRepository,
            OrganizationRepository organizationRepository) {
        this.auditLogRepository = auditLogRepository;
        this.usageRecordRepository = usageRecordRepository;
        this.organizationRepository = organizationRepository;
    }

    @GetMapping("/audit-logs")
    public ResponseEntity<Page<AuditLog>> listAuditLogs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canManageOrganization()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER or ADMIN can view audit logs");
        }
        return ResponseEntity.ok(auditLogRepository.findByOrganizationIdOrderByCreatedAtDesc(
                principal.organizationId(), PageRequest.of(Math.max(page, 0), Math.min(size, 100))));
    }

    @GetMapping("/usage")
    public ResponseEntity<UsageSummary> getUsage(@RequestParam(required = false) String month) {
        UUID orgId = TenantContext.requireOrganizationId();
        String period = (month != null && !month.isBlank()) ? month : YearMonth.now().toString();
        Organization org = organizationRepository.findById(orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));

        List<UsageRecord> records = usageRecordRepository.findByOrganizationIdAndPeriodMonth(orgId, period);
        long totalEvents = records.stream().mapToLong(UsageRecord::getEventCount).sum();
        double utilization = org.getMonthlyEventQuota() > 0
                ? (totalEvents * 100.0) / org.getMonthlyEventQuota()
                : 0.0;

        return ResponseEntity.ok(new UsageSummary(
                org.getName(),
                org.getPlanTier(),
                period,
                totalEvents,
                org.getMonthlyEventQuota(),
                utilization,
                records
        ));
    }

    public record UsageSummary(
            String organizationName,
            String planTier,
            String periodMonth,
            long totalEvents,
            long monthlyEventQuota,
            double utilizationPercent,
            List<UsageRecord> byProject
    ) {
    }
}
