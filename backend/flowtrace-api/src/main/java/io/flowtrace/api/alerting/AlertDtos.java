package io.flowtrace.api.alerting;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class AlertDtos {

    private AlertDtos() {
    }

    public enum AlertMetricType {
        ERROR_RATE_PCT,
        P95_LATENCY_MS,
        KAFKA_LAG,
        NEW_ERROR_FINGERPRINT
    }

    public enum WebhookFormat {
        GENERIC,
        SLACK,
        PAGERDUTY
    }

    public record CreateAlertRuleRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull AlertMetricType metricType,
            @NotNull @PositiveOrZero Double thresholdValue,
            @Min(1) Integer windowMinutes,
            @NotBlank @Size(max = 1024) String webhookUrl,
            String webhookSecret,
            WebhookFormat webhookFormat,
            Boolean enabled
    ) {
    }

    public record UpdateAlertRuleRequest(
            @Size(max = 120) String name,
            AlertMetricType metricType,
            @PositiveOrZero Double thresholdValue,
            @Min(1) Integer windowMinutes,
            @Size(max = 1024) String webhookUrl,
            String webhookSecret,
            WebhookFormat webhookFormat,
            Boolean enabled
    ) {
    }

    public record AlertRuleResponse(
            UUID id,
            UUID projectId,
            String name,
            String metricType,
            double thresholdValue,
            int windowMinutes,
            String webhookUrl,
            String webhookFormat,
            boolean enabled,
            Instant lastTriggeredAt,
            Instant createdAt
    ) {
    }

    public record AlertDeliveryResponse(
            UUID id,
            UUID ruleId,
            String status,
            Integer httpStatus,
            String payloadJson,
            String errorMessage,
            Instant deliveredAt
    ) {
    }
}
