package io.flowtrace.api.dlq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.repository.AuditLogRepository;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.event.DlqEnvelope;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.common.event.IngestedEventEnvelope;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DlqReplayAuditAndIsolationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DlqReplayRepository dlqReplayRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationMemberRepository memberRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private ConsumerFactory<String, String> consumerFactory;

    @MockitoBean
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void shouldFilterDlqByTenantEnforceRoleAndIdempotentlyReplayWithAuditLog() throws Exception {
        TenantAuth orgA = registerTenant("dlq-a-" + UUID.randomUUID() + "@alpha.io", "Alpha DLQ");
        TenantAuth orgB = registerTenant("dlq-b-" + UUID.randomUUID() + "@beta.io", "Beta DLQ");
        UUID projectA = createProject(orgA.token(), "Payments");
        UUID projectB = createProject(orgB.token(), "Other Payments");

        // Create QA_VIEWER in Org A
        User qaUser = userRepository.save(new User(UUID.randomUUID(), "qa-" + UUID.randomUUID() + "@alpha.io",
                passwordEncoder.encode("StrongPassword123!"), "QA Viewer"));
        memberRepository.save(new OrganizationMember(UUID.randomUUID(), orgA.orgId(), qaUser.getId(), Role.QA_VIEWER));
        String qaToken = jwtService.generateToken(qaUser.getId(), orgA.orgId(), qaUser.getEmail(), Role.QA_VIEWER);

        String validDlqId = "dlq-valid-" + UUID.randomUUID();
        String invalidEventDlqId = "dlq-invalid-evt-" + UUID.randomUUID();
        String otherTenantDlqId = "dlq-other-tenant-" + UUID.randomUUID();

        FlowTraceEvent validEvent = new FlowTraceEvent(
                "1.0", "evt-1", "trace-1", "span-1", null, "txn-1", "corr-1",
                "payment-service", "POST /charge", "SERVER", "HTTP", "OK",
                1000L, 2000L, 1000L, null, null, Map.of("env", "prod")
        );
        FlowTraceEvent invalidEvent = new FlowTraceEvent(
                "1.0", "", "trace-bad", "span-bad", null, null, null,
                "", "op", "SERVER", "HTTP", "OK",
                1000L, 2000L, 1000L, null, null, Map.of()
        );

        String validJson = objectMapper.writeValueAsString(new DlqEnvelope(
                validDlqId, orgA.orgId(), projectA, "TRANSIENT_FAILURE", Instant.now(), "{}", validEvent));
        String invalidEventJson = objectMapper.writeValueAsString(new DlqEnvelope(
                invalidEventDlqId, orgA.orgId(), projectA, "SCHEMA_ERROR", Instant.now(), "{}", invalidEvent));
        String otherTenantJson = objectMapper.writeValueAsString(new DlqEnvelope(
                otherTenantDlqId, orgB.orgId(), projectB, "OTHER_ORG_ERR", Instant.now(), "{}", validEvent));
        String corruptedJson = "{not-valid-json";
        String untaggedJson = """
                {"dlqId":"dlq-untagged","reason":"NO_TENANT","rawPayload":"bad"}
                """;

        when(consumerFactory.createConsumer(anyString(), any(), any())).thenAnswer(inv -> {
            MockConsumer<String, String> mockConsumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
            TopicPartition tp = new TopicPartition(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0);
            mockConsumer.updatePartitions(FlowTraceConstants.DLQ_EVENTS_TOPIC,
                    List.of(new PartitionInfo(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, null, null, null)));
            mockConsumer.updateBeginningOffsets(Map.of(tp, 0L));
            mockConsumer.updateEndOffsets(Map.of(tp, 5L));
            mockConsumer.schedulePollTask(() -> {
                mockConsumer.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 0L, projectA.toString(), validJson));
                mockConsumer.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 1L, projectA.toString(), invalidEventJson));
                mockConsumer.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 2L, projectB.toString(), otherTenantJson));
                mockConsumer.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 3L, "unknown", corruptedJson));
                mockConsumer.addRecord(new ConsumerRecord<>(FlowTraceConstants.DLQ_EVENTS_TOPIC, 0, 4L, "unknown", untaggedJson));
            });
            return mockConsumer;
        });

        @SuppressWarnings("unchecked")
        SendResult<String, String> sendResult = mock(SendResult.class);
        when(kafkaTemplate.send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        // 1. Inspect DLQ: must ONLY return Project A's records (never Org B, corrupted, or untagged)
        MvcResult inspectRes = mockMvc.perform(get("/v1/projects/" + projectA + "/kafka/dlq")
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();
        String inspectBody = inspectRes.getResponse().getContentAsString();
        assertThat(inspectBody).contains(validDlqId, invalidEventDlqId);
        assertThat(inspectBody).doesNotContain(otherTenantDlqId, "dlq-untagged", "NO_TENANT");

        // 2. QA_VIEWER cannot replay (403)
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["%s"]}
                                """.formatted(validDlqId)))
                .andExpect(status().isForbidden());

        // 3. Cross-tenant replay returns 404
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + orgB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["%s"]}
                                """.formatted(validDlqId)))
                .andExpect(status().isNotFound());

        // 4. Replay batch with 1 valid, 1 invalid schema, and 1 cross-tenant dlqId
        MvcResult replayRes = mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["%s","%s","%s"]}
                                """.formatted(validDlqId, invalidEventDlqId, otherTenantDlqId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayedCount").value(1))
                .andExpect(jsonPath("$.skippedCount").value(0))
                .andExpect(jsonPath("$.failedCount").value(2))
                .andReturn();

        JsonNode replayJson = objectMapper.readTree(replayRes.getResponse().getContentAsString());
        assertThat(replayJson.get("errors").size()).isEqualTo(2);

        // Verify KafkaTemplate received ONLY the 1 valid IngestedEventEnvelope
        var payloadCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate, times(1)).send(eq(FlowTraceConstants.RAW_EVENTS_TOPIC), eq(projectA + ":trace-1"), payloadCaptor.capture());
        IngestedEventEnvelope republished = objectMapper.readValue(payloadCaptor.getValue(), IngestedEventEnvelope.class);
        assertThat(republished.organizationId()).isEqualTo(orgA.orgId());
        assertThat(republished.projectId()).isEqualTo(projectA);
        assertThat(republished.event().eventId()).isEqualTo("evt-1");

        // Verify idempotency persistence and audit log
        assertThat(dlqReplayRepository.existsByProjectIdAndDlqId(projectA, validDlqId)).isTrue();
        List<AuditLog> logs = auditLogRepository
                .findByOrganizationIdOrderByCreatedAtDesc(orgA.orgId(), PageRequest.of(0, 20))
                .getContent();
        assertThat(logs).extracting(AuditLog::getAction).contains("DLQ_REPLAYED");

        // 5. Inspect again shows alreadyReplayed = true for validDlqId
        mockMvc.perform(get("/v1/projects/" + projectA + "/kafka/dlq")
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].alreadyReplayed").value(true));

        // 6. Replaying validDlqId a second time skips it idempotently without republishing
        clearInvocations(kafkaTemplate);
        mockMvc.perform(post("/v1/projects/" + projectA + "/kafka/dlq/replay")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"dlqIds":["%s"]}
                                """.formatted(validDlqId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayedCount").value(0))
                .andExpect(jsonPath("$.skippedCount").value(1))
                .andExpect(jsonPath("$.failedCount").value(0));

        verify(kafkaTemplate, never()).send(anyString(), anyString(), anyString());
    }

    private TenantAuth registerTenant(String email, String orgName) throws Exception {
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

    private record TenantAuth(String token, UUID orgId) {
    }
}
