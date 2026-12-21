package io.flowtrace.api.observability;

import io.flowtrace.api.observability.ObservabilityDtos.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TraceAssemblyAndQaDiffTest {

    private final ObservabilityService service = new ObservabilityService(null, null);

    @Test
    void shouldAssembleOutOfOrderDuplicateAndMissingParentSpansGracefully() {
        Instant t0 = Instant.parse("2026-12-13T10:00:00Z");
        SpanDetail child = span("e2", "trace-1", "s2", "s1", "trade-service", "POST /trades", "OK", t0.plusMillis(20), 40_000L, null);
        SpanDetail root = span("e1", "trace-1", "s1", null, "api-gateway", "POST /api/trades", "OK", t0, 120_000L, null);
        SpanDetail dupRoot = span("e1-dup", "trace-1", "s1", null, "api-gateway", "POST /api/trades", "OK", t0, 120_000L, null);
        SpanDetail orphan = span("e3", "trace-1", "s3", "missing-parent", "settlement-consumer", "KAFKA_CONSUME trades", "ERROR", t0.plusMillis(80), 30_000L, "Timeout");

        TransactionTraceDetail assembled = service.assembleTrace("trace-1", List.of(child, orphan, root, dupRoot));

        assertThat(assembled.spans()).hasSize(3);
        assertThat(assembled.status()).isEqualTo("ERROR");
        assertThat(assembled.spans().get(0).spanId()).isEqualTo("s1");
        assertThat(assembled.spans().get(0).depth()).isEqualTo(0);
        assertThat(assembled.spans().get(1).spanId()).isEqualTo("s2");
        assertThat(assembled.spans().get(1).depth()).isEqualTo(1);
        assertThat(assembled.spans().get(2).spanId()).isEqualTo("s3");
        assertThat(assembled.spans().get(2).depth()).isEqualTo(0);
        assertThat(assembled.edges()).hasSize(1);
    }

    @Test
    void shouldDetectStatusRegressionAndMissingSpansInQaComparison() {
        Instant t0 = Instant.parse("2026-12-13T10:00:00Z");
        TransactionTraceDetail baseline = service.assembleTrace("t-ok", List.of(
                span("1", "t-ok", "s1", null, "api-gateway", "POST /trades", "OK", t0, 50_000L, null),
                span("2", "t-ok", "s2", "s1", "settlement", "KAFKA_CONSUME", "OK", t0.plusMillis(60), 25_000L, null)
        ));
        TransactionTraceDetail target = service.assembleTrace("t-err", List.of(
                span("3", "t-err", "s1", null, "api-gateway", "POST /trades", "ERROR", t0, 90_000L, "DB Pool Exhausted")
        ));

        QaTraceComparison diff = service.buildQaComparison(baseline, target);

        assertThat(diff.baselineStatus()).isEqualTo("OK");
        assertThat(diff.targetStatus()).isEqualTo("ERROR");
        assertThat(diff.diffs()).anyMatch(d -> d.diffType().equals("STATUS_CHANGED") && "DB Pool Exhausted".equals(d.targetErrorMessage()));
        assertThat(diff.diffs()).anyMatch(d -> d.diffType().equals("MISSING_IN_TARGET") && d.serviceName().equals("settlement"));
        assertThat(service.exportTraceAsCsv(target)).contains("DB Pool Exhausted");
    }

    private static SpanDetail span(
            String eventId, String traceId, String spanId, String parentSpanId,
            String service, String op, String status, Instant start, long durationMicros, String errorMsg) {
        return new SpanDetail(
                eventId, traceId, spanId, parentSpanId, "TXN-1", "CORR-1",
                service, op, "SERVER", "HTTP", status,
                start, start.plusNanos(durationMicros * 1_000L), durationMicros, 0L, 0,
                null, null, null, null, 0,
                errorMsg != null ? "RuntimeException" : null, errorMsg, null, null, Map.of()
        );
    }
}
