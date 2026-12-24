package io.flowtrace.api.story;

import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.story.TransactionStoryDtos.TransactionStoryResponse;
import io.flowtrace.api.story.TransactionStoryDtos.TransactionStoryStep;
import io.flowtrace.common.security.TenantContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class TransactionStoryService {

    private static final double BOTTLENECK_RATIO_THRESHOLD = 0.40;

    private final ProjectRepository projectRepository;
    private final ClickHouseAnalyticsRepository chRepo;
    private final ObservabilityService observabilityService;
    private final TransactionTemplate readOnlyTx;

    @Autowired
    public TransactionStoryService(
            ProjectRepository projectRepository,
            ClickHouseAnalyticsRepository chRepo,
            ObservabilityService observabilityService,
            PlatformTransactionManager transactionManager) {
        this.projectRepository = projectRepository;
        this.chRepo = chRepo;
        this.observabilityService = observabilityService;
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setReadOnly(true);
            this.readOnlyTx = tx;
        } else {
            this.readOnlyTx = null;
        }
    }

    public TransactionStoryService(
            ProjectRepository projectRepository,
            ClickHouseAnalyticsRepository chRepo,
            ObservabilityService observabilityService) {
        this(projectRepository, chRepo, observabilityService, null);
    }

    public TransactionStoryResponse getTransactionStory(UUID projectId, String traceId) {
        UUID orgId = TenantContext.requireOrganizationId();
        boolean exists = readOnlyTx != null
                ? Boolean.TRUE.equals(readOnlyTx.execute(status -> projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent()))
                : projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent();
        if (!exists) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found");
        }

        List<SpanDetail> rawSpans = chRepo.findSpansByTraceId(orgId, projectId, traceId);
        if (rawSpans.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND", "Trace not found");
        }
        return buildStory(traceId, rawSpans);
    }

    public TransactionStoryResponse buildStory(String traceId, List<SpanDetail> rawSpans) {
        if (rawSpans == null || rawSpans.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND", "Trace not found");
        }

        TransactionTraceDetail trace = observabilityService.assembleTrace(traceId, rawSpans);
        List<SpanDetail> spans = trace.spans();
        long totalMicros = trace.totalDurationMicros();
        double totalDurationMs = roundMs(totalMicros);

        // Determine dominant latency bottleneck(s)
        long maxSpanMicros = spans.stream().mapToLong(SpanDetail::durationMicros).max().orElse(0L);
        boolean anyOverThreshold = totalMicros > 0 && spans.stream()
                .anyMatch(s -> s.durationMicros() > totalMicros * BOTTLENECK_RATIO_THRESHOLD);

        List<TransactionStoryStep> steps = new ArrayList<>(spans.size());
        TransactionStoryStep primaryBottleneck = null;
        int errorCount = 0;
        boolean fallbackSlowestMarked = false;

        for (int i = 0; i < spans.size(); i++) {
            SpanDetail span = spans.get(i);
            boolean isError = "ERROR".equalsIgnoreCase(span.status());
            if (isError) {
                errorCount++;
            }

            boolean isBottleneck = false;
            if (anyOverThreshold) {
                isBottleneck = span.durationMicros() > totalMicros * BOTTLENECK_RATIO_THRESHOLD;
            } else if (maxSpanMicros > 0 && !fallbackSlowestMarked && span.durationMicros() == maxSpanMicros) {
                isBottleneck = true;
                fallbackSlowestMarked = true;
            }

            double stepDurationMs = roundMs(span.durationMicros());
            String narrative = buildNarrative(span, stepDurationMs);
            String errorHint = isError ? buildErrorHint(span) : null;

            TransactionStoryStep step = new TransactionStoryStep(
                    i + 1,
                    span.spanId(),
                    span.serviceName(),
                    span.operationName(),
                    span.eventType(),
                    span.status(),
                    stepDurationMs,
                    isBottleneck,
                    narrative,
                    errorHint
            );
            steps.add(step);

            if (isBottleneck && (primaryBottleneck == null || stepDurationMs > primaryBottleneck.durationMs())) {
                primaryBottleneck = step;
            }
        }

        SpanDetail root = spans.getFirst();
        String summary = buildSummary(root, trace.status(), totalDurationMs, steps.size(), errorCount, primaryBottleneck);

        return new TransactionStoryResponse(
                trace.traceId(),
                trace.transactionId(),
                trace.status(),
                totalDurationMs,
                summary,
                steps
        );
    }

    private static String buildSummary(
            SpanDetail root,
            String overallStatus,
            double totalDurationMs,
            int stepCount,
            int errorCount,
            TransactionStoryStep bottleneck) {
        StringBuilder sb = new StringBuilder();
        if ("ERROR".equalsIgnoreCase(overallStatus)) {
            sb.append("Transaction starting at ")
                    .append(root.serviceName())
                    .append(" (")
                    .append(root.operationName())
                    .append(") failed with ")
                    .append(errorCount)
                    .append(errorCount == 1 ? " error" : " errors")
                    .append(" across ")
                    .append(stepCount)
                    .append(stepCount == 1 ? " step" : " steps")
                    .append(" in ")
                    .append(formatMs(totalDurationMs))
                    .append(" ms.");
        } else {
            sb.append("Transaction starting at ")
                    .append(root.serviceName())
                    .append(" (")
                    .append(root.operationName())
                    .append(") completed successfully across ")
                    .append(stepCount)
                    .append(stepCount == 1 ? " step" : " steps")
                    .append(" in ")
                    .append(formatMs(totalDurationMs))
                    .append(" ms.");
        }

        if (bottleneck != null) {
            sb.append(" Primary bottleneck: ")
                    .append(bottleneck.serviceName())
                    .append(" · ")
                    .append(bottleneck.operationName())
                    .append(" (")
                    .append(formatMs(bottleneck.durationMs()))
                    .append(" ms");
            if (totalDurationMs > 0) {
                long pct = Math.min(100L, Math.round((bottleneck.durationMs() / totalDurationMs) * 100.0));
                sb.append(", ").append(pct).append("% of trace");
            }
            sb.append(").");
        }
        return sb.toString();
    }

    private static String buildNarrative(SpanDetail span, double durationMs) {
        Map<String, String> attrs = span.attributes() != null ? span.attributes() : Map.of();
        String eventType = span.eventType() != null ? span.eventType().toUpperCase(Locale.ROOT) : "INTERNAL";
        String spanKind = span.spanKind() != null ? span.spanKind().toUpperCase(Locale.ROOT) : "INTERNAL";
        String statusText = "ERROR".equalsIgnoreCase(span.status()) ? "failed with ERROR" : "succeeded";
        String retrySuffix = buildRetrySuffix(span, attrs);

        return switch (eventType) {
            case "HTTP" -> {
                if ("CLIENT".equals(spanKind)) {
                    yield "%s sent outbound HTTP request '%s' and %s in %s ms%s."
                            .formatted(span.serviceName(), span.operationName(), statusText, formatMs(durationMs), retrySuffix);
                }
                yield "%s handled incoming HTTP request '%s' and %s in %s ms%s."
                        .formatted(span.serviceName(), span.operationName(), statusText, formatMs(durationMs), retrySuffix);
            }
            case "DB", "SQL", "JDBC" -> {
                String dbSystem = attrs.getOrDefault("db.system", "database");
                String dbTable = attrs.get("db.sql.table");
                String dbOp = attrs.get("db.operation");
                String detail = dbOp != null && dbTable != null
                        ? dbOp + " on " + dbTable
                        : span.operationName();
                yield "%s executed %s query (%s) and %s in %s ms%s."
                        .formatted(span.serviceName(), dbSystem, detail, statusText, formatMs(durationMs), retrySuffix);
            }
            case "KAFKA", "MESSAGING" -> {
                String topic = span.kafkaTopic() != null && !span.kafkaTopic().isBlank()
                        ? span.kafkaTopic()
                        : attrs.getOrDefault("messaging.destination.name", "unknown-topic");
                if ("PRODUCER".equals(spanKind)) {
                    yield "%s published a message to Kafka topic '%s' (%s) and %s in %s ms%s."
                            .formatted(span.serviceName(), topic, span.operationName(), statusText, formatMs(durationMs), retrySuffix);
                }
                String groupPart = span.kafkaConsumerGroup() != null && !span.kafkaConsumerGroup().isBlank()
                        ? " in consumer group '" + span.kafkaConsumerGroup() + "'"
                        : "";
                yield "%s consumed a message from Kafka topic '%s'%s (%s) and %s in %s ms%s."
                        .formatted(span.serviceName(), topic, groupPart, span.operationName(), statusText, formatMs(durationMs), retrySuffix);
            }
            case "EXTERNAL" -> "%s invoked external integration '%s' and %s in %s ms%s."
                    .formatted(span.serviceName(), span.operationName(), statusText, formatMs(durationMs), retrySuffix);
            default -> "%s executed internal operation '%s' and %s in %s ms%s."
                    .formatted(span.serviceName(), span.operationName(), statusText, formatMs(durationMs), retrySuffix);
        };
    }

    private static String buildRetrySuffix(SpanDetail span, Map<String, String> attrs) {
        int retries = span.kafkaRetryCount();
        if (retries <= 0 && attrs.containsKey("retry.count")) {
            try {
                retries = Integer.parseInt(attrs.get("retry.count"));
            } catch (NumberFormatException ignored) {
                retries = 0;
            }
        }
        if (retries > 0) {
            return " after " + retries + (retries == 1 ? " retry" : " retries");
        }
        return "";
    }

    private static String buildErrorHint(SpanDetail span) {
        String errClass = span.errorClass() != null ? span.errorClass() : "Error";
        String errMsg = span.errorMessage() != null && !span.errorMessage().isBlank()
                ? span.errorMessage()
                : "No error message captured";
        String lower = (errClass + " " + errMsg).toLowerCase(Locale.ROOT);

        String advice;
        if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("deadline")) {
            advice = "Check downstream latency, timeouts, and circuit-breaker thresholds.";
        } else if (lower.contains("pool") || lower.contains("connection") || lower.contains("refused")) {
            advice = "Verify connection pool capacity and downstream endpoint availability.";
        } else if (lower.contains("sql") || lower.contains("deadlock") || lower.contains("constraint")) {
            advice = "Inspect SQL query plan, database locks, or constraint violations.";
        } else if (lower.contains("kafka") || lower.contains("offset") || lower.contains("broker")) {
            advice = "Check Kafka consumer group health, partition offsets, and DLQ routing.";
        } else {
            advice = "Inspect stack trace and recent deployment releases for " + span.serviceName() + ".";
        }
        return errClass + ": " + errMsg + " — " + advice;
    }

    private static double roundMs(long micros) {
        return Math.round((micros / 1000.0) * 100.0) / 100.0;
    }

    private static String formatMs(double ms) {
        if (ms == Math.rint(ms)) {
            return String.valueOf((long) ms);
        }
        return String.format(Locale.ROOT, "%.2f", ms);
    }
}
