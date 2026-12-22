package io.flowtrace.api.tickets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.security.OutboundUrlValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Component
public class IssueTrackerClient {

    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    private final OutboundUrlValidator outboundUrlValidator;

    @Autowired
    public IssueTrackerClient(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            OutboundUrlValidator outboundUrlValidator) {
        this.restClientBuilder = restClientBuilder;
        this.objectMapper = objectMapper;
        this.outboundUrlValidator = outboundUrlValidator;
    }

    public IssueTrackerClient(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this(restClientBuilder, objectMapper, new OutboundUrlValidator(""));
    }

    public CreatedExternalIssue createIssue(
            IssueTrackerConfig config,
            String decryptedAuthToken,
            String title,
            String description) {

        String baseUrl = trimTrailingSlash(config.getBaseUrl());
        outboundUrlValidator.validate(baseUrl, "INVALID_BASE_URL");
        RestClient client = restClientBuilder
                .requestFactory(OutboundUrlValidator.createNonRedirectingRequestFactory(3_000, 5_000))
                .build();

        return switch (config.getProvider()) {
            case JIRA -> createJiraIssue(client, baseUrl, config, decryptedAuthToken, title, description);
            case LINEAR -> createLinearIssue(client, baseUrl, config, decryptedAuthToken, title, description);
            case GITHUB -> createGithubIssue(client, baseUrl, config, decryptedAuthToken, title, description);
        };
    }

    private CreatedExternalIssue createJiraIssue(
            RestClient client,
            String baseUrl,
            IssueTrackerConfig config,
            String token,
            String title,
            String description) {

        String authHeader;
        if (config.getUsernameOrEmail() != null && !config.getUsernameOrEmail().isBlank()) {
            String creds = config.getUsernameOrEmail().trim() + ":" + token;
            authHeader = "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8));
        } else {
            authHeader = "Bearer " + token;
        }

        Map<String, Object> body = Map.of(
                "fields", Map.of(
                        "project", Map.of("key", config.getProjectOrRepoKey()),
                        "summary", title,
                        "description", Map.of(
                                "type", "doc",
                                "version", 1,
                                "content", List.of(Map.of(
                                        "type", "paragraph",
                                        "content", List.of(Map.of("type", "text", "text", description))
                                ))
                        ),
                        "issuetype", Map.of("name", "Bug")
                )
        );

        String responseBody = executePost(client, baseUrl + "/rest/api/3/issue", authHeader, MediaType.APPLICATION_JSON, body);
        try {
            JsonNode json = objectMapper.readTree(responseBody);
            String key = nonBlankText(json, "key");
            if (key == null) {
                key = nonBlankText(json, "id");
            }
            if (key == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Jira response missing issue key");
            }
            String url = nonBlankText(json, "url");
            if (url == null) {
                url = nonBlankText(json, "browseUrl");
            }
            if (url == null) {
                url = baseUrl + "/browse/" + key;
            }
            return new CreatedExternalIssue(key, url);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Failed to parse Jira response: " + ex.getMessage());
        }
    }

    private CreatedExternalIssue createLinearIssue(
            RestClient client,
            String baseUrl,
            IssueTrackerConfig config,
            String token,
            String title,
            String description) {

        String query = """
                mutation IssueCreate($teamId: String!, $title: String!, $description: String) {
                  issueCreate(input: { teamId: $teamId, title: $title, description: $description }) {
                    success
                    issue {
                      id
                      identifier
                      url
                    }
                  }
                }
                """;
        Map<String, Object> body = Map.of(
                "query", query,
                "variables", Map.of(
                        "teamId", config.getProjectOrRepoKey(),
                        "title", title,
                        "description", description
                )
        );

        String authHeader = token.startsWith("Bearer ") ? token : "Bearer " + token;
        String responseBody = executePost(client, baseUrl + "/graphql", authHeader, MediaType.APPLICATION_JSON, body);
        try {
            JsonNode json = objectMapper.readTree(responseBody);
            JsonNode issueNode = json.path("data").path("issueCreate").path("issue");
            String identifier = nonBlankText(issueNode, "identifier");
            if (identifier == null) {
                identifier = nonBlankText(issueNode, "id");
            }
            String url = nonBlankText(issueNode, "url");
            if (identifier == null || url == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Linear response missing created issue details");
            }
            return new CreatedExternalIssue(identifier, url);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Failed to parse Linear response: " + ex.getMessage());
        }
    }

    private CreatedExternalIssue createGithubIssue(
            RestClient client,
            String baseUrl,
            IssueTrackerConfig config,
            String token,
            String title,
            String description) {

        String repoKey = config.getProjectOrRepoKey().replaceAll("^/+|/+$", "");
        if (!repoKey.contains("/")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GITHUB_REPO", "GitHub projectOrRepoKey must be in 'owner/repo' format");
        }
        String[] parts = repoKey.split("/", 2);
        String endpoint = baseUrl + "/repos/" + parts[0] + "/" + parts[1] + "/issues";

        Map<String, Object> body = Map.of(
                "title", title,
                "body", description,
                "labels", List.of("bug", "flowtrace")
        );

        String responseBody = executePost(
                client,
                endpoint,
                "Bearer " + token,
                MediaType.valueOf("application/vnd.github+json"),
                body
        );
        try {
            JsonNode json = objectMapper.readTree(responseBody);
            String number = json.hasNonNull("number") ? "#" + json.get("number").asText() : nonBlankText(json, "id");
            String url = nonBlankText(json, "html_url");
            if (url == null) {
                url = nonBlankText(json, "url");
            }
            if (number == null || url == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "GitHub response missing created issue details");
            }
            return new CreatedExternalIssue(number, url);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Failed to parse GitHub response: " + ex.getMessage());
        }
    }

    private String executePost(
            RestClient client,
            String url,
            String authHeader,
            MediaType accept,
            Object body) {
        try {
            String res = client.post()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, authHeader)
                    .header(HttpHeaders.ACCEPT, accept.toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            if (res == null || res.isBlank()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Empty response from issue tracker");
            }
            return res;
        } catch (RestClientException ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_TRACKER_ERROR", "Issue tracker call failed: " + ex.getMessage());
        }
    }

    private static String trimTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String nonBlankText(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String val = node.get(field).asText();
        return (val != null && !val.isBlank()) ? val : null;
    }

    public record CreatedExternalIssue(String externalTicketId, String externalUrl) {
    }
}
