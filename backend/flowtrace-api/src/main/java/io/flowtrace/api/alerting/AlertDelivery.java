package io.flowtrace.api.alerting;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "alert_deliveries")
public class AlertDelivery {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "rule_id", nullable = false)
    private UUID ruleId;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "delivered_at", nullable = false)
    private Instant deliveredAt;

    protected AlertDelivery() {
    }

    public AlertDelivery(
            UUID id,
            UUID organizationId,
            UUID projectId,
            UUID ruleId,
            String status,
            Integer httpStatus,
            String payloadJson,
            String errorMessage) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.ruleId = ruleId;
        this.status = status;
        this.httpStatus = httpStatus;
        this.payloadJson = payloadJson;
        this.errorMessage = errorMessage;
        this.deliveredAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public UUID getRuleId() { return ruleId; }
    public String getStatus() { return status; }
    public Integer getHttpStatus() { return httpStatus; }
    public String getPayloadJson() { return payloadJson; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getDeliveredAt() { return deliveredAt; }
}
