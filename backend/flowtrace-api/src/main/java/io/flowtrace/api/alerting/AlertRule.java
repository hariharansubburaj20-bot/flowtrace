package io.flowtrace.api.alerting;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "alert_rules")
public class AlertRule {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "metric_type", nullable = false, length = 40)
    private String metricType;

    @Column(name = "threshold_value", nullable = false)
    private double thresholdValue;

    @Column(name = "window_minutes", nullable = false)
    private int windowMinutes = 5;

    @Column(name = "webhook_url", nullable = false, length = 1024)
    private String webhookUrl;

    @Column(name = "webhook_secret_enc", columnDefinition = "TEXT")
    private String webhookSecretEnc;

    @Column(name = "webhook_format", nullable = false, length = 32)
    private String webhookFormat = "GENERIC";

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "last_triggered_at")
    private Instant lastTriggeredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AlertRule() {
    }

    public AlertRule(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String name,
            String metricType,
            double thresholdValue,
            int windowMinutes,
            String webhookUrl,
            String webhookSecretEnc,
            String webhookFormat,
            boolean enabled) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.name = name;
        this.metricType = metricType;
        this.thresholdValue = thresholdValue;
        this.windowMinutes = windowMinutes;
        this.webhookUrl = webhookUrl;
        this.webhookSecretEnc = webhookSecretEnc;
        this.webhookFormat = webhookFormat;
        this.enabled = enabled;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getName() { return name; }
    public String getMetricType() { return metricType; }
    public double getThresholdValue() { return thresholdValue; }
    public int getWindowMinutes() { return windowMinutes; }
    public String getWebhookUrl() { return webhookUrl; }
    public String getWebhookSecretEnc() { return webhookSecretEnc; }
    public String getWebhookFormat() { return webhookFormat; }
    public boolean isEnabled() { return enabled; }
    public Instant getLastTriggeredAt() { return lastTriggeredAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void update(
            String name,
            String metricType,
            Double thresholdValue,
            Integer windowMinutes,
            String webhookUrl,
            String webhookSecretEnc,
            String webhookFormat,
            Boolean enabled) {
        if (name != null) this.name = name;
        if (metricType != null) this.metricType = metricType;
        if (thresholdValue != null) this.thresholdValue = thresholdValue;
        if (windowMinutes != null) this.windowMinutes = windowMinutes;
        if (webhookUrl != null) this.webhookUrl = webhookUrl;
        if (webhookSecretEnc != null) this.webhookSecretEnc = webhookSecretEnc;
        if (webhookFormat != null) this.webhookFormat = webhookFormat;
        if (enabled != null) this.enabled = enabled;
    }

    public void markTriggered(Instant triggeredAt) {
        this.lastTriggeredAt = triggeredAt;
    }
}
