package io.flowtrace.ingestion.controller;

import com.google.protobuf.util.JsonFormat;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.ingestion.service.ApiKeyAuthService;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import io.flowtrace.ingestion.service.IngestionService;
import io.flowtrace.ingestion.service.IngestionService.IngestionSummary;
import io.flowtrace.ingestion.service.OtlpTraceMapper;
import io.flowtrace.ingestion.service.RateLimiterService;
import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import io.opentelemetry.proto.collector.trace.v1.ExportTracePartialSuccess;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
public class OtlpIngestionController {

    private static final String APPLICATION_X_PROTOBUF = "application/x-protobuf";
    private static final String APPLICATION_PROTOBUF = "application/protobuf";

    private final ApiKeyAuthService apiKeyAuthService;
    private final RateLimiterService rateLimiterService;
    private final IngestionService ingestionService;
    private final OtlpTraceMapper otlpTraceMapper;

    public OtlpIngestionController(
            ApiKeyAuthService apiKeyAuthService,
            RateLimiterService rateLimiterService,
            IngestionService ingestionService,
            OtlpTraceMapper otlpTraceMapper) {
        this.apiKeyAuthService = apiKeyAuthService;
        this.rateLimiterService = rateLimiterService;
        this.ingestionService = ingestionService;
        this.otlpTraceMapper = otlpTraceMapper;
    }

    @PostMapping(
            path = {"/v1/otlp/v1/traces", "/v1/traces"},
            consumes = {MediaType.APPLICATION_JSON_VALUE, APPLICATION_X_PROTOBUF, APPLICATION_PROTOBUF}
    )
    public ResponseEntity<?> ingestOtlpTraces(
            @RequestHeader(value = "X-FlowTrace-Key", required = false) String apiKeyHeader,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorizationHeader,
            @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
            @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String acceptHeader,
            @RequestBody(required = false) byte[] body) {

        String apiKey = extractApiKey(apiKeyHeader, authorizationHeader);
        TenantKeyContext tenant = apiKeyAuthService.resolve(apiKey).orElse(null);
        if (tenant == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("code", "INVALID_API_KEY", "message", "Invalid or revoked API key"));
        }

        if (body == null || body.length == 0) {
            return ResponseEntity.badRequest()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("code", "EMPTY_PAYLOAD", "message", "OTLP trace payload must not be empty"));
        }

        boolean protobufRequest = isProtobuf(contentType);
        List<FlowTraceEvent> events;
        try {
            if (protobufRequest) {
                events = otlpTraceMapper.fromProtobuf(body);
            } else {
                events = otlpTraceMapper.fromJson(new String(body, StandardCharsets.UTF_8));
            }
        } catch (IOException | IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("code", "INVALID_OTLP_PAYLOAD", "message", "Failed to parse OTLP trace payload"));
        }

        int rateUnits = Math.max(1, events.size());
        RateLimitDecision decision = rateLimiterService.check(tenant.projectId(), rateUnits);
        if (decision == RateLimitDecision.RATE_LIMITED) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", "60")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("code", "RATE_LIMIT_EXCEEDED", "message", "Project ingestion rate limit exceeded"));
        }
        if (decision == RateLimitDecision.UNAVAILABLE) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header("Retry-After", "5")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("code", "RATE_LIMITER_UNAVAILABLE", "message", "Ingestion rate limiter unavailable; please retry"));
        }

        IngestionSummary summary = events.isEmpty()
                ? new IngestionSummary(0, 0)
                : ingestionService.ingestBatch(tenant, events);

        ExportTraceServiceResponse.Builder responseBuilder = ExportTraceServiceResponse.newBuilder();
        if (summary.rejected() > 0) {
            responseBuilder.setPartialSuccess(
                    ExportTracePartialSuccess.newBuilder()
                            .setRejectedSpans(summary.rejected())
                            .build()
            );
        }
        ExportTraceServiceResponse responseProto = responseBuilder.build();

        boolean respondProtobuf = protobufRequest
                && (acceptHeader == null || !acceptHeader.toLowerCase(Locale.ROOT).contains("application/json"));

        if (respondProtobuf) {
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(APPLICATION_X_PROTOBUF))
                    .body(responseProto.toByteArray());
        }

        try {
            String jsonResponse = JsonFormat.printer().omittingInsignificantWhitespace().print(responseProto);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(jsonResponse);
        } catch (IOException ex) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{}");
        }
    }

    private static String extractApiKey(String apiKeyHeader, String authorizationHeader) {
        if (apiKeyHeader != null && !apiKeyHeader.isBlank()) {
            return apiKeyHeader.trim();
        }
        if (authorizationHeader != null && authorizationHeader.length() > 7
                && authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorizationHeader.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    private static boolean isProtobuf(String contentType) {
        if (contentType == null) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.contains(APPLICATION_X_PROTOBUF) || lower.contains(APPLICATION_PROTOBUF);
    }
}
