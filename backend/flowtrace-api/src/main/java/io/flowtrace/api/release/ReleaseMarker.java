package io.flowtrace.api.release;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "release_markers")
public class ReleaseMarker {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "service_name", nullable = false, length = 120)
    private String serviceName;

    @Column(nullable = false, length = 80)
    private String version;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(length = 120)
    private String branch;

    @Column(name = "repository_url", length = 512)
    private String repositoryUrl;

    @Column(name = "source_root", length = 255)
    private String sourceRoot;

    @Column(name = "deployed_by", length = 150)
    private String deployedBy;

    @Column(name = "deployed_at", nullable = false)
    private Instant deployedAt;

    protected ReleaseMarker() {
    }

    public ReleaseMarker(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String serviceName,
            String version,
            String commitSha,
            String branch,
            String repositoryUrl,
            String sourceRoot,
            String deployedBy,
            Instant deployedAt) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.serviceName = serviceName;
        this.version = version;
        this.commitSha = commitSha;
        this.branch = branch;
        this.repositoryUrl = repositoryUrl;
        this.sourceRoot = sourceRoot;
        this.deployedBy = deployedBy;
        this.deployedAt = deployedAt != null ? deployedAt : Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getServiceName() { return serviceName; }
    public String getVersion() { return version; }
    public String getCommitSha() { return commitSha; }
    public String getBranch() { return branch; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getSourceRoot() { return sourceRoot; }
    public String getDeployedBy() { return deployedBy; }
    public Instant getDeployedAt() { return deployedAt; }
}
