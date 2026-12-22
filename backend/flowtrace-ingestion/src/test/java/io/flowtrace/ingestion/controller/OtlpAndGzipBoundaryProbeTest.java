package io.flowtrace.ingestion.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.protobuf.ByteString;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.ingestion.config.GzipRequestDecompressionFilter;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OtlpAndGzipBoundaryProbeTest {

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

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new GzipRequestDecompressionFilter(2048))
                .build();
    }

    @Test
    void shouldHandleEmptyResourceSpansAndBearerAuthBoundaries() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_valid")).thenReturn(Optional.of(tenant));
        when(apiKeyAuthService.resolve("invalid_token")).thenReturn(Optional.empty());
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        // Empty resourceSpans with valid Bearer token (lowercase scheme)
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header(HttpHeaders.AUTHORIZATION, "bearer ft_live_valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{}"));

        verify(kafkaTemplate, never()).send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), anyString(), anyString());

        // Invalid Bearer token -> 401
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer invalid_token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_API_KEY"));

        // Blank Bearer token -> 401
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer    ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_API_KEY"));

        // Non-Bearer auth scheme -> 401
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resourceSpans\":[]}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_API_KEY"));
    }

    @Test
    void shouldRejectInvalidHexOrBase64IdsAndMalformedProtobufWith400() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_valid")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        // Invalid non-hex non-base64 traceId in JSON
        String invalidTraceIdJson = """
                {
                  "resourceSpans": [{
                    "scopeSpans": [{
                      "spans": [{
                        "traceId": "not-valid-hex-or-base64!!",
                        "spanId": "00f067aa0ba902b7",
                        "name": "op",
                        "startTimeUnixNano": "1700000000000000000",
                        "endTimeUnixNano": "1700000000001000000"
                      }]
                    }]
                  }]
                }
                """;
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidTraceIdJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OTLP_PAYLOAD"));

        // Malformed protobuf bytes -> 400 INVALID_OTLP_PAYLOAD
        mockMvc.perform(post("/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .contentType("application/x-protobuf")
                        .content(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0x80, 0x01}))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OTLP_PAYLOAD"));
    }

    @Test
    void shouldHandleBase64AndUppercaseHexIdsAndRouteMissingIdsToDlqWithPartialSuccess() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_valid")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        // Base64 traceId (S/kvNXezTaajzpKdDg5HNg== -> 4bf92f3577b34da6a3ce929d0e0e4736) + uppercase hex spanId
        String json = """
                {
                  "resourceSpans": [{
                    "resource": {
                      "attributes": [
                        {"key": "service.name", "value": {"stringValue": "ledger-service"}}
                      ]
                    },
                    "scopeSpans": [{
                      "spans": [{
                        "traceId": "S/kvNXezTaajzpKdDg5HNg==",
                        "spanId": "00F067AA0BA902B7",
                        "name": "GET /accounts",
                        "startTimeUnixNano": "1700000000000000000",
                        "endTimeUnixNano": "1700000000010000000"
                      }]
                    }]
                  }]
                }
                """;
        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andExpect(content().json("{}"));

        ArgumentCaptor<String> rawCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(
                eq(FlowTraceConstants.RAW_EVENTS_TOPIC),
                eq(tenant.projectId() + ":4bf92f3577b34da6a3ce929d0e0e4736"),
                rawCaptor.capture()
        );
        IngestedEventEnvelope env = objectMapper.readValue(rawCaptor.getValue(), IngestedEventEnvelope.class);
        assertThat(env.event().spanId()).isEqualTo("00f067aa0ba902b7");

        // Protobuf span missing traceId/spanId -> rejected by IngestionService schema validation -> DLQ + partialSuccess=1
        ExportTraceServiceRequest missingIdsProto = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder().build())
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .addSpans(Span.newBuilder()
                                        .setTraceId(ByteString.EMPTY)
                                        .setSpanId(ByteString.EMPTY)
                                        .setName("missing-ids-op")
                                        .setStartTimeUnixNano(1_700_000_000_000_000_000L)
                                        .setEndTimeUnixNano(1_700_000_000_005_000_000L)
                                        .build())
                                .build())
                        .build())
                .build();

        byte[] respBytes = mockMvc.perform(post("/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .contentType("application/x-protobuf")
                        .content(missingIdsProto.toByteArray()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        ExportTraceServiceResponse resp = ExportTraceServiceResponse.parseFrom(respBytes);
        assertThat(resp.hasPartialSuccess()).isTrue();
        assertThat(resp.getPartialSuccess().getRejectedSpans()).isEqualTo(1L);
        verify(kafkaTemplate).send(eq(FlowTraceConstants.DLQ_EVENTS_TOPIC), eq(tenant.projectId().toString()), anyString());
    }

    @Test
    void shouldHandleTruncatedAndEmptyGzipPayloads() throws Exception {
        byte[] validGzip = gzip("{\"resourceSpans\":[]}".getBytes(StandardCharsets.UTF_8));
        byte[] truncatedGzip = Arrays.copyOf(validGzip, Math.max(1, validGzip.length / 2));

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(truncatedGzip))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_GZIP_PAYLOAD"));

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[0]))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_GZIP_PAYLOAD"));
    }

    @Test
    void shouldMaskBearerTokensInExceptionStacktraceAndSanitizeSqlInOtlpAttributes() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_valid")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);

        String json = """
                {
                  "resourceSpans": [{
                    "resource": {
                      "attributes": [
                        {"key": "service.name", "value": {"stringValue": "payment-service"}}
                      ]
                    },
                    "scopeSpans": [{
                      "spans": [{
                        "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
                        "spanId": "00f067aa0ba902b7",
                        "name": "SELECT cards",
                        "startTimeUnixNano": "1700000000000000000",
                        "endTimeUnixNano": "1700000000020000000",
                        "attributes": [
                          {"key": "db.system", "value": {"stringValue": "postgresql"}},
                          {"key": "db.statement", "value": {"stringValue": "SELECT * FROM cards WHERE pan = '4111222233334444' AND pin IN (1234, 5678) -- check"}}
                        ],
                        "events": [{
                          "name": "exception",
                          "attributes": [
                            {"key": "exception.type", "value": {"stringValue": "java.lang.RuntimeException"}},
                            {"key": "exception.message", "value": {"stringValue": "Upstream rejected Bearer secret-jwt-token-999"}},
                            {"key": "exception.stacktrace", "value": {"stringValue": "java.lang.RuntimeException: Upstream rejected Bearer secret-jwt-token-999\\n\\tat io.flowtrace.Client.call(Client.java:42)"}}
                          ]
                        }]
                      }]
                    }]
                  }]
                }
                """;

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk());

        ArgumentCaptor<String> rawCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(
                eq(FlowTraceConstants.RAW_EVENTS_TOPIC),
                eq(tenant.projectId() + ":4bf92f3577b34da6a3ce929d0e0e4736"),
                rawCaptor.capture()
        );

        FlowTraceEvent event = objectMapper.readValue(rawCaptor.getValue(), IngestedEventEnvelope.class).event();
        assertThat(event.attributes().get("db.statement"))
                .isEqualTo("SELECT * FROM cards WHERE pan = ? AND pin IN (?)");
        assertThat(event.error().message()).doesNotContain("secret-jwt-token-999");
        assertThat(event.error().stackTrace()).doesNotContain("secret-jwt-token-999");
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
            gzos.write(raw);
        }
        return baos.toByteArray();
    }
}
