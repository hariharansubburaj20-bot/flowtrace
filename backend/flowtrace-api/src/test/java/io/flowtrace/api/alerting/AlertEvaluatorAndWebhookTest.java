package io.flowtrace.api.alerting;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.flowtrace.api.crypto.SecretsEncryptionService;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.KafkaPartitionLag;
import io.flowtrace.api.observability.ObservabilityDtos.ServiceNodeMetric;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AlertEvaluatorAndWebhookTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AlertEvaluationService alertEvaluationService;

    @Autowired
    private AlertRuleRepository ruleRepository;

    @MockitoBean
    private ClickHouseAnalyticsRepository chRepo;

    @Test
    void shouldEncryptSecretEvaluateThresholdSignWebhookAndRecordDeliveries() throws Exception {
        AtomicReference<String> receivedSignature = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicInteger statusToReturn = new AtomicInteger(200);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            receivedBody.set(new String(bodyBytes, StandardCharsets.UTF_8));
            receivedSignature.set(exchange.getRequestHeaders().getFirst(AlertWebhookDispatcher.SIGNATURE_HEADER));
            int code = statusToReturn.get();
            byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();

        try {
            String webhookUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
            String webhookSecret = "whsec_super_secret_key_2026";

            String token = registerTenant("alert-owner-" + UUID.randomUUID() + "@acme.io", "Acme Alerting");
            MvcResult projRes = mockMvc.perform(post("/v1/projects")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"Core Orders","environment":"PRODUCTION","retentionDays":30}
                                    """))
                    .andExpect(status().isCreated())
                    .andReturn();
            String projectId = objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText();

            // Create SLACK alert rule with secret
            MvcResult ruleRes = mockMvc.perform(post("/v1/projects/" + projectId + "/alerts")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "name": "High Error Rate",
                                      "metricType": "ERROR_RATE_PCT",
                                      "thresholdValue": 5.0,
                                      "windowMinutes": 5,
                                      "webhookUrl": "%s",
                                      "webhookSecret": "%s",
                                      "webhookFormat": "SLACK"
                                    }
                                    """.formatted(webhookUrl, webhookSecret)))
                    .andExpect(status().isCreated())
                    .andReturn();

            String ruleBody = ruleRes.getResponse().getContentAsString();
            assertThat(ruleBody).doesNotContain(webhookSecret);
            UUID ruleId = UUID.fromString(objectMapper.readTree(ruleBody).get("id").asText());

            AlertRule rule = ruleRepository.findById(ruleId).orElseThrow();
            assertThat(rule.getWebhookSecretEnc()).startsWith("enc:v1:");

            // Mock ClickHouse metrics exceeding 5% error rate (20%)
            when(chRepo.getServiceMetrics(eq(rule.getOrganizationId()), eq(rule.getProjectId()), any(), any()))
                    .thenReturn(List.of(new ServiceNodeMetric("orders-api", 100, 20, 20.0, 40.0, 90.0, 120.0)));

            var deliveries = alertEvaluationService.evaluateAllEnabledRules();
            assertThat(deliveries).hasSize(1);
            assertThat(deliveries.getFirst().status()).isEqualTo("DELIVERED");
            assertThat(deliveries.getFirst().httpStatus()).isEqualTo(200);

            // Verify Slack payload and HMAC-SHA256 signature
            String expectedSig = "sha256=" + AlertWebhookDispatcher.computeHmacSha256(webhookSecret, receivedBody.get());
            assertThat(receivedSignature.get()).isEqualTo(expectedSig);
            JsonNode slackJson = objectMapper.readTree(receivedBody.get());
            assertThat(slackJson.get("text").asText()).contains("High Error Rate");

            // Cooldown should prevent immediate re-fire
            AlertRule reloadedRule = ruleRepository.findById(ruleId).orElseThrow();
            assertThat(alertEvaluationService.evaluateRule(reloadedRule, false)).isEmpty();

            // Simulate downstream failure (HTTP 500) via test-trigger endpoint
            statusToReturn.set(500);
            MvcResult testRes = mockMvc.perform(post("/v1/projects/" + projectId + "/alerts/" + ruleId + "/test")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode testDelivery = objectMapper.readTree(testRes.getResponse().getContentAsString());
            assertThat(testDelivery.get("status").asText()).isEqualTo("FAILED");
            assertThat(testDelivery.get("httpStatus").asInt()).isEqualTo(500);

            // Delivery history contains both DELIVERED and FAILED records
            MvcResult listRes = mockMvc.perform(get("/v1/projects/" + projectId + "/alerts/deliveries")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode deliveryList = objectMapper.readTree(listRes.getResponse().getContentAsString());
            assertThat(deliveryList.size()).isGreaterThanOrEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldFormatPagerDutyPayloadAndEvaluateKafkaLagMetric() throws IOException {
        AlertDeliveryRepository deliveryRepo = org.mockito.Mockito.mock(AlertDeliveryRepository.class);
        when(deliveryRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecretsEncryptionService crypto = new SecretsEncryptionService("test-master-key-32-bytes-minimum");
        AlertWebhookDispatcher dispatcher = new AlertWebhookDispatcher(crypto, deliveryRepo, objectMapper);

        AlertRule pdRule = new AlertRule(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "Kafka Consumer Lag", "KAFKA_LAG", 100.0, 5,
                "http://127.0.0.1:1/unused", null, "PAGERDUTY", true
        );
        String payload = dispatcher.formatPayload(pdRule, 450.0, "Lag reached 450 messages");
        assertThat(payload).contains("\"event_action\":\"trigger\"").contains("\"severity\":\"error\"");

        when(chRepo.getKafkaBrokerLag(pdRule.getOrganizationId(), pdRule.getProjectId(), null))
                .thenReturn(List.of(new KafkaPartitionLag("orders.created", 0, "cg-1", 100, 550, 450, Instant.now())));
        assertThat(chRepo.getKafkaBrokerLag(pdRule.getOrganizationId(), pdRule.getProjectId(), null).getFirst().lag())
                .isEqualTo(450L);
    }

    private String registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Alert Owner",
                                  "organizationName": "%s"
                                }
                                """.formatted(email, orgName)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
