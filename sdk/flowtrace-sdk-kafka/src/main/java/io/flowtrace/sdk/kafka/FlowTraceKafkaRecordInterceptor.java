package io.flowtrace.sdk.kafka;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.SdkEvent;
import io.flowtrace.sdk.core.TraceContext;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.listener.RecordInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public class FlowTraceKafkaRecordInterceptor<K, V> implements RecordInterceptor<K, V> {

    private static final String HEADER_RETRY_COUNT = "X-FlowTrace-Retry-Count";
    private final FlowTraceClient client;
    private final ThreadLocal<Long> startMicrosHolder = new ThreadLocal<>();

    public FlowTraceKafkaRecordInterceptor(FlowTraceClient client) {
        this.client = client;
    }

    @Override
    public ConsumerRecord<K, V> intercept(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        String traceparent = headerValue(record, TraceContext.HEADER_TRACEPARENT);
        String transactionId = headerValue(record, TraceContext.HEADER_TRANSACTION_ID);
        String correlationId = headerValue(record, TraceContext.HEADER_CORRELATION_ID);

        TraceContext.fromIncomingHeaders(traceparent, transactionId, correlationId);
        startMicrosHolder.set(FlowTraceClient.nowMicros());
        return record;
    }

    @Override
    public void success(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        finish(record, consumer, null);
    }

    @Override
    public void failure(ConsumerRecord<K, V> record, Exception exception, Consumer<K, V> consumer) {
        finish(record, consumer, exception);
    }

    private void finish(ConsumerRecord<K, V> record, Consumer<K, V> consumer, Exception exception) {
        try {
            TraceContext.SpanContext ctx = TraceContext.current();
            if (ctx == null) {
                return;
            }
            long start = startMicrosHolder.get() != null ? startMicrosHolder.get() : FlowTraceClient.nowMicros();
            long end = FlowTraceClient.nowMicros();
            String groupId = consumer != null && consumer.groupMetadata() != null
                    ? consumer.groupMetadata().groupId()
                    : "unknown-group";
            int retryCount = parseRetryCount(headerValue(record, HEADER_RETRY_COUNT));

            client.recordEvent(
                    ctx,
                    "KAFKA_CONSUME " + record.topic(),
                    "CONSUMER",
                    "KAFKA",
                    exception == null ? "OK" : "ERROR",
                    start,
                    end,
                    new SdkEvent.KafkaMetadata(record.topic(), record.partition(), record.offset(), groupId, retryCount),
                    exception,
                    Map.of(
                            "messaging.system", "kafka",
                            "messaging.destination", record.topic(),
                            "messaging.kafka.partition", String.valueOf(record.partition()),
                            "messaging.kafka.offset", String.valueOf(record.offset())
                    )
            );
        } finally {
            startMicrosHolder.remove();
            TraceContext.clear();
        }
    }

    private static String headerValue(ConsumerRecord<?, ?> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header != null && header.value() != null
                ? new String(header.value(), StandardCharsets.UTF_8)
                : null;
    }

    private static int parseRetryCount(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
