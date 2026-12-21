package io.flowtrace.api.tickets;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "issue_tracker_configs",
       uniqueConstraints = @UniqueConstraint(name = "uq_issue_tracker_project_provider", columnNames = {"project_id", "provider"}))
public class IssueTrackerConfig {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 24)
    private IssueTrackerProvider provider;

    @Column(name = "base_url", nullable = false, length = 512)
    private String baseUrl;

    @Column(name = "project_or_repo_key", nullable = false, length = 120)
    private String projectOrRepoKey;

    @Column(name = "auth_token_enc", nullable = false, columnDefinition = "TEXT")
    private String authTokenEnc;

    @Column(name = "username_or_email", length = 255)
    private String usernameOrEmail;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IssueTrackerConfig() {
    }

    public IssueTrackerConfig(
            UUID id,
            UUID organizationId,
            UUID projectId,
            IssueTrackerProvider provider,
            String baseUrl,
            String projectOrRepoKey,
            String authTokenEnc,
            String usernameOrEmail,
            boolean enabled) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.projectOrRepoKey = projectOrRepoKey;
        this.authTokenEnc = authTokenEnc;
        this.usernameOrEmail = usernameOrEmail;
        this.enabled = enabled;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getProjectId() {
        return projectId;
    }

    public IssueTrackerProvider getProvider() {
        return provider;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getProjectOrRepoKey() {
        return projectOrRepoKey;
    }

    public String getAuthTokenEnc() {
        return authTokenEnc;
    }

    public String getUsernameOrEmail() {
        return usernameOrEmail;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void update(String baseUrl, String projectOrRepoKey, String authTokenEnc, String usernameOrEmail, boolean enabled) {
        this.baseUrl = baseUrl;
        this.projectOrRepoKey = projectOrRepoKey;
        if (authTokenEnc != null) {
            this.authTokenEnc = authTokenEnc;
        }
        this.usernameOrEmail = usernameOrEmail;
        this.enabled = enabled;
    }
}
