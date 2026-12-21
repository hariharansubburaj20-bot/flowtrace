package io.flowtrace.api.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "projects",
       uniqueConstraints = @UniqueConstraint(name = "uq_project_name_per_org", columnNames = {"organization_id", "name"}))
public class Project {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 32)
    private String environment;

    @Column(name = "retention_days", nullable = false)
    private int retentionDays = 30;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Project() {
    }

    public Project(UUID id, UUID organizationId, String name, String environment, int retentionDays) {
        this.id = id;
        this.organizationId = organizationId;
        this.name = name;
        this.environment = environment;
        this.retentionDays = retentionDays;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public String getName() { return name; }
    public String getEnvironment() { return environment; }
    public int getRetentionDays() { return retentionDays; }
    public Instant getCreatedAt() { return createdAt; }
}
