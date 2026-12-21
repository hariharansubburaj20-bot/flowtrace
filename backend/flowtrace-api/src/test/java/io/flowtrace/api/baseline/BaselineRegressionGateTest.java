package io.flowtrace.api.baseline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.baseline.BaselineDtos.AssertionType;
import io.flowtrace.api.baseline.BaselineDtos.QaAssertionRule;
import io.flowtrace.api.baseline.BaselineDtos.RegressionGateResult;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BaselineRegressionGateTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BaselineService baselineService;

    @Autowired
    private ObservabilityService observabilityService;

    @Autowired
    private io.flowtrace.api.security.JwtService jwtService;

    @MockitoBean
    private ClickHouseAnalyticsRepository chRepo;

    @Test
    void shouldEnforceBaselineCrudPermissionsGateCheckAndMaskedAssertions() throws Exception {
        String tokenOrgA = registerTenant("owner-a-" + UUID.randomUUID() + "@alpha.io", "Alpha Gate Org");
        String tokenOrgB = registerTenant("owner-b-" + UUID.randomUUID() + "@beta.io", "Beta Gate Org");

        // Create project in Org A
        MvcResult projRes = mockMvc.perform(post("/v1/projects")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Payments API","environment":"PRODUCTION","retentionDays":30}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String projectId = objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText();

        // Create project-bound API key in Org A
        MvcResult keyRes = mockMvc.perform(post("/v1/projects/" + projectId + "/api-keys")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"ci-gate-key"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String apiKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("plaintextKey").asText();

        // Refuse unsafe assertion attempting to match raw secret literal on sensitive key
        mockMvc.perform(post("/v1/projects/" + projectId + "/baselines")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "unsafe-secret-baseline",
                                  "serviceName": "auth-service",
                                  "operationName": "POST /login",
                                  "baselineTraceId": "trace-base-1",
                                  "assertions": [
                                    {"type": "ATTR_EQUALS", "attributeKey": "password", "expected": "hunter2"}
                                  ]
                                }
                                """))
                .andExpect(status().isBadRequest());

        // Create valid baseline with safe masked attribute assertions
        MvcResult baseRes = mockMvc.perform(post("/v1/projects/" + projectId + "/baselines")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "checkout-golden",
                                  "serviceName": "checkout-service",
                                  "operationName": "POST /checkout",
                                  "baselineTraceId": "trace-base-1",
                                  "maxDurationMicros": 500000,
                                  "p95ThresholdMs": 500.0,
                                  "assertions": [
                                    {"type": "SPAN_EXISTS", "serviceName": "checkout-service", "operationName": "POST /checkout"},
                                    {"type": "STATUS_EQUALS", "serviceName": "checkout-service", "expected": "OK"},
                                    {"type": "MAX_DURATION_MS", "serviceName": "checkout-service", "maxDurationMs": 500.0},
                                    {"type": "ATTR_EXISTS", "attributeKey": "authorization"},
                                    {"type": "ATTR_EQUALS", "attributeKey": "authorization", "expected": "[MASKED]"},
                                    {"type": "ATTR_REGEX", "attributeKey": "http.route", "expected": "^/checkout$"}
                                  ]
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String baselineId = objectMapper.readTree(baseRes.getResponse().getContentAsString()).get("id").asText();

        // Cross-tenant access must return 404
        mockMvc.perform(get("/v1/projects/" + projectId + "/baselines")
                        .header("Authorization", "Bearer " + tokenOrgB))
                .andExpect(status().isNotFound());

        // QA_VIEWER must get 403 on mutations (baselines & releases)
        String qaToken = jwtService.generateToken(
                UUID.randomUUID(), orgIdOfProject(tokenOrgA), "qa@alpha.io", io.flowtrace.common.security.Role.QA_VIEWER);
        mockMvc.perform(delete("/v1/projects/" + projectId + "/baselines/" + baselineId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/v1/projects/" + projectId + "/releases")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout-service","version":"v1.4.3"}
                                """))
                .andExpect(status().isForbidden());

        // Mock passing trace in ClickHouse
        Instant t0 = Instant.parse("2026-12-20T12:00:00Z");
        UUID projUuid = UUID.fromString(projectId);
        SpanDetail okSpan = new SpanDetail(
                "ev-ok", "trace-pass", "s1", null, "TXN-1", null,
                "checkout-service", "POST /checkout", "SERVER", "HTTP", "OK",
                t0, t0.plusMillis(120), 120_000L, 0L, 0,
                null, null, null, null, 0, null, null, null, null,
                Map.of("authorization", "Bearer super-secret-jwt", "http.route", "/checkout")
        );
        when(chRepo.findSpansByTraceId(orgIdOfProject(tokenOrgA), projUuid, "trace-pass"))
                .thenReturn(List.of(okSpan));

        // CI Gate via X-FlowTrace-Key passes with 200 OK
        MvcResult gatePass = mockMvc.perform(post("/v1/projects/" + projectId + "/ci/regression-gate")
                        .header("X-FlowTrace-Key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baselineId": "%s", "targetTraceId": "trace-pass", "failOnRegression": true}
                                """.formatted(baselineId)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode passJson = objectMapper.readTree(gatePass.getResponse().getContentAsString());
        assertThat(passJson.get("passed").asBoolean()).isTrue();
        assertThat(passJson.get("violations").size()).isZero();

        // Mock slow + failing trace
        SpanDetail slowErrSpan = new SpanDetail(
                "ev-fail", "trace-fail", "s1", null, "TXN-2", null,
                "checkout-service", "POST /checkout", "SERVER", "HTTP", "ERROR",
                t0, t0.plusMillis(800), 800_000L, 0L, 0,
                null, null, null, null, 0, "RuntimeException", "Gateway timeout", null, "fp-err",
                Map.of("http.route", "/other")
        );
        when(chRepo.findSpansByTraceId(orgIdOfProject(tokenOrgA), projUuid, "trace-fail"))
                .thenReturn(List.of(slowErrSpan));

        // CI Gate fails with 422 Unprocessable Entity when failOnRegression=true
        MvcResult gateFail = mockMvc.perform(post("/v1/projects/" + projectId + "/ci/regression-gate")
                        .header("X-FlowTrace-Key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baselineId": "%s", "targetTraceId": "trace-fail", "failOnRegression": true}
                                """.formatted(baselineId)))
                .andExpect(status().isUnprocessableEntity())
                .andReturn();
        JsonNode failJson = objectMapper.readTree(gateFail.getResponse().getContentAsString());
        assertThat(failJson.get("passed").asBoolean()).isFalse();
        assertThat(failJson.get("violations").size()).isGreaterThanOrEqualTo(3);

        // Release markers & Saved views tenant isolation + API key support + repositoryUrl validation
        mockMvc.perform(post("/v1/projects/" + projectId + "/releases")
                        .header("X-FlowTrace-Key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout-service","version":"v1.4.2","commitSha":"abc123def","repositoryUrl":"https://github.com/acme/checkout"}
                                """))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/v1/projects/" + projectId + "/releases")
                        .header("X-FlowTrace-Key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout-service","version":"v1.4.3","repositoryUrl":"javascript:alert(1)"}
                                """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/v1/projects/" + projectId + "/releases")
                        .header("X-FlowTrace-Key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout-service","version":"v1.4.4","repositoryUrl":"data:text/html,<script>alert(1)</script>"}
                                """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/v1/projects/" + projectId + "/releases")
                        .header("Authorization", "Bearer " + tokenOrgB))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/v1/projects/" + projectId + "/saved-views")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Slow Errors","pageKey":"transactions","filterStateJson":"{\\"status\\":\\"ERROR\\"}"}
                                """))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/v1/projects/" + projectId + "/saved-views")
                        .header("Authorization", "Bearer " + tokenOrgB))
                .andExpect(status().isNotFound());
    }

    @Test
    void shouldRefuseUnsafeSecretAssertionDuringDirectEvaluationWithoutLeakingSecrets() throws Exception {
        String assertionsJson = objectMapper.writeValueAsString(List.of(
                new QaAssertionRule(AssertionType.ATTR_EQUALS, null, null, "raw-secret-value", null, "api_key"),
                new QaAssertionRule(AssertionType.ATTR_REGEX, null, null, "sk_live_.*", null, "secret_token")
        ));
        GoldenBaseline baseline = new GoldenBaseline(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "direct-check", "auth", "POST /token", "base-1",
                null, null, assertionsJson, null
        );
        Instant t0 = Instant.now();
        TransactionTraceDetail trace = observabilityService.assembleTrace("t-sec", List.of(
                new SpanDetail(
                        "e1", "t-sec", "s1", null, null, null,
                        "auth", "POST /token", "SERVER", "HTTP", "OK",
                        t0, t0.plusMillis(10), 10_000L, 0L, 0,
                        null, null, null, null, 0, null, null, null, null,
                        Map.of("api_key", "raw-secret-value", "secret_token", "sk_live_9999")
                )
        ));

        RegressionGateResult result = baselineService.evaluateTraceAgainstBaseline(baseline, trace);

        assertThat(result.passed()).isFalse();
        assertThat(result.assertionResults()).hasSize(2);
        assertThat(result.assertionResults()).allSatisfy(ar -> {
            assertThat(ar.passed()).isFalse();
            assertThat(ar.message()).contains("Refused unsafe assertion");
            assertThat(ar.message()).doesNotContain("sk_live_9999");
        });
    }

    @Test
    void shouldNormalizeHyphenatedAndUnderscoredSensitiveKeysAndMaskBase64BearerTokens() {
        assertThat(SensitiveAttributeGuard.isSensitiveKey("access_key")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("card_number")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("credit-card")).isTrue();
        assertThat(SensitiveAttributeGuard.isSensitiveKey("private_key")).isTrue();

        Map<String, String> masked = SensitiveAttributeGuard.maskAttributes(Map.of(
                "access_key", "AKIA123",
                "card_number", "4111111111111111",
                "credit_card", "4242",
                "private_key", "pem-data",
                "auth_header", "Bearer dXNlcjpwYXNz+/=="
        ));

        assertThat(masked.get("access_key")).isEqualTo("[MASKED]");
        assertThat(masked.get("card_number")).isEqualTo("[MASKED]");
        assertThat(masked.get("credit_card")).isEqualTo("[MASKED]");
        assertThat(masked.get("private_key")).isEqualTo("[MASKED]");
        assertThat(masked.get("auth_header")).isEqualTo("Bearer [MASKED]");
    }

    private UUID orgIdOfProject(String jwt) throws Exception {
        MvcResult meRes = mockMvc.perform(get("/v1/auth/me")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(meRes.getResponse().getContentAsString()).get("organizationId").asText());
    }

    private String registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Owner",
                                  "organizationName": "%s"
                                }
                                """.formatted(email, orgName)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
