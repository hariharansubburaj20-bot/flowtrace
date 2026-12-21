package io.flowtrace.sdk.kafka;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.SdkEvent;
import io.flowtrace.sdk.core.TraceContext;
import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public class FlowTraceKafkaProducerInterceptor<K, V> implements ProducerInterceptor<K, V> {

    public static final String CONFIG_CLIENT_KEY = "flowtrace.client";

    private FlowTraceClient client;

    @Override
    public void configure(Map<String, ?> configs) {
        Object configured = configs.get(CONFIG_CLIENT_KEY);
        if (configured instanceof FlowTraceClient c) {
            this.client = c;
        }
    }

    @Override
    public ProducerRecord<K, V> onSend(ProducerRecord<K, V> record) {
        TraceContext.SpanContext parent = TraceContext.current();
        TraceContext.SpanContext child = parent != null ? TraceContext.startChild() : TraceContext.startRoot(null, null);

        record.headers().remove(TraceContext.HEADER_TRACEPARENT);
        record.headers().add(TraceContext.HEADER_TRACEPARENT, TraceContext.toTraceparent(child).getBytes(StandardCharsets.UTF_8));
        if (child.transactionId() != null) {
            record.headers().remove(TraceContext.HEADER_TRANSACTION_ID);
            record.headers().add(TraceContext.HEADER_TRANSACTION_ID, child.transactionId().getBytes(StandardCharsets.UTF_8));
        }
        if (child.correlationId() != null) {
            record.headers().remove(TraceContext.HEADER_CORRELATION_ID);
            record.headers().add(TraceContext.HEADER_CORRELATION_ID, child.correlationId().getBytes(StandardCharsets.UTF_8));
        }

        if (client != null) {
            long now = FlowTraceClient.nowMicros();
            client.recordEvent(
                    child,
                    "KAFKA_PRODUCE " + record.topic(),
                    "PRODUCER",
                    "KAFKA",
                    "OK",
                    now,
                    now,
                    new SdkEvent.KafkaMetadata(record.topic(), record.partition(), null, null, 0),
                    null,
                    Map.of("messaging.system", "kafka", "messaging.destination", record.topic())
            );
        }

        if (parent != null) {
            TraceContext.set(parent);
        } else {
            TraceContext.clear();
        }
        return record;
    }

    @Override
    public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
        if (client != null && exception != null) {
            TraceContext.SpanContext ctx = TraceContext.current();
            if (ctx == null) {
                ctx = TraceContext.startRoot(null, null);
            }
            long now = FlowTraceClient.nowMicros();
            String topic = metadata != null ? metadata.topic() : "unknown";
            Integer partition = metadata != null ? metadata.partition() : null;
            client.recordEvent(
                    ctx,
                    "KAFKA_PRODUCE_ACK_FAILED " + topic,
                    "PRODUCER",
                    "KAFKA",
                    "ERROR",
                    now,
                    now,
                    new SdkEvent.KafkaMetadata(topic, partition, null, null, 0),
                    exception,
                    Map.of("messaging.system", "kafka")
            );
        }
    }

    @Override
    public void close() {
        // Lifecycle managed by Spring or caller
    }
}
