package io.flowtrace.demo;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.TraceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@RestController
public class CheckoutController {

    private final LedgerRepository ledgerRepository;
    private final OtlpFraudClient otlpFraudClient;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final FlowTraceClient flowTraceClient;
    private final String ingestionUrl;
    private final String apiKey;
    private final RestClient plainRestClient = RestClient.create();

    public CheckoutController(
            LedgerRepository ledgerRepository,
            OtlpFraudClient otlpFraudClient,
            KafkaTemplate<String, String> kafkaTemplate,
            FlowTraceClient flowTraceClient,
            @Value("${flowtrace.ingestion-url:http://flowtrace-ingestion:8081/v1/ingest/events/batch}") String ingestionUrl,
            @Value("${flowtrace.api-key}") String apiKey) {
        this.ledgerRepository = ledgerRepository;
        this.otlpFraudClient = otlpFraudClient;
        this.kafkaTemplate = kafkaTemplate;
        this.flowTraceClient = flowTraceClient;
        this.ingestionUrl = ingestionUrl;
        this.apiKey = apiKey;
    }

    @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
    public String landingPage() {
        return """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8" />
                  <title>FlowTrace FinTech Sandbox</title>
                  <style>
                    body { font-family: system-ui, sans-serif; background: #0f172a; color: #e2e8f0; margin: 0; padding: 2rem; }
                    .card { max-width: 760px; margin: 0 auto; background: #1e293b; border: 1px solid #334155; border-radius: 12px; padding: 1.75rem; }
                    h1 { margin-top: 0; color: #38bdf8; }
                    .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 0.75rem; margin: 1.25rem 0; }
                    button { cursor: pointer; border: 0; border-radius: 8px; padding: 0.75rem 1rem; font-weight: 600; color: #0f172a; background: #38bdf8; }
                    button.warn { background: #fbbf24; }
                    button.err { background: #f87171; }
                    button.dlq { background: #c084fc; }
                    pre { background: #020617; padding: 1rem; border-radius: 8px; overflow-x: auto; font-size: 0.85rem; }
                    a { color: #38bdf8; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>FlowTrace FinTech Microservices Sandbox</h1>
                    <p>Simulates <code>checkout-api</code> &rarr; <code>fraud-service</code> (OTLP/HTTP) &rarr; <code>ledger-db</code> (H2 JDBC) &rarr; Kafka <code>fintech.payments</code> &rarr; <code>settlement-worker</code>.</p>
                    <p>Open FlowTrace UI: <a href="http://localhost" target="_blank">http://localhost</a> (demo@fintech-sandbox.local / DemoPass123!)</p>
                    <div class="grid">
                      <button onclick="trigger('/demo/trigger/checkout')">Trigger Checkout</button>
                      <button class="warn" onclick="trigger('/demo/trigger/slow-db')">Trigger Slow DB</button>
                      <button class="err" onclick="trigger('/demo/trigger/fraud-error')">Trigger Fraud Error</button>
                      <button class="dlq" onclick="trigger('/demo/trigger/dlq-poison')">Inject DLQ Poison</button>
                    </div>
                    <pre id="out">Click any scenario above to generate a live distributed trace...</pre>
                  </div>
                  <script>
                    async function trigger(path) {
                      const out = document.getElementById('out');
                      out.textContent = 'Running ' + path + '...';
                      const res = await fetch(path, { method: 'POST' });
                      const txt = await res.text();
                      out.textContent = 'HTTP ' + res.status + '\\n' + txt;
                    }
                  </script>
                </body>
                </html>
                """;
    }

    @PostMapping("/demo/trigger/checkout")
    public ResponseEntity<Map<String, Object>> triggerCheckout() {
        return ResponseEntity.ok(executeCheckout(false, false));
    }

    @PostMapping("/demo/trigger/slow-db")
    public ResponseEntity<Map<String, Object>> triggerSlowDb() {
        return ResponseEntity.ok(executeCheckout(true, false));
    }

    @PostMapping("/demo/trigger/fraud-error")
    public ResponseEntity<Map<String, Object>> triggerFraudError() {
        try {
            executeCheckout(false, true);
            return ResponseEntity.ok(Map.of("status", "UNEXPECTED_OK"));
        } catch (FraudEvaluationException ex) {
            TraceContext.SpanContext ctx = TraceContext.current();
            if (ctx != null) {
                long now = FlowTraceClient.nowMicros();
                flowTraceClient.recordEvent(
                        TraceContext.startChild(),
                        "fraud-service.evaluateRisk",
                        "CLIENT",
                        "INTERNAL",
                        "ERROR",
                        now - 15000L,
                        now,
                        null,
                        ex,
                        Map.of("fraud.decision", "REJECT", "fraud.risk_score", "0.97")
                );
                TraceContext.set(ctx);
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                    "status", "ERROR",
                    "error", ex.getMessage(),
                    "traceId", ctx != null ? ctx.traceId() : "",
                    "transactionId", ctx != null && ctx.transactionId() != null ? ctx.transactionId() : ""
            ));
        }
    }

    @PostMapping("/demo/trigger/dlq-poison")
    public ResponseEntity<Map<String, Object>> triggerDlqPoison() {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String spanId = traceId.substring(0, 16);
        long nowMicros = FlowTraceClient.nowMicros();

        // schemaVersion "0.9" triggers IngestionService schema validation -> routes valid DlqEnvelope to flowtrace.events.dlq
        // so DlqService can inspect & auditable-replay it back into ClickHouse!
        Map<String, Object> poisonEvent = Map.ofEntries(
                Map.entry("schemaVersion", "0.9"),
                Map.entry("eventId", "evt-dlq-" + UUID.randomUUID().toString().substring(0, 8)),
                Map.entry("traceId", traceId),
                Map.entry("spanId", spanId),
                Map.entry("transactionId", "TXN-DLQ-" + traceId.substring(0, 6)),
                Map.entry("correlationId", "CORR-DLQ-" + traceId.substring(0, 6)),
                Map.entry("serviceName", "checkout-api"),
                Map.entry("operationName", "POST /api/v1/checkout/poison"),
                Map.entry("spanKind", "SERVER"),
                Map.entry("eventType", "HTTP"),
                Map.entry("status", "OK"),
                Map.entry("startTimeMicros", nowMicros),
                Map.entry("endTimeMicros", nowMicros + 22000L),
                Map.entry("durationMicros", 22000L),
                Map.entry("attributes", Map.of("demo.dlq", "true", "http.method", "POST"))
        );
        Map<String, Object> poisonBatch = Map.of("events", List.of(poisonEvent));

        String resp = plainRestClient.post()
                .uri(ingestionUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-FlowTrace-Key", apiKey)
                .body(poisonBatch)
                .retrieve()
                .body(String.class);

        return ResponseEntity.accepted().body(Map.of(
                "status", "DLQ_INJECTED",
                "traceId", traceId,
                "ingestionResponse", resp != null ? resp : ""
        ));
    }

    private Map<String, Object> executeCheckout(boolean slowDb, boolean fraudReject) {
        TraceContext.SpanContext ctx = TraceContext.current();
        if (ctx == null) {
            ctx = TraceContext.startRoot("TXN-" + shortId(), "CORR-" + shortId());
        }
        String txnId = ctx.transactionId() != null ? ctx.transactionId() : "TXN-" + shortId();
        long amountCents = ThreadLocalRandom.current().nextLong(1500, 95000);

        // 1. Call Fraud Service (emits OTLP/HTTP span under same traceId)
        otlpFraudClient.emitFraudEvaluationSpan(ctx, amountCents, fraudReject);
        if (fraudReject) {
            throw new FraudEvaluationException("Payment rejected by fraud-service (riskScore=0.97, txn=" + txnId + ")");
        }

        // 2. Execute JDBC queries on H2 ledger-db (captured by FlowTraceDataSourceBeanPostProcessor)
        Long balance = ledgerRepository.findBalance("acct-buyer-042");
        if (slowDb) {
            long dbStart = FlowTraceClient.nowMicros();
            try {
                Thread.sleep(320L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            flowTraceClient.recordDbSpan(
                    ctx,
                    "h2",
                    "SELECT * FROM ledger_entries WHERE account_id = 'acct-buyer-042' FOR UPDATE",
                    "SELECT",
                    "ledger_entries",
                    dbStart,
                    FlowTraceClient.nowMicros(),
                    null,
                    Map.of("db.slow_query", "true")
            );
        }
        ledgerRepository.debitAndRecordEntry("acct-buyer-042", txnId, amountCents, "AUTHORIZED");

        // 3. Publish payment event to Kafka (FlowTraceKafkaProducerInterceptor injects traceparent)
        String eventJson = String.format(
                "{\"transactionId\":\"%s\",\"accountId\":\"acct-buyer-042\",\"amountCents\":%d,\"timestamp\":\"%s\"}",
                txnId, amountCents, Instant.now());
        kafkaTemplate.send(SandboxConfig.PAYMENTS_TOPIC, txnId, eventJson);

        return Map.of(
                "status", "AUTHORIZED",
                "traceId", ctx.traceId(),
                "transactionId", txnId,
                "amountCents", amountCents,
                "remainingBalanceCents", balance != null ? balance - amountCents : 0
        );
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    public static class FraudEvaluationException extends RuntimeException {
        public FraudEvaluationException(String message) {
            super(message);
        }
    }
}
