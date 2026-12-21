package io.flowtrace.sdk.core;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public class FlowTraceClient implements AutoCloseable {

    private final FlowTraceConfig config;
    private final SensitiveDataMasker masker;
    private final AsyncEventDispatcher dispatcher;

    public FlowTraceClient(FlowTraceConfig config) {
        this.config = config;
        this.masker = new SensitiveDataMasker(config.customMaskedKeys());
        this.dispatcher = new AsyncEventDispatcher(config);
    }

    public FlowTraceConfig getConfig() {
        return config;
    }

    public SensitiveDataMasker getMasker() {
        return masker;
    }

    public void recordEvent(
            TraceContext.SpanContext ctx,
            String operationName,
            String spanKind,
            String eventType,
            String status,
            long startTimeMicros,
            long endTimeMicros,
            SdkEvent.KafkaMetadata kafkaMetadata,
            Throwable error,
            Map<String, String> attributes) {

        boolean isError = error != null || "ERROR".equalsIgnoreCase(status);
        if (!shouldSample(isError)) {
            return;
        }

        long durationMicros = Math.max(0L, endTimeMicros - startTimeMicros);
        SdkEvent.ErrorDetails errorDetails = error != null ? toErrorDetails(error) : null;

        Map<String, String> enrichedAttributes = new HashMap<>();
        if (attributes != null && !attributes.isEmpty()) {
            enrichedAttributes.putAll(attributes);
        }
        if (config.serviceVersion() != null && !config.serviceVersion().isBlank()) {
            enrichedAttributes.putIfAbsent("service.version", config.serviceVersion());
        }
        if (config.gitCommitSha() != null && !config.gitCommitSha().isBlank()) {
            enrichedAttributes.putIfAbsent("git.commit.sha", config.gitCommitSha());
        }

        Map<String, String> maskedAttributes = masker.maskAttributes(enrichedAttributes);

        SdkEvent event = new SdkEvent(
                "1.0",
                UUID.randomUUID().toString(),
                ctx.traceId(),
                ctx.spanId(),
                ctx.parentSpanId(),
                ctx.transactionId(),
                ctx.correlationId(),
                config.serviceName(),
                operationName,
                spanKind,
                eventType,
                isError ? "ERROR" : status,
                startTimeMicros,
                endTimeMicros,
                durationMicros,
                kafkaMetadata,
                errorDetails,
                maskedAttributes
        );
        dispatcher.enqueue(event);
    }

    public void recordDbSpan(
            TraceContext.SpanContext ctx,
            String dbSystem,
            String rawSql,
            String dbOperation,
            String dbTable,
            long startTimeMicros,
            long endTimeMicros,
            Throwable error,
            Map<String, String> extraAttributes) {

        String sanitizedSql = SqlParameterMasker.sanitize(rawSql);
        String resolvedOp = (dbOperation != null && !dbOperation.isBlank())
                ? dbOperation
                : SqlParameterMasker.extractOperation(rawSql);
        String resolvedTable = (dbTable != null && !dbTable.isBlank())
                ? dbTable
                : SqlParameterMasker.extractTable(rawSql);

        String operationName;
        if (resolvedOp != null && resolvedTable != null) {
            operationName = resolvedOp + " " + resolvedTable;
        } else if (resolvedOp != null) {
            operationName = resolvedOp;
        } else {
            operationName = "DB";
        }

        Map<String, String> attrs = new HashMap<>();
        if (extraAttributes != null && !extraAttributes.isEmpty()) {
            attrs.putAll(extraAttributes);
        }
        attrs.put("db.system", (dbSystem != null && !dbSystem.isBlank()) ? dbSystem : "jdbc");
        if (sanitizedSql != null && !sanitizedSql.isBlank()) {
            attrs.put("db.statement", sanitizedSql);
        }
        if (resolvedOp != null && !resolvedOp.isBlank()) {
            attrs.put("db.operation", resolvedOp);
        }
        if (resolvedTable != null && !resolvedTable.isBlank()) {
            attrs.put("db.sql.table", resolvedTable);
        }

        recordEvent(
                ctx,
                operationName,
                "CLIENT",
                "DB",
                error != null ? "ERROR" : "OK",
                startTimeMicros,
                endTimeMicros,
                null,
                error,
                attrs
        );
    }

    public static long nowMicros() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000L + (now.getNano() / 1_000L);
    }

    private boolean shouldSample(boolean isError) {
        if (isError && config.alwaysSampleErrors()) {
            return true;
        }
        if (config.sampleRate() >= 1.0) {
            return true;
        }
        if (config.sampleRate() <= 0.0) {
            return false;
        }
        return ThreadLocalRandom.current().nextDouble() < config.sampleRate();
    }

    private static SdkEvent.ErrorDetails toErrorDetails(Throwable error) {
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        String stack = sw.toString();
        if (stack.length() > 8192) {
            stack = stack.substring(0, 8192);
        }
        return new SdkEvent.ErrorDetails(
                error.getClass().getName(),
                error.getMessage(),
                stack,
                null
        );
    }

    @Override
    public void close() {
        dispatcher.close();
    }
}
