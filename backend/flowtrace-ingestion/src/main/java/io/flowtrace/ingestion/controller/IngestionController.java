package io.flowtrace.ingestion.controller;

import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.ingestion.service.ApiKeyAuthService;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import io.flowtrace.ingestion.service.IngestionService;
import io.flowtrace.ingestion.service.IngestionService.IngestionSummary;
import io.flowtrace.ingestion.service.RateLimiterService;
import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/ingest")
public class IngestionController {

    private final ApiKeyAuthService apiKeyAuthService;
    private final RateLimiterService rateLimiterService;
    private final IngestionService ingestionService;

    public IngestionController(
            ApiKeyAuthService apiKeyAuthService,
            RateLimiterService rateLimiterService,
            IngestionService ingestionService) {
        this.apiKeyAuthService = apiKeyAuthService;
        this.rateLimiterService = rateLimiterService;
        this.ingestionService = ingestionService;
    }

    @PostMapping("/events/batch")
    public ResponseEntity<?> ingestBatch(
            @RequestHeader(value = "X-FlowTrace-Key", required = false) String apiKey,
            @RequestBody BatchRequest request) {

        if (request == null || request.events() == null || request.events().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("code", "EMPTY_BATCH", "message", "events must not be empty"));
        }
        if (request.events().size() > 500) {
            return ResponseEntity.badRequest().body(Map.of("code", "BATCH_TOO_LARGE", "message", "Maximum 500 events per batch"));
        }

        TenantKeyContext tenant = apiKeyAuthService.resolve(apiKey).orElse(null);
        if (tenant == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("code", "INVALID_API_KEY", "message", "Invalid or revoked API key"));
        }

        RateLimitDecision decision = rateLimiterService.check(tenant.projectId(), request.events().size());
        if (decision == RateLimitDecision.RATE_LIMITED) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", "60")
                    .body(Map.of("code", "RATE_LIMIT_EXCEEDED", "message", "Project ingestion rate limit exceeded"));
        }
        if (decision == RateLimitDecision.UNAVAILABLE) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header("Retry-After", "5")
                    .body(Map.of("code", "RATE_LIMITER_UNAVAILABLE", "message", "Ingestion rate limiter unavailable; please retry"));
        }

        IngestionSummary summary = ingestionService.ingestBatch(tenant, request.events());
        return ResponseEntity.accepted().body(summary);
    }

    public record BatchRequest(
            @NotEmpty @Size(max = 500) List<FlowTraceEvent> events
    ) {
    }
}
