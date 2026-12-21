package io.flowtrace.ingestion.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.util.SqlSanitizer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class OtlpTraceMapper {

    public static final String MASK = "[MASKED]";

    private static final Set<String> SENSITIVE_FRAGMENTS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "authorization",
            "cookie", "apikey", "accesskey", "privatekey",
            "creditcard", "cardnumber", "cvv", "cvc", "ssn", "pan", "pin"
    );

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)[a-z0-9._\\-+/=]+");
    private static final Pattern HEX_TRACE_ID = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern HEX_SPAN_ID = Pattern.compile("^[0-9a-fA-F]{16}$");

    private final ObjectMapper objectMapper;

    public OtlpTraceMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<FlowTraceEvent> fromProtobuf(byte[] payload) throws InvalidProtocolBufferException {
        ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(payload);
        return mapRequest(request);
    }

    public List<FlowTraceEvent> fromJson(String json) throws IOException {
        String normalizedJson = normalizeHexIdsInOtlpJson(json);
        ExportTraceServiceRequest.Builder builder = ExportTraceServiceRequest.newBuilder();
        JsonFormat.parser().ignoringUnknownFields().merge(normalizedJson, builder);
        return mapRequest(builder.build());
    }

    public List<FlowTraceEvent> mapRequest(ExportTraceServiceRequest request) {
        if (request == null || request.getResourceSpansCount() == 0) {
            return List.of();
        }
        List<FlowTraceEvent> events = new ArrayList<>();
        for (ResourceSpans resourceSpans : request.getResourceSpansList()) {
            Map<String, String> resourceAttrs = extractAttributes(
                    resourceSpans.hasResource() ? resourceSpans.getResource().getAttributesList() : List.of()
            );
            String serviceName = nonBlankOrDefault(resourceAttrs.get("service.name"), "unknown-service");

            for (ScopeSpans scopeSpans : resourceSpans.getScopeSpansList()) {
                String scopeName = scopeSpans.hasScope() ? scopeSpans.getScope().getName() : null;
                for (Span span : scopeSpans.getSpansList()) {
                    events.add(mapSpan(span, serviceName, resourceAttrs, scopeName));
                }
            }
        }
        return events;
    }

    private FlowTraceEvent mapSpan(
            Span span,
            String serviceName,
            Map<String, String> resourceAttrs,
            String scopeName) {

        String traceId = toHex(span.getTraceId().toByteArray());
        String spanId = toHex(span.getSpanId().toByteArray());
        String parentSpanId = span.getParentSpanId().isEmpty() ? null : toHex(span.getParentSpanId().toByteArray());

        Map<String, String> mergedAttrs = new HashMap<>(resourceAttrs);
        if (scopeName != null && !scopeName.isBlank()) {
            mergedAttrs.putIfAbsent(FlowTraceConstants.ATTR_TELEMETRY_SDK_NAME, scopeName);
        }
        mergedAttrs.putAll(extractAttributes(span.getAttributesList()));

        if (!mergedAttrs.containsKey(FlowTraceConstants.ATTR_GIT_COMMIT_SHA)
                && mergedAttrs.containsKey("vcs.commit.id")) {
            mergedAttrs.put(FlowTraceConstants.ATTR_GIT_COMMIT_SHA, mergedAttrs.get("vcs.commit.id"));
        }

        String transactionId = firstNonBlank(
                mergedAttrs.get("flowtrace.transaction_id"),
                mergedAttrs.get("transaction.id"),
                mergedAttrs.get("transactionId")
        );
        String correlationId = firstNonBlank(
                mergedAttrs.get("flowtrace.correlation_id"),
                mergedAttrs.get("correlation.id"),
                mergedAttrs.get("correlationId")
        );

        String operationName = nonBlankOrDefault(span.getName(), "unknown-operation");
        String spanKind = mapSpanKind(span.getKind());
        String eventType = inferEventType(mergedAttrs);

        FlowTraceEvent.KafkaMetadata kafkaMetadata = FlowTraceConstants.EVENT_TYPE_KAFKA.equals(eventType)
                ? extractKafkaMetadata(mergedAttrs)
                : null;

        long startMicros = Math.max(0L, span.getStartTimeUnixNano() / 1_000L);
        long endMicros = Math.max(startMicros, span.getEndTimeUnixNano() / 1_000L);
        long durationMicros = Math.max(0L, endMicros - startMicros);

        ExceptionInfo exceptionInfo = extractExceptionInfo(span);
        boolean isError = (span.hasStatus() && span.getStatus().getCode() == Status.StatusCode.STATUS_CODE_ERROR)
                || exceptionInfo != null;

        String status = isError ? FlowTraceConstants.STATUS_ERROR : FlowTraceConstants.STATUS_OK;
        FlowTraceEvent.ErrorDetails errorDetails = null;
        if (isError) {
            String exClass = exceptionInfo != null ? exceptionInfo.exceptionClass() : "OtlpSpanError";
            String exMessage = exceptionInfo != null && exceptionInfo.message() != null
                    ? exceptionInfo.message()
                    : (span.hasStatus() && !span.getStatus().getMessage().isBlank() ? span.getStatus().getMessage() : null);
            String exStack = exceptionInfo != null ? exceptionInfo.stackTrace() : null;
            if (exMessage != null) {
                exMessage = maskBearerTokens(exMessage);
            }
            if (exStack != null) {
                exStack = maskBearerTokens(exStack);
            }
            errorDetails = new FlowTraceEvent.ErrorDetails(exClass, exMessage, exStack, null);
        }

        if (mergedAttrs.containsKey(FlowTraceConstants.ATTR_DB_STATEMENT)) {
            mergedAttrs.put(FlowTraceConstants.ATTR_DB_STATEMENT,
                    SqlSanitizer.sanitize(mergedAttrs.get(FlowTraceConstants.ATTR_DB_STATEMENT)));
        }
        if (mergedAttrs.containsKey("db.query.text")) {
            mergedAttrs.put("db.query.text", SqlSanitizer.sanitize(mergedAttrs.get("db.query.text")));
        }

        Map<String, String> maskedAttrs = maskAttributes(mergedAttrs);

        return new FlowTraceEvent(
                FlowTraceConstants.SCHEMA_VERSION_1_0,
                UUID.randomUUID().toString(),
                traceId,
                spanId,
                parentSpanId,
                transactionId,
                correlationId,
                serviceName,
                operationName,
                spanKind,
                eventType,
                status,
                startMicros,
                endMicros,
                durationMicros,
                kafkaMetadata,
                errorDetails,
                maskedAttrs
        );
    }

    private String normalizeHexIdsInOtlpJson(String json) throws IOException {
        JsonNode root = objectMapper.readTree(json);
        if (root != null) {
            normalizeNode(root);
        }
        return objectMapper.writeValueAsString(root);
    }

    private void normalizeNode(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            convertHexField(obj, "traceId", HEX_TRACE_ID);
            convertHexField(obj, "trace_id", HEX_TRACE_ID);
            convertHexField(obj, "spanId", HEX_SPAN_ID);
            convertHexField(obj, "span_id", HEX_SPAN_ID);
            convertHexField(obj, "parentSpanId", HEX_SPAN_ID);
            convertHexField(obj, "parent_span_id", HEX_SPAN_ID);

            Iterator<Map.Entry<String, JsonNode>> fields = obj.fields();
            while (fields.hasNext()) {
                normalizeNode(fields.next().getValue());
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                normalizeNode(child);
            }
        }
    }

    private static void convertHexField(ObjectNode obj, String fieldName, Pattern hexPattern) {
        JsonNode val = obj.get(fieldName);
        if (val != null && val.isTextual()) {
            String text = val.asText().trim();
            if (hexPattern.matcher(text).matches()) {
                byte[] bytes = HexFormat.of().parseHex(text);
                obj.put(fieldName, Base64.getEncoder().encodeToString(bytes));
            }
        }
    }

    private static Map<String, String> extractAttributes(List<KeyValue> kvs) {
        Map<String, String> attrs = new HashMap<>();
        if (kvs == null) {
            return attrs;
        }
        for (KeyValue kv : kvs) {
            if (kv.getKey() != null && !kv.getKey().isBlank() && kv.hasValue()) {
                String value = anyValueToString(kv.getValue());
                if (value != null) {
                    attrs.put(kv.getKey(), value);
                }
            }
        }
        return attrs;
    }

    private static String anyValueToString(AnyValue value) {
        return switch (value.getValueCase()) {
            case STRING_VALUE -> value.getStringValue();
            case BOOL_VALUE -> String.valueOf(value.getBoolValue());
            case INT_VALUE -> String.valueOf(value.getIntValue());
            case DOUBLE_VALUE -> String.valueOf(value.getDoubleValue());
            case BYTES_VALUE -> HexFormat.of().formatHex(value.getBytesValue().toByteArray());
            case ARRAY_VALUE -> value.getArrayValue().getValuesList().stream()
                    .map(OtlpTraceMapper::anyValueToString)
                    .collect(Collectors.joining(",", "[", "]"));
            case KVLIST_VALUE -> value.getKvlistValue().getValuesList().stream()
                    .map(kv -> kv.getKey() + "=" + anyValueToString(kv.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
            case VALUE_NOT_SET -> null;
        };
    }

    private static String mapSpanKind(Span.SpanKind kind) {
        return switch (kind) {
            case SPAN_KIND_SERVER -> FlowTraceConstants.SPAN_KIND_SERVER;
            case SPAN_KIND_CLIENT -> FlowTraceConstants.SPAN_KIND_CLIENT;
            case SPAN_KIND_PRODUCER -> FlowTraceConstants.SPAN_KIND_PRODUCER;
            case SPAN_KIND_CONSUMER -> FlowTraceConstants.SPAN_KIND_CONSUMER;
            default -> FlowTraceConstants.SPAN_KIND_INTERNAL;
        };
    }

    private static String inferEventType(Map<String, String> attrs) {
        if (attrs.containsKey(FlowTraceConstants.ATTR_DB_SYSTEM)
                || attrs.containsKey(FlowTraceConstants.ATTR_DB_STATEMENT)
                || attrs.containsKey("db.query.text")) {
            return FlowTraceConstants.EVENT_TYPE_DB;
        }
        if (attrs.containsKey("messaging.system")
                || attrs.containsKey("messaging.destination")
                || attrs.containsKey("messaging.destination.name")
                || attrs.containsKey("kafka.topic")) {
            return FlowTraceConstants.EVENT_TYPE_KAFKA;
        }
        if (attrs.containsKey("http.method")
                || attrs.containsKey("http.request.method")
                || attrs.containsKey("http.url")
                || attrs.containsKey("url.full")
                || attrs.containsKey("http.target")
                || attrs.containsKey("url.path")
                || attrs.containsKey("http.route")) {
            return FlowTraceConstants.EVENT_TYPE_HTTP;
        }
        return FlowTraceConstants.EVENT_TYPE_INTERNAL;
    }

    private static FlowTraceEvent.KafkaMetadata extractKafkaMetadata(Map<String, String> attrs) {
        String topic = firstNonBlank(
                attrs.get("messaging.destination.name"),
                attrs.get("messaging.destination"),
                attrs.get("kafka.topic")
        );
        Integer partition = parseIntOrNull(firstNonBlank(
                attrs.get("messaging.kafka.destination.partition"),
                attrs.get("messaging.kafka.partition")
        ));
        Long offset = parseLongOrNull(firstNonBlank(
                attrs.get("messaging.kafka.message.offset"),
                attrs.get("messaging.kafka.offset")
        ));
        String consumerGroup = firstNonBlank(
                attrs.get("messaging.kafka.consumer.group"),
                attrs.get("kafka.consumer.group")
        );
        Integer retryCount = parseIntOrNull(attrs.get("messaging.kafka.retry_count"));

        if (topic == null && partition == null && offset == null && consumerGroup == null && retryCount == null) {
            return null;
        }
        return new FlowTraceEvent.KafkaMetadata(topic, partition, offset, consumerGroup, retryCount);
    }

    private static ExceptionInfo extractExceptionInfo(Span span) {
        for (Span.Event event : span.getEventsList()) {
            Map<String, String> eventAttrs = extractAttributes(event.getAttributesList());
            boolean isExceptionEvent = "exception".equalsIgnoreCase(event.getName())
                    || eventAttrs.containsKey("exception.type")
                    || eventAttrs.containsKey("exception.message")
                    || eventAttrs.containsKey("exception.stacktrace");
            if (isExceptionEvent) {
                return new ExceptionInfo(
                        nonBlankOrDefault(eventAttrs.get("exception.type"), "Exception"),
                        eventAttrs.get("exception.message"),
                        eventAttrs.get("exception.stacktrace")
                );
            }
        }
        return null;
    }

    private static Map<String, String> maskAttributes(Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Map.of();
        }
        Map<String, String> masked = new HashMap<>(attributes.size());
        for (Map.Entry<String, String> entry : attributes.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (isSensitiveKey(key)) {
                masked.put(key, MASK);
            } else if (value != null) {
                masked.put(key, maskBearerTokens(value));
            }
        }
        return masked;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace("-", "");
        for (String fragment : SENSITIVE_FRAGMENTS) {
            if (normalized.contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    private static String maskBearerTokens(String value) {
        return BEARER_PATTERN.matcher(value).replaceAll("$1" + MASK);
    }

    private static String toHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        return HexFormat.of().formatHex(bytes);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    private static Integer parseIntOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Long parseLongOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private record ExceptionInfo(String exceptionClass, String message, String stackTrace) {
    }
}
