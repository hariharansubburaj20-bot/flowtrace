package io.flowtrace.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantIsolationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void shouldIsolateProjectsAndApiKeysAcrossTenants() throws Exception {
        String tokenOrgA = registerTenant("alice@alpha-bank.com", "Alpha Bank");
        String tokenOrgB = registerTenant("bob@beta-pay.com", "Beta Pay");

        // Org A creates a project and an API key
        MvcResult projectRes = mockMvc.perform(post("/v1/projects")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Core Payments","environment":"PRODUCTION","retentionDays":30}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        String orgAProjectId = objectMapper.readTree(projectRes.getResponse().getContentAsString())
                .get("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/v1/projects/" + orgAProjectId + "/api-keys")
                        .header("Authorization", "Bearer " + tokenOrgA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"prod-ingest-key"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode keyJson = objectMapper.readTree(keyRes.getResponse().getContentAsString());
        assertThat(keyJson.get("plaintextKey").asText()).startsWith("ft_live_");

        // Org B must NOT see Org A's projects or access Org A's API keys
        MvcResult orgBProjects = mockMvc.perform(get("/v1/projects")
                        .header("Authorization", "Bearer " + tokenOrgB))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(orgBProjects.getResponse().getContentAsString()).doesNotContain("Core Payments");

        mockMvc.perform(get("/v1/projects/" + orgAProjectId + "/api-keys")
                        .header("Authorization", "Bearer " + tokenOrgB))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/v1/projects/" + orgAProjectId + "/api-keys")
                        .header("Authorization", "Bearer " + tokenOrgB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"malicious-key"}
                                """))
                .andExpect(status().isNotFound());
    }

    private String registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Test Owner",
                                  "organizationName": "%s"
                                }
                                """.formatted(email, orgName)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
