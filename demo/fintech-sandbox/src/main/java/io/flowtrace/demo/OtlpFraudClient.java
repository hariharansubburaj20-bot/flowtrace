package io.flowtrace.demo;

import io.flowtrace.sdk.core.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Component
public class OtlpFraudClient {

    private static final Logger log = LoggerFactory.getLogger(OtlpFraudClient.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RestClient plainRestClient = RestClient.create();
    private final String otlpUrl;
    private final String apiKey;

    public OtlpFraudClient(
            @Value("${flowtrace.otlp-url:http://flowtrace-ingestion:8081/v1/otlp/v1/traces}") String otlpUrl,
            @Value("${flowtrace.api-key}") String apiKey) {
        this.otlpUrl = otlpUrl;
        this.apiKey = apiKey;
    }

    public void emitFraudEvaluationSpan(
            TraceContext.SpanContext parentContext,
            long amountCents,
            boolean fraudRejected) {
        try {
            long startNanos = System.currentTimeMillis() * 1_000_000L;
            long durationNanos = (fraudRejected ? 28_000_000L : 14_000_000L);
            long endNanos = startNanos + durationNanos;

            byte[] spanBytes = new byte[8];
            RANDOM.nextBytes(spanBytes);
            String spanId = HexFormat.of().formatHex(spanBytes);

            List<Map<String, Object>> attributes = List.of(
                    attr("http.method", "POST"),
                    attr("http.route", "/internal/fraud/score"),
                    attr("fraud.risk_score", fraudRejected ? "0.97" : "0.08"),
                    attr("fraud.decision", fraudRejected ? "REJECT" : "APPROVE"),
                    attr("payment.amount_cents", String.valueOf(amountCents)),
                    attr("flowtrace.transaction_id", parentContext.transactionId() != null ? parentContext.transactionId() : ""),
                    attr("flowtrace.correlation_id", parentContext.correlationId() != null ? parentContext.correlationId() : ""),
                    attr("card.token", "tok_masked_4242"),
                    attr("secret_key", "sk_live_should_be_masked_by_ingestion")
            );

            Map<String, Object> span = new java.util.LinkedHashMap<>();
            span.put("traceId", parentContext.traceId());
            span.put("spanId", spanId);
            span.put("parentSpanId", parentContext.spanId());
            span.put("name", "POST /internal/fraud/score");
            span.put("kind", 2); // SPAN_KIND_SERVER
            span.put("startTimeUnixNano", String.valueOf(startNanos));
            span.put("endTimeUnixNano", String.valueOf(endNanos));
            span.put("attributes", attributes);
            span.put("status", fraudRejected
                    ? Map.of("code", 2, "message", "High fraud risk score 0.97 exceeds threshold 0.85")
                    : Map.of("code", 1));

            Map<String, Object> payload = Map.of(
                    "resourceSpans", List.of(Map.of(
                            "resource", Map.of(
                                    "attributes", List.of(
                                            attr("service.name", "fraud-service"),
                                            attr("service.version", "v1.9.2")
                                    )
                            ),
                            "scopeSpans", List.of(Map.of(
                                    "scope", Map.of("name", "io.flowtrace.demo.otlp", "version", "1.0.0"),
                                    "spans", List.of(span)
                            ))
                    ))
            );

            plainRestClient.post()
                    .uri(otlpUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-FlowTrace-Key", apiKey)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("OTLP fraud span emission failed: {}", ex.getMessage());
        }
    }

    private static Map<String, Object> attr(String key, String value) {
        return Map.of(
                "key", key,
                "value", Map.of("stringValue", value)
        );
    }
}
