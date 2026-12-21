package io.flowtrace.api.story;

import io.flowtrace.api.domain.Project;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.story.TransactionStoryDtos.TransactionStoryResponse;
import io.flowtrace.api.story.TransactionStoryDtos.TransactionStoryStep;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TransactionStoryServiceTest {

    private final ProjectRepository projectRepository = mock(ProjectRepository.class);
    private final ClickHouseAnalyticsRepository chRepo = mock(ClickHouseAnalyticsRepository.class);
    private final ObservabilityService observabilityService = new ObservabilityService(projectRepository, chRepo);
    private final TransactionStoryService storyService =
            new TransactionStoryService(projectRepository, chRepo, observabilityService);

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void shouldBuildPlainEnglishStoryWithBottleneckAndErrorHints() {
        Instant t0 = Instant.parse("2026-12-20T10:00:00Z");

        SpanDetail httpRoot = new SpanDetail(
                "e1", "trace-story-1", "s1", null, "TXN-99", "CORR-99",
                "api-gateway", "POST /v1/payments", "SERVER", "HTTP", "OK",
                t0, t0.plusMillis(200), 200_000L, 0L, 0,
                null, null, null, null, 0,
                null, null, null, null, Map.of("http.method", "POST")
        );
        SpanDetail dbSpan = new SpanDetail(
                "e2", "trace-story-1", "s2", "s1", "TXN-99", "CORR-99",
                "payment-service", "SELECT ledger_accounts", "CLIENT", "DB", "OK",
                t0.plusMillis(20), t0.plusMillis(140), 120_000L, 20_000L, 1,
                null, null, null, null, 0,
                null, null, null, null,
                Map.of("db.system", "postgresql", "db.operation", "SELECT", "db.sql.table", "ledger_accounts")
        );
        SpanDetail kafkaSpan = new SpanDetail(
                "e3", "trace-story-1", "s3", "s1", "TXN-99", "CORR-99",
                "settlement-worker", "consume payment-settled", "CONSUMER", "KAFKA", "ERROR",
                t0.plusMillis(145), t0.plusMillis(195), 50_000L, 145_000L, 1,
                "payment.settled", 2, 412L, "settlement-cg", 2,
                "SocketTimeoutException", "Downstream bank gateway timed out", null, "fp-1", Map.of()
        );

        TransactionStoryResponse story = storyService.buildStory("trace-story-1", List.of(kafkaSpan, dbSpan, httpRoot));

        assertThat(story.traceId()).isEqualTo("trace-story-1");
        assertThat(story.transactionId()).isEqualTo("TXN-99");
        assertThat(story.status()).isEqualTo("ERROR");
        assertThat(story.totalDurationMs()).isEqualTo(200.0);
        assertThat(story.summary())
                .contains("api-gateway")
                .contains("1 error")
                .contains("3 steps")
                .contains("Primary bottleneck");

        assertThat(story.steps()).hasSize(3);

        TransactionStoryStep step1 = story.steps().get(0);
        assertThat(step1.stepNumber()).isEqualTo(1);
        assertThat(step1.narrative()).contains("handled incoming HTTP request 'POST /v1/payments'");
        assertThat(step1.errorHint()).isNull();

        TransactionStoryStep step2 = story.steps().get(1);
        assertThat(step2.stepNumber()).isEqualTo(2);
        assertThat(step2.bottleneck()).isTrue(); // 120ms = 60% > 40%
        assertThat(step2.narrative()).contains("postgresql").contains("SELECT on ledger_accounts");

        TransactionStoryStep step3 = story.steps().get(2);
        assertThat(step3.stepNumber()).isEqualTo(3);
        assertThat(step3.status()).isEqualTo("ERROR");
        assertThat(step3.narrative()).contains("payment.settled").contains("settlement-cg").contains("after 2 retries");
        assertThat(step3.errorHint()).contains("SocketTimeoutException").contains("timeout");
    }

    @Test
    void shouldMarkSingleSlowestSpanAsBottleneckWhenNoneExceedsFortyPercent() {
        Instant t0 = Instant.parse("2026-12-20T10:00:00Z");
        // Total span window: 100ms (t0 to t0+100ms), steps 35ms, 38ms, 27ms (none > 40ms)
        SpanDetail s1 = new SpanDetail(
                "e1", "trace-bal", "s1", null, null, null,
                "gateway", "GET /orders", "SERVER", "HTTP", "OK",
                t0, t0.plusMillis(35), 35_000L, 0L, 0,
                null, null, null, null, 0, null, null, null, null, Map.of());
        SpanDetail s2 = new SpanDetail(
                "e2", "trace-bal", "s2", "s1", null, null,
                "inventory", "reserve", "CLIENT", "EXTERNAL", "OK",
                t0.plusMillis(35), t0.plusMillis(73), 38_000L, 35_000L, 1,
                null, null, null, null, 0, null, null, null, null, Map.of());
        SpanDetail s3 = new SpanDetail(
                "e3", "trace-bal", "s3", "s1", null, null,
                "audit", "writeAudit", "INTERNAL", "INTERNAL", "OK",
                t0.plusMillis(73), t0.plusMillis(100), 27_000L, 73_000L, 1,
                null, null, null, null, 0, null, null, null, null, Map.of());

        TransactionStoryResponse story = storyService.buildStory("trace-bal", List.of(s1, s2, s3));

        assertThat(story.status()).isEqualTo("OK");
        assertThat(story.steps().get(0).bottleneck()).isFalse();
        assertThat(story.steps().get(1).bottleneck()).isTrue();
        assertThat(story.steps().get(2).bottleneck()).isFalse();
    }

    @Test
    void shouldReturn404WhenProjectNotInCurrentTenant() {
        UUID orgId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        TenantContext.set(new TenantPrincipal(UUID.randomUUID(), orgId, "user@org-a.com", Role.ENGINEER));

        when(projectRepository.findByIdAndOrganizationId(projectId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> storyService.getTransactionStory(projectId, "trace-1"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
