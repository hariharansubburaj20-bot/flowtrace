package io.flowtrace.sdk.core;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

public final class TraceContext {

    public static final String HEADER_TRACEPARENT = "traceparent";
    public static final String HEADER_TRANSACTION_ID = "X-FlowTrace-Transaction-Id";
    public static final String HEADER_CORRELATION_ID = "X-FlowTrace-Correlation-Id";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TRACEPARENT_PATTERN = Pattern.compile("^00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$");

    private static final ThreadLocal<SpanContext> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    public static SpanContext current() {
        return CURRENT.get();
    }

    public static void set(SpanContext context) {
        CURRENT.set(context);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static SpanContext startRoot(String transactionId, String correlationId) {
        SpanContext ctx = new SpanContext(newTraceId(), newSpanId(), null, transactionId, correlationId);
        CURRENT.set(ctx);
        return ctx;
    }

    public static SpanContext startChild() {
        SpanContext parent = CURRENT.get();
        if (parent == null) {
            return startRoot(null, null);
        }
        SpanContext child = new SpanContext(
                parent.traceId(),
                newSpanId(),
                parent.spanId(),
                parent.transactionId(),
                parent.correlationId()
        );
        CURRENT.set(child);
        return child;
    }

    public static SpanContext fromIncomingHeaders(String traceparent, String transactionId, String correlationId) {
        if (traceparent != null) {
            var matcher = TRACEPARENT_PATTERN.matcher(traceparent.trim().toLowerCase());
            if (matcher.matches()) {
                String traceId = matcher.group(1);
                String parentSpanId = matcher.group(2);
                SpanContext ctx = new SpanContext(traceId, newSpanId(), parentSpanId, transactionId, correlationId);
                CURRENT.set(ctx);
                return ctx;
            }
        }
        return startRoot(transactionId, correlationId);
    }

    public static String toTraceparent(SpanContext ctx) {
        return "00-" + ctx.traceId() + "-" + ctx.spanId() + "-01";
    }

    public static String newTraceId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String newSpanId() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public record SpanContext(
            String traceId,
            String spanId,
            String parentSpanId,
            String transactionId,
            String correlationId
    ) {
    }
}
