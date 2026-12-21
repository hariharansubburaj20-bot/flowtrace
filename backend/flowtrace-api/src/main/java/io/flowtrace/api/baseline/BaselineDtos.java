package io.flowtrace.api.baseline;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class BaselineDtos {

    private BaselineDtos() {
    }

    public enum AssertionType {
        SPAN_EXISTS,
        STATUS_EQUALS,
        MAX_DURATION_MS,
        ATTR_EXISTS,
        ATTR_EQUALS,
        ATTR_REGEX
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QaAssertionRule(
            AssertionType type,
            String serviceName,
            String operationName,
            String expected,
            Double maxDurationMs,
            String attributeKey
    ) {
    }

    public record CreateBaselineRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 120) String serviceName,
            @NotBlank @Size(max = 255) String operationName,
            @NotBlank @Size(max = 64) String baselineTraceId,
            @PositiveOrZero Long maxDurationMicros,
            @PositiveOrZero Double p95ThresholdMs,
            @Valid List<QaAssertionRule> assertions
    ) {
    }

    public record GoldenBaselineResponse(
            UUID id,
            UUID projectId,
            String name,
            String serviceName,
            String operationName,
            String baselineTraceId,
            Long maxDurationMicros,
            Double p95ThresholdMs,
            List<QaAssertionRule> assertions,
            Instant createdAt
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RegressionGateRequest(
            UUID baselineId,
            String targetTraceId,
            String serviceName,
            String operationName,
            Boolean failOnRegression
    ) {
    }

    public record AssertionEvaluationResult(
            QaAssertionRule rule,
            boolean passed,
            String message
    ) {
    }

    public record RegressionGateResult(
            boolean passed,
            UUID baselineId,
            String targetTraceId,
            List<String> violations,
            List<AssertionEvaluationResult> assertionResults
    ) {
    }
}
