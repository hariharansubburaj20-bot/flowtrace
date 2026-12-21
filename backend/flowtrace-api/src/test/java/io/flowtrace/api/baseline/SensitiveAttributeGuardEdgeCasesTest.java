package io.flowtrace.api.baseline;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.baseline.BaselineDtos.AssertionType;
import io.flowtrace.api.baseline.BaselineDtos.QaAssertionRule;
import io.flowtrace.api.baseline.BaselineDtos.RegressionGateResult;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SensitiveAttributeGuardEdgeCasesTest {

    private BaselineService baselineService;

    @BeforeEach
    void setUp() {
        ObservabilityService observabilityService = new ObservabilityService(
                mock(ProjectRepository.class),
                mock(ClickHouseAnalyticsRepository.class));
        baselineService = new BaselineService(
                mock(GoldenBaselineRepository.class),
                mock(ProjectRepository.class),
                mock(ClickHouseAnalyticsRepository.class),
                observabilityService,
                mock(AuditLogService.class),
                new ObjectMapper()
        );
    }

    @Test
    void shouldMaskTrickyKeyCasingAndRejectRawOrRegexSecretProbes() {
        assertThat(SensitiveAttributeGuard.isSensitiveKey("Authorization")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("AUTHORIZATION")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("x_api_key")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("X-API-KEY")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("cardNumber")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("CustomerCardNumber")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("http.route")).isFalse();

        // Regex .*secret.* on sensitive keys must be rejected
        for (String key : List.of("Authorization", "x_api_key", "cardNumber", "client_secret")) {
            QaAssertionRule regexProbe = new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, ".*secret.*", null, key);
            assertThat(SensitiveAttributeGuard.isUnsafeSensitiveRule(regexProbe))
                    .as("Expected unsafe rule for key=%s with .*secret.*", key)
                    .isTrue();

            QaAssertionRule safeExists = new QaAssertionRule(AssertionType.ATTR_EXISTS, null, null, null, null, key);
            QaAssertionRule safeMaskedEquals = new QaAssertionRule(AssertionType.ATTR_EQUALS, null, null, "[MASKED]", null, key);
            QaAssertionRule safeMaskedRegex = new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, "^\\[MASKED\\]$", null, key);

            assertThat(SensitiveAttributeGuard.isUnsafeSensitiveRule(safeExists)).isFalse();
            assertThat(SensitiveAttributeGuard.isUnsafeSensitiveRule(safeMaskedEquals)).isFalse();
            assertThat(SensitiveAttributeGuard.isUnsafeSensitiveRule(safeMaskedRegex)).isFalse();
        }
    }

    @Test
    void shouldEvaluateSafeAssertionsAndRefuseRegexSecretExtractionOnTrace() throws Exception {
        Map<String, String> attrs = Map.of(
                "Authorization", "Bearer top-secret-jwt-token",
                "x_api_key", "ft_live_raw_api_key_123",
                "cardNumber", "4111111111111111",
                "note", "header Bearer embedded-secret-val"
        );
        Instant t0 = Instant.now();
        SpanDetail span = new SpanDetail(
                "e1", "t-mask", "s1", null, null, null,
                "checkout", "POST /pay", "SERVER", "HTTP", "OK",
                t0, t0.plusMillis(20), 20_000L, 0L, 0,
                null, null, null, null, 0, null, null, null, null,
                attrs
        );
        TransactionTraceDetail trace = new ObservabilityService(
                mock(ProjectRepository.class),
                mock(ClickHouseAnalyticsRepository.class))
                .assembleTrace("t-mask", List.of(span));

        // 1. Safe masked assertions pass without exposing raw secrets
        String safeJson = new ObjectMapper().writeValueAsString(List.of(
                new QaAssertionRule(AssertionType.ATTR_EXISTS, null, null, null, null, "Authorization"),
                new QaAssertionRule(AssertionType.ATTR_EQUALS, null, null, "[MASKED]", null, "x_api_key"),
                new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, "^\\[MASKED\\]$", null, "cardNumber")
        ));
        GoldenBaseline safeBaseline = new GoldenBaseline(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "safe-mask", "checkout", "POST /pay", "t-base",
                null, null, safeJson, null
        );
        RegressionGateResult safeResult = baselineService.evaluateTraceAgainstBaseline(safeBaseline, trace);
        assertThat(safeResult.passed()).isTrue();
        assertThat(safeResult.violations()).isEmpty();

        // 2. Unsafe regex .*secret.* on sensitive key is refused, and non-sensitive key with Bearer token is masked before regex
        String unsafeJson = new ObjectMapper().writeValueAsString(List.of(
                new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, ".*secret.*", null, "Authorization"),
                new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, ".*embedded-secret-val.*", null, "note")
        ));
        GoldenBaseline unsafeBaseline = new GoldenBaseline(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "unsafe-mask", "checkout", "POST /pay", "t-base",
                null, null, unsafeJson, null
        );
        RegressionGateResult unsafeResult = baselineService.evaluateTraceAgainstBaseline(unsafeBaseline, trace);
        assertThat(unsafeResult.passed()).isFalse();
        assertThat(unsafeResult.assertionResults().get(0).passed()).isFalse();
        assertThat(unsafeResult.assertionResults().get(0).message()).contains("Refused unsafe assertion");
        assertThat(unsafeResult.assertionResults().get(1).passed()).isFalse();
    }
}
