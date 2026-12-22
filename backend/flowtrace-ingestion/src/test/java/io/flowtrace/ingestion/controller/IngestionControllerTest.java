package io.flowtrace.ingestion.controller;

import io.flowtrace.ingestion.service.ApiKeyAuthService;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import io.flowtrace.ingestion.service.IngestionService;
import io.flowtrace.ingestion.service.IngestionService.IngestionSummary;
import io.flowtrace.ingestion.service.RateLimiterService;
import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IngestionControllerTest {

    private static final String SINGLE_EVENT_JSON = """
            {
              "events": [{
                "schemaVersion": "1.0",
                "eventId": "evt-1",
                "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
                "spanId": "00f067aa0ba902b7",
                "serviceName": "orders-api",
                "operationName": "POST /orders",
                "spanKind": "SERVER",
                "eventType": "HTTP",
                "status": "OK",
                "startTimeMicros": 1000,
                "endTimeMicros": 2000,
                "durationMicros": 1000,
                "attributes": {}
              }]
            }
            """;

    private ApiKeyAuthService apiKeyAuthService;
    private RateLimiterService rateLimiterService;
    private IngestionService ingestionService;
    private MockMvc mockMvc;
    private TenantKeyContext tenant;

    @BeforeEach
    void setUp() {
        apiKeyAuthService = mock(ApiKeyAuthService.class);
        rateLimiterService = mock(RateLimiterService.class);
        ingestionService = mock(IngestionService.class);
        tenant = new TenantKeyContext(UUID.randomUUID(), UUID.randomUUID());
        mockMvc = MockMvcBuilders.standaloneSetup(
                new IngestionController(apiKeyAuthService, rateLimiterService, ingestionService)
        ).build();
    }

    @Test
    void shouldAcceptBatchWhenAllowed() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_ok")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(tenant.projectId(), 1)).thenReturn(RateLimitDecision.ALLOWED);
        when(ingestionService.ingestBatch(eq(tenant), anyList())).thenReturn(new IngestionSummary(1, 0));

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SINGLE_EVENT_JSON))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(0));
    }

    @Test
    void shouldReturn429WhenRateLimitExceeded() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_limited")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(tenant.projectId(), 1)).thenReturn(RateLimitDecision.RATE_LIMITED);

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_limited")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SINGLE_EVENT_JSON))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));

        verify(ingestionService, never()).ingestBatch(eq(tenant), anyList());
    }

    @Test
    void shouldReturn503WhenRateLimiterUnavailable() throws Exception {
        when(apiKeyAuthService.resolve("ft_live_ok")).thenReturn(Optional.of(tenant));
        when(rateLimiterService.check(tenant.projectId(), 1)).thenReturn(RateLimitDecision.UNAVAILABLE);

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "ft_live_ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SINGLE_EVENT_JSON))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITER_UNAVAILABLE"));

        verify(ingestionService, never()).ingestBatch(eq(tenant), anyList());
    }

    @Test
    void shouldReturn401WhenApiKeyInvalid() throws Exception {
        when(apiKeyAuthService.resolve("bad")).thenReturn(Optional.empty());

        mockMvc.perform(post("/v1/ingest/events/batch")
                        .header("X-FlowTrace-Key", "bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SINGLE_EVENT_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_API_KEY"));
    }
}
