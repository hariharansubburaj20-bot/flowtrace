package io.flowtrace.api.baseline;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "golden_baselines",
        uniqueConstraints = @UniqueConstraint(name = "uq_golden_baseline_name", columnNames = {"project_id", "name"})
)
public class GoldenBaseline {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "service_name", nullable = false, length = 120)
    private String serviceName;

    @Column(name = "operation_name", nullable = false, length = 255)
    private String operationName;

    @Column(name = "baseline_trace_id", nullable = false, length = 64)
    private String baselineTraceId;

    @Column(name = "max_duration_micros")
    private Long maxDurationMicros;

    @Column(name = "p95_threshold_ms")
    private Double p95ThresholdMs;

    @Column(name = "assertions_json", columnDefinition = "TEXT")
    private String assertionsJson;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected GoldenBaseline() {
    }

    public GoldenBaseline(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String name,
            String serviceName,
            String operationName,
            String baselineTraceId,
            Long maxDurationMicros,
            Double p95ThresholdMs,
            String assertionsJson,
            UUID createdBy) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.name = name;
        this.serviceName = serviceName;
        this.operationName = operationName;
        this.baselineTraceId = baselineTraceId;
        this.maxDurationMicros = maxDurationMicros;
        this.p95ThresholdMs = p95ThresholdMs;
        this.assertionsJson = assertionsJson;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getName() { return name; }
    public String getServiceName() { return serviceName; }
    public String getOperationName() { return operationName; }
    public String getBaselineTraceId() { return baselineTraceId; }
    public Long getMaxDurationMicros() { return maxDurationMicros; }
    public Double getP95ThresholdMs() { return p95ThresholdMs; }
    public String getAssertionsJson() { return assertionsJson; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
}
