package io.flowtrace.api.comments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.repository.AuditLogRepository;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.security.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SpanCommentIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationMemberRepository memberRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void shouldCreateListDeleteCommentsWithTenantIsolationAndAuditLogs() throws Exception {
        TenantAuth orgA = registerTenant("owner-a-" + UUID.randomUUID() + "@alpha.io", "Alpha Comments");
        TenantAuth orgB = registerTenant("owner-b-" + UUID.randomUUID() + "@beta.io", "Beta Comments");

        String projectAId = createProject(orgA.token(), "Alpha Payments");

        // Add QA_VIEWER and ENGINEER to Org A
        String qaToken = createMemberWithToken(orgA.orgId(), "qa-" + UUID.randomUUID() + "@alpha.io", Role.QA_VIEWER);
        String engToken = createMemberWithToken(orgA.orgId(), "eng-" + UUID.randomUUID() + "@alpha.io", Role.ENGINEER);

        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";

        // Engineer creates a span comment
        MvcResult createRes = mockMvc.perform(post("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + engToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"spanId":"00f067aa0ba902b7","body":"DB query took 450ms due to missing index"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.projectId").value(projectAId))
                .andExpect(jsonPath("$.traceId").value(traceId))
                .andExpect(jsonPath("$.spanId").value("00f067aa0ba902b7"))
                .andExpect(jsonPath("$.body").value("DB query took 450ms due to missing index"))
                .andReturn();

        String engCommentId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText();

        // QA_VIEWER can also collaborate by posting a comment
        MvcResult qaCreateRes = mockMvc.perform(post("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"Reproduced in staging regression run"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        String qaCommentId = objectMapper.readTree(qaCreateRes.getResponse().getContentAsString()).get("id").asText();

        // List returns both comments in chronological order
        mockMvc.perform(get("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // Cross-tenant access from Org B returns 404
        mockMvc.perform(get("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + orgB.token()))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments")
                        .header("Authorization", "Bearer " + orgB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"body":"cross-tenant probe"}
                                """))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments/" + engCommentId)
                        .header("Authorization", "Bearer " + orgB.token()))
                .andExpect(status().isNotFound());

        // QA_VIEWER cannot delete Engineer's comment (403)
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments/" + engCommentId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isForbidden());

        // QA_VIEWER can delete own comment (204)
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments/" + qaCommentId)
                        .header("Authorization", "Bearer " + qaToken))
                .andExpect(status().isNoContent());

        // OWNER can delete any comment in the org (204)
        mockMvc.perform(delete("/v1/projects/" + projectAId + "/traces/" + traceId + "/comments/" + engCommentId)
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isNoContent());

        // Verify audit logs recorded
        List<AuditLog> logs = auditLogRepository
                .findByOrganizationIdOrderByCreatedAtDesc(orgA.orgId(), PageRequest.of(0, 20))
                .getContent();
        assertThat(logs).extracting(AuditLog::getAction)
                .contains("SPAN_COMMENT_CREATED", "SPAN_COMMENT_DELETED");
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
                UUID.fromString(json.get("organizationId").asText()),
                UUID.fromString(json.get("userId").asText())
        );
    }

    private String createProject(String token, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/projects")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s","environment":"PRODUCTION","retentionDays":30}
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private String createMemberWithToken(UUID orgId, String email, Role role) {
        User user = userRepository.save(new User(UUID.randomUUID(), email, passwordEncoder.encode("StrongPassword123!"), role.name()));
        memberRepository.save(new OrganizationMember(UUID.randomUUID(), orgId, user.getId(), role));
        return jwtService.generateToken(user.getId(), orgId, user.getEmail(), role);
    }

    private record TenantAuth(String token, UUID orgId, UUID userId) {
    }
}
