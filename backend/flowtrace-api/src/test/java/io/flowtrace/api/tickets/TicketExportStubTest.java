package io.flowtrace.api.tickets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.repository.AuditLogRepository;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.security.Role;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketExportStubTest {

    private static HttpServer stubServer;
    private static String stubBaseUrl;
    private static final List<String> capturedRequests = new CopyOnWriteArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IssueTrackerConfigRepository configRepository;

    @Autowired
    private ExportedTicketRepository exportedTicketRepository;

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

    @BeforeAll
    static void startStubServer() throws Exception {
        stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stubServer.createContext("/rest/api/3/issue", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedRequests.add("JIRA:" + exchange.getRequestHeaders().getFirst("Authorization") + ":" + body);
            String resp = """
                    {"id":"10042","key":"PAY-42","self":"%s/rest/api/3/issue/10042"}
                    """.formatted(stubBaseUrl);
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        stubServer.createContext("/graphql", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedRequests.add("LINEAR:" + body);
            String resp = """
                    {"data":{"issueCreate":{"success":true,"issue":{"id":"lin-99","identifier":"ENG-99","url":"https://linear.app/acme/issue/ENG-99"}}}}
                    """;
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        stubServer.createContext("/repos/acme/payments/issues", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedRequests.add("GITHUB:" + body);
            String resp = """
                    {"id":777,"number":128,"html_url":"https://github.com/acme/payments/issues/128"}
                    """;
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        stubServer.start();
        stubBaseUrl = "http://127.0.0.1:" + stubServer.getAddress().getPort();
    }

    @AfterAll
    static void stopStubServer() {
        if (stubServer != null) {
            stubServer.stop(0);
        }
    }

    @Test
    void shouldEncryptTrackerTokensAndExportTicketsToJiraLinearAndGithub() throws Exception {
        capturedRequests.clear();
        TenantAuth orgA = registerTenant("tickets-a-" + UUID.randomUUID() + "@acme.io", "Acme Tickets");
        TenantAuth orgB = registerTenant("tickets-b-" + UUID.randomUUID() + "@other.io", "Other Tickets");
        UUID projectId = createProject(orgA.token(), "Checkout Service");

        // QA_VIEWER cannot configure issue trackers
        User qaUser = userRepository.save(new User(UUID.randomUUID(), "qa-" + UUID.randomUUID() + "@acme.io",
                passwordEncoder.encode("StrongPassword123!"), "QA"));
        memberRepository.save(new OrganizationMember(UUID.randomUUID(), orgA.orgId(), qaUser.getId(), Role.QA_VIEWER));
        String qaToken = jwtService.generateToken(qaUser.getId(), orgA.orgId(), qaUser.getEmail(), Role.QA_VIEWER);

        mockMvc.perform(put("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + qaToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "JIRA",
                                  "baseUrl": "%s",
                                  "projectOrRepoKey": "PAY",
                                  "authToken": "jira-secret-token-xyz",
                                  "usernameOrEmail": "bot@acme.io",
                                  "enabled": true
                                }
                                """.formatted(stubBaseUrl)))
                .andExpect(status().isForbidden());

        // Configure JIRA, LINEAR, GITHUB as OWNER
        mockMvc.perform(put("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "JIRA",
                                  "baseUrl": "%s",
                                  "projectOrRepoKey": "PAY",
                                  "authToken": "jira-secret-token-xyz",
                                  "usernameOrEmail": "bot@acme.io",
                                  "enabled": true
                                }
                                """.formatted(stubBaseUrl)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("JIRA"))
                .andExpect(jsonPath("$.authToken").doesNotExist())
                .andExpect(jsonPath("$.authTokenEnc").doesNotExist());

        mockMvc.perform(put("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "LINEAR",
                                  "baseUrl": "%s",
                                  "projectOrRepoKey": "team-eng-1",
                                  "authToken": "lin_api_secret_123",
                                  "enabled": true
                                }
                                """.formatted(stubBaseUrl)))
                .andExpect(status().isOk());

        mockMvc.perform(put("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "GITHUB",
                                  "baseUrl": "%s",
                                  "projectOrRepoKey": "acme/payments",
                                  "authToken": "ghp_secret_abc",
                                  "enabled": true
                                }
                                """.formatted(stubBaseUrl)))
                .andExpect(status().isOk());

        // Verify token encrypted at rest and never exposed on GET
        List<IssueTrackerConfig> storedConfigs = configRepository
                .findByOrganizationIdAndProjectIdOrderByCreatedAtAsc(orgA.orgId(), projectId);
        assertThat(storedConfigs).hasSize(3);
        assertThat(storedConfigs).allSatisfy(c -> {
            assertThat(c.getAuthTokenEnc()).startsWith("enc:v1:");
            assertThat(c.getAuthTokenEnc()).doesNotContain("jira-secret-token-xyz");
            assertThat(c.getAuthTokenEnc()).doesNotContain("lin_api_secret_123");
            assertThat(c.getAuthTokenEnc()).doesNotContain("ghp_secret_abc");
        });

        MvcResult listRes = mockMvc.perform(get("/v1/projects/" + projectId + "/integrations/issue-trackers")
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andReturn();
        String listJson = listRes.getResponse().getContentAsString();
        assertThat(listJson).doesNotContain("jira-secret-token-xyz", "lin_api_secret_123", "ghp_secret_abc", "enc:v1:");

        // Export ticket to JIRA
        mockMvc.perform(post("/v1/projects/" + projectId + "/tickets")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "JIRA",
                                  "traceId": "trace-jira-1",
                                  "errorFingerprint": "fp-abc123",
                                  "serviceName": "payment-service",
                                  "errorClass": "TimeoutException",
                                  "errorMessage": "Upstream gateway timeout"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.externalTicketId").value("PAY-42"))
                .andExpect(jsonPath("$.externalUrl").value(stubBaseUrl + "/browse/PAY-42"))
                .andExpect(jsonPath("$.provider").value("JIRA"));

        // Export ticket to LINEAR
        mockMvc.perform(post("/v1/projects/" + projectId + "/tickets")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "LINEAR",
                                  "traceId": "trace-lin-2",
                                  "title": "Checkout NPE"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.externalTicketId").value("ENG-99"))
                .andExpect(jsonPath("$.externalUrl").value("https://linear.app/acme/issue/ENG-99"))
                .andExpect(jsonPath("$.provider").value("LINEAR"));

        // Export ticket to GITHUB
        mockMvc.perform(post("/v1/projects/" + projectId + "/tickets")
                        .header("Authorization", "Bearer " + orgA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "provider": "GITHUB",
                                  "errorFingerprint": "fp-gh-3",
                                  "serviceName": "ledger-worker",
                                  "errorMessage": "Deadlock detected"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.externalTicketId").value("#128"))
                .andExpect(jsonPath("$.externalUrl").value("https://github.com/acme/payments/issues/128"))
                .andExpect(jsonPath("$.provider").value("GITHUB"));

        assertThat(capturedRequests).hasSize(3);
        assertThat(capturedRequests.get(0)).startsWith("JIRA:Basic ");
        assertThat(exportedTicketRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgA.orgId(), projectId))
                .hasSize(3);

        // Cross-tenant isolation returns 404
        mockMvc.perform(post("/v1/projects/" + projectId + "/tickets")
                        .header("Authorization", "Bearer " + orgB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"provider":"JIRA","traceId":"probe"}
                                """))
                .andExpect(status().isNotFound());

        // Delete tracker config
        mockMvc.perform(delete("/v1/projects/" + projectId + "/integrations/issue-trackers/LINEAR")
                        .header("Authorization", "Bearer " + orgA.token()))
                .andExpect(status().isNoContent());

        List<AuditLog> logs = auditLogRepository
                .findByOrganizationIdOrderByCreatedAtDesc(orgA.orgId(), PageRequest.of(0, 20))
                .getContent();
        assertThat(logs).extracting(AuditLog::getAction)
                .contains("ISSUE_TRACKER_CONFIGURED", "BUG_TICKET_EXPORTED", "ISSUE_TRACKER_DELETED");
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
