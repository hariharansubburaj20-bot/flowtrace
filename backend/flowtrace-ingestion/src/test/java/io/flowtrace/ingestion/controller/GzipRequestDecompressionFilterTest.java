package io.flowtrace.ingestion.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.ingestion.config.GzipRequestDecompressionFilter;
import io.flowtrace.ingestion.service.ApiKeyAuthService;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import io.flowtrace.ingestion.service.IngestionService;
import io.flowtrace.ingestion.service.IngestionService.IngestionSummary;
import io.flowtrace.ingestion.service.RateLimiterService;
import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration"
})
@AutoConfigureMockMvc
class GzipRequestDecompressionFilterTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IngestionController ingestionController;

    @Autowired
    private OtlpIngestionController otlpIngestionController;

    @MockitoBean
    private ApiKeyAuthService apiKeyAuthService;

    @MockitoBean
    private RateLimiterService rateLimiterService;

    @MockitoBean
    private IngestionService ingestionService;

    @Test
    void shouldDecompressGzippedBatchRequestAndPassParsedEventsToIngestionService() throws Exception {
        TenantKeyContext tenant = new TenantKeyContext(UUID.randomUUID(), UUID.randomUUID());
        when(apiKeyAuthService.resolve("ft_live_sdk_key")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);
        when(ingestionService.ingestBatch(eq(tenant), anyList())).thenReturn(new IngestionSummary(1, 0));

        FlowTraceEvent event = new FlowTraceEvent(
                "1.0",
                "evt-gzip-1",
                "4bf92f3577b34da6a3ce929d0e0e4736",
                "00f067aa0ba902b7",
                null,
                "TXN-42",
                "CORR-42",
                "orders-service",
                "POST /orders",
                "SERVER",
                "HTTP",
                "OK",
                1_700_000_000_000_000L,
                1_700_000_000_025_000L,
                25_000L,
                null,
                null,
                Map.of("http.status_code", "201")
        );

        byte[] jsonBytes = objectMapper.writeValueAsBytes(Map.of("events", List.of(event)));
        byte[] gzipped = gzip(jsonBytes);

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_sdk_key")
                        .header(HttpHeaders.CONTENT_ENCODING, "GZIP")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gzipped))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(0));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FlowTraceEvent>> eventsCaptor = ArgumentCaptor.forClass(List.class);
        verify(ingestionService).ingestBatch(eq(tenant), eventsCaptor.capture());

        assertThat(eventsCaptor.getValue()).hasSize(1);
        FlowTraceEvent parsed = eventsCaptor.getValue().getFirst();
        assertThat(parsed.eventId()).isEqualTo("evt-gzip-1");
        assertThat(parsed.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(parsed.serviceName()).isEqualTo("orders-service");
        assertThat(parsed.attributes()).containsEntry("http.status_code", "201");
    }

    @Test
    void shouldDecompressGzippedOtlpJsonAndProtobufRequests() throws Exception {
        TenantKeyContext tenant = new TenantKeyContext(UUID.randomUUID(), UUID.randomUUID());
        when(apiKeyAuthService.resolve("ft_live_otlp_key")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(eq(tenant.projectId()), anyInt())).thenReturn(RateLimitDecision.ALLOWED);
        when(ingestionService.ingestBatch(eq(tenant), anyList())).thenReturn(new IngestionSummary(1, 0));

        String otlpJson = """
                {
                  "resourceSpans": [
                    {
                      "resource": {
                        "attributes": [
                          {"key": "service.name", "value": {"stringValue": "payment-service"}}
                        ]
                      },
                      "scopeSpans": [
                        {
                          "spans": [
                            {
                              "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
                              "spanId": "00f067aa0ba902b7",
                              "name": "POST /payments",
                              "kind": 2,
                              "startTimeUnixNano": "1700000000000000000",
                              "endTimeUnixNano": "1700000000010000000",
                              "status": {"code": 1}
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """;

        mockMvc.perform(post("/v1/otlp/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_otlp_key")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gzip(otlpJson.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{}"));

        ExportTraceServiceRequest protoRequest = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder()
                                .addAttributes(KeyValue.newBuilder()
                                        .setKey("service.name")
                                        .setValue(AnyValue.newBuilder().setStringValue("billing-service").build())
                                        .build())
                                .build())
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .addSpans(Span.newBuilder()
                                        .setName("GET /invoices")
                                        .setStartTimeUnixNano(1_700_000_000_000_000_000L)
                                        .setEndTimeUnixNano(1_700_000_000_005_000_000L)
                                        .build())
                                .build())
                        .build())
                .build();

        mockMvc.perform(post("/v1/traces")
                        .header("X-FlowTrace-Key", "ft_live_otlp_key")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType("application/x-protobuf")
                        .content(gzip(protoRequest.toByteArray())))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/x-protobuf"));
    }

    @Test
    void shouldReturn400ForMalformedGzipPayload() throws Exception {
        byte[] notGzipBytes = "{\"events\":[]}".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_sdk_key")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(notGzipBytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_GZIP_PAYLOAD"));

        verifyNoInteractions(ingestionService);
    }

    @Test
    void shouldReturn413WhenDecompressedPayloadExceedsLimit() throws Exception {
        MockMvc boundedMockMvc = MockMvcBuilders
                .standaloneSetup(ingestionController, otlpIngestionController)
                .addFilters(new GzipRequestDecompressionFilter(128))
                .build();

        String largeJson = "{\"events\":[{\"notes\":\"" + "a".repeat(512) + "\"}]}";
        byte[] gzippedLargeJson = gzip(largeJson.getBytes(StandardCharsets.UTF_8));
        // Compressed size is well below 128 bytes, while decompressed size exceeds 128 bytes
        assertThat(gzippedLargeJson.length).isLessThan(128);

        boundedMockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_sdk_key")
                        .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(gzippedLargeJson))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        verifyNoInteractions(ingestionService);
    }

    @Test
    void shouldStripContentEncodingAndUpdateContentLengthHeadersOnWrappedRequest() throws Exception {
        GzipRequestDecompressionFilter filter = new GzipRequestDecompressionFilter();
        byte[] plainBytes = "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8);
        byte[] gzipped = gzip(plainBytes);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/ingest/events/batch");
        request.addHeader(HttpHeaders.CONTENT_ENCODING, "gzip");
        request.addHeader(HttpHeaders.CONTENT_LENGTH, String.valueOf(gzipped.length));
        request.addHeader("X-FlowTrace-Key", "ft_live_sdk_key");
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setCharacterEncoding(StandardCharsets.UTF_8.name());
        request.setContent(gzipped);

        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        jakarta.servlet.http.HttpServletRequest wrapped =
                (jakarta.servlet.http.HttpServletRequest) chain.getRequest();
        assertThat(wrapped).isNotNull();
        assertThat(wrapped.getHeader(HttpHeaders.CONTENT_ENCODING)).isNull();
        assertThat(Collections.list(wrapped.getHeaders(HttpHeaders.CONTENT_ENCODING))).isEmpty();
        assertThat(wrapped.getIntHeader(HttpHeaders.CONTENT_ENCODING)).isEqualTo(-1);
        assertThat(wrapped.getContentLength()).isEqualTo(plainBytes.length);
        assertThat(wrapped.getContentLengthLong()).isEqualTo(plainBytes.length);
        assertThat(wrapped.getHeader(HttpHeaders.CONTENT_LENGTH)).isEqualTo(String.valueOf(plainBytes.length));
        assertThat(wrapped.getIntHeader(HttpHeaders.CONTENT_LENGTH)).isEqualTo(plainBytes.length);
        assertThat(Collections.list(wrapped.getHeaders(HttpHeaders.CONTENT_LENGTH)))
                .containsExactly(String.valueOf(plainBytes.length));
        assertThat(Collections.list(wrapped.getHeaderNames()))
                .doesNotContain(HttpHeaders.CONTENT_ENCODING)
                .contains(HttpHeaders.CONTENT_LENGTH, "X-FlowTrace-Key");
        assertThat(wrapped.getReader().readLine()).isEqualTo("{\"hello\":\"world\"}");
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
            gzos.write(raw);
        }
        return baos.toByteArray();
    }
}
