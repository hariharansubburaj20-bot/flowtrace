package io.flowtrace.api.livetail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.LiveTailEvent;
import io.flowtrace.common.security.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LiveTailControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private LiveTailBroadcaster broadcaster;

    @Autowired
    private JwtService jwtService;

    @Test
    void shouldStreamFilteredLiveTailViaSseAndRejectCrossTenant() throws Exception {
        TenantAuth orgA = registerTenant("sse-alice@alpha.io", "Alpha SSE Org");
        TenantAuth orgB = registerTenant("sse-bob@beta.io", "Beta SSE Org");
        UUID projectA = createProject(orgA.token(), "SSE Payments");

        // Unauthenticated SSE must be rejected
        mockMvc.perform(get("/v1/projects/" + projectA + "/live-tail/stream"))
                .andExpect(status().is4xxClientError());

        // Cross-tenant SSE must return 404
        mockMvc.perform(get("/v1/projects/" + projectA + "/live-tail/stream")
                        .header("Authorization", "Bearer " + orgB.token()))
                .andExpect(status().isNotFound());

        // Authorized SSE with ?token= and filters
        MvcResult sseAsync = mockMvc.perform(get("/v1/projects/" + projectA + "/live-tail/stream")
                        .param("token", orgA.token())
                        .param("service", "payment-service")
                        .param("status", "ERROR"))
                .andExpect(request().asyncStarted())
                .andReturn();

        // Broadcast non-matching (OK) and matching (ERROR) events
        LiveTailEvent okEvent = sampleEvent("evt-ok", "payment-service", "OK", "txn-1");
        LiveTailEvent otherService = sampleEvent("evt-other", "ledger-service", "ERROR", "txn-2");
        LiveTailEvent matchingError = sampleEvent("evt-err", "payment-service", "ERROR", "txn-3");

        broadcaster.broadcast(projectA, okEvent);
        broadcaster.broadcast(projectA, otherService);
        broadcaster.broadcast(projectA, matchingError);

        String body = sseAsync.getResponse().getContentAsString();
        assertThat(body).contains("evt-err");
        assertThat(body).doesNotContain("evt-ok");
        assertThat(body).doesNotContain("evt-other");
    }

    @Test
    void shouldStreamFilteredLiveTailViaWebSocketAndEnforceAuth() throws Exception {
        TenantAuth orgA = registerTenant("ws-alice@alpha.io", "Alpha WS Org");
        TenantAuth orgB = registerTenant("ws-bob@beta.io", "Beta WS Org");
        UUID projectA = createProject(orgA.token(), "WS Settlements");

        StandardWebSocketClient wsClient = new StandardWebSocketClient();

        // Missing token -> handshake fails
        String noTokenUrl = "ws://localhost:" + port + "/ws/projects/" + projectA + "/live-tail";
        assertThatThrownBy(() -> wsClient.execute(new TextWebSocketHandler(), noTokenUrl).get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);

        // Cross-tenant token -> handshake fails (404)
        String crossTenantUrl = "ws://localhost:" + port + "/ws/projects/" + projectA + "/live-tail?token=" + orgB.token();
        assertThatThrownBy(() -> wsClient.execute(new TextWebSocketHandler(), crossTenantUrl).get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);

        // Valid connection with transactionId filter
        BlockingQueue<String> received = new LinkedBlockingQueue<>();
        String validUrl = "ws://localhost:" + port + "/ws/projects/" + projectA
                + "/live-tail?token=" + orgA.token() + "&transactionId=txn-target";

        WebSocketSession session = wsClient.execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                received.offer(message.getPayload());
            }
        }, validUrl).get(5, TimeUnit.SECONDS);

        try {
            // Simulate Redis subscriber message delivery
            LiveTailRedisSubscriber subscriber = new LiveTailRedisSubscriber(broadcaster, objectMapper);
            byte[] channel = FlowTraceConstants.liveTailChannel(projectA.toString()).getBytes(StandardCharsets.UTF_8);

            byte[] nonMatchingBytes = objectMapper.writeValueAsBytes(
                    sampleEvent("evt-skip", "payment-service", "OK", "txn-other"));
            subscriber.onMessage(new DefaultMessage(channel, nonMatchingBytes), null);

            byte[] matchingBytes = objectMapper.writeValueAsBytes(
                    sampleEvent("evt-match", "payment-service", "OK", "txn-target"));
            subscriber.onMessage(new DefaultMessage(channel, matchingBytes), null);

            String payload = received.poll(3, TimeUnit.SECONDS);
            assertThat(payload).isNotNull();
            LiveTailEvent parsed = objectMapper.readValue(payload, LiveTailEvent.class);
            assertThat(parsed.eventId()).isEqualTo("evt-match");
            assertThat(parsed.transactionId()).isEqualTo("txn-target");
            assertThat(received.poll(200, TimeUnit.MILLISECONDS)).isNull();
        } finally {
            session.close();
        }
    }

    @Test
    void shouldManageKafkaMappingsWithTenantIsolationAndRoleEnforcement() throws Exception {
        TenantAuth orgA = registerTenant("map-alice@alpha.io", "Alpha Mapping Org");
        TenantAuth orgB = registerTenant("map-bob@beta.io", "Beta Mapping Org");
        UUID projectA = createProject(orgA.token(), "Kafka Mapping Project");

        String qaViewerToken = jwtService.generateToken(
                UUID.randomUUID(),
                orgA.organizationId(),
                "qa@alpha.io",
                Role.QA_VIEWER
        );

        // QA_VIEWER cannot create mapping -> 403
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + qaViewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"orders-cg","topicPattern":"orders.*"}
                                """))
                .andExpect(status().isForbidden());

        // OWNER creates mapping -> 201
        MvcResult createdRes = mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"orders-cg","topicPattern":"orders.*"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.projectId").value(projectA.toString()))
                .andExpect(jsonPath("$.consumerGroup").value("orders-cg"))
                .andExpect(jsonPath("$.topicPattern").value("orders.*"))
                .andReturn();

        String mappingId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .get("id").asText();

        // Duplicate mapping -> 409
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"orders-cg","topicPattern":"orders.*"}
                                """))
                .andExpect(status().isConflict());

        // QA_VIEWER can list mappings -> 200
        mockMvc.perform(get("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + qaViewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(mappingId));

        // Cross-tenant GET/POST/DELETE -> 404
        mockMvc.perform(get("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + orgB.token()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/mappings")
                        .header("Authorization", "Bearer " + orgB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"consumerGroup":"evil-cg","topicPattern":"*"}
                                """))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/v1/projects/" + projectA + "/kafka/mappings/" + mappingId)
                        .header("Authorization", "Bearer " + orgB.token()))
                .andExpect(status().isNotFound());

        // QA_VIEWER cannot delete -> 403
        mockMvc.perform(delete("/v1/projects/" + projectA + "/kafka/mappings/" + mappingId)
                        .header("Authorization", "Bearer " + qaViewerToken))
                .andExpect(status().isForbidden());

        // OWNER deletes mapping -> 204
        mockMvc.perform(delete("/v1/projects/" + projectA + "/kafka/mappings/" + mappingId)
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isNoContent());

        // Audit log contains KAFKA_MAPPING_CREATED and KAFKA_MAPPING_DELETED
        mockMvc.perform(get("/v1/enterprise/audit-logs")
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("KAFKA_MAPPING_CREATED")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("KAFKA_MAPPING_DELETED")));
    }

    private TenantAuth registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Test User",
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

    private static LiveTailEvent sampleEvent(String eventId, String service, String status, String txnId) {
        return new LiveTailEvent(
                eventId,
                "trace-" + eventId,
                "span-" + eventId,
                null,
                txnId,
                "corr-1",
                service,
                "POST /pay",
                "HTTP",
                status,
                1_700_000_000_000L,
                12_500L,
                "ERROR".equals(status) ? "java.lang.IllegalStateException" : null,
                "ERROR".equals(status) ? "Insufficient funds" : null,
                null
        );
    }

    private record TenantAuth(String token, UUID organizationId) {
    }
}
