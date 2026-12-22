package io.flowtrace.ingestion.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.protobuf.ByteString;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.ingestion.service.ApiKeyAuthService;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import io.flowtrace.ingestion.service.IngestionService;
import io.flowtrace.ingestion.service.OtlpTraceMapper;
import io.flowtrace.ingestion.service.RateLimiterService;
import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OtlpIngestionControllerTest {

    private ApiKeyAuthService apiKeyAuthService;
    private RateLimiterService rateLimiterService;
    private KafkaTemplate<String, String> kafkaTemplate;
    private ObjectMapper objectMapper;
    private MockMvc mockMvc;

    private final TenantKeyContext tenant = new TenantKeyContext(UUID.randomUUID(), UUID.randomUUID());

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        apiKeyAuthService = mock(ApiKeyAuthService.class);
        rateLimiterService = mock(RateLimiterService.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

        IngestionService ingestionService = new IngestionService(
                kafkaTemplate,
                objectMapper,
                FlowTraceConstants.RAW_EVENTS_TOPIC,
                FlowTraceConstants.DLQ_EVENTS_TOPIC
        );
        OtlpTraceMapper mapper = new OtlpTraceMapper(objectMapper);
        OtlpIngestionController controller = new OtlpIngestionController(
                apiKeyAuthService,
                rateLimiterService,
                ingestionService,
                mapper
        );

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void shouldIngestOtlpJsonWithHexIdsMaskingAndSqlSanitization() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_json_key")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        String otlpJson = """
                {
                  "resourceSpans": [
                    {
                      "resource": {
                        "attributes": [
                          {"key": "service.name", "value": {"stringValue": "checkout-service"}},
                          {"key": "service.version", "value": {"stringValue": "2.1.0"}},
                          {"key": "git.commit.sha", "value": {"stringValue": "deadbeef1234"}}
                        ]
                      },
                      "scopeSpans": [
                        {
                          "scope": {"name": "io.opentelemetry.jdbc"},
                          "spans": [
                            {
                              "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
                              "spanId": "00f067aa0ba902b7",
                              "parentSpanId": "0000000000000001",
                              "name": "SELECT users",
                              "kind": 3,
                              "startTimeUnixNano": "1700000000000000000",
                              "endTimeUnixNano": "1700000000050000000",
                              "attributes": [
                                {"key": "db.system", "value": {"stringValue": "postgresql"}},
                                {"key": "db.statement", "value": {"stringValue": "SELECT * FROM users WHERE email = 'alice@example.com' AND pin = 1234"}},
                                {"key": "db.password", "value": {"stringValue": "super-secret"}},
                                {"key": "http.authorization", "value": {"stringValue": "Bearer secret-token-value"}}
                              ],
                              "status": {"code": 2, "message": "Query failed"},
                              "events": [
                                {
                                  "name": "exception",
                                  "attributes": [
                                    {"key": "exception.type", "value": {"stringValue": "java.sql.SQLException"}},
                                    {"key": "exception.message", "value": {"stringValue": "Connection refused"}}
                                  ]
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """;

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_json_key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(otlpJson))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{}"));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(
                eq(FlowTraceConstants.RAW_EVENTS_TOPIC),
                eq(tenant.projectId() + ":4bf92f3577b34da6a3ce929d0e0e4736"),
                payloadCaptor.capture()
        );

        IngestedEventEnvelope envelope = objectMapper.readValue(payloadCaptor.getValue(), IngestedEventEnvelope.class);
        FlowTraceEvent event = envelope.event();
        assertThat(event.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(event.spanId()).isEqualTo("00f067aa0ba902b7");
        assertThat(event.parentSpanId()).isEqualTo("0000000000000001");
        assertThat(event.serviceName()).isEqualTo("checkout-service");
        assertThat(event.spanKind()).isEqualTo("CLIENT");
        assertThat(event.eventType()).isEqualTo("DB");
        assertThat(event.status()).isEqualTo("ERROR");
        assertThat(event.durationMicros()).isEqualTo(50_000L);
        assertThat(event.error()).isNotNull();
        assertThat(event.error().exceptionClass()).isEqualTo("java.sql.SQLException");
        assertThat(event.error().message()).isEqualTo("Connection refused");
        assertThat(event.attributes().get("service.version")).isEqualTo("2.1.0");
        assertThat(event.attributes().get("git.commit.sha")).isEqualTo("deadbeef1234");
        assertThat(event.attributes().get("db.statement")).isEqualTo("SELECT * FROM users WHERE email = ? AND pin = ?");
        assertThat(event.attributes().get("db.password")).isEqualTo("[MASKED]");
        assertThat(event.attributes().get("http.authorization")).isEqualTo("[MASKED]");
    }

    @Test
    void shouldIngestOtlpProtobufWithBearerAuthAndReturnProtobufResponse() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_proto_key")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        byte[] traceIdBytes = HexFormat.of().parseHex("11223344556677889900aabbccddeeff");
        byte[] spanIdBytes = HexFormat.of().parseHex("0102030405060708");

        ExportTraceServiceRequest protoRequest = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder()
                                .addAttributes(kv("service.name", "ledger-service"))
                                .addAttributes(kv("service.version", "3.0.0"))
                                .build())
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .addSpans(Span.newBuilder()
                                        .setTraceId(ByteString.copyFrom(traceIdBytes))
                                        .setSpanId(ByteString.copyFrom(spanIdBytes))
                                        .setName("POST /ledger/entries")
                                        .setKind(Span.SpanKind.SPAN_KIND_SERVER)
                                        .setStartTimeUnixNano(1_700_000_000_000_000_000L)
                                        .setEndTimeUnixNano(1_700_000_000_010_000_000L)
                                        .addAttributes(kv("http.request.method", "POST"))
                                        .addAttributes(kv("notes", "Authorization Bearer raw-jwt-token"))
                                        .setStatus(Status.newBuilder().setCode(Status.StatusCode.STATUS_CODE_OK).build())
                                        .build())
                                .build())
                        .build())
                .build();

        byte[] responseBytes = mockMvc.perform(post("/v1/traces")
                        .header("Authorization", "Bearer ft_live_proto_key")
                        .contentType("application/x-protobuf")
                        .content(protoRequest.toByteArray()))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/x-protobuf"))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();

        ExportTraceServiceResponse parsedResponse = ExportTraceServiceResponse.parseFrom(responseBytes);
        assertThat(parsedResponse.hasPartialSuccess()).isFalse();

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(
                eq(FlowTraceConstants.RAW_EVENTS_TOPIC),
                eq(tenant.projectId() + ":11223344556677889900aabbccddeeff"),
                payloadCaptor.capture()
        );

        IngestedEventEnvelope envelope = objectMapper.readValue(payloadCaptor.getValue(), IngestedEventEnvelope.class);
        assertThat(envelope.event().eventType()).isEqualTo("HTTP");
        assertThat(envelope.event().spanKind()).isEqualTo("SERVER");
        assertThat(envelope.event().attributes().get("notes")).isEqualTo("Authorization Bearer [MASKED]");
    }

    @Test
    void shouldReturn401WhenApiKeyInvalid429WhenRateLimitedAnd503WhenRateLimiterUnavailable() throws Exception {
        when(apiKeyAuthService.resolve(null)).thenReturn(Optional.empty());
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isUnauthorized());

        when(apiKeyAuthService.resolve("ft_live_limited")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.RATE_LIMITED);

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_limited")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"));

        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.UNAVAILABLE);

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_limited")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITER_UNAVAILABLE"));
    }

    private static KeyValue kv(String key, String value) {
        return KeyValue.newBuilder()
                .setKey(key)
                .setValue(AnyValue.newBuilder().setStringValue(value).build())
                .build();
    }
}
