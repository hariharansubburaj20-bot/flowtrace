package io.flowtrace.api.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.baseline.BaselineDtos.AssertionType;
import io.flowtrace.api.baseline.BaselineDtos.QaAssertionRule;
import io.flowtrace.api.baseline.BaselineDtos.RegressionGateResult;
import io.flowtrace.api.baseline.BaselineService;
import io.flowtrace.api.baseline.GoldenBaseline;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.security.Role;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Stage2Stage3AcceptanceTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private BaselineService baselineService;

    @Autowired
    private ObservabilityService observabilityService;

    @Autowired
    private List<RequestMappingHandlerMapping> handlerMappings;

    @MockitoBean
    private ClickHouseAnalyticsRepository chRepo;

    @MockitoBean
    private ConsumerFactory<String, String> consumerFactory;

    @MockitoBean
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void shouldVerifyEndToEndAuthUsageIsolationRbacMaskedGateAndR5BillingExclusion() throws Exception {
        // 1. Full Auth -> Org -> Project -> API Key -> Usage (strictly non-billing)
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String ownerAEmail = "owner-a-" + suffix + "@alpha.io";
        TenantAuth orgA = registerTenant(ownerAEmail, "Alpha Acceptance " + suffix);
        String loggedInOwnerAToken = login(ownerAEmail, "StrongPassword123!");

        mockMvc.perform(get("/v1/auth/me")
                        .header("Authorization", "Bearer " + loggedInOwnerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(ownerAEmail))
                .andExpect(jsonPath("$.organizationId").value(orgA.orgId().toString()))
                .andExpect(jsonPath("$.role").value("OWNER"));

        mockMvc.perform(get("/v1/orgs/current")
                        .header("Authorization", "Bearer " + loggedInOwnerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orgA.orgId().toString()));

        UUID projectAId = createProject(loggedInOwnerAToken, "Checkout Core");
        String apiKeyA = createApiKey(loggedInOwnerAToken, projectAId, "ci-acceptance-key");
        assertThat(apiKeyA).startsWith("ft_live_");

        MvcResult usageRes = mockMvc.perform(get("/v1/enterprise/usage")
                        .header("Authorization", "Bearer " + loggedInOwnerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organizationName").value("Alpha Acceptance " + suffix))
                .andExpect(jsonPath("$.planTier").isNotEmpty())
                .andExpect(jsonPath("$.periodMonth").isNotEmpty())
                .andExpect(jsonPath("$.monthlyEventQuota").isNumber())
                .andExpect(jsonPath("$.utilizationPercent").isNumber())
                .andExpect(jsonPath("$.byProject").isArray())
                .andReturn();
        String usageJson = usageRes.getResponse().getContentAsString().toLowerCase(Locale.ROOT);
        assertThat(usageJson).doesNotContain("stripe", "invoice", "checkout", "subscription", "creditcard", "paymentmethod", "billingperiod");

        // Provision Org B for cross-tenant checks
        TenantAuth orgB = registerTenant("owner-b-" + suffix + "@beta.io", "Beta Acceptance " + suffix);
        createProject(orgB.token(), "Beta Ledger");

        // Provision QA_VIEWER and ENGINEER in Org A via /v1/orgs/{orgId}/members + /v1/auth/login
        String qaEmail = "qa-" + suffix + "@alpha.io";
        String engEmail = "eng-" + suffix + "@alpha.io";
        userRepository.save(new User(UUID.randomUUID(), qaEmail, passwordEncoder.encode("StrongPassword123!"), "QA Viewer"));
        userRepository.save(new User(UUID.randomUUID(), engEmail, passwordEncoder.encode("StrongPassword123!"), "Platform Engineer"));

        addOrgMember(loggedInOwnerAToken, orgA.orgId(), qaEmail, Role.QA_VIEWER);
        addOrgMember(loggedInOwnerAToken, orgA.orgId(), engEmail, Role.ENGINEER);

        String qaToken = login(qaEmail, "StrongPassword123!");
        String engToken = login(engEmail, "StrongPassword123!");

        // Create Org A resources across all Stage 2 & Stage 3 domains
        String baselineId = createBaseline(loggedInOwnerAToken, projectAId, "checkout-golden");
        String releaseId = createRelease(loggedInOwnerAToken, projectAId, "v2.1.0");
        String alertId = createAlertRule(loggedInOwnerAToken, projectAId, "High Error Rate");
        String savedViewId = createSavedView(loggedInOwnerAToken, projectAId, "Critical Errors");
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String commentId = createComment(loggedInOwnerAToken, projectAId, traceId, "Latency spike on DB pool");
        configureIssueTracker(loggedInOwnerAToken, projectAId);
        String kafkaMappingId = createKafkaMapping(loggedInOwnerAToken, projectAId, "payments-cg-" + suffix, "payments.events." + suffix);

        // 2. Cross-tenant isolation (404 across orgs for all resources)
        assertCrossTenantNotFound(orgB.token(), projectAId, baselineId, releaseId, alertId, savedViewId, traceId, commentId, kafkaMappingId);

        // 3. RBAC enforcement: QA_VIEWER gets 403 on mutations; ENGINEER allowed
        assertQaViewerForbiddenOnMutations(qaToken, projectAId, baselineId, releaseId, alertId, kafkaMappingId);
        assertQaViewerAllowedOnReads(qaToken, projectAId, traceId);
        assertEngineerAllowedOnMutations(engToken, orgA.orgId(), projectAId, suffix);

        // 4. Safe masked payload assertions in regression gate
        verifySafeMaskedPayloadAssertionsInRegressionGate(loggedInOwnerAToken, orgA.orgId(), projectAId, apiKeyA);

        // 5. R5 static/runtime check: /v1/billing/** does not exist & zero Stripe/billing classes exist
        verifyR5BillingExclusion(loggedInOwnerAToken);
    }

    private void assertCrossTenantNotFound(
            String orgBToken,
            UUID projectAId,
            String baselineId,
            String releaseId,
            String alertId,
            String savedViewId,
            String traceId,
            String commentId,
            String kafkaMappingId) throws Exception {

        // Baselines
        mockMvc.perform(get("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/baselines/" + baselineId)
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());

        // Releases
        mockMvc.perform(get("/v1/projects/" + projectAId + "/releases")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/releases/" + releaseId)
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());

        // Alerts
        mockMvc.perform(get("/v1/projects/" + projectAId + "/alerts")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/v1/projects/" + projectAId + "/alerts/" + alertId)
                        .header("Authorization", "Bearer " + orgBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false}
                                """))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/alerts/deliveries")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());

        // Saved Views
        mockMvc.perform(get("/v1/projects/" + projectAId + "/saved-views")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/saved-views/" + savedViewId)
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());

        // Span Comments
        mockMvc.perform(get("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments/" + commentId)
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());

        // Issue Trackers
        mockMvc.perform(get("/v1/projects/" + projectAId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/v1/projects/" + projectAId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"provider":"GITHUB","baseUrl":"http://127.0.0.1:9999","projectOrRepoKey":"acme/app","authToken":"tok"}
                                """))
                .andExpect(status().isNotFound());

        // Kafka Mappings & DLQ
        mockMvc.perform(get("/v1/projects/" + projectAId + "/kafka/mappings")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/kafka/mappings/" + kafkaMappingId)
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/kafka/dlq")
                        .header("Authorization", "Bearer " + orgBToken))
                .andExpect(status().isNotFound());
    }

    private void assertQaViewerForbiddenOnMutations(
            String qaToken,
            UUID projectAId,
            String baselineId,
            String releaseId,
            String alertId,
            String kafkaMappingId) throws Exception {

        // Baselines
        mockMvc.perform(post("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"qa-attempt","serviceName":"svc","operationName":"GET /x","baselineTraceId":"t1"}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/baselines/" + baselineId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());

        // Releases
        mockMvc.perform(post("/v1/projects/" + projectAId + "/releases")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout","version":"v9.9.9"}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/releases/" + releaseId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());

        // Alerts
        mockMvc.perform(post("/v1/projects/" + projectAId + "/alerts")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"qa-alert","metricType":"ERROR_RATE_PCT","thresholdValue":5.0,"webhookUrl":"http://127.0.0.1:9999/hook"}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/v1/projects/" + projectAId + "/alerts/" + alertId)
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/alerts/" + alertId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());

        // Kafka Mappings
        mockMvc.perform(post("/v1/projects/" + projectAId + "/kafka/mappings")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"qa-cg","topicPattern":"qa.topic"}
                                """))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/kafka/mappings/" + kafkaMappingId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());

        // DLQ Replay
        mockMvc.perform(post("/v1/projects/" + projectAId + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["dlq-1"]}
                                """))
                .andExpect(status().isForbidden());

        // Issue Tracker Configuration
        mockMvc.perform(put("/v1/projects/" + projectAId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"provider":"LINEAR","baseUrl":"http://127.0.0.1:9999","projectOrRepoKey":"ENG","authToken":"tok"}
                                """))
                .andExpect(status().isForbidden());
    }

    private void assertQaViewerAllowedOnReads(String qaToken, UUID projectAId, String traceId) throws Exception {
        mockMvc.perform(get("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/releases")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/alerts")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/kafka/mappings")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk());
    }

    private void assertEngineerAllowedOnMutations(String engToken, UUID orgAId, UUID projectAId, String suffix) throws Exception {
        String engBaselineId = createBaseline(engToken, projectAId, "eng-baseline-" + suffix);
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/baselines/" + engBaselineId)
                        .header("Authorization", "Bearer " + engToken))
                .andExpect(status().isNoContent());

        String engReleaseId = createRelease(engToken, projectAId, "v2.2.0-eng");
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/releases/" + engReleaseId)
                        .header("Authorization", "Bearer " + engToken))
                .andExpect(status().isNoContent());

        String engAlertId = createAlertRule(engToken, projectAId, "Eng P95 Alert");
        mockMvc.perform(patch("/v1/projects/" + projectAId + "/alerts/" + engAlertId)
                        .header("Authorization", "Bearer " + engToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"thresholdValue":250.0,"enabled":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/alerts/" + engAlertId)
                        .header("Authorization", "Bearer " + engToken))
                .andExpect(status().isNoContent());

        String engMappingId = createKafkaMapping(engToken, projectAId, "eng-cg-" + suffix, "eng.events." + suffix);
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/kafka/mappings/" + engMappingId)
                        .header("Authorization", "Bearer " + engToken))
                .andExpect(status().isNoContent());

        // Engineer allowed to replay DLQ
        String dlqId = "dlq-eng-" + suffix;
        FlowTraceEvent validEvent = new FlowTraceEvent(
                "1.0", "evt-eng-1", "trace-eng-1", "span-eng-1", null, "txn-eng-1", "corr-eng-1",
                "checkout-service", "POST /checkout", "SERVER", "HTTP", "OK",
                1000L, 2000L, 1000L, null, null, Map.of()
        );
        String dlqJson = objectMapper.writeValueAsString(new DlqEnvelope(
                dlqId, orgAId, projectAId, "TRANSIENT_ERR", Instant.now(), "{}", validEvent));

        when(consumerFactory.createConsumer(anyString(), any(), any())).thenAnswer(inv -> {
            MockConsumer<String, String> mockConsumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
            TopicPartition tp = new TopicPartition(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0);
            mockConsumer.updatePartitions(FlowTraceConstants.DLQ_EVENTS_TOPIC,
                    List.of(new PartitionInfo(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, null, null, null)));
            mockConsumer.updateBeginningOffsets(Map.of(tp, 0L));
            mockConsumer.updateEndOffsets(Map.of(tp, 1L));
            mockConsumer.schedulePollTask(() -> mockConsumer.addRecord(
                    new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 0L, projectAId.toString(), dlqJson)));
            return mockConsumer;
        });

        @SuppressWarnings("unchecked")
        SendResult<String, String> sendResult = mock(SendResult.class);
        when(kafkaTemplate.send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        mockMvc.perform(post("/v1/projects/" + projectAId + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + engToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["%s"]}
                                """.formatted(dlqId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayedCount").value(1))
                .andExpect(jsonPath("$.failedCount").value(0));
    }

    private void verifySafeMaskedPayloadAssertionsInRegressionGate(
            String ownerToken,
            UUID orgAId,
            UUID projectAId,
            String apiKeyA) throws Exception {

        // Unsafe assertions matching raw secret literals must be rejected with 400
        mockMvc.perform(post("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "unsafe-literal-check",
                                  "serviceName": "auth-service",
                                  "operationName": "POST /login",
                                  "baselineTraceId": "trace-unsafe",
                                  "assertions": [
                                    {"type": "ATTR_EQUALS", "attributeKey": "password", "expected": "hunter2-raw-pass"}
                                  ]
                                }
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "unsafe-regex-check",
                                  "serviceName": "auth-service",
                                  "operationName": "POST /login",
                                  "baselineTraceId": "trace-unsafe",
                                  "assertions": [
                                    {"type": "ATTR_REGEX", "attributeKey": "api_key", "expected": "sk_live_.*"}
                                  ]
                                }
                                """))
                .andExpect(status().isBadRequest());

        // Safe masked assertions succeed
        MvcResult safeBaselineRes = mockMvc.perform(post("/v1/projects/" + projectAId + "/baselines")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "safe-masked-gate",
                                  "serviceName": "auth-service",
                                  "operationName": "POST /login",
                                  "baselineTraceId": "trace-safe-base",
                                  "maxDurationMicros": 300000,
                                  "assertions": [
                                    {"type": "SPAN_EXISTS", "serviceName": "auth-service", "operationName": "POST /login"},
                                    {"type": "STATUS_EQUALS", "serviceName": "auth-service", "expected": "OK"},
                                    {"type": "ATTR_EXISTS", "attributeKey": "authorization"},
                                    {"type": "ATTR_EXISTS", "attributeKey": "password"},
                                    {"type": "ATTR_EQUALS", "attributeKey": "authorization", "expected": "[MASKED]"},
                                    {"type": "ATTR_EQUALS", "attributeKey": "password", "expected": "[MASKED]"},
                                    {"type": "ATTR_REGEX", "attributeKey": "api_key", "expected": "^\\\\[MASKED\\\\]$"}
                                  ]
                                }
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String safeBaselineId = objectMapper.readTree(safeBaselineRes.getResponse().getContentAsString()).get("id").asText();

        Instant t0 = Instant.parse("2026-12-20T14:00:00Z");
        SpanDetail spanWithRawSecrets = new SpanDetail(
                "ev-sec-1", "trace-safe-target", "s1", null, "TXN-SEC", null,
                "auth-service", "POST /login", "SERVER", "HTTP", "OK",
                t0, t0.plusMillis(45), 45_000L, 0L, 0,
                null, null, null, null, 0, null, null, null, null,
                Map.of(
                        "authorization", "Bearer raw-top-secret-jwt-999",
                        "password", "hunter2-raw-pass",
                        "api_key", "sk_live_raw_key_888"
                )
        );
        when(chRepo.findSpansByTraceId(orgAId, projectAId, "trace-safe-target"))
                .thenReturn(List.of(spanWithRawSecrets));

        MvcResult gateRes = mockMvc.perform(post("/v1/projects/" + projectAId + "/ci/regression-gate")
                        .header("X-FlowTrace-Key", apiKeyA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baselineId": "%s", "targetTraceId": "trace-safe-target", "failOnRegression": true}
                                """.formatted(safeBaselineId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.violations.length()").value(0))
                .andReturn();

        String gateBody = gateRes.getResponse().getContentAsString();
        assertThat(gateBody).doesNotContain("raw-top-secret-jwt-999", "hunter2-raw-pass", "sk_live_raw_key_888");

        // Also confirm direct evaluation refuses unsafe rules without leaking raw secret values
        String unsafeAssertionsJson = objectMapper.writeValueAsString(List.of(
                new QaAssertionRule(AssertionType.ATTR_EQUALS, null, null, "hunter2-raw-pass", null, "password")
        ));
        GoldenBaseline tamperedBaseline = new GoldenBaseline(
                UUID.randomUUID(), orgAId, projectAId, "tampered", "auth-service", "POST /login",
                "trace-safe-base", null, null, unsafeAssertionsJson, null
        );
        TransactionTraceDetail trace = observabilityService.assembleTrace("trace-safe-target", List.of(spanWithRawSecrets));
        RegressionGateResult refusedResult = baselineService.evaluateTraceAgainstBaseline(tamperedBaseline, trace);
        assertThat(refusedResult.passed()).isFalse();
        assertThat(refusedResult.assertionResults().getFirst().message()).contains("Refused unsafe assertion");
        assertThat(objectMapper.writeValueAsString(refusedResult))
                .doesNotContain("raw-top-secret-jwt-999", "sk_live_raw_key_888");
    }

    private void verifyR5BillingExclusion(String ownerToken) throws Exception {
        // Runtime: unauthenticated /v1/billing/** is blocked (401/403), authenticated /v1/billing/** is 404 (not routed)
        mockMvc.perform(get("/v1/billing"))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).isIn(401, 403, 404));

        for (String path : List.of("/v1/billing", "/v1/billing/checkout", "/v1/billing/subscription", "/v1/billing/invoices")) {
            mockMvc.perform(get(path).header("Authorization", "Bearer " + ownerToken))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(post("/v1/billing/checkout")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());

        // Spring MVC handler mappings must not register any /v1/billing routes
        assertThat(handlerMappings.stream().flatMap(m -> m.getHandlerMethods().keySet().stream()))
                .noneMatch(info -> info.getPatternValues().stream()
                        .anyMatch(p -> p.toLowerCase(Locale.ROOT).contains("billing")
                                || p.toLowerCase(Locale.ROOT).contains("stripe")));

        // Static / classpath checks: Role has no canManageBilling(), no Stripe SDK on classpath, no billing classes in io.flowtrace
        assertThat(Arrays.stream(Role.class.getDeclaredMethods()).map(Method::getName))
                .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("billing"));

        assertThatThrownBy(() -> Class.forName("com.stripe.Stripe"))
                .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> Class.forName("com.stripe.model.checkout.Session"))
                .isInstanceOf(ClassNotFoundException.class);

        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] flowtraceClasses = resolver.getResources("classpath*:io/flowtrace/**/*.class");
        assertThat(flowtraceClasses).isNotEmpty();
        for (Resource resource : flowtraceClasses) {
            String filename = resource.getFilename();
            if (filename != null) {
                String lower = filename.toLowerCase(Locale.ROOT);
                assertThat(lower)
                        .as("Forbidden R5 class artifact on classpath: %s", filename)
                        .doesNotContain("billing", "stripe", "checkout", "invoice");
                if (!lower.startsWith("livetailbroadcaster$")) {
                    assertThat(lower)
                            .as("Forbidden billing subscription class on classpath: %s", filename)
                            .doesNotContain("subscription");
                }
            }
        }
    }

    private TenantAuth registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Owner User",
                                  "organizationName": "%s"
                                }
                                """.formatted(email, orgName)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return new TenantAuth(
                json.get("accessToken").asText(),
                UUID.fromString(json.get("organizationId").asText())
        );
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private void addOrgMember(String ownerToken, UUID orgId, String email, Role role) throws Exception {
        mockMvc.perform(post("/v1/orgs/" + orgId + "/members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","role":"%s"}
                                """.formatted(email, role.name())))
                .andExpect(status().isCreated());
    }

    private UUID createProject(String token, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","environment":"PRODUCTION","retentionDays":30}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private String createApiKey(String token, UUID projectId, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/api-keys")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("plaintextKey").asText();
    }

    private String createBaseline(String token, UUID projectId, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/baselines")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "serviceName": "checkout-service",
                                  "operationName": "POST /checkout",
                                  "baselineTraceId": "trace-base-1",
                                  "maxDurationMicros": 500000
                                }
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private String createRelease(String token, UUID projectId, String version) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/releases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"serviceName":"checkout-service","version":"%s","commitSha":"abc123"}
                                """.formatted(version)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private String createAlertRule(String token, UUID projectId, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/alerts")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "metricType": "ERROR_RATE_PCT",
                                  "thresholdValue": 5.0,
                                  "windowMinutes": 5,
                                  "webhookUrl": "http://127.0.0.1:19999/webhook",
                                  "webhookSecret": "whsec-test-secret",
                                  "webhookFormat": "GENERIC"
                                }
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private String createSavedView(String token, UUID projectId, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/saved-views")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","pageKey":"transactions","filterStateJson":"{\\"status\\":\\"ERROR\\"}"}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private String createComment(String token, UUID projectId, String traceId, String body) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"spanId":"00f067aa0ba902b7","body":"%s"}
                                """.formatted(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private void configureIssueTracker(String token, UUID projectId) throws Exception {
        mockMvc.perform(put("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "JIRA",
                                  "baseUrl": "http://127.0.0.1:19999",
                                  "projectOrRepoKey": "PAY",
                                  "authToken": "jira-secret-token",
                                  "usernameOrEmail": "bot@alpha.io",
                                  "enabled": true
                                }
                                """))
                .andExpect(status().isOk());
    }

    private String createKafkaMapping(String token, UUID projectId, String group, String topic) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects/" + projectId + "/kafka/mappings")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"%s","topicPattern":"%s"}
                                """.formatted(group, topic)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private record TenantAuth(String token, UUID orgId) {
    }
}
